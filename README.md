# FamilyTimeAndroid

### WinARM — a standalone ARM64 Windows emulation layer for Android

Not a game bundle. The APK ships a **hub**, a **build inspector**, a **pre-flight verdict** and a
**session screen** — and nothing else. Every executable it runs comes from files *you* add at
runtime: a game folder, a lone `.exe`, or a `.zip`.

The project started as a wrapper for the PC game *Family Time*, and that title is still the
worked example in [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md), but no game name, executable
name, engine version or folder layout is hardcoded anywhere in the app.

Target device used throughout the docs: **Redmi Note 14 Pro 4G** — ARM64, MediaTek
Helio G100-Ultra, Mali-G57 MC2, Android 16 / HyperOS.

---

## The two screens

### 1. Hub (`MainActivity`)

* **Library** — every game you have added, with entry point, engine, size. Tap to select,
  long-press to remove (deletes the imported copy only; your originals are untouched).
* **Add** — three routes, in order of usefulness:
  | Action | Use when | What happens |
  |---|---|---|
  | **Add folder** | normal case (Unity / any Win32 game) | copies the whole tree via SAF into app storage, so `<Exe>` and `<Exe>_Data` stay together |
  | **Add .exe** | you only have the executable | copies that file; the inspector will warn if its `_Data` folder is missing |
  | **Add .zip** | the game is archived | hardened extraction (zip-slip + zip-bomb guards) |
* **Re-scan** — adopts folders dropped straight into
  `Android/data/io.familytime.launcher/files/games/` over MTP or `adb push`, which is far faster
  than a SAF copy for multi-GB games.
* **Settings** — per game: translation mode (`AUTO` / D3D11 / D3D12), window size, Box64 safe
  profile, extra argv.
* **Pre-flight** — a rule list with `BLOCK` / `WARN` / `OK` / `INFO` and a reason for each, per
  selected game. `Report` copies the whole thing to the clipboard.
* **Launch** — opens the session screen for the selected executable.

An empty install shows an empty library and an invitation to add something. There is no
pre-embedded game and no default exe.

### 2. Session (`SessionActivity`)

* Starts the **launch pipeline** for the selected `.exe` (or reattaches to a session that is
  already running — the process tree lives in a foreground service, not in the activity).
* Live state chip (`starting` → `running` → `exited`/`error`), elapsed timer, and a streaming
  session log.
* **On-screen control pad**: `ESC` `TAB` `ENTER` / `W` / `A` `S` `D` / `SPACE` `SHIFT`, with
  press-and-hold semantics.
* **Stop** destroys the process tree (`destroy()` → `destroyForcibly()` after a grace period).
* The "emulation surface" area explains where the game window actually lives (the guest X server,
  e.g. Termux:X11, on `DISPLAY=:0`) until an embedded surface ships with the runtime pack.

### How the control pad reaches the game

Two paths, both honest about their state:

1. **Bridge** — when the runtime pack is staged and the guest rootfs exists, a press runs
   `xdotool key <keysym>` through the same proot/box64 chain as the game, so it becomes a real X
   key event.
2. **Journal** — always on. Every press is appended to `work/session/input.log` with the action and
   keysym, so the control layer is inspectable even on a build where nothing can be executed.

The runtime card in the hub reports which one is active (`Input bridge: available/unavailable`).

---

## Reality check

The app is complete as a *layer*; what it cannot do is make a Direct3D game playable on a Mali GPU.
That is a driver gap, not a packaging one:

| # | What a typical Windows game needs | Redmi Note 14 Pro | Result |
|---|---|---|---|
| 1 | x86-64 binary | ARM64 host | Box64 translates every instruction (5–20× CPU cost) |
| 2 | D3D11 or D3D12 renderer | no D3D on Android | needs DXVK / VKD3D-Proton, which realistically need **Turnip** — **Adreno only** |
| 3 | GPU compute (on engine-heavy titles) | Mali-G57 on stock drivers | compute kernels and `R11G11B10` render targets are unreliable → missing geometry / kernel errors |
| 4 | desktop-class GPU | entry-level 2019-class iGPU | not in the same league |
| 5 | 2–4 GB for the game | 8 GB minus Android | the least of the problems |

So the pre-flight engine will print `BLOCK — Mali GPU: no DXVK/VKD3D driver path` on that phone for
almost every D3D title. It says so **before** you spend an evening on black screens, and it says
*which* requirement failed. On an Adreno device the same verdict flips and the pipeline is already
correct.

