# Compatibility analysis — the device side of the layer

This document is about the **device**, not about one game: what an Android phone must provide for
the Wine/Box64/DXVK stack to work at all, and where a mid-range Mali phone falls short. The target
title from the project's origin, *Family Time*, is used as the worked example because its reported
failure modes are unusually well documented.

Everything below is derived from (a) the public facts about the worked example's PC build, in
[`BASELINE.md`](BASELINE.md), and (b) the known properties of the Android x86-on-ARM stack.
Figures marked **(verify)** should be confirmed by the numbers the app prints on the device.

---

## 1. The two sides of the equation

### Host: Redmi Note 14 Pro 4G

| Property | Value |
|---|---|
| SoC | MediaTek **Helio G100-Ultra** (MT6789 class, 6 nm) |
| CPU | 2× Cortex-A76 @ ~2.2 GHz + 6× Cortex-A55 @ ~2.0 GHz — **no SVE/SVE2, no SME** |
| GPU | **Mali-G57 MC2**, ~950 MHz class, Valhall gen-1, 2 cores |
| Memory | LPDDR4X, 8 GB typical |
| OS | Android 16 / HyperOS |
| Page size | 4 KB or 16 KB depending on the shipped kernel — **(verify on the Device card)** |
| Display | 1080×2400 → will need ~720p class render target to have any chance |

### Guest: the worked example (a Unity/D3D Windows build)

| Property | Value |
|---|---|
| Architecture | **x86-64 (Windows PE)**. No ARM64 build exists, public or announced. |
| Engine | Unity (Mono scripting backend, per `MonoBleedingEdge/` + `Managed/Assembly-CSharp.dll`) |
| Graphics | D3D11 **and** D3D12 variants shipped per episode |
| Workload | GPU-driven crowd simulation: compute shaders + `B10G11R11` (R11G11B10) float render targets |
| Vendor minimum | GTX 780; recommended GTX 970 |
| Footprint | 250 MB – 830 MB depending on episode bundle |

---

## 2. Translation stack, layer by layer

```
FamilyTime.exe          x86-64 PE                    ← the game
  └─ Wine               x86-64 ELF (a guest!)        ← Win32 API
      └─ Box64          arm64 native, dynarec/JIT    ← x86-64 instruction → ARM64
          └─ proot      arm64 native                 ← fake root / path mapping
              └─ Android 16 arm64 kernel
```

Two consequences that people routinely underestimate:

1. **Wine itself is emulated.** It is not "native ARM64 Wine running x86 games natively" — the
   classic Winlator-style stack runs an *x86-64 Wine under Box64*. Every `memcpy` inside Wine pays
   the translation tax.
2. **Mono's JIT + a dynarec + self-modifying code is the worst case for Box64.** Unity generates
   code at runtime, so `BOX64_DYNAREC_BIGBLOCK` must be 0 and `STRONGMEM` high, which is the slow
   configuration. This is why the launcher ships a "safe mode" profile as the default.

### Expected performance ceiling

A rough, honest order of magnitude: complex Unity titles under Box64 on a 2×A76 mid-range SoC
typically land at **3–10 fps** when they run at all. Family Time additionally asks the GPU to
simulate thousands of agents every frame. Even if the graphics stack worked, the simulation budget
is far beyond a Mali-G57 MC2.

---

## 3. Where it actually breaks: the GPU

D3D is not a thing on Android. The only plausible mapping is Vulkan:

| Guest API | Translator | Needs |
|---|---|---|
| D3D11 | **DXVK** | Vulkan 1.3, transform feedback, geometry shaders, wide float formats, robust compute |
| D3D12 | **VKD3D-Proton** | Vulkan 1.3 + many optional features; effectively needs Turnip |

On **Adreno**, `Turnip` (Mesa's open-source Adreno Vulkan driver) makes this work well enough that
Winlator is a real product. On **Mali**, there is no equivalent: you are stuck with the vendor
binary driver, and that driver:

- exposes Vulkan 1.1/1.2-class feature sets on older Valhall parts (not 1.3), and
- has **no reliable `VK_FORMAT_B10G11R11_UFLOAT_PACK32` render-target** support.

That second point is not hypothetical. PC users on old Kepler cards report *exactly* this:

```
Texture format B10G11R11_UFloatPack32 is unsupported... using fallback R16G16B16A16_SFloat
```

…after which **trees and water stop being generated** while character AI keeps working, because the
compute passes that place foliage/water write into those targets. On the D3D11 path the same
hardware dies earlier with `Kernel '...' not found` — a compute-kernel lookup failure.

**Conclusion for this device: the primary blocker is not CPU translation, it is the absence of a
usable Vulkan translation path for a Mali GPU running a compute-heavy Unity renderer.** No amount of
APK packaging changes that.

---

## 4. Secondary issues

### 4.1 Page size
Android 15+ allows 16 KB page kernels. Box64's dynarec emits code that assumes a specific page
granularity; Wine's preloader is similarly sensitive. If the app's Device card shows **16 KB**,
only 2025-or-later builds of Box64/Wine will load at all — older packs fail with a loader error
before any window appears.

### 4.2 W^X / exec permissions
Covered in the README: targetSdk ≥ 29 forbids `execve()` on app-writable files, so a rootfs under
`files/` cannot run. The `legacy` flavor (targetSdk 28) sidesteps it the same way Termux does.

### 4.3 RAM
8 GB total, ~5–6 GB usable. Guest footprint: Wine prefix + translated code caches (Box64 allocates
hundreds of MB) + the game's own ~2 GB claim + the 4 km² procedural map. Tight but not the blocker.

### 4.4 Storage
episodes are 250–830 MB, plus a ~1 GB rootfs, plus the embedded game install. Budget 4 GB free.

### 4.5 HyperOS specifics
- Aggressive background reaping: the foreground service + wake lock in `LaunchService` exist for
  this reason.
- "Display over other apps" must be granted if you later attach an X server surface.
- Battery saver will throttle the A76 cluster; disable it for a session.

---

## 5. What would have to be true for this to work

| Scenario | Feasible? | Notes |
|---|---|---|
| Run the existing x86-64 build on this Mali phone | **No** | GPU translation path does not exist; compute + R11G11B10 gap |
| Run it on an Adreno 7xx/8xx device via a Winlator-style fork | **Plausible** | different device, still slow; expect the foliage/compute risk |
| Stream from a PC (Sunshine + Moonlight) | **Yes, today** | the only route that gives a real playable result on this phone |
| Official Android port | Unknown | developer has hinted, never announced; the GPU-compute design is the obstacle |
| Reimplement the game loop in an ARM-native engine | Out of scope | would be a remake, not a wrapper |

---

## 6. What this app still buys you on this device

1. A **definitive answer** with per-requirement reasons, instead of an evening of black screens.
2. A **build inspector** that works on a zip before you copy 800 MB over USB.
3. A **launch pipeline** that is already correct for the day you put the pack on an Adreno device —
   the env vars, argv, prefix layout and exec-policy handling carry over unchanged.
4. A **report** you can attach to a bug thread or compare across devices.
