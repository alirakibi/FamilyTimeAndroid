package io.familytime.launcher;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the environment + argv for one emulated run. Keeping this in one place means the exact
 * flags can be reviewed, diffed and reproduced from a bug report instead of living in shell
 * one-liners.
 *
 * The four-layer stack this builds, bottom-up (this ordering is the whole trick):
 *
 *   Android arm64 kernel + SurfaceFlinger          <- host
 *     libproot.so        (arm64, native)           <- fake root, path translation, chroot-ish
 *       libbox64.so      (arm64, native)           <- x86_64 ELF loader + dynarec/JIT
 *         wine           (x86_64 ELF)              <- runs as a *guest* binary under box64
 *           FamilyTime.exe (x86_64 PE)             <- what Wine actually executes
 *
 * So files/work/rootfs must be an **amd64 (x86_64) userland**, not an arm64 one: Wine itself is
 * a guest. Box64 re-execs itself to handle Wine's child processes (wineserver, services.exe).
 *
 * Layout assumed inside the runtime pack:
 *   nativeLibraryDir/libproot.so      proot (arm64)
 *   nativeLibraryDir/libbox64.so      box64 (arm64)
 *   nativeLibraryDir/libwine.so       x86_64 wine loader, invoked *through* box64
 *   files/work/rootfs/                amd64 Debian-ish userland (bin, lib, usr, ...)
 *   files/work/prefix/                WINEPREFIX (created on first run)
 */
public final class LaunchProfile {

    public enum Mode {
        /** D3D11 -> DXVK -> Vulkan. The realistic path; needs Turnip-class drivers. */
        DXVK_D3D11,
        /** D3D12 -> VKD3D-Proton -> Vulkan. Only if the payload has no DX11 build. */
        VKD3D_D3D12
    }

    public Mode mode = Mode.DXVK_D3D11;
    public int width = 1280;
    public int height = 720;
    /** "SAFE" lowers expectations (no async pipelines, small block sizes) for weak drivers. */
    public boolean safeMode = true;

    private LaunchProfile() {
    }

    public static LaunchProfile forReport(CompatEngine.Report report) {
        LaunchProfile p = new LaunchProfile();
        if ("VKD3D_D3D12".equals(report.recommendedMode)) {
            p.mode = Mode.VKD3D_D3D12;
        }
        return p;
    }

    /**
     * Android 10 (API 29) began refusing execve() on app-writable files for apps that target that
     * API level or newer (W^X). proot has to exec the guest binaries inside the rootfs, so a
     * rootfs-in-app-data design only works when the app targets API 28 — which is exactly why
     * Termux and Winlator pin targetSdk 28. This launcher ships two flavors to make that explicit.
     */
    public static boolean canExecFromAppData(Context ctx) {
        return ctx.getApplicationInfo().targetSdkVersion < Build.VERSION_CODES.Q;
    }