Realistic ways to play a Windows game on this phone: stream from a PC (Sunshine + Moonlight), or
use an Adreno device with a Turnip-based stack.

---

## What is implemented

| Component | Status | Where |
|---|---|---|
| Emulation hub + library (add / select / remove / re-scan) | **working** | `MainActivity`, `GameLibrary`, `GameEntry` |
| SAF import: folder tree, single file, zip (hardened) | **working** | `SafImport`, `SafeZip` |
| Session screen with on-screen controls, live log, stop | **working** | `SessionActivity`, `SessionBus`, `SessionInput` |
| Static build inspector — entry-point selection, Unity version, Mono vs IL2CPP, DX11/DX12, compute markers | **working** | `BuildInspector`, `BuildFacts` |
| Per-game launch settings (mode / resolution / safe profile / extra args) | **working** | `LaunchSettings` |
| Launch pipeline (proot → box64 → wine → your exe) with env/argv construction | **working** | `LaunchProfile`, `LaunchService` |
| Pre-flight rule engine + shareable report | **working** | `CompatEngine` |
| Host-side twin of the inspector | **working** | `tools/inspect_build.py` |
| Wine / Box64 / proot binaries and the guest rootfs | **not bundled** — see [`docs/RUNTIME_PACK.md`](docs/RUNTIME_PACK.md) | `runtime-pack/arm64-v8a/` |
| Embedded game surface (X server view) | **not implemented** — the session screen points at an external X server for now | — |

Until a runtime pack is staged, the APK is a **launcher shell**: hub, library, inspection, verdict
and report all work; the session screen starts and reports exactly why it cannot run anything.

---

## Build

Requirements: JDK 17 and Android SDK 35. Everything else comes from the Gradle wrapper.

```bash
git clone https://github.com/alirakibi/FamilyTimeAndroid && cd FamilyTimeAndroid
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug
```

| Flavor | targetSdk | APK | Purpose |
|---|---|---|---|
| `shell` | 35 | `app/build/outputs/apk/shell/debug/app-shell-debug.apk` | modern target; inspect + report only |
| `legacy` | 28 | `app/build/outputs/apk/legacy/debug/app-legacy-debug.apk` | pre-W^X semantics, required for the runtime to exec a rootfs |

### Why two flavors (the W^X problem)

Since Android 10, an app targeting API 29+ may not `execve()` files it can write, and SELinux gives
app data no execute permission — so a rootfs under `files/` is inert. Termux and Winlator pin
`targetSdk 28` for exactly this reason. This project does both: `useLegacyPackaging = true` puts
`libproot.so` / `libbox64.so` / `libwine.so` in the exec-mounted `nativeLibraryDir`, **and** ships a
`legacy` flavor for the rootfs case. The session screen reports which policy is in force.

Install: `adb install -r app/build/outputs/apk/legacy/debug/app-legacy-debug.apk`

### Verifying a build without a phone

```bash
./gradlew test    # 18 JVM tests over the launch/decision logic (no device, no emulator)
./gradlew lint    # must stay at zero errors; CI runs both before assembling
python3 tools/inspect_build.py /path/to/GameFolder   # host twin of the on-device inspector
```

The unit tests cover the things that decide *what* gets launched and *whether* it may launch:
`BuildInspector.chooseExecutable` (Unity pairing, installer deny-list, nested paths, nothing-found),
the `CompatEngine` verdict matrix (Mali block, Vulkan floor, DX12-only → VKD3D, missing runtime pack,
incomplete Unity layout), `GameLibrary.slugify`, `LaunchProfile` argument splitting and mode
resolution, and `BuildFacts.humanBytes`. They are plain JUnit 4 with no AndroidX and no Robolectric,
so `gradle test` finishes in seconds.

---

## Usage flow

1. Open the app → the **Device** card fills itself in (no permissions needed).
2. `Add folder` → pick your game directory (or `Add .exe` / `Add .zip`).
   The importer copies it into `Android/data/io.familytime.launcher/files/games/<slug>/`.
3. The entry appears in the **Library**; tap it to select. The **Selected game** card shows the
   entry point the inspector chose and whether a `<Exe>_Data` folder sits next to it.
4. Read the **Pre-flight** card. `BLOCK` means don't bother on this device; `WARN` means try.
5. `Launch` → the **Session** screen opens and starts the pipeline for that executable.
6. `Stop` (or the notification) ends the session. Leaving the screen does not.

