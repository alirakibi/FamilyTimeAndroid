package io.familytime.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The user's game list. Persisted as JSON under files/library.json; the folders themselves live in
 * games/ (app-specific external storage, so they can also be dropped in over MTP/adb and picked up
 * by {@link #rescan(Context)}).
 */
public final class GameLibrary {

    private static final String LIBRARY_FILE = "library.json";
    private static final String PREFS = "library";
    private static final String KEY_SELECTED = "selected_id";

    private GameLibrary() {
    }

    // ---------------------------------------------------------------- read / write

    public static synchronized List<GameEntry> list(Context ctx) {
        List<GameEntry> out = new ArrayList<>();
        File f = new File(ctx.getFilesDir(), LIBRARY_FILE);
        if (!f.isFile()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(readFile(f));
            for (int i = 0; i < arr.length(); i++) {
                GameEntry e = GameEntry.fromJson(arr.optJSONObject(i));
                if (e != null) {
                    out.add(e);
                }
            }
        } catch (Exception ignored) {
            // A corrupt library must not brick the app: start empty, folders are still on disk.
        }
        return out;
    }

    public static synchronized void save(Context ctx, List<GameEntry> games) {
        JSONArray arr = new JSONArray();
        for (GameEntry g : games) {
            arr.put(g.toJson());
        }
        try {
            File f = new File(ctx.getFilesDir(), LIBRARY_FILE);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }

    public static GameEntry find(Context ctx, String id) {
        for (GameEntry g : list(ctx)) {
            if (g.id.equals(id)) {
                return g;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- selection

    public static String selectedId(Context ctx) {
        return prefs(ctx).getString(KEY_SELECTED, "");
    }

    public static void setSelectedId(Context ctx, String id) {
        prefs(ctx).edit().putString(KEY_SELECTED, id == null ? "" : id).apply();
    }

    public static GameEntry selected(Context ctx) {
        String id = selectedId(ctx);
        GameEntry e = id.isEmpty() ? null : find(ctx, id);
        if (e == null) {
            List<GameEntry> all = list(ctx);
            e = all.isEmpty() ? null : all.get(0);
            if (e != null) {
                setSelectedId(ctx, e.id);
            }
        }
        return e;
    }

    // ---------------------------------------------------------------- mutate

    /**
     * Records an already-imported folder as a game. The folder must live under the games root.
     *
     * @return the stored entry, or null when the folder produced nothing usable.
     */
    public static GameEntry register(Context ctx, String label, File dir, String exeRel) {
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        BuildFacts facts = BuildInspector.inspectDirectory(dir, null);

        GameEntry e = new GameEntry();
        e.id = dir.getName();
        e.label = label == null || label.trim().isEmpty() ? prettify(dir.getName()) : label.trim();
        e.dirPath = dir.getAbsolutePath();
        e.exeRel = exeRel != null && !exeRel.isEmpty()
                ? exeRel
                : (facts.exeRel != null ? facts.exeRel : "");
        e.unityVersion = facts.unityVersion;
        e.backend = facts.scriptingBackend();
        e.looksLikeUnity = facts.looksLikeUnity();
        e.fileCount = facts.fileCount;
        e.bytes = facts.totalBytes;
        e.addedAt = System.currentTimeMillis();

        List<GameEntry> all = list(ctx);
        all.removeIf(g -> g.id.equals(e.id));
        all.add(0, e);
        save(ctx, all);
        setSelectedId(ctx, e.id);
        LogSink.i("library", "registered '" + e.label + "' (" + e.exeRel + ") at " + e.dirPath);
        return e;
    }

    public static void remove(Context ctx, String id) {
        List<GameEntry> all = list(ctx);
        GameEntry doomed = null;
        for (GameEntry g : all) {
            if (g.id.equals(id)) {
                doomed = g;
            }
        }
        if (doomed != null) {
            all.remove(doomed);
            save(ctx, all);
            GameStore.deleteRecursive(doomed.dir());
            LogSink.i("library", "removed '" + doomed.label + "' and its " 
                    + BuildFacts.humanBytes(doomed.bytes) + " payload");
        }
        if (id.equals(selectedId(ctx))) {
            setSelectedId(ctx, all.isEmpty() ? "" : all.get(0).id);
        }
    }

    /** Adopts folders that were copied straight into games/ over MTP or adb. */
    public static int rescan(Context ctx) {
        List<GameEntry> all = list(ctx);
        File root = GameStore.gamesRoot(ctx);
        File[] children = root.listFiles();
        int adopted = 0;
        if (children == null) {
            return 0;
        }
        for (File dir : children) {
            if (!dir.isDirectory()) {
                continue;
            }
            boolean known = false;
            for (GameEntry g : all) {
                if (g.id.equals(dir.getName())) {
                    known = true;
                    break;
                }
            }
            if (known) {
                continue;
            }
            BuildFacts facts = BuildInspector.inspectDirectory(dir, null);
            if (facts.exeRel == null) {
                continue; // not a game folder
            }
            GameEntry e = new GameEntry();
            e.id = dir.getName();
            e.label = prettify(dir.getName());
            e.dirPath = dir.getAbsolutePath();
            e.exeRel = facts.exeRel;
            e.unityVersion = facts.unityVersion;
            e.backend = facts.scriptingBackend();
            e.looksLikeUnity = facts.looksLikeUnity();
            e.fileCount = facts.fileCount;
            e.bytes = facts.totalBytes;
            e.addedAt = System.currentTimeMillis();
            all.add(e);
            adopted++;
        }
        if (adopted > 0) {
            save(ctx, all);
            LogSink.i("library", "adopted " + adopted + " folder(s) found in games/");
        }
        return adopted;
    }

    // ---------------------------------------------------------------- helpers

    public static String slugify(String raw) {
        String s = raw == null ? "game" : raw.toLowerCase(Locale.US);
        s = s.replaceAll("\\.[a-z0-9]+$", "");          // drop extension
        s = s.replaceAll("[^a-z0-9]+", "-");
        s = s.replaceAll("(^-+|-+$)", "");
        if (s.isEmpty()) {
            s = "game";
        }
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    private static String prettify(String slug) {
        String s = slug.replace('-', ' ').replace('_', ' ').trim();
        StringBuilder sb = new StringBuilder();
        for (String word : s.split("\\s+")) {
            if (word.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.length() == 0 ? slug : sb.toString();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }
}
