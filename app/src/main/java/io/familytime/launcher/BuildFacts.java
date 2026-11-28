package io.familytime.launcher;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Result of inspecting a PC game folder (or zip) for the facts the launcher cares about. */
public final class BuildFacts {

    public String source = "none";        // "directory" | "zip" | "none"
    public File root;                     // null when scanned from a zip
    public String exeName;                // best candidate executable
    public String dataDirName;            // e.g. "FamilyTime_Data"
    public String productDirectory;       // e.g. the top-level folder inside a zip
    public String unityVersion;           // e.g. "6000.0.32f1" or null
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
    public final List<String> largeAssets = new ArrayList<>();
    public final List<String> notes = new ArrayList<>();

    public boolean looksLikeUnity() {
        return hasUnityPlayer && dataDirName != null;
    }

    public boolean scriptingBackendMono() {
        return hasMonoBleedingEdge && !hasIl2Cpp;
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

    /** One-line headline used in the UI / reports. */
    public String headline() {
        if (!hasExe && !looksLikeUnity()) {
            return "No Windows game detected";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(exeName == null ? "(no .exe yet)" : exeName);
        if (looksLikeUnity()) {
            sb.append("  ·  Unity");
            if (unityVersion != null) {
                sb.append(' ').append(unityVersion);
            }
        } else {
            sb.append("  ·  not a recognised Unity layout");
        }
        return sb.toString();
    }

    public List<String> toLines() {
        List<String> out = new ArrayList<>();
        out.add("Source: " + source + (root == null ? "" : " (" + root.getAbsolutePath() + ")"));
        out.add("Executable: " + (exeName == null ? "—" : exeName));
        out.add("Data folder: " + (dataDirName == null ? "—" : dataDirName));
        out.add("Unity: " + (unityVersion == null ? "not detected" : unityVersion)
                + "  ·  backend: " + scriptingBackend());
        out.add("UnityPlayer.dll: " + yesNo(hasUnityPlayer)
                + "  ·  MonoBleedingEdge: " + yesNo(hasMonoBleedingEdge)
                + "  ·  GameAssembly.dll: " + yesNo(hasIl2Cpp));
        out.add("API builds present: " + (hasDx11Folder ? "DX11 " : "") + (hasDx12Folder ? "DX12" : "")
                + ((!hasDx11Folder && !hasDx12Folder) ? "single build (no DX split folders)" : ""));
        out.add("Files: " + fileCount + "  ·  payload: " + humanBytes(totalBytes));
        if (computeHint) {
            out.add("GPU compute: likely required — " + computeEvidence);
        }
        for (String n : notes) {
            out.add("Note: " + n);
        }
        return out;
    }

    static String humanBytes(long b) {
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
        return String.format(java.util.Locale.US, "%.1f %s", v, units[u]);
    }

    private static String yesNo(boolean b) {
        return b ? "yes" : "no";
    }
}
