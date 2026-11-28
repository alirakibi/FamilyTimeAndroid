# "Family Time" (PC) — Baseline Technical Reference

Compiled 2026-11-28. Everything below is labelled **Confirmed** (stated by the developer / storefront /
reproducible player report) or **Inferred** (deduced from evidence, not officially stated).

---

## 0. Disambiguation — there are at least three PC games called *Family Time*

| # | Title | Author | What it is | Relevance |
|---|-------|--------|-----------|-----------|
| **A** | **Family Time** (Steam AppID **5072600**) | **sgthale** / "DevShinobu" | First-person wolf-family **colony sim**, Unity, Early builds via Patreon "episodes", Steam release **Q1 2027** | **Primary subject** — the one people mean in 2026; huge wishlist numbers, has a real shipping Windows build |
| B | **FAMILY TIME** | Ruben Gandus | Short **psychological-horror** walking sim (quarantined with your parents), itch.io, ~2019–2020, 132 MB `.rar` containing `FamiliTime.exe` (note the typo) | Same name, different game; also likely Unity |
| C | **Family Time** | Sebastian Lague | **GMTK Game Jam 2025** micro-game, 3-minute time-loop, source on GitHub (`SebLague/Family-Time`), `Family-Time.exe` / `.x86_64` / `.app` | Same name; Unity, open source, tiny |

**This document covers A.** (Note also a 2026 clone, "Family Time" by *Hilly Games*, Steam AppID 5361210 — fox
version, 1–4 player co-op; the developer filed a DMCA against it. Do not confuse the two.)

---

## 1. Identity & product facts (Confirmed)

| Field | Value |
|---|---|
| Title / AppID | Family Time — **5072600** |
| Developer / Publisher | sgthale (self-published, solo dev; X handle @DevShinobu) |
| Previous title | *MyRobot* (Steam, 27 Mar 2026) |
| Engine | **Unity** (stated in itch.io tags + IndieDB + IGDB project metadata) |
| Genres / tags | Adventure, Casual, Indie, Simulation; user tags: Colony Sim, Farming Sim, Life Sim, First-Person, 3D, Sandbox |
| Perspective / mode | First-person, **single-player only** (multiplayer explicitly not planned) |
| Platform | **Windows x64 only** (Steam). No console version. **No official mobile app** (dev warns of scams) |
| Release | **Q1 2027** on Steam; build shipped to supporters now as numbered **episodes** |
| Notable scale claim | "Take care of literal thousands of wolf children — novel GPU tech to push Unity past its limits" |
| World | Randomly generated, **4 km × 4 km** map |
| AI disclosure | Concept art, prototype textures, quick mesh tests; wolf/pup voice drafts (being replaced by a voice actress) |
| Rating/reach | ~550k Steam wishlists pre-launch (3rd-party estimate, not Valve data); top-50 most wishlisted |

**Gameplay loop:** exiled human "Papa" + "Wolf Mama" → litter grows every night → provide food (farm / hunt),
shelter (build houses, or command pups to build), beds, water, protection. Failure = Wolf Mama kills you
(three-strike style). Episodes shipped: E1 (early Aug 2026), E2 (mid Sep 2026), E3 (Oct 2026, E2 went free);
player-recorded runs reached 100–384 pups.

---

## 2. Engine & architecture

### Confirmed signals
- **Unity**, 64-bit Windows player.
- Ships **two separate builds per episode**: a **DirectX 11** build and a **DirectX 12** build (E2 onward,
  per the fan wiki + dev notes). `-force-d3d11` / `-force-d3d12` command-line switches are also used as workarounds.
- **Mono scripting backend**, not IL2CPP. Evidence: `MonoBleedingEdge/` in the install tree, and a working
  community **BepInEx** (Mono, x64) install producing a plugin menu on **F2** against the **DX12 episode-2 build**.
- Heavy **compute-shader / GPU-driven simulation**. Player-captured `Player.log` warning:
  `Texture format B10G11R11_UFloatPack32 is unsupported... using fallback R16G16B16A16_SFloat`, after which
  **foliage and water placement (compute-driven) silently disappear** while character/animal AI keeps working.
  On a DX11 path the same rig threw `Kernel '...' not found` compute-shader errors.
- Simulation split: most of the crowd/agent logic runs on the **GPU**; certain close-range interactions hand
  logic back to the **CPU** (dev statements around interaction footage).

### Inferred
- Unity **6.x / 2023+ class** runtime: DX12 as a first-class backend, `UnityPlayer.dll` ≈ **32.5 MB**,
  B10G11R11 (R11G11B10 float) render targets used by compute — all consistent with a modern URP/HDRP-adjacent
  setup. **Exact Unity version is not publicly confirmed.**
