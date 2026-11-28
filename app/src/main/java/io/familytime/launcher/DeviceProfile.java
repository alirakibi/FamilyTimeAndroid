package io.familytime.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.system.Os;
import android.system.OsConstants;

import java.util.Locale;

/**
 * Everything the launcher needs to know about the phone, gathered once and cached in-memory.
 * No permissions required: all of it comes from Build, ActivityManager and Os.sysconf.
 */
public final class DeviceProfile {

    public String manufacturer = "?";
    public String model = "?";
    public String socManufacturer = "?";
    public String socModel = "?";
    public String androidRelease = "?";
    public String abiList = "?";
    public String gpuRenderer = "unknown";
    public String gpuVendor = "unknown";
    public String glVersion = "unknown";
    public int sdkInt;
    public int cpuCores;
    public int ramMb;
    public int pageSizeKb;
    public int vulkanMajor;
    public int vulkanMinor;
    public boolean hasVulkan;
    /** Full GPU identity string, lower-cased, for the compatibility rules. */
    public String gpuKey = "";

    DeviceProfile() {
    }

    public static DeviceProfile collect(Context ctx) {
        DeviceProfile p = new DeviceProfile();
        p.manufacturer = Build.MANUFACTURER == null ? "?" : capitalize(Build.MANUFACTURER);
        p.model = Build.MODEL == null ? "?" : Build.MODEL;
        p.androidRelease = Build.VERSION.RELEASE == null ? "?" : Build.VERSION.RELEASE;
        p.sdkInt = Build.VERSION.SDK_INT;
        p.abiList = String.join(",", Build.SUPPORTED_ABIS);
        p.cpuCores = Runtime.getRuntime().availableProcessors();

        if (Build.VERSION.SDK_INT >= 31) {
            p.socManufacturer = safe(Build.SOC_MANUFACTURER);
            p.socModel = safe(Build.SOC_MODEL);
        }
        if ("?".equals(p.socModel) || p.socModel.isEmpty()) {
            p.socModel = safe(Build.HARDWARE);
        }

        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            p.ramMb = (int) (mi.totalMem / (1024L * 1024L));
        }

        try {
            long ps = Os.sysconf(OsConstants._SC_PAGESIZE);
            p.pageSizeKb = (int) (ps / 1024L);
        } catch (Throwable t) {
            p.pageSizeKb = 4;
        }

        GpuProbe.Info gpu = GpuProbe.probe();
        p.gpuRenderer = gpu.renderer;
        p.gpuVendor = gpu.vendor;
        p.glVersion = gpu.glVersion;
        p.gpuKey = (gpu.renderer + " " + gpu.vendor).toLowerCase(Locale.US);

        int[] vk = vulkanVersion(ctx);
        p.hasVulkan = vk != null;
        if (vk != null) {
            p.vulkanMajor = vk[0];
            p.vulkanMinor = vk[1];
        }
        return p;
    }

    /**
     * Reads android.hardware.vulkan.version, whose FeatureInfo.version packs
     * (major &lt;&lt; 22) | (minor &lt;&lt; 12) | patch.
     */
    private static int[] vulkanVersion(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            FeatureInfo[] features = pm.getSystemAvailableFeatures();
            if (features == null) {
                return null;
            }
            for (FeatureInfo fi : features) {
                if (fi != null && "android.hardware.vulkan.version".equals(fi.name)) {
                    int v = fi.version;
                    int major = (v >> 22) & 0x3ff;
                    int minor = (v >> 12) & 0x3ff;
                    return new int[]{major, minor};
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public boolean isArm64() {
        // Prefer the recorded ABI list: it is filled from Build.SUPPORTED_ABIS on device and can
        // be set explicitly elsewhere (JVM verification, log replay), where the framework static
        // is unavailable.
        String abis = abiList;
        if (abis == null || abis.isEmpty() || "?".equals(abis)) {
            String[] supported = Build.SUPPORTED_ABIS;
            if (supported == null) {
                return false;
            }
            abis = String.join(",", supported);
        }
        for (String abi : abis.split(",")) {
            if ("arm64-v8a".equals(abi.trim())) {
                return true;
            }
        }
        return false;
    }

    public String vulkanString() {
        if (!hasVulkan) {
            return "none";
        }
        return vulkanMajor + "." + vulkanMinor;
    }

    public String glesString() {
        return glVersion;
    }

    private static String safe(String s) {
        return s == null ? "?" : s;
    }

    private static String capitalize(String s) {
        if (s.isEmpty()) {
            return s;
        }
        return s.substring(0, 1).toUpperCase(Locale.US) + s.substring(1);
    }
}
