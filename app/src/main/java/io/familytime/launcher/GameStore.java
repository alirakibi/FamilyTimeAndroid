package io.familytime.launcher;

import android.content.Context;

import java.io.File;
import java.util.Locale;

/** Filesystem layout for imported games and the emulation working tree. */
public final class GameStore {

    private GameStore() {
    }

    /** Imported games live in app-specific external storage: no permissions, visible over MTP. */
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

    /** Working tree for the emulation stack: prefix, rootfs, logs, session input journal. */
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

    /** Creates a fresh, uniquely named folder for an import. Never reuses an existing one. */
    public static File newInstallDir(Context ctx, String hint) {
        String slug = GameLibrary.slugify(hint);
        File root = gamesRoot(ctx);
        File dir = new File(root, slug);
        int n = 2;
        while (dir.exists()) {
            dir = new File(root, slug + "-" + n);
            n++;
        }
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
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

    public static String label(String name) {
        return name == null ? "game" : name.toLowerCase(Locale.US);
    }
}
