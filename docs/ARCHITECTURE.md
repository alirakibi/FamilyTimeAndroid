# Architecture

A standalone emulation layer: the APK owns no game. It owns a **library of things the user added**,
the **inspection** that turns a folder into facts, the **verdict** that explains whether those facts
can run here, and the **session** that executes the chosen executable.

## 1. Screens and data flow

```
┌────────────────────────── MainActivity — the hub ──────────────────────────┐
│  LIBRARY (GameLibrary)            SELECTED GAME (GameEntry + BuildFacts)   │
│    add folder / .exe / .zip ──┐        PRE-FLIGHT (CompatEngine)           │
│    re-scan ───────────────────┤        DEVICE (DeviceProfile/GpuProbe)     │
│    remove ────────────────────┘        RUNTIME (RuntimePack)               │
│                                 [ Launch ]                                 │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ Intent(EXTRA_GAME_ID)
┌───────────────────────────────────▼────────────────────────────────────────┐
│  SessionActivity — the session screen                                      │
│    state chip · timer · session log · on-screen pad · Stop                 │
│    pad ──► SessionInput ──► (xdotool bridge | journal)                     │
└───────────────────────────────────┬────────────────────────────────────────┘
                                    │ startForegroundService
┌───────────────────────────────────▼────────────────────────────────────────┐
│  LaunchService (foreground, specialUse)                                    │
│    LaunchSettings → LaunchProfile → ProcessBuilder(proot/box64/wine/exe)   │
│    stdout+stderr ──► SessionBus ──► SessionActivity                        │
│                     LogSink ──► files/work/logs/launcher.log               │
└────────────────────────────────────────────────────────────────────────────┘
```

`SessionBus` is what lets the session screen be closed and reopened while a game runs: the service
keeps producing lines into a bounded tail, and a new activity instance replays it.

## 2. Components

| Class | Responsibility | Notable detail |
|---|---|---|
| `MainActivity` | Hub | Library rows are tappable (select) and long-pressable (remove). Launch is enabled only when the selected entry actually has an executable. |
| `GameLibrary` | The game list | JSON at `files/library.json`; folders under `games/`. `rescan()` adopts directories pushed over MTP/adb. |
| `GameEntry` | One library item | Stores the executable's **relative** path, so the folder can be moved without breaking the entry. |
| `SafImport` | SAF → app storage | Document-tree walk with depth/file/byte caps; single-file copy for the `.exe` route. |
| `SafeZip` | Archive import | Canonical-path zip-slip guard, 200k entry cap, 16 GB expansion cap, wrapper-dir stripping. |
| `BuildInspector` | Static analysis | Choses an entry point: an `.exe` with a sibling `<Exe>_Data/` wins, else the largest non-installer executable. Nothing game-specific. |
| `BuildFacts` | Facts | Unity version (regex covers `2021.x` and `6000.x`), backend, DX split folders, compute markers, size. |
| `CompatEngine` | Verdict | Pure `(device, facts, pack) → Report`; every check carries a level and an explanation. |
| `LaunchSettings` | Per-game options | `AUTO`/`D3D11`/`D3D12`, window size, safe Box64 profile, extra argv. |
| `LaunchProfile` | Command builder | One place for env vars and argv; Unity switches are appended **only** when the payload looks like a Unity player. |
| `LaunchService` | Process owner | Foreground special-use service, capped wake lock, merged output, teardown in `finally`. |
| `SessionBus` | State + log fan-out | 800-line tail, mainthread callbacks, `State` enum. |
| `SessionInput` | On-screen pad | Rate-limited; real X injection via `xdotool` when the runtime exists, otherwise journaled. |
| `DeviceProfile` / `GpuProbe` | Device facts | `Build.SOC_MODEL`, `sysconf(_SC_PAGESIZE)`, Vulkan feature version, off-screen EGL `GL_RENDERER`. |
| `RuntimePack` | Presence check | `libproot.so`, `libbox64.so`, `libwine.so` in `nativeLibraryDir`. Drives the "shell-only" state. |

## 3. Picking an entry point (no hardcoded names)