Stage a runtime pack first if you want step 5 to actually spawn something — see
[`docs/RUNTIME_PACK.md`](docs/RUNTIME_PACK.md).

Vet a payload on the PC before copying gigabytes over USB:

```bash
python3 tools/inspect_build.py "/path/to/Game Folder"    # or a .zip
python3 tools/inspect_build.py game.zip --json facts.json
```

---

## Repository layout

```
app/src/main/java/io/familytime/launcher/
  MainActivity.java      hub: library, add/select/remove, verdict, launch
  SessionActivity.java   session screen: state, log, on-screen control pad, stop
  SessionBus.java        in-process state/log bridge between service and screen
  SessionInput.java      pad → guest keys (xdotool bridge, always journaled)
  GameEntry.java         one library entry (folder, exe rel path, cached facts)
  GameLibrary.java       JSON-backed game list, selection, re-scan
  SafImport.java         SAF tree/single-file copy with progress
  SafeZip.java           hardened zip extraction
  LaunchSettings.java    per-game mode/resolution/safe-profile/extra args
  LaunchProfile.java     env + argv for one run (Unity switches only when relevant)
  LaunchService.java     foreground service owning the process tree
  BuildInspector.java    game-agnostic static analysis (folder or zip)
  BuildFacts.java        facts + human-readable render
  CompatEngine.java      rule set producing the verdict
  DeviceProfile.java     SoC / RAM / page size / Vulkan / ABI
  GpuProbe.java          off-screen EGL probe → real GL_RENDERER string
  RuntimePack.java       which emulation binaries are present
  GameStore.java         filesystem layout
  LogSink.java           ring buffer + launcher.log + live UI
docs/                    architecture, compatibility analysis, runtime-pack contract, baseline
tools/inspect_build.py   host-side inspector (mirrors BuildInspector)
runtime-pack/            staging dir for the (external) emulation binaries — gitignored
.github/workflows/       CI: builds both flavors, verifies manifests, self-tests the inspector
```

---

## Environment variables the launcher sets (and why)

| Variable | Value | Reason |
|---|---|---|
| `BOX64_DYNAREC_STRONGMEM` | `2` | managed/JIT runtimes rely on strong memory ordering; without it you get random crashes |
| `BOX64_DYNAREC_SAFEFLAGS` / `X87DOUBLE` | `2` / `1` | correct x87/flag semantics; slow but needed |
| `BOX64_AVX` | `0` | emulated AVX is very slow and rarely required |
| `BOX64_DYNAREC_BIGBLOCK` | `0` in safe mode | self-modifying code from JIT engines breaks large blocks |
| `PROOT_NO_SECCOMP` | `1` | Android's seccomp filter kills proot's ptrace tricks otherwise |
| `WINEDEBUG` | `-all` | fixme spam costs measurable frame time |
| `DXVK_CONFIG` (safe mode) | `d3d11.maxFeatureLevel = 11_1` | stops DXVK probing features the driver lacks |
| `GALLIUM_DRIVER` | `zink` | route GL through Vulkan when the vendor GLES driver is the weak link |

Full list: `LaunchProfile#environment`.

---

## Roadmap

- [x] Game-agnostic hub, library and import routes
- [x] Session screen with on-screen controls and live log
- [x] Per-game launch settings
- [x] Entry-point selection without hardcoded names
- [x] CI building both flavors + inspector self-test
- [ ] `tools/fetch_runtime_pack.sh` with pinned Box64/Wine versions
- [ ] Embedded game surface (Winlator-style `XServerView`) instead of an external X server
- [ ] Automatic `Player.log` / `wine.log` collection appended to the session report

---

## Legal

- No game files and no emulation binaries are in this repo. Import your own legally obtained copy.
  The `FamilyTime.exe` at the repository root is an upstream upload of a Unity player stub, kept
  for reference; it is not used by the app.
- Wine is LGPL-2.1+, Box64 is MIT, proot is GPL-2.0+. If you bundle them, ship their licences and
  the corresponding source, and keep the pack separable (it already is: `runtime-pack/`).
- The `legacy` flavor targets API 28 for technical reasons; it is not Play-Store distributable.
- This is an unofficial interoperability layer. Game titles and assets belong to their authors.

Research baseline for the original target title: [`docs/BASELINE.md`](docs/BASELINE.md).
