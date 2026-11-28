# FamilyTimeAndroid

### Family Time · Android ARM64 wrapper & emulation launcher

A small Android app that wraps the Windows build of **Family Time** (sgthale, Steam AppID 5072600)
in a Wine + Box64 + proot emulation layer, and tells you — before it wastes your evening — whether
that is going to work on *your* phone.

Target device: **Redmi Note 14 Pro 4G** — ARM64, MediaTek Helio G100-Ultra, Mali-G57 MC2,
Android 16 / HyperOS.

---

## Reality check (read this first)

The APK in this repo **builds, installs, imports the game, inspects it, produces a pre-flight
verdict and drives the emulation stack**. What it cannot do is make this game playable on this
phone. That is not a packaging problem; it is three hard blockers:

| # | Requirement of the PC build | Redmi Note 14 Pro | Result |
|---|---|---|---|
| 1 | x86-64 Windows binary | ARM64 host, no ARM build of the game exists | Box64 must translate every instruction → 5–20× CPU cost |
| 2 | D3D11 **or** D3D12 renderer | Android has no D3D; needs DXVK (D3D11→Vulkan) or VKD3D (D3D12→Vulkan) | Both are realistically usable only on **Turnip**, which is **Adreno-only**; Mali has no equivalent |
| 3 | GPU compute shaders + `B10G11R11` float render targets (the crowd sim is GPU-driven) | Mali-G57 MC2 on stock vendor drivers | This is the exact failure PC users hit on old Kepler cards: *missing trees/water, `Kernel '...' not found`, black screen* |
| 4 | GTX 780 minimum, GTX 970 recommended | Mali-G57 is roughly entry-level-2019-class, ~1/13 of a GTX 970 in compute | Not in the same league |
| 5 | 2–4 GB RAM for the game | 8 GB total, minus Android/HyperOS | Survivable, and the least of the problems |

**Verdict the app itself will print on that phone: `BLOCK` — Mali GPU, no DXVK/VKD3D driver path.**

If you want Family Time on a phone, the realistic routes are: (a) an **Adreno** device with a
Turnip-based stack (Winlator/Mobox fork), (b) **streaming** from a PC (Moonlight/Sunshine, Steam
Link), or (c) wait for the official mobile build the developer has hinted at but never announced.

