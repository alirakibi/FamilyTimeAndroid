package io.familytime.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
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
 * Owns the emulated process tree. Runs as a special-use foreground service so HyperOS/Android 16
 * does not freeze or reap the process tree while the game has focus.
 */
public final class LaunchService extends Service {

    public static final String EXTRA_LABEL = "label";
    private static final String CHANNEL_ID = "session";
    private static final int NOTIF_ID = 42;

    private volatile Process process;
    private PowerManager.WakeLock wakeLock;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        startForeground(NOTIF_ID, notification("Launching Family Time…"));
        acquireWakeLock();

        String label = intent == null ? null : intent.getStringExtra(EXTRA_LABEL);
        new Thread(() -> runSession(label), "ft-launch").start();
        return START_NOT_STICKY;
    }

    private void runSession(String label) {
        RuntimePack pack = RuntimePack.inspect(this);
        BuildFacts facts = BuildInspector.inspectDirectory(GameStore.currentGame(this), null);
        LaunchProfile profile = LaunchProfile.forReport(
                CompatEngine.evaluate(DeviceProfile.collect(this), facts, pack));

        File game = GameStore.currentGame(this);
        if (game == null) {
            fail("No game imported. Import the Family Time build first.");
            return;
        }
        if (!pack.bundled) {
            fail("Runtime pack missing (" + String.join(", ", pack.missing) + "). "
                    + "This APK is shell-only — see docs/RUNTIME_PACK.md.");
            return;
        }
        if (!LaunchProfile.canExecFromAppData(this)) {
            fail("This build targets API " + getApplicationInfo().targetSdkVersion
                    + ", so Android blocks execve() on the guest binaries in app storage (W^X). "
                    + "Install the `legacy` flavor (targetSdk 28) to run the emulation layer.");
            return;
        }
        File rootfs = new File(GameStore.workRoot(this), "rootfs");
        if (!rootfs.isDirectory()) {
            fail("Guest rootfs not found at " + rootfs.getAbsolutePath()
                    + ". The runtime pack must ship one (see docs/RUNTIME_PACK.md).");
            return;
        }

        List<String> cmd = profile.command(this, pack, facts);
        Map<String, String> env = profile.environment(this, pack);

        LogSink.i("run", "label=" + label + " dir=" + game.getAbsolutePath());
        LogSink.i("run", "argv=" + String.join(" ", cmd));
        LogSink.i("run", "WINEPREFIX=" + env.get("WINEPREFIX"));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(game);
        pb.environment().putAll(env);
        pb.redirectErrorStream(true);

        try {
            process = pb.start();
            LogSink.i("run", "process started");
            updateNotification("Family Time is running");
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    LogSink.write(line);
                }
            }
            int code = process.waitFor();
            LogSink.i("run", "process exited with " + code);
            updateNotification(code == 0 ? "Session ended (0)" : "Session ended (" + code + ")");
        } catch (IOException e) {
            LogSink.i("run", "exec failed: " + e.getMessage());
            fail("Could not start the emulation stack: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LogSink.i("run", "interrupted");
        } finally {
            process = null;
            releaseWakeLock();
            stopForeground(true);
            stopSelf();
        }
    }

    private void fail(String message) {
        LogSink.i("run", "ABORT: " + message);
        updateNotification("Launch aborted — see log");
        releaseWakeLock();
        stopForeground(true);
        stopSelf();
    }

    // ---------------------------------------------------------------- notifications

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
    }

    @SuppressWarnings("deprecation")
    private Notification notification(String text) {
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle(getString(R.string.app_name))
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
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "familytime:session");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(4 * 60 * 60 * 1000L); // safety cap
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }
}