- Rendering is almost certainly **GPU-instanced crowd drawing** (indirect/instanced mesh draws driven from
  compute-written buffers) rather than thousands of GameObjects with `SkinnedMeshRenderer`s — that is the only
  realistic way to hit four-figure agent counts in Unity. Treat "novel GPU tech" as marketing wording for
  compute + indirect instancing + GPU-side spatial data.
- Because agents live in GPU buffers, expect **no per-agent colliders/physics** at scale, LOD/impostor tiers, and
  data-oriented C# jobs for the CPU-side subset.
- Reliance on `B10G11R11_UFloatPack32` + compute kernels means **hard floor on GPU feature level** (roughly
  D3D11.3/D3D12 FL11_0+ with compute and R11G11B10 render-target support). Old mobile-class GPUs (GTX 765M)
  fail *partially* rather than cleanly.

---

## 3. Typical install / runtime file layout (Confirmed from build listings)

The distributed folder is **~829 MB, ~827 files** for the multi-episode repack (single episode ≈ 250 MB;
Steam listing oddly still says 100 MB and 2 GB RAM — treat store specs as stale).

```
Family Time\
├── FamilyTime.exe                 ~652 KB   Unity player stub (generated launcher, no game code)
├── UnityPlayer.dll                ~32.5 MB  Unity native runtime (all engine code)
├── UnityCrashHandler64.exe        ~1.5 MB   crash reporter
├── MonoBleedingEdge\                        Mono VM + mscorlib/System/etc.  → scripting backend = Mono
│   ├── Mono\ (mono-2.0-bdwgc.dll, etc.)
│   └── etc\mono\...
├── FamilyTime_Data\                         the actual game payload
│   ├── globalgamemanagers / globalgamemanagers.assets
│   ├── level0, level1 …                     scene data
│   ├── sharedassets0.assets …               ~84.6 MB+ shared assets
│   ├── resources.assets
│   ├── Managed\Assembly-CSharp.dll …        ← game logic (moddable/decompilable; BepInEx hooks here)
│   ├── StreamingAssets\                     (present if used)
│   ├── boot.config
│   └── data.unity3d / *.bundle              (compressed asset bundles, build-dependent;
│                                             repack lists also show a `data1.bin`)
├── DX11\  and  DX12\                        separate per-API episode builds (E2+)
└── (macOS leftovers in some repacks: UnityPlayer.dylib ~58 MB)
```

