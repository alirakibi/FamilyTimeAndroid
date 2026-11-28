package io.familytime.launcher;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the environment + argv for one emulated run of whatever executable the user selected.
 *
 * Nothing here is game-specific: the entry point comes from the user's folder, and Unity player
 * switches are only appended when the payload actually looks like a Unity build.
 *
 * The four-layer stack, bottom-up (this ordering is the whole trick):
 *
 *   Android arm64 kernel + SurfaceFlinger          <- host
 *     libproot.so        (arm64, native)           <- fake root, path translation
 *       libbox64.so      (arm64, native)           <- x86-64 ELF loader + dynarec
 *         wine           (x86-64 ELF)              <- runs as a *guest* binary under box64
 *           <game>.exe     (x86-64 PE)             <- what Wine actually executes
 *
 * So files/work/rootfs must be an amd64 (x86_64) userland, not an arm64 one: Wine itself is a guest.
 */
public final class LaunchProfile {

    public enum Mode {
        /** D3D11 -> DXVK -> Vulkan. */
        DXVK_D3D11,
        /** D3D12 -> VKD3D-Proton -> Vulkan. */
        VKD3D_D3D12
    }

    public Mode mode = Mode.DXVK_D3D11;
    public int width = 1280;
    public int height = 720;
    /** Conservative dynarec settings; safest for JIT-heavy runtimes. */
    public boolean safeMode = true;
    public String extraArgs = "";
    /** Append Unity player switches (only meaningful for Unity builds). */
    public boolean unityPlayer;

    private LaunchProfile() {
    }

    public static LaunchProfile forGame(boolean looksLikeUnity, LaunchSettings settings) {
        LaunchProfile p = new LaunchProfile();
        LaunchSettings s = settings == null ? new LaunchSettings() : settings;
        p.width = s.width;
        p.height = s.height;
        p.safeMode = s.safeMode;
        p.extraArgs = s.extraArgs == null ? "" : s.extraArgs;
        p.unityPlayer = looksLikeUnity;
        p.mode = s.resolve(null) == Mode.VKD3D_D3D12 ? Mode.VKD3D_D3D12 : Mode.DXVK_D3D11;
        return p;
    }

    /** Resolves the mode from the actual payload (used once facts are known). */
    public void applyFacts(BuildFacts facts, LaunchSettings settings) {
        if (settings != null) {
            mode = settings.resolve(facts);
        }
    }

