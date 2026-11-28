package io.familytime.launcher;

import android.content.Context;
import android.net.Uri;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Zip extraction hardened for a hostile-ish input file:
 *  - rejects absolute paths, "..", and anything that escapes the destination (zip-slip)
 *  - caps entry count and total expanded bytes (zip-bomb guard)
 *  - strips a single wrapper directory so the game root lands directly in the destination
 */
public final class SafeZip {

    public interface Progress {
        void onProgress(long written, long totalEntries, String currentEntry);
    }

    private static final int MAX_ENTRIES = 200_000;
    private static final long MAX_TOTAL_BYTES = 16L * 1024 * 1024 * 1024; // 16 GB

    private SafeZip() {
    }

    public static int extract(Context ctx, Uri uri, File dest, Progress progress) throws IOException {
        if (!dest.exists() && !dest.mkdirs()) {
            throw new IOException("Cannot create " + dest.getAbsolutePath());
        }
        String destCanonical = dest.getCanonicalPath() + File.separator;

        // Pass 1: find the entry names so we can decide whether to strip a wrapper dir.
        List<String> names = new ArrayList<>();
        try (InputStream raw = open(ctx, uri)) {
            ZipInputStream zin = new ZipInputStream(new BufferedInputStream(raw, 1 << 16));
            ZipEntry e;
            int guard = 0;
            while ((e = zin.getNextEntry()) != null) {
                names.add(e.getName().replace('\\', '/'));
                if (++guard > MAX_ENTRIES) {
                    throw new IOException("Archive has too many entries.");
                }
            }
        }
        String wrapper = detectSingleWrapper(names);

        int written = 0;
        long total = 0;
        try (InputStream raw = open(ctx, uri)) {
            ZipInputStream zin = new ZipInputStream(new BufferedInputStream(raw, 1 << 16));
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("__MACOSX/")) {
                    continue;
                }
                if (wrapper != null) {
                    if (name.equals(wrapper) || name.startsWith(wrapper + "/")) {
                        name = name.length() > wrapper.length()
                                ? name.substring(wrapper.length() + 1) : "";
                    }
                }
                if (name.isEmpty()) {
                    continue;
                }
                File out = new File(dest, name);
                String outCanonical = out.getCanonicalPath();
                if (!outCanonical.startsWith(destCanonical)) {
                    throw new IOException("Blocked unsafe path: " + name);
                }
                if (e.isDirectory()) {
                    if (!out.isDirectory() && !out.mkdirs()) {
                        throw new IOException("Cannot create directory " + name);
                    }
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw new IOException("Cannot create " + parent.getAbsolutePath());
                }
                try (BufferedOutputStream bos =
                             new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
                    int n;
                    while ((n = zin.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        total += n;
                        if (total > MAX_TOTAL_BYTES) {
                            throw new IOException("Archive expands beyond the 16 GB safety cap.");
                        }
                    }
                }
                written++;
                if (progress != null && (written % 25 == 0)) {
                    progress.onProgress(total, written, name);
                }
            }
        }
        if (progress != null) {
            progress.onProgress(total, written, "done");
        }
        return written;
    }

    /**
     * If every entry lives under exactly one top-level directory, that directory is redundant
     * ("Family Time/Game/FamilyTime.exe" should become "Game/FamilyTime.exe").
     */
    private static String detectSingleWrapper(List<String> names) {
        String candidate = null;
        for (String n : names) {
            if (n.isEmpty() || n.startsWith("__MACOSX/")) {
                continue;
            }
            int slash = n.indexOf('/');
            if (slash <= 0) {
                return null; // a top-level file exists => no wrapper
            }
            String top = n.substring(0, slash);
            if (candidate == null) {
                candidate = top;
            } else if (!candidate.equals(top)) {
                return null;
            }
        }
        return candidate;
    }

    private static InputStream open(Context ctx, Uri uri) throws IOException {
        InputStream in = ctx.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("Cannot open " + uri);
        }
        return in;
    }
}
