package io.familytime.launcher;

import android.content.Context;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Static inspection of an arbitrary Windows game folder or archive.
 *
 * Game-agnostic: no executable name is expected. The launcher picks a plausible entry point from
 * whatever the user supplied, preferring a Unity-style "<Exe>" + "<Exe>_Data" pairing and falling
 * back to the largest non-installer executable.
 */
public final class BuildInspector {

    public interface Progress {
        void onProgress(String message);
    }

    private static final int MAX_VERSION_SNIFF = 8 * 1024 * 1024;
    private static final long MAX_TOKEN_SCAN_BYTES = 24L * 1024 * 1024;

    /** Matches both 2021.3.18f1 and 6000.0.32f1 style versions. */
    private static final Pattern UNITY_VERSION =
            Pattern.compile("(\\d{4,5}\\.\\d+\\.\\d+[abfp]\\d+)");

    /** Files that are never the game: installers, redistributables, crash handlers. */
    private static final String[] EXE_DENY = {
            "unins", "uninst", "setup", "install", "vcredist", "vc_redist", "dxsetup",
            "dxwebsetup", "crashhandler", "unitycrashhandler", "eossdk", "launcher_installer",
            "updater", "reporthelper", "createdump"
    };

    private BuildInspector() {
    }

    // ---------------------------------------------------------------- directory

    public static BuildFacts inspectDirectory(File root, Progress p) {
        BuildFacts f = new BuildFacts();
        f.source = "directory";
        f.root = root;
        if (root == null || !root.isDirectory()) {
            f.notes.add("Path is not a directory.");
            return f;
        }
        List<File> assets = new ArrayList<>();
        walk(root, root, f, assets, 0);
        finish(f, assets, p);
        return f;
    }

