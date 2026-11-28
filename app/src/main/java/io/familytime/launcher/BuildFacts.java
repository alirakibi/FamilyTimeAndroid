package io.familytime.launcher;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Facts gathered from a game folder. Everything here is derived from the user's files at runtime —
 * no game name, executable name or engine version is assumed anywhere.
 */
public final class BuildFacts {

    public String source = "none";        // "directory" | "zip"
    public File root;                     // null when scanned from a zip
    public String exeRel;                 // executable path relative to the root, forward slashes
    public String exeName;                // basename of exeRel
    public String dataDirName;            // e.g. "<Exe>_Data"
    public String unityVersion;
    public int fileCount;
    public long totalBytes;

    public boolean hasExe;
    public boolean hasUnityPlayer;
    public boolean hasMonoBleedingEdge;
    public boolean hasIl2Cpp;
    public boolean hasCrashHandler;
    public boolean hasDx11Folder;
    public boolean hasDx12Folder;
    public boolean computeHint;
    public String computeEvidence;

    /** Every candidate executable seen, relative path -> size. */
    public final LinkedHashMap<String, Long> exes = new LinkedHashMap<>();
    /** Every directory seen (relative, trailing slash), used to match "<Exe>_Data". */
    public final java.util.HashSet<String> dirs = new java.util.HashSet<>();
    public final List<String> notes = new ArrayList<>();

    public boolean looksLikeUnity() {
        return hasUnityPlayer && dataDirName != null;
    }

    public String scriptingBackend() {
        if (hasIl2Cpp) {
            return "IL2CPP (AOT, harder to mod)";
        }
        if (hasMonoBleedingEdge) {
            return "Mono (JIT, BepInEx-moddable)";
        }
        return "unknown";
    }

    public String headline() {
        if (exeRel == null) {
            return "No executable found";
        }
        StringBuilder sb = new StringBuilder(exeName == null ? exeRel : exeName);
        if (looksLikeUnity()) {
            sb.append("  ·  Unity");
            if (unityVersion != null) {
                sb.append(' ').append(unityVersion);
            }
        } else if (hasUnityPlayer) {
            sb.append("  ·  Unity player, data folder not found");
        } else {
            sb.append("  ·  native Windows executable");
        }
        return sb.toString();
    }

    public List<String> toLines() {
        List<String> out = new ArrayList<>();
        out.add("Source: " + source + (root == null ? "" : " (" + root.getAbsolutePath() + ")"));
        out.add("Executable: " + (exeRel == null ? "—" : exeRel));
        out.add("Data folder: " + (dataDirName == null ? "—" : dataDirName));
        out.add("Engine: " + (looksLikeUnity()
                ? "Unity " + (unityVersion == null ? "(version unknown)" : unityVersion)
                : (hasUnityPlayer ? "Unity player (incomplete)" : "non-Unity")));
        out.add("Scripting: " + scriptingBackend());
        out.add("UnityPlayer.dll: " + yesNo(hasUnityPlayer)
                + "  ·  MonoBleedingEdge: " + yesNo(hasMonoBleedingEdge)
                + "  ·  GameAssembly.dll: " + yesNo(hasIl2Cpp));
        out.add("API builds present: " + (hasDx11Folder ? "DX11 " : "") + (hasDx12Folder ? "DX12" : "")
                + ((!hasDx11Folder && !hasDx12Folder) ? "single build (no DX split folders)" : ""));
        out.add("Files: " + fileCount + "  ·  payload: " + humanBytes(totalBytes));
        if (exes.size() > 1) {
            out.add("Other executables: " + (exes.size() - 1));
        }
        if (computeHint) {
            out.add("GPU compute: likely required — " + computeEvidence);
        }
        for (String n : notes) {
            out.add("Note: " + n);
        }
        return out;
    }

    public static String humanBytes(long b) {
        if (b <= 0) {
            return "0 B";
        }
        String[] units = {"B", "KB", "MB", "GB"};
        int u = 0;
        double v = b;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        if (u == 0) {
            return b + " B";
        }
        return String.format(java.util.Locale.US, "%.1f %s", v, units[u]);
    }

    private static String yesNo(boolean b) {
        return b ? "yes" : "no";
    }
}
