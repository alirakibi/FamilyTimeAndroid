package io.familytime.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.Locale;

/** Owns where imported game data and launcher state live on disk. */
public final class GameStore {

    private static final String PREFS = "launcher";
    private static final String KEY_GAME_PATH = "game_path";
    private static final String KEY_GAME_LABEL = "game_label";

    private GameStore() {
    }

    /** Prefer external app-specific storage: visible over MTP, no permissions, easy to delete. */
    public static File gamesRoot(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) {
            base = ctx.getFilesDir();
        }
        File root = new File(base, "games");
        if (!root.exists()) {
            //noinspection ResultOfMethodCallIgnored
            root.mkdirs();
        }
        return root;
    }

    /** Working dirs for the emulation stack: prefix, runtime logs, dumps. */
    public static File workRoot(Context ctx) {
        File root = new File(ctx.getFilesDir(), "work");
        if (!root.exists()) {
            //noinspection ResultOfMethodCallIgnored
            root.mkdirs();
        }
        return root;
    }

    public static File logsDir(Context ctx) {
        File dir = new File(workRoot(ctx), "logs");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static File launcherLog(Context ctx) {
        return new File(logsDir(ctx), "launcher.log");
    }

    public static File newInstallDir(Context ctx, String hint) {
        String safe = hint == null ? "game" : hint.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("(^-|-$)", "");
        if (safe.isEmpty()) {
            safe = "game";
        }
        File dir = new File(gamesRoot(ctx), safe);
        if (dir.exists()) {
            // Reinstall path: replace, don't merge stale files.
            deleteRecursive(dir);
        }
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static void setCurrentGame(Context ctx, File dir, String label) {
        prefs(ctx).edit()
                .putString(KEY_GAME_PATH, dir == null ? null : dir.getAbsolutePath())
                .putString(KEY_GAME_LABEL, label)
                .apply();
    }

    public static File currentGame(Context ctx) {
        String p = prefs(ctx).getString(KEY_GAME_PATH, null);
        if (p == null) {
            return null;
        }
        File f = new File(p);
        return f.isDirectory() ? f : null;
    }

    public static String currentLabel(Context ctx) {
        return prefs(ctx).getString(KEY_GAME_LABEL, null);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteRecursive(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static long sizeOf(File f) {
        if (f == null || !f.exists()) {
            return 0;
        }
        if (f.isFile()) {
            return f.length();
        }
        long total = 0;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                total += sizeOf(c);
            }
        }
        return total;
    }
}
