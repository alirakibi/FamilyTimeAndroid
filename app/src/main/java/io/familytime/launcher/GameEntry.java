package io.familytime.launcher;

import org.json.JSONObject;

import java.io.File;

/**
 * One Windows game the user added. Nothing about it is baked into the APK: the folder, the
 * executable and every inspected property come from the user's own files at runtime.
 */
public final class GameEntry {

    /** Folder name under the games root; also the stable id used for per-game settings. */
    public String id = "";
    /** Display name, from the folder name or the picked file. */
    public String label = "";
    /** Absolute path of the game folder. */
    public String dirPath = "";
    /** Executable path relative to {@link #dirPath} (forward slashes). Empty when none was found. */
    public String exeRel = "";

    // Snapshot of the last inspection, cached so the hub can render without re-walking the tree.
    public String unityVersion;
    public String backend = "unknown";
    public boolean looksLikeUnity;
    public int fileCount;
    public long bytes;
    public long addedAt;

    public File dir() {
        return new File(dirPath);
    }

    public File exe() {
        return exeRel == null || exeRel.isEmpty() ? null : new File(dirPath, exeRel);
    }

    public String exeName() {
        if (exeRel == null || exeRel.isEmpty()) {
            return "";
        }
        int i = exeRel.lastIndexOf('/');
        return i < 0 ? exeRel : exeRel.substring(i + 1);
    }

    public boolean hasExe() {
        File e = exe();
        return e != null && e.isFile();
    }

    /** True when the executable sits next to a sibling "_Data" folder (Unity player layout). */
    public boolean hasDataFolder() {
        File exe = exe();
        if (exe == null) {
            return false;
        }
        String base = exe.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        return new File(exe.getParentFile(), base + "_Data").isDirectory();
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("label", label);
            o.put("dir", dirPath);
            o.put("exe", exeRel);
            o.put("unity", unityVersion == null ? JSONObject.NULL : unityVersion);
            o.put("backend", backend);
            o.put("unityLayout", looksLikeUnity);
            o.put("files", fileCount);
            o.put("bytes", bytes);
            o.put("added", addedAt);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static GameEntry fromJson(JSONObject o) {
        if (o == null) {
            return null;
        }
        GameEntry e = new GameEntry();
        e.id = o.optString("id", "");
        e.label = o.optString("label", e.id);
        e.dirPath = o.optString("dir", "");
        e.exeRel = o.optString("exe", "");
        e.unityVersion = o.isNull("unity") ? null : o.optString("unity", null);
        e.backend = o.optString("backend", "unknown");
        e.looksLikeUnity = o.optBoolean("unityLayout", false);
        e.fileCount = o.optInt("files", 0);
        e.bytes = o.optLong("bytes", 0);
        e.addedAt = o.optLong("added", 0);
        if (e.id.isEmpty() || e.dirPath.isEmpty()) {
            return null;
        }
        return e;
    }
}
