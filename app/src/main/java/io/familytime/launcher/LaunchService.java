package io.familytime.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Owns the emulated process tree for the selected game. Runs as a special-use foreground service so
 * the OS does not freeze or reap the tree while the session screen is in the background.
 */
public final class LaunchService extends Service {

    public static final String ACTION_START = "io.familytime.launcher.START";
    public static final String ACTION_STOP = "io.familytime.launcher.STOP";
    public static final String EXTRA_GAME_ID = "game_id";

    private static final String CHANNEL_ID = "session";
    private static final int NOTIF_ID = 42;

    private static volatile boolean running;
    private static volatile boolean starting;

    private volatile Process process;
    private PowerManager.WakeLock wakeLock;
    private String gameLabel = "game";

    public static boolean isRunning() {
        return running;
    }

    public static void start(Context ctx, String gameId) {
        Intent i = new Intent(ctx, LaunchService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_GAME_ID, gameId);
        ctx.startForegroundService(i);   // minSdk 26: the O-only API is always available
    }

    public static void stop(Context ctx) {
        Intent i = new Intent(ctx, LaunchService.class);
        i.setAction(ACTION_STOP);
        try {
            ctx.startService(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }
        // A second launch tap while the first is still resolving would otherwise start a second
        // process tree against the same prefix. Ignore it.
        if (running || starting) {
            LogSink.i("run", "ignoring duplicate start request");
            return START_NOT_STICKY;
        }
        starting = true;

        createChannel();
        startForeground(NOTIF_ID, notification("Preparing session…"));
        acquireWakeLock();

        String gameId = intent == null ? null : intent.getStringExtra(EXTRA_GAME_ID);
        new Thread(() -> runSession(gameId), "ft-launch").start();
        return START_NOT_STICKY;
    }

    // ---------------------------------------------------------------- session

    private void runSession(String gameId) {
        GameEntry game = gameId == null ? GameLibrary.selected(this) : GameLibrary.find(this, gameId);
        if (game == null) {
            game = GameLibrary.selected(this);
        }
        if (game == null) {
            fail("No game selected. Add one from the hub first.");
            return;
        }
        gameLabel = game.label;
        SessionBus.reset();
        SessionBus.setGame(game.label);
        SessionBus.setState(SessionBus.State.STARTING, "resolving " + game.exeName());

        if (!game.hasExe()) {
            fail("'" + game.label + "' has no executable. Re-add the folder and pick the .exe.");
            return;
        }
        RuntimePack pack = RuntimePack.inspect(this);
        if (!pack.bundled) {
            fail("Runtime pack missing (" + String.join(", ", pack.missing) + "). This APK is the "
                    + "launcher shell — see docs/RUNTIME_PACK.md.");
            return;
        }
        if (!LaunchProfile.canExecFromAppData(this)) {
            fail("This build targets API " + getApplicationInfo().targetSdkVersion
                    + ", so Android blocks execve() on guest binaries in app storage (W^X). Install "
                    + "the `legacy` flavor (targetSdk 28) to run the emulation layer.");
            return;
        }
        File rootfs = new File(GameStore.workRoot(this), "rootfs");
        if (!rootfs.isDirectory()) {
            fail("Guest rootfs not found at " + rootfs.getAbsolutePath()
                    + ". The runtime pack must ship one (see docs/RUNTIME_PACK.md).");
            return;
        }

        LaunchSettings settings = LaunchSettings.load(this, game.id);
        BuildFacts facts = BuildInspector.inspectDirectory(game.dir(), null);
        LaunchProfile profile = LaunchProfile.forGame(game.looksLikeUnity, settings);
        profile.applyFacts(facts, settings);

        List<String> cmd = profile.command(this, pack, game);
        Map<String, String> env = profile.environment(this, pack);

        log("game: " + game.label + " (" + game.exeRel + ")");
        log("mode: " + profile.mode + " · unity switches: " + (profile.unityPlayer ? "on" : "off"));
        log("argv: " + String.join(" ", cmd));
        log("WINEPREFIX: " + env.get("WINEPREFIX"));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(game.dir());
        pb.environment().putAll(env);
        pb.redirectErrorStream(true);

        try {
            process = pb.start();
            running = true;
            SessionBus.setState(SessionBus.State.RUNNING, "pid unknown · " + profile.mode);
            updateNotification(game.label + " is running");
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    log(line);
                }
            }
            int code = process.waitFor();
            log("process exited with " + code);
            starting = false;
            SessionBus.setState(code == 0 ? SessionBus.State.EXITED : SessionBus.State.ERROR,
                    "exit code " + code);
            updateNotification(code == 0 ? "Session ended" : "Session ended (exit " + code + ")");
        } catch (IOException e) {
            fail("Could not start the emulation stack: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log("interrupted");
            SessionBus.setState(SessionBus.State.EXITED, "interrupted");
        } finally {
            process = null;
            running = false;
            starting = false;
            releaseWakeLock();
            stopForeground(true);
            stopSelf();
        }
    }

    private void stopSession() {
        starting = false;
        Process p = process;
        if (p != null) {
            log("stop requested");
            p.destroy();
            try {
                Thread.sleep(400);
            } catch (InterruptedException ignored) {
            }
            if (p.isAlive()) {
                p.destroyForcibly();
            }
        }
        SessionBus.setState(SessionBus.State.EXITED, "stopped by user");
        running = false;
        releaseWakeLock();
        stopForeground(true);
        stopSelf();
    }

    private void fail(String message) {
        log("ABORT: " + message);
        starting = false;
        SessionBus.setState(SessionBus.State.ERROR, message);
        running = false;
        updateNotification("Launch aborted — see session log");
        releaseWakeLock();
        stopForeground(true);
        stopSelf();
    }

    private void log(String line) {
        LogSink.write(line);
        SessionBus.line(line);
    }

    // ---------------------------------------------------------------- notifications

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(R.string.notif_channel_desc));
            nm.createNotificationChannel(ch);
        }
    }

    @SuppressWarnings("deprecation")
    private Notification notification(String text) {
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, new Intent(this, SessionActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID);
        return b.setContentTitle(gameLabel)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, notification(text));
        }
    }

    private void acquireWakeLock() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "launcher:session");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(4 * 60 * 60 * 1000L);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }
}
