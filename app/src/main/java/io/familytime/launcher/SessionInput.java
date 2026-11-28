package io.familytime.launcher;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * On-screen control pad → guest input.
 *
 * Two paths, in order of preference:
 *
 *  1. **Bridge** — when the runtime pack is staged and the guest X server is reachable, each press
 *     is forwarded as a real X key event by running {@code xdotool} through the same
 *     proot/box64/wine chain the game uses. This is the path that actually drives the game.
 *  2. **Journal** — always on. Every press is appended to {@code work/session/input.log} together
 *     with whether the bridge accepted it, so the control layer is inspectable even on a shell-only
 *     build where nothing can be executed.
 *
 * The pad never blocks the UI thread: bridging happens on a single background executor.
 */
public final class SessionInput {

    /** Pad layout, in display order. Values are X keysyms. */
    public static final String[][] PAD = {
            {"ESC", "Escape"},
            {"TAB", "Tab"},
            {"ENTER", "Return"},
            {"W", "w"},
            {"A", "a"},
            {"S", "s"},
            {"D", "d"},
            {"SPACE", "space"},
            {"SHIFT", "Shift_L"}
    };

    private static final ExecutorService BRIDGE = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ft-input-bridge");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicLong LAST = new AtomicLong(0);
    private static final long MIN_INTERVAL_MS = 33;
    private static final SimpleDateFormat TS =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private SessionInput() {
    }

    public static String keysym(String label) {
        for (String[] row : PAD) {
            if (row[0].equals(label)) {
                return row[1];
            }
        }
        return label.toLowerCase(Locale.US);
    }

    /** True when presses can plausibly reach the guest (runtime staged + guest rootfs present). */
    public static boolean bridgeAvailable(Context ctx) {
        RuntimePack pack = RuntimePack.inspect(ctx);
        if (!pack.bundled) {
            return false;
        }
        return new File(GameStore.workRoot(ctx), "rootfs").isDirectory()
                && LaunchProfile.canExecFromAppData(ctx);
    }

    public static void send(Context ctx, String label, boolean down) {
        final String action = down ? "DOWN" : "UP";
        final String keysym = keysym(label);
        journal(ctx, action, label, keysym);

        if (!down) {
            return; // xdotool keysym presses are momentary; only DOWN triggers the bridge
        }
        long now = System.currentTimeMillis();
        if (now - LAST.get() < MIN_INTERVAL_MS) {
            return;
        }
        LAST.set(now);

        if (!bridgeAvailable(ctx)) {
            SessionBus.line("[input] " + label + " (no bridge — journaled only)");
            return;
        }
        final Context app = ctx.getApplicationContext();
        BRIDGE.execute(() -> inject(app, keysym));
    }

    private static void inject(Context ctx, String keysym) {
        RuntimePack pack = RuntimePack.inspect(ctx);
        GameEntry game = GameLibrary.selected(ctx);
        LaunchProfile profile = LaunchProfile.forGame(
                game == null ? null : game.looksLikeUnity, LaunchSettings.load(ctx,
                        game == null ? "" : game.id));
        try {
            java.util.List<String> cmd = new java.util.ArrayList<>(
                    profile.xdotoolCommand(ctx, pack, keysym));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.environment().putAll(profile.environment(ctx, pack));
            pb.redirectErrorStream(true);
            Process p = pb.start();
            int code = p.waitFor();
            SessionBus.line("[input] " + keysym + " → xdotool exit " + code);
        } catch (Exception e) {
            SessionBus.line("[input] " + keysym + " failed: " + e.getMessage());
        }
    }

    private static void journal(Context ctx, String action, String label, String keysym) {
        File dir = new File(GameStore.workRoot(ctx), "session");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File log = new File(dir, "input.log");
        String line = TS.format(new Date()) + " " + action + " " + label + " (" + keysym + ")\n";
        try (FileWriter w = new FileWriter(log, true)) {
            w.write(line);
        } catch (IOException ignored) {
        }
    }
}
