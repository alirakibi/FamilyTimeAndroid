package io.familytime.launcher;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-process bridge between the running emulation session (owned by {@link LaunchService}) and the
 * UI ({@link SessionActivity}, which may be opened, closed and reopened while the game runs).
 *
 * Keeps a bounded tail of output so a freshly opened session screen can render history immediately.
 */
public final class SessionBus {

    public enum State {IDLE, STARTING, RUNNING, EXITED, ERROR}

    public interface Listener {
        void onState(State state, String detail);

        void onLine(String line);
    }

    private static final int TAIL_LIMIT = 800;
    private static final ArrayDeque<String> TAIL = new ArrayDeque<>(TAIL_LIMIT);
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile State state = State.IDLE;
    private static volatile String detail = "";
    private static volatile String gameLabel = "";

    private SessionBus() {
    }

    public static void addListener(Listener l) {
        if (l != null && !LISTENERS.contains(l)) {
            LISTENERS.add(l);
        }
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    public static State state() {
        return state;
    }

    public static String detail() {
        return detail;
    }

    public static String gameLabel() {
        return gameLabel;
    }

    public static synchronized String tail() {
        return String.join("\n", TAIL);
    }

    public static void setState(State s, String d) {
        state = s;
        detail = d == null ? "" : d;
        for (Listener l : LISTENERS) {
            MAIN.post(() -> l.onState(s, detail));
        }
    }

    public static void setGame(String label) {
        gameLabel = label == null ? "" : label;
    }

    public static void line(String text) {
        String line = text == null ? "" : text;
        synchronized (SessionBus.class) {
            TAIL.addLast(line);
            while (TAIL.size() > TAIL_LIMIT) {
                TAIL.removeFirst();
            }
        }
        for (Listener l : LISTENERS) {
            MAIN.post(() -> l.onLine(line));
        }
    }

    public static synchronized void reset() {
        TAIL.clear();
        state = State.IDLE;
        detail = "";
    }
}
