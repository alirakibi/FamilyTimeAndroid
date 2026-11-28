package io.familytime.launcher;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies user-picked content out of the Storage Access Framework into the launcher's own tree.
 *
 * SAF hands out document ids, not POSIX paths, and Wine needs a real path, so a copy is required.
 * Two entry points: a whole folder tree (the normal route for a game) and a single file (when the
 * user picks just an .exe).
 */
public final class SafImport {

    public interface Progress {
        void onProgress(long bytes, int files, String name);
    }

    private static final int MAX_DEPTH = 12;
    private static final int MAX_FILES = 200_000;
    private static final long MAX_BYTES = 32L * 1024 * 1024 * 1024;

    private static final class Counter {
        long bytes;
        int files;
    }

    private SafImport() {
    }

    /** Copies an entire tree into {@code dest}. Returns the number of files written. */
    public static int copyTree(Context ctx, Uri treeUri, File dest, Progress p) throws IOException {
        if (!dest.exists() && !dest.mkdirs()) {
            throw new IOException("Cannot create " + dest.getAbsolutePath());
        }
        String rootId;
        try {
            rootId = DocumentsContract.getTreeDocumentId(treeUri);
        } catch (Exception e) {
            throw new IOException("Not a folder URI — pick the game folder again.", e);
        }
        Counter cnt = new Counter();
        copyDir(ctx, treeUri, rootId, dest, p, 0, cnt);
        if (cnt.files == 0) {
            throw new IOException("The selected folder is empty or could not be read.");
        }
        return cnt.files;
    }

    private static void copyDir(Context ctx, Uri tree, String docId, File dest, Progress p,
                                int depth, Counter cnt) throws IOException {
        if (depth > MAX_DEPTH) {
            return;
        }
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor c = ctx.getContentResolver().query(children, cols, null, null, null)) {
            if (c == null) {
                return;
            }
            while (c.moveToNext()) {
                String childId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (name == null || name.startsWith(".")) {
                    continue;
                }
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    File sub = new File(dest, name);
                    if (!sub.exists() && !sub.mkdirs()) {
                        continue;
                    }
                    copyDir(ctx, tree, childId, sub, p, depth + 1, cnt);
                } else {
                    if (cnt.files >= MAX_FILES) {
                        throw new IOException("Folder has more than " + MAX_FILES + " files.");
                    }
                    File out = new File(dest, name);
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(tree, childId);
                    copyStream(ctx, docUri, out, p, cnt);
                }
            }
        }
    }

    /** Copies a single document into {@code destDir} keeping its display name. */
    public static File copyFile(Context ctx, Uri uri, String displayName, File destDir,
                                Progress p) throws IOException {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new IOException("Cannot create " + destDir.getAbsolutePath());
        }
        String name = displayName == null || displayName.isEmpty() ? "game.exe" : displayName;
        File out = new File(destDir, name.replace('/', '_'));
        Counter cnt = new Counter();
        copyStream(ctx, uri, out, p, cnt);
        return out;
    }

    private static void copyStream(Context ctx, Uri uri, File out, Progress p, Counter cnt)
            throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("Cannot read " + uri);
            }
            try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    cnt.bytes += n;
                    if (cnt.bytes > MAX_BYTES) {
                        throw new IOException("Selection exceeds the 32 GB safety cap.");
                    }
                }
            }
        }
        cnt.files++;
        if (p != null) {
            p.onProgress(cnt.bytes, cnt.files, out.getName());
        }
    }
}