Notes:
- `FamilyTime.exe` alone is **useless** — it must sit beside `FamilyTime_Data\`, `UnityPlayer.dll`,
  `MonoBleedingEdge\`. A common user error ("missing file data1.bin", "could not start") is a broken/incomplete
  copy, not a download.
- `MonoBleedingEdge` + `Managed\*.dll` being present is what makes **BepInEx 5.x (x64)** and ordinary C#
  assembly editing viable; an IL2CPP build would instead show `GameAssembly.dll` + `il2cpp_data\Metadata\
  global-metadata.dat`. **No GameAssembly.dll reported → Mono confirmed.**

---

## 4. Executable structure & launch flow

1. `FamilyTime.exe` = tiny Unity **player stub**: parses command line, loads `UnityPlayer.dll`,
   resolves `FamilyTime_Data\boot.config` + `globalgamemanagers`, then hands off to the engine.
2. Native Unity runtime initialises graphics device (D3D11 or D3D12 per build/flag), audio (FMOD), input
   (`UnityEngine.Input` legacy or the new Input System), then `MonoBleedingEdge` loads
   `Managed\Assembly-CSharp.dll` and scene scripts start.
3. Player settings / first-run config are **registry-backed** (`HKCU\Software\<Company>\<Product>`), and the
   **log is written to** `%USERPROFILE%\AppData\LocalLow\<Company>\<Product>\Player.log` — the standard
   Unity diagnostics path (this is how the community diagnoses the GPU-feature failures).
4. Useful command-line switches (Unity player args, used by the community as workarounds):
   `-force-d3d11`, `-force-d3d12`, `-screen-width/-screen-height`, `-windowed`, `-force-glcore`,
   `-logFile <path>`, `-nolog`, `-popupwindow`. They must be added to a shortcut's Target *after* the closing
   quote, or they're ignored.
5. No Steamworks-integrated features beyond family sharing; **no Workshop**, **no official mod API** yet, so the
   store-layer of the executable is minimal (no EOS/anti-cheat/service DLLs reported).

---

## 5. Platform characteristics & requirements

| Aspect | Value | Status |
|---|---|---|
| OS | Windows 10/11, **64-bit required** | Confirmed |
| Graphics APIs | **D3D11** and **D3D12** (separate builds + `-force-*` overrides) | Confirmed |
| Min GPU (store) | GTX 780 (Kepler) | Confirmed (but see caveat) |
| Rec. GPU (store) | GTX 970 | Confirmed |
| Min RAM (store) | 2 GB (a press summary quotes 4 GB) | Conflicting / stale |
| Storage (store) | 100 MB | Stale — real builds are 250 MB–830 MB |
| CPU | not specified; ordinary quad-core assumed | Inferred |
| Resolution/window | standard Unity fullscreen/windowed, 1280×720 documented as workaround | Confirmed |
| Multiplayer / online | none, offline single-player | Confirmed |
| Console / mobile | none; mobile apps in the wild are scams | Confirmed |
| Modding | unofficial only: BepInEx 5.x + community DLL, F2 menu, tested on DX12 E2 build | Confirmed |
| Logs/config | `%USERPROFILE%\AppData\LocalLow\<Company>\Family Time\Player.log`; registry `HKCU\Software\...` | Confirmed pattern |

**Caveat on the store specs:** the "GTX 780 / 2 GB RAM" minimum is contradicted by every real-world report. The
build leans on compute shaders and float render targets, so **Kepler-class and mobile GPUs either crash
(`Kernel not found`) or render partially** (missing trees/water). Practical floor is more like a modern-ish
DX12 GPU with solid compute support.

---

## 6. Known runtime failure modes (community-verified)

| Symptom | Likely cause | Community workaround |
|---|---|---|
| `Kernel '...' not found` crash on DX11 | compute shader kernel unsupported/missing for that GPU/API (DX11 path) | run the DX12 build / `-force-d3d12` |
| Black screen at launch | wrong API build for the GPU, overlay hooks (Discord/RTSS/GeForce Experience), GPU selection | try the other DX folder; disable overlays; force discrete GPU |
| **No trees / no water, grass + AI fine** | `B10G11R11_UFloatPack32` unsupported → fallback → compute placement breaks | update driver; needs a build with the Sep 11 2026 hotfix (AMD-specific bug) |
| "The game could not be started, please try again" | running an DX11/DX12 mismatch folder or incomplete copy | run the other subfolder's exe, re-verify files, non-Cyrillic path, run as admin |
| Crash during map generation | 4 km² procedural gen + GPU buffers exhausting RAM/pagefile | close apps, let Windows manage pagefile |
| Missing `data1.bin` / won't boot | partial download; exe copied away from its `_Data` folder | force-recheck, keep full folder together |
| Spawning underground / pups ignoring commands / rapid-shovel crash | genuine alpha bugs in episode builds | none — build-specific |

---

## 7. Confidence & open gaps

**High confidence:** Unity engine; Mono backend; Windows x64 only; D3D11 + D3D12 builds; compute-shader-driven
GPU simulation and foliage/water placement; standard Unity file layout with `FamilyTime.exe` +
`FamilyTime_Data\`; BepInEx moddability; single-player; Q1 2027 Steam target; no public free demo.

**Unknown / unverified:** exact Unity version and render pipeline (URP vs built-in vs HDRP); whether agents use
`Graphics.DrawMeshInstancedIndirect`, BRG, or a custom compute pipeline; shader model floor; presence of
Steamworks/EOS DLLs in the retail build; save-file format (likely Unity `PlayerPrefs`/JSON in `LocalLow` —
not confirmed); final retail size and specs; whether the retail build moves to IL2CPP (which would break the
current BepInEx route).

---

## 8. Sources

- Steam store page, AppID 5072600 — genre, premise, system requirements, AI disclosure, languages, release window.
- itch.io project page `sgthale.itch.io/family-time` — engine tag, "GPU tech / push Unity past its limits", devlogs, player comments containing the `Player.log` / `Kernel not found` / `B10G11R11_UFloatPack32` evidence.
- IndieDB entry — "Engine: Unity", Windows-only, single-player.
- IGDB entry — engine Unity, first-person, survival theme, Q1 2027.
- Fan wiki `family-time.wiki` — episode cadence (E1/E2/E3), separate DX11/DX12 builds, BepInEx 5.x install
  steps and F2 menu, 4 km × 4 km random map, no official mobile app.
- Repack file listing (GoFrag, "Build 108", 827 files / 829.3 MB) — `FamilyTime.exe` 652 KB,
  `UnityPlayer.dll` 32.5 MB, `UnityCrashHandler64.exe` 1.5 MB, `sharedassets0.assets` 84.6 MB,
  `MonoBleedingEdge`, `FamilyTime_Data`, `UnityPlayer.dylib`, `data1.bin`, DX11/DX12 subfolders,
  `Player.log` guidance.
- Press: RYGAMES newsroom summary; ixbt.games (clone/DMCA); wishlist-count aggregator articles.
- Disambiguation: `ruben-gandus.itch.io/family-time` (horror, `FamiliTime.exe`, 132 MB rar);
  `sebastian.itch.io/family-time` + `github.com/SebLague/Family-Time` (GMTK 2025 jam game).