So why does this repo exist? Because the wrapper, the build inspector, the pre-flight rule engine
and the launch pipeline are real, reusable, and the honest part of the job. See
[`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) for the full analysis.

---

## What is actually implemented

| Component | Status | Where |
|---|---|---|
| Device profiling (SoC, GPU renderer via off-screen EGL, Vulkan level via `PackageManager`, page size via `sysconf`, RAM) | **working** | `DeviceProfile`, `GpuProbe` |
| Build inspector (Unity version from `globalgamemanagers`, Mono vs IL2CPP, DX11/DX12 variants, compute-shader heuristic) — on folder **and** on `.zip` | **working** | `BuildInspector` |
| Host-side twin of the inspector, so you can vet a payload on the PC first | **working** | `tools/inspect_build.py` |
| Hardened zip import (zip-slip + zip-bomb guards, wrapper-dir stripping) | **working** | `SafeZip` |
| Pre-flight rule engine with severity levels and a copy/shareable report | **working** | `CompatEngine` |
| Launch pipeline: env + argv construction, foreground service, log capture, wake lock | **working** | `LaunchProfile`, `LaunchService` |
| Wine / Box64 / proot binaries themselves | **not bundled** — third-party, ~200 MB, must be staged (see [`docs/RUNTIME_PACK.md`](docs/RUNTIME_PACK.md)) | `runtime-pack/arm64-v8a/` |
| Guest rootfs (amd64 userland + Wine) | **not bundled** | `files/work/rootfs` at runtime |
| On-screen X/Wayland server for the game window | **not bundled** (use Termux:X11 or a Winlator-style surface) | — |

The APK therefore reports itself as a **shell-only build** until a runtime pack is staged. Nothing
pretends otherwise: the Launch button is disabled and says why.

---

## Build

Requirements: JDK 17, Android SDK 35. Everything else comes from the Gradle wrapper.

```bash
git clone <this repo> && cd family-time-android
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug
```

Two flavors are produced, and the difference is the whole point:

| Flavor | targetSdk | APK | Purpose |
|---|---|---|---|
| `shell` | 35 | `app/build/outputs/apk/shell/debug/app-shell-debug.apk` | modern target; can inspect a build and print a verdict, **cannot** exec the guest binaries |
| `legacy` | 28 | `app/build/outputs/apk/legacy/debug/app-legacy-debug.apk` | pins targetSdk below 29 to keep legacy W^X semantics, which is what lets proot `execve()` the rootfs binaries |

### Why two flavors (the W^X problem)

Since Android 10, an app that targets API 29+ may not `execve()` files it can write, and SELinux
gives app data no execute permission. A rootfs under `files/` is therefore inert. Termux and
Winlator both pin `targetSdk 28` for exactly this reason; the alternative is shipping every
executable as `lib*.so` in `jniLibs` and keeping only *data* under `files/`.

This project does both: `useLegacyPackaging = true` so `libproot.so`/`libbox64.so`/`libwine.so` land
in the exec-mounted `nativeLibraryDir`, **and** a `legacy` flavor for the rootfs case.

### Install

```bash
adb install -r app/build/outputs/apk/legacy/debug/app-legacy-debug.apk
```

On HyperOS you will also need to allow "Install via USB", and grant the app
"Display over other apps" + unrestricted battery if you ever run a session.

---

## Use

1. Launch the app. The **DEVICE** card fills itself in (no permissions needed).
2. `Import .zip` → pick the Family Time Windows build (or extract one episode's folder into a zip).
   The importer guards against zip-slip, strips a single wrapper directory, and stores the payload
   in app-specific external storage (`Android/data/io.familytime.launcher/files/games/…`).
3. The **PRE-FLIGHT** card lists every check with `BLOCK` / `WARN` / `OK` / `INFO` and explains
   *why*, in terms of this specific build and this specific GPU.
4. `Report` copies a full text report to the clipboard (device, build facts, verdict, launch plan)
   and offers Share — that is what you paste into a bug thread.

Vet the payload on the PC first if you prefer:

```bash
python3 tools/inspect_build.py "/path/to/Family Time"     # or a .zip
python3 tools/inspect_build.py build.zip --json facts.json
```

Exit code 0 means "recognised Unity player layout", 1 means not — usable as a CI gate.

---

## Repository layout

```
app/src/main/java/io/familytime/launcher/
  MainActivity.java      single-screen UI (framework-only, no AndroidX)
  DeviceProfile.java     SoC / RAM / page size / Vulkan / ABI
  GpuProbe.java          off-screen EGL probe → real GL_RENDERER string
  BuildInspector.java    static analysis of a folder or zip
  BuildFacts.java        facts + human-readable render
  SafeZip.java           hardened extraction
  GameStore.java         where payloads, prefixes and logs live
  RuntimePack.java       which emulation binaries are present
  CompatEngine.java      the rule set that produces the verdict
  LaunchProfile.java     env vars + argv for one run
  LaunchService.java     foreground service that owns the process tree
  LogSink.java           ring buffer + launcher.log + live UI
docs/                    architecture, compatibility analysis, runtime pack contract
tools/inspect_build.py   host-side inspector (mirrors BuildInspector)
runtime-pack/            staging dir for the (external) emulation binaries — gitignored
.github/workflows/       CI: builds both flavors, uploads APKs
```

---

## Environment variables the launcher sets (and why)

| Variable | Value | Reason |
|---|---|---|
| `BOX64_DYNAREC_STRONGMEM` | `2` | Unity's Mono JIT relies on strong memory ordering; without it you get random crashes |
| `BOX64_DYNAREC_SAFEFLAGS` / `X87DOUBLE` | `2` / `1` | correct x87/flag semantics; slow but Unity needs it |
| `BOX64_AVX` | `0` | emulated AVX is very slow; Unity does not require it |
| `BOX64_DYNAREC_BIGBLOCK` | `0` in safe mode | self-modifying code from Mono's JIT breaks large blocks |
| `PROOT_NO_SECCOMP` | `1` | Android's seccomp filter kills proot's ptrace tricks otherwise |
| `WINEDEBUG` | `-all` | Unity + Wine fixme spam costs measurable frame time |
| `DXVK_CONFIG` (safe mode) | `d3d11.maxFeatureLevel = 11_1` | stops DXVK probing D3D12 features the driver lacks |
| `GALLIUM_DRIVER` | `zink` | route GL through Vulkan when the vendor GLES driver is the weak link |

Full list: `LaunchProfile#environment`.

---

## Roadmap

- [x] Device profile + pre-flight rules + report
- [x] Build inspector (device + host)
- [x] Import pipeline with hardening
- [x] Launch pipeline (env/argv/service/log capture)
- [x] CI producing both flavors
- [ ] Runtime pack staging script (`tools/fetch_runtime_pack.sh`) with pinned Box64/Wine versions
- [ ] On-screen X server surface (Termux:X11 intent handoff or a Winlator-style `XServerView`)
- [ ] Optional: a stripped Winlator/Mobox container fork — the only route that ever runs a D3D title
- [ ] `dumpsys`-driven post-mortem: pull `Player.log` from the prefix automatically and append to the report

---

## Legal

- This repo contains **no game files** and no emulation binaries. Import your own legally obtained
  copy; the game is a paid Steam title (unreleased at the time of writing — the developer publishes
  "episode" builds to supporters).
- Wine is LGPL-2.1+, Box64 is MIT, proot is GPL-2.0+. If you bundle them, ship their licences and
  the corresponding source, and keep the whole pack separable from this app where the licence
  requires it.
- The `legacy` flavor targets API 28 for technical reasons; it is not Play-Store distributable.
- "Family Time" and its assets belong to sgthale. This is an unofficial interoperability wrapper.

Research baseline for the game build itself: [`docs/BASELINE.md`](docs/BASELINE.md).