    public Map<String, String> environment(Context ctx, RuntimePack pack) {
        Map<String, String> env = new LinkedHashMap<>();
        File work = GameStore.workRoot(ctx);
        File tmp = new File(work, "tmp");
        File prefix = new File(work, "prefix");
        File cache = new File(work, "cache");
        //noinspection ResultOfMethodCallIgnored
        tmp.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        prefix.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        cache.mkdirs();

        env.put("HOME", work.getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("PATH", "/system/bin:/system/xbin:/usr/bin:/usr/local/bin");
        env.put("LANG", "en_US.UTF-8");
        env.put("WINEPREFIX", prefix.getAbsolutePath());
        env.put("WINEDEBUG", "-all");
        env.put("WINEARCH", "win64");
        // Some Unity titles pollute the log with fixmes; keep -all and only raise when debugging.

        env.put("LD_LIBRARY_PATH", pack.nativeLibraryDir);

        // proot
        env.put("PROOT_NO_SECCOMP", "1");
        env.put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        env.put("PROOT_VERBOSE", "1");

        // box64 — tuned for a Unity/mono JIT workload on a big.LITTLE ARMv8.2 SoC.
        env.put("BOX64_NOBANNER", "1");
        env.put("BOX64_LOG", "1");
        env.put("BOX64_DYNAREC", "1");
        env.put("BOX64_DYNAREC_BIGBLOCK", safeMode ? "0" : "1");
        env.put("BOX64_DYNAREC_STRONGMEM", "2");   // Unity's atomics/ordering need this
        env.put("BOX64_DYNAREC_SAFEFLAGS", "2");
        env.put("BOX64_DYNAREC_X87DOUBLE", "1");
        env.put("BOX64_DYNAREC_FASTNAN", "0");
        env.put("BOX64_DYNAREC_FASTROUND", "0");
        env.put("BOX64_DYNAREC_CALLRET", "0");
        env.put("BOX64_AVX", "0");                 // emulating AVX is slow; Unity does not need it
        env.put("BOX64_MMAP32", "1");
        env.put("BOX64_DLSYM_ERROR", "1");
        env.put("BOX64_LD_LIBRARY_PATH", "/usr/lib/x86_64-linux-gnu:/usr/lib:/lib");

        // Presentation path.
        env.put("DISPLAY", ":0");                  // supplied by a companion X server (Termux:X11)
        env.put("GALLIUM_DRIVER", "zink");         // try Vulkan-backed GL first
        env.put("MESA_GL_VERSION_OVERRIDE", "4.5");
        env.put("MESA_GLSL_VERSION_OVERRIDE", "450");
        env.put("vblank_mode", "0");

        // DXVK / VKD3D
        if (mode == Mode.DXVK_D3D11) {
            env.put("DXVK_STATE_CACHE_PATH", cache.getAbsolutePath());
            env.put("DXVK_LOG_LEVEL", "warn");
            env.put("DXVK_HUD", "0");
            if (safeMode) {
                env.put("DXVK_CONFIG", "dxgi.maxFrameLatency = 1; d3d11.maxFeatureLevel = 11_1");
            }
        } else {
            env.put("VKD3D_LOG_LEVEL", "warn");
            env.put("VKD3D_FEATURE_LEVEL", "12_0");
            env.put("VKD3D_CONFIG", safeMode ? "no_upload_hvv" : "");
        }
        return env;
    }

    /** argv handed to ProcessBuilder. First element is an actual file in nativeLibraryDir. */
    public List<String> command(Context ctx, RuntimePack pack, BuildFacts facts) {
        List<String> cmd = new ArrayList<>();
        File work = GameStore.workRoot(ctx);
        File rootfs = new File(work, "rootfs");
        File game = GameStore.currentGame(ctx);
        File prefix = new File(work, "prefix");

        File proot = pack.binary(ctx, "libproot.so");
        File wine = pack.binary(ctx, "libwine.so");
        File box64 = pack.binary(ctx, "libbox64.so");

        cmd.add(proot == null ? "proot" : proot.getAbsolutePath());
        cmd.add("--kill-on-exit");
        cmd.add("--link2symlink");
        cmd.add("-0");                                   // fake root inside the guest
        cmd.add("-r");
        cmd.add(rootfs.getAbsolutePath());
        cmd.add("-b");
        cmd.add("/dev");
        cmd.add("-b");
        cmd.add("/proc");
        cmd.add("-b");
        cmd.add("/sys");
        cmd.add("-b");
        cmd.add(prefix.getAbsolutePath() + ":/home/player/.wine");
        if (game != null) {
            cmd.add("-b");
            cmd.add(game.getAbsolutePath() + ":/game");
        }
        cmd.add("-w");
        cmd.add("/game");

        cmd.add(box64 == null ? "box64" : box64.getAbsolutePath());
        cmd.add(wine == null ? "wine" : wine.getAbsolutePath());

        String exe = facts != null && facts.exeName != null ? facts.exeName : "FamilyTime.exe";
        cmd.add(exe);

        // Unity player arguments — same switches PC users already rely on.
        cmd.add(mode == Mode.VKD3D_D3D12 ? "-force-d3d12" : "-force-d3d11");
        cmd.add("-screen-width");
        cmd.add(Integer.toString(width));
        cmd.add("-screen-height");
        cmd.add(Integer.toString(height));
        cmd.add("-screen-fullscreen");
        cmd.add("0");
        cmd.add("-window-mode");
        cmd.add("windowed");
        cmd.add("-logFile");
        cmd.add("Z:\\home\\player\\Player.log");
        return cmd;
    }

    /** Human-readable, copy-pasteable description of what the Launch button will do. */
    public String describe(Context ctx, RuntimePack pack, BuildFacts facts) {
        StringBuilder sb = new StringBuilder();
        sb.append("mode: ").append(mode).append('\n');
        sb.append("window: ").append(width).append('x').append(height).append(" windowed\n");
        sb.append("exec from app data: ")
                .append(canExecFromAppData(ctx) ? "allowed (targetSdk<29)" : "BLOCKED (targetSdk>=29)")
                .append('\n');
        sb.append("runtime: ").append(pack.summary()).append('\n');
        sb.append("argv:");
        for (String a : command(ctx, pack, facts)) {
            sb.append("\n  ").append(a);
        }
        sb.append('\n');
        sb.append("env (subset):");
        Map<String, String> env = environment(ctx, pack);
        for (String k : new String[]{"WINEPREFIX", "BOX64_DYNAREC_STRONGMEM", "DXVK_CONFIG",
                "VKD3D_CONFIG", "DISPLAY"}) {
            if (env.containsKey(k)) {
                sb.append("\n  ").append(k).append('=').append(env.get(k));
            }
        }
        return sb.toString();
    }
}
