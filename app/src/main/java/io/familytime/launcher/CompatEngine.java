package io.familytime.launcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rule-based pre-flight engine, evaluated per selected game.
 *
 * It answers one question honestly: on *this* phone, with *this* payload, is a Wine+Box64 launch
 * plausible — and if not, exactly which requirement fails. The device rules encode what is
 * generally true of the Android x86-on-ARM stack; the build rules only use what was observed in
 * the user's own files.
 */
public final class CompatEngine {

    public enum Level {OK, INFO, WARN, BLOCK}

    public static final class Check {
        public final Level level;
        public final String title;
        public final String detail;

        Check(Level level, String title, String detail) {
            this.level = level;
            this.title = title;
            this.detail = detail;
        }
    }

    public static final class Report {
        public final List<Check> checks = new ArrayList<>();
        public Level overall = Level.OK;
        /** "DXVK_D3D11", "VKD3D_D3D12" or "UNSUPPORTED". */
        public String recommendedMode = "DXVK_D3D11";
        public boolean launchPermitted;

        public String headline() {
            switch (overall) {
                case BLOCK:
                    return "Not runnable on this device";
                case WARN:
                    return "Runnable, with serious caveats";
                case INFO:
                    return "Plausible — verify at runtime";
                default:
                    return "Requirements look satisfied";
            }
        }

        public int count(Level l) {
            int n = 0;
            for (Check c : checks) {
                if (c.level == l) {
                    n++;
                }
            }
            return n;
        }
    }

    private static final Pattern GLES_VERSION =
            Pattern.compile("OpenGL ES (\\d+)\\.(\\d+)", Pattern.CASE_INSENSITIVE);

    private CompatEngine() {
    }

    public static Report evaluate(DeviceProfile d, BuildFacts f, RuntimePack pack) {
        Report r = new Report();
        if (d != null) {
            deviceRules(d, r);
        }
        if (f != null) {
            buildRules(f, r);
        } else {
            r.checks.add(new Check(Level.WARN, "No game selected",
                    "Add a game folder or an .exe from the hub to get a payload-specific verdict."));
        }
        if (pack != null) {
            packRules(pack, r);
        }

        Level overall = Level.OK;
        for (Check c : r.checks) {
            if (c.level.ordinal() > overall.ordinal()) {
                overall = c.level;
            }
        }
        r.overall = overall;
        r.recommendedMode = chooseMode(f, r);
        r.launchPermitted = overall != Level.BLOCK;
        Collections.sort(r.checks, (a, b) -> Integer.compare(b.level.ordinal(), a.level.ordinal()));
        return r;
    }

    // ---------------------------------------------------------------- device

    private static void deviceRules(DeviceProfile d, Report r) {
        if (!d.isArm64()) {
            r.checks.add(new Check(Level.BLOCK, "Not an ARM64 device",
                    "Supported ABIs are " + d.abiList + ". This launcher only ships arm64-v8a "
                            + "emulation binaries."));
        } else {
            r.checks.add(new Check(Level.OK, "ARM64 device",
                    "Supported ABIs: " + d.abiList + "."));
        }

        String gpu = d.gpuKey == null ? "" : d.gpuKey;
        boolean mali = gpu.contains("mali") || gpu.contains("immortalis");
        boolean adreno = gpu.contains("adreno");
        boolean powervr = gpu.contains("powervr");

        if (mali) {
            r.checks.add(new Check(Level.BLOCK, "Mali GPU: no DXVK/VKD3D driver path",
                    "Your GPU reports \"" + d.gpuRenderer + "\". The Android translation stack "
                            + "(DXVK for D3D11, VKD3D-Proton for D3D12) effectively requires the "
                            + "open-source Turnip Vulkan driver, which is Adreno-only. On Mali only "
                            + "the stock vendor drivers are available. Expect a black screen, "
                            + "missing geometry or an immediate shader/kernel failure."));
        } else if (adreno) {
            r.checks.add(new Check(Level.OK, "Adreno GPU",
                    "Detected \"" + d.gpuRenderer + "\". Turnip is available for Adreno, which is "
                            + "the only well-trodden path to DXVK on Android."));
        } else if (powervr) {
            r.checks.add(new Check(Level.BLOCK, "PowerVR GPU",
                    "Detected \"" + d.gpuRenderer + "\". No Turnip driver exists for PowerVR."));
        } else {
            r.checks.add(new Check(Level.WARN, "Unrecognised GPU",
                    "GPU string \"" + d.gpuRenderer + "\" did not match a known vendor rule; treat "
                            + "driver support as unknown."));
        }

        if (!d.hasVulkan) {
            r.checks.add(new Check(Level.BLOCK, "No Vulkan",
                    "The device exposes no android.hardware.vulkan.version feature, so neither DXVK "
                            + "nor VKD3D can run."));
        } else if (d.vulkanMajor < 1 || (d.vulkanMajor == 1 && d.vulkanMinor < 3)) {
            r.checks.add(new Check(Level.WARN, "Vulkan " + d.vulkanString() + " (DXVK prefers 1.3)",
                    "DXVK 2.x targets Vulkan 1.3. On 1.1/1.2 many features fall back to slower or "
                            + "broken paths; VKD3D-Proton (D3D12) is essentially out."));
        } else {
            r.checks.add(new Check(Level.OK, "Vulkan " + d.vulkanString(), "Meets the 1.3 baseline."));
        }

        int[] gles = parseGles(d.glVersion);
        if (gles == null) {
            r.checks.add(new Check(Level.WARN, "GLES version unknown",
                    "Could not parse \"" + d.glVersion + "\"."));
        } else if (gles[0] < 3 || (gles[0] == 3 && gles[1] < 2)) {
            r.checks.add(new Check(Level.BLOCK, "GLES " + gles[0] + "." + gles[1] + " too old",
                    "WineD3D needs at least GLES 3.2 to translate a D3D11 renderer."));
        } else {
            r.checks.add(new Check(Level.OK, "GLES " + gles[0] + "." + gles[1],
                    "WineD3D-over-GLES is at least arithmetically possible."));
        }

        if (d.pageSizeKb >= 16) {
            r.checks.add(new Check(Level.WARN, d.pageSizeKb + " KB page size",
                    "Android 15+ can ship 16 KB page kernels. Wine, Box64 and proot must be built "
                            + "16 KB-aware or the loader dies before any window appears. Use "
                            + "runtime-pack binaries from 2025+ builds only."));
        } else {
            r.checks.add(new Check(Level.OK, "4 KB pages", "Legacy page size; widest binary support."));
        }

        if (d.ramMb < 4096) {
            r.checks.add(new Check(Level.BLOCK, "Only " + d.ramMb + " MB RAM",
                    "Emulation adds roughly 1.5–2x the game's own footprint on top of Android."));
        } else if (d.ramMb < 6144) {
            r.checks.add(new Check(Level.WARN, d.ramMb + " MB RAM is tight",
                    "A large game process plus Box64 translation caches plus the Android framework "
                            + "will thrash. Close everything else first."));
        } else {
            r.checks.add(new Check(Level.OK, d.ramMb + " MB RAM", "Enough headroom for the stack."));
        }

        r.checks.add(new Check(Level.INFO, "Device: " + d.manufacturer + " " + d.model
                + " · Android " + d.androidRelease + " (API " + d.sdkInt + ")",
                d.cpuCores + " cores · " + d.pageSizeKb + " KB pages · " + d.ramMb + " MB RAM · SoC "
                        + d.socModel.toLowerCase(Locale.US)));
    }

