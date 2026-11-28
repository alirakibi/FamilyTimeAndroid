package io.familytime.launcher;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Tiny in-memory + on-disk log sink. The launcher shows these lines live in the console pane,
 * and everything is mirrored to files/logs/launcher.log so a failed run can be inspected later
 * (or attached to a bug report) without adb.
 */
public final class LogSink {

    public interface Listener {
        void onLine(String stampedLine);
    }

    private static final int MAX_LINES = 4000;
    private static final ArrayDeque<String> RING = new ArrayDeque<>(MAX_LINES);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final SimpleDateFormat TS =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private static volatile Listener listener;
    private static volatile File logFile;

    private LogSink() {
    }

    public static void attach(File file) {
        logFile = file;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    public static void i(String tag, String msg) {
        write("[" + tag + "] " + msg);
    }

    public static void write(String line) {
        final String stamped = TS.format(new Date()) + "  " + line;
        synchronized (LogSink.class) {
            RING.addLast(stamped);
            while (RING.size() > MAX_LINES) {
                RING.removeFirst();
            }
            File f = logFile;
            if (f != null) {
                try (FileWriter w = new FileWriter(f, true)) {
                    w.write(stamped);
                    w.write('\n');
                } catch (IOException ignored) {
                    // Logging must never be the reason a launch fails.
                }
            }
        }
        final Listener l = listener;
        if (l != null) {
            MAIN.post(() -> l.onLine(stamped));
        }
    }

    public static synchronized String dump() {
        return String.join("\n", RING);
    }

    public static synchronized void clear() {
        RING.clear();
    }
}