    /**
     * Android 10 (API 29) began refusing execve() on app-writable files for apps targeting that API
     * level or newer (W^X). proot has to exec the guest binaries inside the rootfs, so a
     * rootfs-in-app-data design only works when the app targets API 28 — which is why Termux and
     * Winlator pin targetSdk 28, and why this project ships a `legacy` flavor.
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
        env.put("LD_LIBRARY_PATH", pack.nativeLibraryDir);

        // proot
        env.put("PROOT_NO_SECCOMP", "1");
        env.put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        env.put("PROOT_VERBOSE", "1");

        // box64 — tuned for CPU-heavy JIT guests on a big.LITTLE ARMv8 SoC.
        env.put("BOX64_NOBANNER", "1");
        env.put("BOX64_LOG", "1");
        env.put("BOX64_DYNAREC", "1");
        env.put("BOX64_DYNAREC_BIGBLOCK", safeMode ? "0" : "1");
        env.put("BOX64_DYNAREC_STRONGMEM", "2");
        env.put("BOX64_DYNAREC_SAFEFLAGS", "2");
        env.put("BOX64_DYNAREC_X87DOUBLE", "1");
        env.put("BOX64_DYNAREC_FASTNAN", "0");
        env.put("BOX64_DYNAREC_FASTROUND", "0");
        env.put("BOX64_DYNAREC_CALLRET", "0");
        env.put("BOX64_AVX", "0");
        env.put("BOX64_MMAP32", "1");
        env.put("BOX64_DLSYM_ERROR", "1");
        env.put("BOX64_LD_LIBRARY_PATH", "/usr/lib/x86_64-linux-gnu:/usr/lib:/lib");

        // Presentation.
        env.put("DISPLAY", ":0");
        env.put("GALLIUM_DRIVER", "zink");
        env.put("MESA_GL_VERSION_OVERRIDE", "4.5");
        env.put("MESA_GLSL_VERSION_OVERRIDE", "450");
        env.put("vblank_mode", "0");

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

    /** Full argv for the guest session. The exe comes from the selected game, never a constant. */
    public List<String> command(Context ctx, RuntimePack pack, GameEntry game) {
        List<String> cmd = new ArrayList<>();
        File work = GameStore.workRoot(ctx);
        File rootfs = new File(work, "rootfs");
        File prefix = new File(work, "prefix");
        File gameDir = game == null ? null : game.dir();

        File proot = pack.binary(ctx, "libproot.so");
        File wine = pack.binary(ctx, "libwine.so");
        File box64 = pack.binary(ctx, "libbox64.so");

        cmd.add(proot == null ? "proot" : proot.getAbsolutePath());
        cmd.add("--kill-on-exit");
        cmd.add("--link2symlink");
        cmd.add("-0");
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
        if (gameDir != null) {
            cmd.add("-b");
            cmd.add(gameDir.getAbsolutePath() + ":/game");
            cmd.add("-w");
            cmd.add("/game");
        }

        cmd.add(box64 == null ? "box64" : box64.getAbsolutePath());
        cmd.add(wine == null ? "wine" : wine.getAbsolutePath());

        String exe = game == null ? "" : game.exeRel;
        if (exe == null || exe.isEmpty()) {
            exe = "game.exe";
        }
        cmd.add("/game/" + exe);

        if (unityPlayer) {
            cmd.add(mode == Mode.VKD3D_D3D12 ? "-force-d3d12" : "-force-d3d11");
            cmd.add("-screen-width");
            cmd.add(Integer.toString(width));
            cmd.add("-screen-height");
            cmd.add(Integer.toString(height));
            cmd.add("-screen-fullscreen");
            cmd.add("0");
            cmd.add("-window-mode");
            cmd.add("windowed");
        }
        for (String extra : splitArgs(extraArgs)) {
            cmd.add(extra);
        }
        return cmd;
    }

    /** argv used by the on-screen control pad to inject a key into the guest. */
    public List<String> xdotoolCommand(Context ctx, RuntimePack pack, String keysym) {
        List<String> cmd = new ArrayList<>();
        File work = GameStore.workRoot(ctx);
        File rootfs = new File(work, "rootfs");
        File proot = pack.binary(ctx, "libproot.so");
        File box64 = pack.binary(ctx, "libbox64.so");

        cmd.add(proot == null ? "proot" : proot.getAbsolutePath());
        cmd.add("--kill-on-exit");
        cmd.add("-0");
        cmd.add("-r");
        cmd.add(rootfs.getAbsolutePath());
        cmd.add("-b");
        cmd.add("/dev");
        cmd.add("-b");
        cmd.add("/proc");
        cmd.add("-b");
        cmd.add("/sys");
        cmd.add(box64 == null ? "box64" : box64.getAbsolutePath());
        cmd.add("/usr/bin/xdotool");
        cmd.add("key");
        cmd.add("--clearmodifiers");
        cmd.add(keysym);
        return cmd;
    }

    public String describe(Context ctx, RuntimePack pack, GameEntry game) {
        StringBuilder sb = new StringBuilder();
        sb.append("game: ").append(game == null ? "(none)" : game.label).append('\n');
        sb.append("exe: ").append(game == null ? "(none)" : game.exeRel).append('\n');
        sb.append("mode: ").append(mode).append('\n');
        sb.append("unity switches: ").append(unityPlayer ? "on" : "off").append('\n');
        sb.append("window: ").append(width).append('x').append(height).append(" windowed\n");
        sb.append("exec from app data: ")
                .append(canExecFromAppData(ctx) ? "allowed (targetSdk<29)" : "BLOCKED (targetSdk>=29)")
                .append('\n');
        sb.append("runtime: ").append(pack.summary()).append('\n');
        sb.append("argv:");
        for (String a : command(ctx, pack, game)) {
            sb.append("\n  ").append(a);
        }
        return sb.toString();
    }

    static List<String> splitArgs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        for (String part : raw.trim().split("\\s+")) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }
}
