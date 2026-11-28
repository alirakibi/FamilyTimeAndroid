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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Static inspection of an imported PC build. Works on an extracted directory (post-install) or
 * directly on a .zip stream (pre-install), so the user can be told whether a payload is worth
 * copying to the phone before spending 800 MB of storage on it.
 *
 * Deliberately heuristic: it reports what it found and how sure it is, and never pretends to be
 * a disassembler.
 */
public final class BuildInspector {

    public interface Progress {
        void onProgress(String message);
    }

    /** Runtime payload cap for one zip entry we are willing to read into memory for version sniffing. */
    private static final int MAX_VERSION_SNIFF = 8 * 1024 * 1024;
    /** Bound on how much asset data we stream through the compute-shader heuristic. */
    private static final long MAX_TOKEN_SCAN_BYTES = 24L * 1024 * 1024;

    private static final Pattern UNITY_VERSION =
            Pattern.compile("(\\d{4,5}\\.\\d+\\.\\d+[abfp]\\d+)");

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
        walk(root, root, f, assets, 0, p);
        finish(f, assets, p);
        return f;
    }

    private static void walk(File root, File dir, BuildFacts f, List<File> assets,
                             int depth, Progress p) {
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
                    walk(root, c, f, assets, depth + 1, p);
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
        List<String> tokensToScan = new ArrayList<>();

        try (InputStream raw = ctx.getContentResolver().openInputStream(uri)) {
            if (raw == null) {
                throw new IOException("Could not open the selected file.");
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
                    f.totalBytes += Math.max(e.getSize(), 0);
                }
                boolean asset = acceptPath(name, e.getSize(), f);

                // Read globalgamemanagers (and boot.config) so the zip path gets a real version too.
                String lower = name.toLowerCase(Locale.US);
                if (lower.endsWith("globalgamemanagers") || lower.endsWith("boot.config")) {
                    byte[] data = readCapped(zin, MAX_VERSION_SNIFF);
                    if (sniffedVersion == null) {
                        sniffedVersion = findUnityVersion(data);
                    }
                } else if (asset && tokensToScan.size() < 3
                        && (lower.endsWith(".assets") || lower.endsWith(".unity3d")
                        || lower.endsWith(".bundle"))) {
                    tokensToScan.add(name);
                }
            }
        }

        if (sniffedVersion != null) {
            f.unityVersion = sniffedVersion;
        }

        // Content heuristic cannot re-open entries after the stream is consumed; for zip payloads we
        // fall back to a name-based hint and say so.
        if (!tokensToScan.isEmpty()) {
            f.computeHint = true;
            f.computeEvidence = "asset bundles present (" + tokensToScan.get(0)
                    + ") — compute usage not verifiable from the zip; verify after install";
        }
        finish(f, new ArrayList<>(), p);
        return f;
    }

    // ---------------------------------------------------------------- shared

    private static void finish(BuildFacts f, List<File> assets, Progress p) {
        if (f.hasDx11Folder && f.hasDx12Folder) {
            f.notes.add("Both DX11 and DX12 builds are present — prefer the DX11 folder for "
                    + "DXVK, the DX12 folder only with VKD3D-Proton.");
        } else if (f.hasDx12Folder && !f.hasDx11Folder) {
            f.notes.add("Only a DX12 build was found: the emulation layer then has no DXVK fallback.");
        }
        if (f.hasIl2Cpp) {
            f.notes.add("IL2CPP backend: BepInEx 5 (Mono) plugins will not load.");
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
        if (!f.computeHint) {
            f.computeEvidence = null;
        }
    }

    /**
     * @return true when the file looks like an asset payload worth deeper inspection.
     */
    private static boolean acceptPath(String rawPath, long size, BuildFacts f) {
        String path = rawPath.replace('\\', '/');
        String lower = path.toLowerCase(Locale.US);

        if (lower.endsWith(".exe")) {
            f.hasExe = true;
            String name = path.substring(path.lastIndexOf('/') + 1);
            String nameLower = name.toLowerCase(Locale.US);
            if (f.exeName == null
                    || nameLower.contains("familytime")
                    || nameLower.contains("familitime")
                    || (!f.exeName.toLowerCase(Locale.US).contains("family")
                    && !nameLower.contains("unitycrash")
                    && !nameLower.contains("unity")) ) {
                if (!nameLower.contains("unitycrash")) {
                    f.exeName = name;
                }
            }
        } else if (lower.endsWith("unityplayer.dll")) {
            f.hasUnityPlayer = true;
        } else if (lower.endsWith("gameassembly.dll")) {
            f.hasIl2Cpp = true;
        } else if (lower.endsWith("unitycrashhandler64.exe")
                || lower.endsWith("unitycrashhandler32.exe")) {
            f.hasCrashHandler = true;
        } else if (lower.endsWith("monobleedingedge/") || lower.contains("monobleedingedge/")) {
            f.hasMonoBleedingEdge = true;
        } else if (lower.startsWith("dx11/") || lower.contains("/dx11/") || lower.equals("dx11/")) {
            f.hasDx11Folder = true;
        } else if (lower.startsWith("dx12/") || lower.contains("/dx12/") || lower.equals("dx12/")) {
            f.hasDx12Folder = true;
        }

        // <Product>_Data folder
        int dataIdx = lower.indexOf("_data/");
        if (dataIdx > 0 && f.dataDirName == null) {
            String prefix = path.substring(0, dataIdx);          // e.g. "sub/FamilyTime"
            int slash = prefix.lastIndexOf('/');
            f.dataDirName = (slash >= 0 ? prefix.substring(slash + 1) : prefix) + "_Data";
        }

        boolean asset = lower.endsWith(".assets")
                || lower.endsWith(".unity3d")
                || lower.endsWith(".bundle")
                || lower.endsWith(".ress")
                || lower.endsWith(".resource");
        if (asset && size > 0) {
            f.largeAssets.add(path);
        }
        return asset;
    }

    private static final class ScanHit {
        final String token;

        ScanHit(String token) {
            this.token = token;
        }
    }

    /**
     * Streams a file looking for ASCII markers that indicate GPU compute work or the specific
     * float render-target format the known Family Time build depends on.
     */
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

    /** Finds the Unity editor version string in a globalgamemanagers/boot.config blob. */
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
