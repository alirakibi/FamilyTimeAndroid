# Architecture

## 1. Division of labour

```
┌───────────────────────────── MainActivity (single screen) ─────────────────────────────┐
│  Device card        Build card          Runtime card        Pre-flight card             │
│      ▲                  ▲                    ▲                    ▲                      │
│      │                  │                    │                    │                      │
│  DeviceProfile     BuildInspector       RuntimePack          CompatEngine                │
│  GpuProbe          BuildFacts                                   (rule list)              │
│                          ▲                                                                │
│                     SafeZip  ←  SAF Uri (game .zip)                                        │
│                     GameStore ← /Android/data/…/files/games/<slug>/                        │
│                                                                                            │
│  [Launch]  →  LaunchProfile (env + argv)  →  LaunchService (foreground)  →  process tree   │
│                 │                                    │                                     │
│                 └── RuntimePack (nativeLibraryDir)   └── LogSink → UI console + launcher.log│
└────────────────────────────────────────────────────────────────────────────────────────────┘
```

Every decision the launcher makes is data → rules → verdict. There is no hidden state: the same
three inputs (device, build facts, runtime pack) always produce the same report, and the report is
reproducible from the text the user can copy out.

## 2. Key components

| Class | Responsibility | Notable detail |
|---|---|---|
| `DeviceProfile` | Snapshot of the phone | `Build.SOC_MODEL` on API 31+, `Os.sysconf(_SC_PAGESIZE)` for page size, `PackageManager` feature scan for the Vulkan level |
| `GpuProbe` | Real GPU identity | Creates an off-screen EGL PBuffer and reads `GL_RENDERER`. SoC model → GPU is guesswork; the driver string is not |
| `BuildFacts` | Plain data + rendering | `headline()`, `toLines()` — used by both the UI and the shared report |
| `BuildInspector` | Static analysis | Two entry points: `inspectDirectory` (post-install) and `inspectZip` (pre-install, streams, nothing extracted). Bounded reads: 8 MB for version sniffing, 24 MB total for token scanning |
| `SafeZip` | Import | Zip-slip check on canonical paths, 200k entry cap, 16 GB expansion cap, single-wrapper-dir stripping |
| `GameStore` | Locations | Payloads in app-specific *external* storage (visible in MTP), prefixes/logs in internal `files/work` |
| `RuntimePack` | Presence check | Looks for `libproot.so`, `libbox64.so`, `libwine.so` in `nativeLibraryDir`. Drives the "shell-only build" state |
| `CompatEngine` | Rules | Pure function `(device, build, pack) → Report`. Sorted most-severe-first. `recommendedMode` picks DXVK vs VKD3D |
| `LaunchProfile` | Reproduction | One place for env vars and argv, so a bug report can be replayed verbatim |
| `LaunchService` | Process ownership | Foreground special-use service, `PARTIAL_WAKE_LOCK` with a 4 h cap, stdout/stderr merged into `LogSink`, teardown in `finally` |
| `LogSink` | Observability | 4000-line ring + append-only `files/work/logs/launcher.log` + live listener for the console pane |

## 3. Inspecting a build without trusting it

`BuildInspector` never executes anything. It reads names, sizes, and two bounded byte ranges:

1. **`globalgamemanagers`** — the only reliable place the Unity editor version appears in a player
   build. Regex `\d{4,5}\.\d+\.\d+[abfp]\d+` (matches both `2021.3.18f1` and `6000.0.32f1`).
2. **Asset payloads** (`*.assets`, `*.unity3d`, `*.bundle`) — a streaming search for
   `ComputeShader`, `UnityComputeShader`, `B10G11R11`.

The compute check is explicitly a **heuristic**: shader binaries are compiled, so a negative result
does not prove the absence of compute. The UI says so rather than implying certainty. A positive
result is strong evidence, and for this title it is corroborated by the developer's own statements
and by the failure mode PC users hit.

## 4. The launch pipeline

`LaunchProfile#command` builds, in order:

```
libproot.so --kill-on-exit --link2symlink -0 -r <work>/rootfs
            -b /dev -b /proc -b /sys
            -b <work>/prefix:/home/player/.wine
            -b <game dir>:/game -w /game
            libbox64.so libwine.so FamilyTime.exe
            -force-d3d11|-force-d3d12 -screen-width W -screen-height H
            -screen-fullscreen 0 -window-mode windowed -logFile Z:\home\player\Player.log
```

- `-0` gives the guest a fake root, which Wine's installer-ish paths expect.
- The Unity switches are the same ones PC users already use for the black-screen workaround, so
  behaviour is comparable across platforms.
- `--kill-on-exit` matters: without it, orphaned `wineserver` processes survive the session and
  poison the next launch.
- `ProcessBuilder.directory(game)` plus `-w /game` means relative asset paths resolve the way the
  game expects.

Preconditions are checked *before* spawning anything, and each failure has its own message:
no game imported → no runtime pack → W^X blocked → missing rootfs → exec failure (with errno text).

## 5. Why framework-only (no AndroidX, no Compose)

The APK is 92 KB. That matters because the artifact may eventually sit next to a ~200 MB runtime
pack and a ~1 GB rootfs; every megabyte of UI framework is a megabyte the user pays for twice
(install + update). It also means the build has zero remote dependencies beyond AGP itself, so CI
on a fresh runner is fast and cannot break on a transitive version bump.

## 6. Failure handling philosophy

The launcher's job is to fail **loudly and early**, with a cause:

| Situation | Behaviour |
|---|---|
| Runtime pack missing | Launch disabled; dialog names the missing libs and the doc to read |
| targetSdk ≥ 29 (W^X) | Launch disabled; dialog explains the exec restriction and points at the `legacy` flavour |
| Pre-flight says BLOCK | Dialog with the first blocker; "Launch anyway" is still offered because the user may know better |
| Process exits non-zero | Exit code written to the console and the notification; log persisted |
| Exec throws (ENOENT/EACCES) | `IOException` message surfaced verbatim, never swallowed |

## 7. Deliberate non-goals

- **No attempt at a Winlator fork.** Copying a container runtime wholesale would add ~150 MB, a
  second build system, and GPL obligations, for a result that is still blocked by the GPU on this
  device. The clean interface (`RuntimePack` + `LaunchProfile`) means a fork can be dropped in later
  without touching the inspector, the rules, or the UI.
- **No automatic download of Wine/Box64.** Unattended binary fetching inside an emulation wrapper is
  how supply-chain incidents happen. The pack is staged deliberately, with pinned versions, by a
  human.
- **No game files, no DRM circumvention.** The wrapper assumes a legally obtained build.