    // ---------------------------------------------------------------- build

    private static void buildRules(BuildFacts f, Report r) {
        if (f.exeRel == null) {
            r.checks.add(new Check(Level.BLOCK, "No executable in the selected folder",
                    "Add a folder that contains a Windows .exe, or add the .exe directly."));
            return;
        }

        r.checks.add(new Check(Level.OK, "Executable: " + f.exeRel,
                BuildFacts.humanBytes(f.totalBytes) + " payload · " + f.fileCount + " files."));

        if (f.looksLikeUnity()) {
            r.checks.add(new Check(Level.OK, "Unity player layout",
                    (f.dataDirName == null ? "<Exe>_Data" : f.dataDirName)
                            + (f.unityVersion == null ? "" : " · Unity " + f.unityVersion)));
        } else if (f.hasUnityPlayer) {
            r.checks.add(new Check(Level.WARN, "Incomplete Unity layout",
                    "UnityPlayer.dll is present but the matching <Exe>_Data folder is not. The "
                            + "executable will start and immediately fail. Add the whole game "
                            + "folder instead of the .exe alone."));
        } else {
            r.checks.add(new Check(Level.INFO, "Native Windows executable",
                    "Not a Unity player, so launcher-side Unity switches are skipped. Generic "
                            + "Win32 titles work through the same Wine/Box64 path."));
        }

        if (f.hasIl2Cpp) {
            r.checks.add(new Check(Level.INFO, "IL2CPP build",
                    "No Mono assemblies to hook, so Mono-targeting mod loaders will not attach."));
        }
        if (f.hasDx12Folder && !f.hasDx11Folder) {
            // Warn, not block: chooseMode() then routes the launch through VKD3D-Proton. Blocking
            // here would make the VKD3D path unreachable and would refuse a DX12-only title even
            // on the Adreno/Turnip combination that can actually run it.
            r.checks.add(new Check(Level.WARN, "DX12-only payload",
                    "Only a Direct3D 12 build is present, so the launch will target VKD3D-Proton, "
                            + "which in practice needs Turnip (Adreno)."));
        }
        if (f.computeHint) {
            r.checks.add(new Check(Level.WARN, "Compute-shader dependent build",
                    (f.computeEvidence == null ? "GPU compute markers found in the payload."
                            : f.computeEvidence)
                            + " Translation layers that cannot supply compute kernels and R11G11B10 "
                            + "render targets will drop geometry or fail at load."));
        }
    }

    // ---------------------------------------------------------------- runtime pack

    private static void packRules(RuntimePack pack, Report r) {
        if (!pack.bundled) {
            r.checks.add(new Check(Level.WARN, "Emulation runtime not bundled",
                    "This APK is the launcher shell. Missing: " + String.join(", ", pack.missing)
                            + ". Nothing can be executed until a runtime pack is staged into "
                            + "runtime-pack/arm64-v8a/ and the APK is rebuilt — see "
                            + "docs/RUNTIME_PACK.md. The hub, the inspector and this verdict still "
                            + "work."));
        } else {
            r.checks.add(new Check(Level.OK, "Emulation runtime bundled",
                    pack.found.size() + " native runtime libraries in nativeLibraryDir."));
        }
    }

    private static String chooseMode(BuildFacts f, Report r) {
        if (r.overall == Level.BLOCK) {
            return "UNSUPPORTED";
        }
        if (f != null && f.hasDx12Folder && !f.hasDx11Folder) {
            return "VKD3D_D3D12";
        }
        return "DXVK_D3D11";
    }

    private static int[] parseGles(String s) {
        if (s == null) {
            return null;
        }
        Matcher m = GLES_VERSION.matcher(s);
        if (m.find()) {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        }
        return null;
    }
}