    private static void walk(File root, File dir, BuildFacts f, List<File> assets, int depth) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File c : children) {
            String rel = relativize(root, c);
            if (c.isDirectory()) {
                f.fileCount++;
                acceptPath(rel + "/", 0, f);
                if (depth < 5) {
                    walk(root, c, f, assets, depth + 1);
                }
            } else {
                f.fileCount++;
                long len = c.length();
                f.totalBytes += len;
                if (acceptPath(rel, len, f)) {
                    assets.add(c);
                }
            }
        }
    }

    // ---------------------------------------------------------------- zip

    public static BuildFacts inspectZip(Context ctx, Uri uri, Progress p) throws IOException {
        BuildFacts f = new BuildFacts();
        f.source = "zip";

        String sniffedVersion = null;
        List<String> assetNames = new ArrayList<>();

        try (InputStream raw = ctx.getContentResolver().openInputStream(uri)) {
            if (raw == null) {
                throw new IOException("Could not open the selected archive.");
            }
            ZipInputStream zin = new ZipInputStream(new BufferedInputStream(raw, 1 << 16));
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("__MACOSX/")) {
                    continue;
                }
                f.fileCount++;
                if (!e.isDirectory()) {
                    long size = Math.max(e.getSize(), 0);
                    f.totalBytes += size;
                }
                boolean asset = acceptPath(name, Math.max(e.getSize(), 0), f);

                String lower = name.toLowerCase(Locale.US);
                if (lower.endsWith("globalgamemanagers") || lower.endsWith("boot.config")) {
                    byte[] data = readCapped(zin, MAX_VERSION_SNIFF);
                    if (sniffedVersion == null) {
                        sniffedVersion = findUnityVersion(data);
                    }
                } else if (asset && assetNames.size() < 3
                        && (lower.endsWith(".assets") || lower.endsWith(".unity3d")
                        || lower.endsWith(".bundle"))) {
                    assetNames.add(name);
                }
            }
        }

        if (sniffedVersion != null) {
            f.unityVersion = sniffedVersion;
        }
        if (!assetNames.isEmpty()) {
            f.computeHint = true;
            f.computeEvidence = "asset bundles present (" + assetNames.get(0)
                    + ") — compute usage not verifiable before extraction";
        }
        finish(f, new ArrayList<>(), p);
        return f;
    }

    // ---------------------------------------------------------------- shared

    private static void finish(BuildFacts f, List<File> assets, Progress p) {
        chooseExecutable(f);

        if (f.hasDx11Folder && f.hasDx12Folder) {
            f.notes.add("Both DX11 and DX12 builds present — the DX11 one is the realistic path.");
        } else if (f.hasDx12Folder && !f.hasDx11Folder) {
            f.notes.add("Only a DX12 build was found: no D3D11 fallback for the translation layer.");
        }
        if (f.hasIl2Cpp) {
            f.notes.add("IL2CPP backend: Mono-targeting mod loaders will not attach.");
        }
        if (f.exeRel != null && f.dataDirName == null && f.hasUnityPlayer) {
            f.notes.add("UnityPlayer.dll is present but the matching <Exe>_Data folder is not, so "
                    + "the executable cannot start on its own.");
        }
        if (assets.isEmpty()) {
            return;
        }
        if (p != null) {
            p.onProgress("Scanning asset payloads for compute-shader usage…");
        }
        long budget = MAX_TOKEN_SCAN_BYTES;
        for (File a : assets) {
            if (budget <= 0) {
                break;
            }
            long limit = Math.min(budget, MAX_TOKEN_SCAN_BYTES / 3);
            ScanHit hit = scanForTokens(a, limit);
            budget -= limit;
            if (hit != null) {
                f.computeHint = true;
                f.computeEvidence = hit.token + " found in " + a.getName();
                break;
            }
        }
    }

    /**
     * Picks the entry point the user most likely means:
     *  1. an executable that has a sibling "<name>_Data" directory (Unity player layout),
     *  2. otherwise the largest executable that is not an installer/redistributable.
     */
    private static void chooseExecutable(BuildFacts f) {
        String best = null;
        long bestScore = Long.MIN_VALUE;
        for (Map.Entry<String, Long> e : f.exes.entrySet()) {
            String rel = e.getKey();
            long size = e.getValue() == null ? 0 : e.getValue();
            String name = rel.substring(rel.lastIndexOf('/') + 1).toLowerCase(Locale.US);
            if (isDenied(name)) {
                continue;
            }
            String base = name;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
            String parent = rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/') + 1) : "";
            boolean unityPair = f.dirs.contains(parent + base + "_data/");
            // Unity pairing dominates; size breaks ties (the player stub dwarfs helpers).
            long score = (unityPair ? 1_000_000_000_000L : 0) + size;
            if (score > bestScore) {
                bestScore = score;
                best = rel;
            }
        }
        if (best != null) {
            f.exeRel = best;
            f.exeName = best.substring(best.lastIndexOf('/') + 1);
            f.hasExe = true;
            String base = f.exeName;
            int dot = base.lastIndexOf('.');
            if (dot > 0) {
                base = base.substring(0, dot);
            }
            String parent = best.contains("/") ? best.substring(0, best.lastIndexOf('/') + 1) : "";
            if (f.dirs.contains(parent + base.toLowerCase(Locale.US) + "_data/")
                    || f.dirs.contains(parent + base + "_Data/")) {
                f.dataDirName = base + "_Data";
            }
        }
    }

    private static boolean isDenied(String lowerName) {
        for (String bad : EXE_DENY) {
            if (lowerName.contains(bad)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true when the file looks like an asset payload worth deeper inspection.
     */
    private static boolean acceptPath(String rawPath, long size, BuildFacts f) {
        String path = rawPath.replace('\\', '/');
        String lower = path.toLowerCase(Locale.US);

        if (lower.endsWith("/")) {
            f.dirs.add(lower);
            if (lower.contains("monobleedingedge/")) {
                f.hasMonoBleedingEdge = true;
            }
            if (lower.startsWith("dx11/") || lower.contains("/dx11/")) {
                f.hasDx11Folder = true;
            }
            if (lower.startsWith("dx12/") || lower.contains("/dx12/")) {
                f.hasDx12Folder = true;
            }
        } else if (lower.endsWith(".exe")) {
            f.exes.put(path, size);
        } else if (lower.endsWith("unityplayer.dll")) {
            f.hasUnityPlayer = true;
        } else if (lower.endsWith("gameassembly.dll")) {
            f.hasIl2Cpp = true;
        } else if (lower.contains("unitycrashhandler")) {
            f.hasCrashHandler = true;
        } else if (lower.contains("monobleedingedge/")) {
            f.hasMonoBleedingEdge = true;
        }

        boolean asset = lower.endsWith(".assets")
                || lower.endsWith(".unity3d")
                || lower.endsWith(".bundle")
                || lower.endsWith(".ress")
                || lower.endsWith(".resource");
        return asset;
    }

    private static final class ScanHit {
        final String token;

        ScanHit(String token) {
            this.token = token;
        }
    }

    private static ScanHit scanForTokens(File file, long limit) {
        String[] tokens = {"ComputeShader", "B10G11R11", "UnityComputeShader"};
        byte[][] needles = new byte[tokens.length][];
        for (int i = 0; i < tokens.length; i++) {
            needles[i] = tokens[i].getBytes(StandardCharsets.US_ASCII);
        }
        try (InputStream in = new FileInputStream(file)) {
            BufferedInputStream bin = new BufferedInputStream(in, 1 << 16);
            byte[] buf = new byte[1 << 16];
            long read = 0;
            int keep = 32;
            byte[] carry = new byte[0];
            while (read < limit) {
                int n = bin.read(buf);
                if (n <= 0) {
                    break;
                }
                read += n;
                byte[] hay = new byte[carry.length + n];
                System.arraycopy(carry, 0, hay, 0, carry.length);
                System.arraycopy(buf, 0, hay, carry.length, n);
                for (int i = 0; i < needles.length; i++) {
                    if (indexOf(hay, needles[i]) >= 0) {
                        return new ScanHit(tokens[i]);
                    }
                }
                int carryLen = Math.min(keep, hay.length);
                carry = new byte[carryLen];
                System.arraycopy(hay, hay.length - carryLen, carry, 0, carryLen);
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static byte[] readCapped(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(max, 1 << 16));
        byte[] buf = new byte[1 << 15];
        int total = 0;
        while (total < max) {
            int n = in.read(buf, 0, Math.min(buf.length, max - total));
            if (n <= 0) {
                break;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }

    static String findUnityVersion(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        String ascii = new String(data, StandardCharsets.ISO_8859_1);
        Matcher m = UNITY_VERSION.matcher(ascii);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        return last;
    }

    private static String relativize(File root, File f) {
        String r = root.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (p.startsWith(r)) {
            p = p.substring(r.length());
            if (p.startsWith("/")) {
                p = p.substring(1);
            }
        }
        return p.replace('\\', '/');
    }
}
