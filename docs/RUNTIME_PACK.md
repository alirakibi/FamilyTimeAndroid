# Runtime pack contract

The emulation binaries are **not** in this repository. They are third-party, large, and version
sensitive. This document defines the exact contract so that dropping a pack in makes the whole
launcher light up, with no code changes.

> Reminder from [`COMPATIBILITY.md`](COMPATIBILITY.md): on a Mali-G57 device the pack will still be
> predicted `BLOCK`. Completing this document gets you a correct, complete stack — not a playable
> game on that hardware.

---

## 1. What the app looks for at runtime

`RuntimePack.inspect()` checks `ApplicationInfo.nativeLibraryDir` for:

| File | Role | Upstream |
|---|---|---|
| `libproot.so` | fake root / path translation (arm64) | `proot` (GPL-2.0), termux/proot |
| `libbox64.so` | x86-64 ELF loader + dynarec (arm64) | `ptitSeb/box64` (MIT) |
| `libwine.so` | Wine loader (**x86-64 ELF**, run as a guest through box64) | Wine (LGPL-2.1+) |
| `libwineserver.so` *optional* | Wine server IPC | Wine |
| `libwinepreloader.so` *optional* | 32-bit-compatible preloader | Wine |

Anything else Wine needs (DXVK, VKD3D, the amd64 userland) lives outside `nativeLibraryDir`:

```
<app files>/work/
├── rootfs/            amd64 (x86_64) Debian-ish userland: /bin /lib /usr, wine installed
├── prefix/            WINEPREFIX (created on first run)
├── cache/             DXVK state cache
├── tmp/               TMPDIR + PROOT_TMP_DIR
└── logs/launcher.log
```

`<app external files>/games/<slug>/` holds the imported Windows build.

---

## 2. Staging the binaries

```bash
mkdir -p runtime-pack/arm64-v8a
cp /path/to/proot      runtime-pack/arm64-v8a/libproot.so
cp /path/to/box64      runtime-pack/arm64-v8a/libbox64.so
cp /path/to/wine       runtime-pack/arm64-v8a/libwine.so
cp /path/to/wineserver runtime-pack/arm64-v8a/libwineserver.so   # optional
./gradlew assembleLegacyDebug
```

The Gradle task `stageRuntimePack` copies `runtime-pack/arm64-v8a/*.so` into the generated jniLibs
directory before packaging; `useLegacyPackaging = true` then makes the installer extract them to a
real directory so they can be `execve`d. If the directory is empty the build still succeeds and the
APK reports **"not bundled (shell-only APK)"** — that is the state of the APK currently checked in.

### Building Box64 for this device

```bash
git clone https://github.com/ptitSeb/box64 && cd box64
cmake -B build -DARM64=1 -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28
cmake --build build -j"$(nproc)"
# output: build/box64  → copy to runtime-pack/arm64-v8a/libbox64.so
```

Notes:
- Android 15+ page size: use a **2025-or-later** Box64. Older dynarecs hard-code 4 KB granularity
  and fail to load on 16 KB kernels.
- Check the page size on the Device card before you debug anything else.

### Getting an x86-64 Wine

The clean route is a **staged Debian amd64 userland**:

```bash
# on an x86-64 Linux host with an arm64 Android NDK only for box64/proot; wine itself stays x86-64
debootstrap --arch=amd64 bookworm rootfs http://deb.debian.org/debian
chroot rootfs apt-get install -y wine64 wine32 xvfb x11-utils
```

Then trim and push `rootfs/` into the app:

```bash
adb push rootfs/. /sdcard/Android/data/io.familytime.launcher/files/work/rootfs/
```

For a phone-friendly size (and to avoid shipping a 1.2 GB rootfs), most projects package it as a
`.tar.zst` in `assets/` and extract on first run. If you do that, extract to `files/work/rootfs`
and keep the archive's uid/gid mapping flat (`--no-same-owner`).

---

## 3. Presentation

The launcher sets `DISPLAY=:0`; it does **not** ship an X server. Two supported arrangements:

1. **Termux:X11** (or any X server app) running a `:0` display that the guest can reach.
2. A Winlator-style embedded `XServerView` — larger change, needs its own native component, but it
   is the only way to get the game inside your own window.

Until one of those exists, launching produces a Wine window a user cannot see. The console and
`launcher.log` still show the handshake, which is enough to validate the stack end-to-end.

---

## 4. Verification checklist

Run through this in order; each step isolates one layer.

| Step | Command inside the guest | Proves |
|---|---|---|
| 1 | `libbox64.so /usr/bin/uname -m` | box64 executes x86-64 ELF |
| 2 | `... box64 wine --version` | Wine runs under box64 |
| 3 | `... box64 wine cmd /c echo ok` | Wine can spawn a PE child process |
| 4 | launch `FamilyTime.exe -force-d3d11` | DXVK initialises (watch for `err: DxvkAdapter`) |
| 5 | watch the console for `B10G11R11` | the exact compute/format failure documented on PC |

Step 5 is the one that decides whether this title can run at all on the GPU in question.

---

## 5. Licensing when you bundle

| Component | Licence | Obligation |
|---|---|---|
| Box64 | MIT | keep copyright notice |
| proot | GPL-2.0 | provide source for the binaries you ship |
| Wine | LGPL-2.1+ | provide source, allow relinking (keep it a separate `.so` — which this design does) |
| DXVK | zlib | notice |
| VKD3D-Proton | LGPL-2.1 | as Wine |
| Debian rootfs | mixed | ship `/usr/share/doc` copyright files |

Keep the pack separable from the app (it already is: `runtime-pack/`, gitignored) and include a
`NOTICE` listing versions and sources.