The inspector collects **every** `.exe` it sees and then scores them:

1. `+1e12` when `<same dir>/<exe base>_Data/` exists — that is the Unity player convention, and it
   is the only reliable signal that a given `.exe` is the game rather than a helper.
2. otherwise the score is the file size, which reliably beats updaters, crash reporters and
   redistributables.
3. a deny-list (`unins*`, `*setup*`, `vcredist*`, `*crashhandler*`, `dxwebsetup*`, `*updater*`, …)
   removes the obvious non-starters first.

The chosen relative path is stored with the entry and passed verbatim to Wine:
`/game/<relative path>` with `-w /game` after binding the game folder into the guest.

## 4. The launch pipeline

```
libproot.so --kill-on-exit --link2symlink -0 -r <work>/rootfs
            -b /dev -b /proc -b /sys
            -b <work>/prefix:/home/player/.wine
            -b <game dir>:/game -w /game
            libbox64.so libwine.so /game/<exe>
            [-force-d3d11|-force-d3d12 -screen-width W -screen-height H
             -screen-fullscreen 0 -window-mode windowed]   ← only for Unity payloads
            <extra args from LaunchSettings>
```

Preconditions are checked before anything is spawned, each with its own message: no game selected →
no executable → runtime pack missing → W^X blocked → rootfs missing → exec failure (with the OS
error text). Failures land on the session screen via `SessionBus.setState(ERROR, …)`, not in a
silent log file.

## 5. Why framework-only (no AndroidX, no Compose)

The APK is ~73 KB. It may eventually sit next to a ~200 MB runtime pack and a ~1 GB rootfs, so
every megabyte of UI framework is paid for twice (install + update). It also keeps the build free of
remote dependencies: CI on a fresh runner cannot break on a transitive version bump.

## 6. Failure handling philosophy

Fail loudly, early, and with a cause — and never pretend a session is running when it is not.

| Situation | Behaviour |
|---|---|
| Empty library | Hub invites you to add something; Launch is disabled with the reason in the label |
| Entry without an executable | Launch disabled, label says "no executable" |
| Runtime pack missing | Session screen opens and reports the missing libraries |
| targetSdk ≥ 29 | Session reports the W^X block and points at the `legacy` flavor |
| Pre-flight `BLOCK` | The hub says so; launching is still allowed because the user may know better |
| Process exits | Exit code shown in the log and the chip; notification updated |
| Exec throws | `IOException` text surfaced verbatim |

## 7. Deliberate non-goals

- **No bundled game, ever.** An empty install is a valid, expected state.
- **No automatic download of Wine/Box64.** Unattended binary fetching inside an emulation layer is
  how supply-chain incidents happen. The pack is staged deliberately with pinned versions.
- **No fork of an existing container runtime yet.** `RuntimePack` + `LaunchProfile` are the seam: a
  Winlator/Mobox-style runtime can be dropped in later without touching the hub, the inspector or
  the rules.

## 8. Verification

| Layer | Check | Command |
|---|---|---|
| Decision logic | entry-point scoring, verdict matrix, slugify, argv splitting | `./gradlew test` |
| Resource/manifest health | zero lint errors (i18n/touch audits are disabled on purpose: the UI is programmatic, English-only) | `./gradlew lint` |
| Packaging | both flavors assemble, `targetSdk` per flavor survives | `./gradlew assembleDebug` + `aapt2 dump badging` in `.github/workflows/android.yml` |
| Inspector parity | host tool agrees with the on-device inspector | `python3 tools/inspect_build.py <folder>` |

Tests live in `app/src/test` and deliberately touch no framework API, so the whole suite runs on a
plain JVM. Where production code needed a seam for that (`DeviceProfile()` constructor,
`BuildInspector.chooseExecutable`, `RuntimePack.empty()`), the seam is package-private and documented
in place rather than widened.

`DeviceProfile.isArm64()` reads the recorded `abiList` and only falls back to the
`Build.SUPPORTED_ABIS` static when it is unset — the static is null off-device, which previously made
the verdict matrix untestable.
