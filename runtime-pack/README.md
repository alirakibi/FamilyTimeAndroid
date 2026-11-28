# runtime-pack/ — drop the emulation binaries here

This directory is where the (external, third-party) native runtime libraries go. It is empty on
purpose and `*.so` is gitignored: they are large, version-sensitive and licence-encumbered.

Expected contents once staged:

```
runtime-pack/arm64-v8a/
├── libproot.so        proot  (arm64)   – fake root / path translation
├── libbox64.so        box64  (arm64)   – x86-64 → ARM64 dynarec
├── libwine.so         wine   (x86-64)  – runs as a guest through box64
└── libwineserver.so   wineserver (x86-64, optional)
```

They are copied into `jniLibs` at build time by the `stageRuntimePack` Gradle task, so the installer
extracts them into the exec-mounted `nativeLibraryDir`.

Without them the APK builds and runs as a **shell-only** build: device profiling, build inspection,
pre-flight verdict and report all work; Launch stays disabled and says why.

Full instructions, build flags, rootfs layout, verification steps and licence obligations:
[`../docs/RUNTIME_PACK.md`](../docs/RUNTIME_PACK.md).
