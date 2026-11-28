package io.familytime.launcher;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Describes the (external) emulation binaries that must ride inside the APK as lib*.so.
 *
 * Why lib*.so: everything under getFilesDir()/getExternalFilesDir() is app-writable, and since
 * API 29 a targetSdk>=29 app may not execve() files it can write (W^X). The only exec-permitted,
 * package-controlled location is nativeLibraryDir, populated from jniLibs at install time.
 */
public final class RuntimePack {

    /** Entry points the launcher execs. Everything else is loaded by these. */
    public static final String[] REQUIRED = {
            "libproot.so",
            "libbox64.so",
            "libwine.so"
    };

    /** Nice-to-have; absence is reported but does not block the launch button. */
    public static final String[] OPTIONAL = {
            "libwineserver.so",
            "libwinepreloader.so"
    };

    public final List<String> found = new ArrayList<>();
    public final List<String> missing = new ArrayList<>();
    public final List<String> optionalMissing = new ArrayList<>();
    public boolean bundled;
    public String nativeLibraryDir = "(unknown)";

    private RuntimePack() {
    }

    /** Helper for tests and for "nothing installed" states. */
    static RuntimePack empty() {
        RuntimePack p = new RuntimePack();
        p.missing.addAll(Arrays.asList(REQUIRED));
        return p;
    }

    public static RuntimePack inspect(Context ctx) {
        RuntimePack p = new RuntimePack();
        String dirPath = ctx.getApplicationInfo().nativeLibraryDir;
        p.nativeLibraryDir = dirPath == null ? "(null)" : dirPath;
        File dir = dirPath == null ? null : new File(dirPath);
        if (dir == null || !dir.isDirectory()) {
            p.missing.addAll(Arrays.asList(REQUIRED));
            return p;
        }
        for (String name : REQUIRED) {
            File f = new File(dir, name);
            if (f.isFile()) {
                p.found.add(name);
            } else {
                p.missing.add(name);
            }
        }
        for (String name : OPTIONAL) {
            if (!new File(dir, name).isFile()) {
                p.optionalMissing.add(name);
            }
        }
        p.bundled = p.missing.isEmpty();
        return p;
    }

    public File dir(Context ctx) {
        String d = ctx.getApplicationInfo().nativeLibraryDir;
        return d == null ? null : new File(d);
    }

    public File binary(Context ctx, String libName) {
        File d = dir(ctx);
        return d == null ? null : new File(d, libName);
    }

    public String summary() {
        if (bundled) {
            return "bundled · " + found.size() + " entry points";
        }
        if (found.isEmpty()) {
            return "not bundled (shell-only APK)";
        }
        return "incomplete · missing " + String.join(", ", missing);
    }
}
