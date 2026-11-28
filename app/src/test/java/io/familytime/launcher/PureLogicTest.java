package io.familytime.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/**
 * JVM verification of the layer's decision logic — the parts that decide <em>what</em> to launch and
 * <em>whether</em> it can launch. No Android framework calls are made here on purpose, so these
 * tests run on a plain JVM in CI without a device or emulator.
 */
public class PureLogicTest {

    // ---------------------------------------------------------------- BuildInspector

    @Test
    public void unityVersionPrefersTheLastMatch() {
        byte[] blob = ("hdr\0m_EditorVersion\0 2021.3.18f1 \0"
                + "\0m_EditorVersionWithRevision\0 6000.0.32f1 \0").getBytes();
        assertEquals("6000.0.32f1", BuildInspector.findUnityVersion(blob));
    }

    @Test
    public void unityVersionIsNullWhenAbsentOrEmpty() {
        assertNull(BuildInspector.findUnityVersion(null));
        assertNull(BuildInspector.findUnityVersion(new byte[0]));
        assertNull(BuildInspector.findUnityVersion("no version marker here".getBytes()));
    }

    @Test
    public void picksUnityPairedExecutableOverALargerInstaller() {
        BuildFacts f = new BuildFacts();
        f.exes.put("Game.exe", 500_000L);
        f.exes.put("unins000.exe", 9_000_000L);   // decoy: bigger, but an uninstaller
        f.dirs.add("game_data/");

        BuildInspector.chooseExecutable(f);

        assertEquals("Game.exe", f.exeRel);
        assertEquals("Game.exe", f.exeName);
        assertEquals("Game_Data", f.dataDirName);
        assertTrue(f.hasExe);
    }

    @Test
    public void picksLargestNonInstallerWhenThereIsNoUnityPair() {
        BuildFacts f = new BuildFacts();
        f.exes.put("tool.exe", 20_000L);
        f.exes.put("setup.exe", 5_000_000L);
        f.exes.put("game.exe", 2_000_000L);

        BuildInspector.chooseExecutable(f);

        assertEquals("game.exe", f.exeRel);
        assertNull(f.dataDirName);
    }

    @Test
    public void nestedExecutableKeepsItsRelativePath() {
        BuildFacts f = new BuildFacts();
        f.exes.put("bin/win64/Game.exe", 700_000L);
        f.dirs.add("bin/win64/game_data/");

        BuildInspector.chooseExecutable(f);

        assertEquals("bin/win64/Game.exe", f.exeRel);
        assertEquals("Game.exe", f.exeName);
        assertEquals("Game_Data", f.dataDirName);
    }

    @Test
    public void installerOnlyFolderHasNoEntryPoint() {
        BuildFacts f = new BuildFacts();
        f.exes.put("unins000.exe", 1000L);
        f.exes.put("vcredist_x64.exe", 2000L);

        BuildInspector.chooseExecutable(f);

        assertNull(f.exeRel);
        assertFalse(f.hasExe);
        assertEquals("No executable found", f.headline());
    }

    @Test
    public void humanBytesIsReadable() {
        assertEquals("0 B", BuildFacts.humanBytes(0));
        assertEquals("512 B", BuildFacts.humanBytes(512));
        assertEquals("1.0 KB", BuildFacts.humanBytes(1024));
        assertEquals("1.5 MB", BuildFacts.humanBytes(1024L * 1024L * 3 / 2));
    }

    // ---------------------------------------------------------------- LaunchProfile / Settings

    @Test
    public void splittingExtraArgumentsIgnoresWhitespace() {
        assertTrue(LaunchProfile.splitArgs(null).isEmpty());
        assertTrue(LaunchProfile.splitArgs("   ").isEmpty());
        assertEquals(Arrays.asList("-windowed", "-someflag"),
                LaunchProfile.splitArgs("  -windowed   -someflag "));
    }

    @Test
    public void autoModeFollowsThePayloadAndOverridesWin() {
        BuildFacts dx12Only = new BuildFacts();
        dx12Only.hasDx12Folder = true;
        BuildFacts both = new BuildFacts();
        both.hasDx11Folder = true;
        both.hasDx12Folder = true;

        LaunchSettings auto = new LaunchSettings();
        assertEquals(LaunchProfile.Mode.VKD3D_D3D12, auto.resolve(dx12Only));
        assertEquals(LaunchProfile.Mode.DXVK_D3D11, auto.resolve(both));
        assertEquals(LaunchProfile.Mode.DXVK_D3D11, auto.resolve(null));

        LaunchSettings forcedD3d12 = new LaunchSettings();
        forcedD3d12.mode = LaunchSettings.Mode.D3D12;
        assertEquals(LaunchProfile.Mode.VKD3D_D3D12, forcedD3d12.resolve(both));

        LaunchSettings forcedD3d11 = new LaunchSettings();
        forcedD3d11.mode = LaunchSettings.Mode.D3D11;
        assertEquals(LaunchProfile.Mode.DXVK_D3D11, forcedD3d11.resolve(dx12Only));
    }

    @Test
    public void unitySwitchesAreOptOutForNonUnityPayloads() {
        LaunchProfile unity = LaunchProfile.forGame(true, new LaunchSettings());
        LaunchProfile nativeWin32 = LaunchProfile.forGame(false, new LaunchSettings());
        assertTrue(unity.unityPlayer);
        assertFalse(nativeWin32.unityPlayer);
        assertEquals(1280, unity.width);
        assertEquals(720, unity.height);
    }

    // ---------------------------------------------------------------- GameLibrary

    @Test
    public void slugifyIsStableSafeAndBounded() {
        assertEquals("my-game-2024", GameLibrary.slugify("My Game (2024).zip"));
        assertEquals("game", GameLibrary.slugify(""));
        assertEquals("game", GameLibrary.slugify("!!!"));
        assertEquals("game", GameLibrary.slugify(null));
        String longSlug = GameLibrary.slugify("x".repeat(200));
        assertTrue(longSlug.length() <= 40);
        assertFalse(GameLibrary.slugify("A/B\\C").contains("/"));
    }

    // ---------------------------------------------------------------- CompatEngine

    @Test
    public void maliIsBlockedButAdrenoIsNot() {
        BuildFacts facts = unityFacts();
        RuntimePack noPack = RuntimePack.empty();

        CompatEngine.Report mali = CompatEngine.evaluate(
                device("Mali-G57 MC2", 1, 3, 8192), facts, noPack);
        assertEquals(CompatEngine.Level.BLOCK, mali.overall);
        assertFalse(mali.launchPermitted);
        assertTrue(hasCheck(mali, "Mali GPU"));

        CompatEngine.Report adreno = CompatEngine.evaluate(
                device("Adreno (TM) 730", 1, 3, 8192), facts, noPack);
        assertNotEquals(CompatEngine.Level.BLOCK, adreno.overall);
        assertTrue(adreno.launchPermitted);
    }

    @Test
    public void oldVulkanIsAWarningAndNoVulkanIsABlock() {
        BuildFacts facts = unityFacts();
        RuntimePack noPack = RuntimePack.empty();

        CompatEngine.Report old = CompatEngine.evaluate(
                device("Adreno (TM) 640", 1, 1, 8192), facts, noPack);
        assertTrue(hasCheck(old, "Vulkan 1.1"));

        DeviceProfile noVk = device("Adreno (TM) 730", 1, 3, 8192);
        noVk.hasVulkan = false;
        CompatEngine.Report none = CompatEngine.evaluate(noVk, facts, noPack);
        assertEquals(CompatEngine.Level.BLOCK, none.overall);
        assertTrue(hasCheck(none, "No Vulkan"));
    }

    @Test
    public void dx12OnlyPayloadRecommendsVkd3d() {
        BuildFacts facts = unityFacts();
        facts.hasDx12Folder = true;
        CompatEngine.Report r = CompatEngine.evaluate(
                device("Adreno (TM) 730", 1, 3, 8192), facts, RuntimePack.empty());
        assertEquals("VKD3D_D3D12", r.recommendedMode);
    }

    @Test
    public void missingRuntimePackIsAWarningNotABlock() {
        BuildFacts facts = unityFacts();
        CompatEngine.Report r = CompatEngine.evaluate(
                device("Adreno (TM) 730", 1, 3, 8192), facts, RuntimePack.empty());
        assertEquals(CompatEngine.Level.WARN, r.overall);
        assertTrue(r.launchPermitted);   // the session screen explains the failure instead
        assertTrue(hasCheck(r, "Emulation runtime not bundled"));
    }

    @Test
    public void emptyFolderIsBlockedWithAClearReason() {
        CompatEngine.Report r = CompatEngine.evaluate(
                device("Adreno (TM) 730", 1, 3, 8192), new BuildFacts(), RuntimePack.empty());
        assertEquals(CompatEngine.Level.BLOCK, r.overall);
        assertTrue(hasCheck(r, "No executable"));
    }

    @Test
    public void incompleteUnityLayoutIsFlagged() {
        BuildFacts facts = new BuildFacts();
        facts.exeRel = "Game.exe";
        facts.exeName = "Game.exe";
        facts.hasUnityPlayer = true;          // dll present, no _Data folder
        CompatEngine.Report r = CompatEngine.evaluate(
                device("Adreno (TM) 730", 1, 3, 8192), facts, RuntimePack.empty());
        assertTrue(hasCheck(r, "Incomplete Unity layout"));
    }

    @Test
    public void nonUnityExecutableIsInfoNotAnError() {
        BuildFacts facts = new BuildFacts();
        facts.exeRel = "tool.exe";
        facts.exeName = "tool.exe";
        CompatEngine.Report r = CompatEngine.evaluate(
                device("Adreno (TM) 730", 1, 3, 8192), facts, RuntimePack.empty());
        assertTrue(hasCheck(r, "Native Windows executable"));
        assertEquals(CompatEngine.Level.WARN, r.overall);   // only the missing pack warns
    }

    // ---------------------------------------------------------------- fixtures

    private static boolean hasCheck(CompatEngine.Report r, String titleFragment) {
        for (CompatEngine.Check c : r.checks) {
            if (c.title.contains(titleFragment)) {
                return true;
            }
        }
        return false;
    }

    private static BuildFacts unityFacts() {
        BuildFacts f = new BuildFacts();
        f.exeRel = "Game.exe";
        f.exeName = "Game.exe";
        f.dataDirName = "Game_Data";
        f.hasUnityPlayer = true;
        f.hasMonoBleedingEdge = true;
        f.unityVersion = "2022.3.19f1";
        f.fileCount = 42;
        f.totalBytes = 1024L * 1024L;
        f.hasExe = true;
        return f;
    }

    private static DeviceProfile device(String gpu, int vkMajor, int vkMinor, int ramMb) {
        DeviceProfile d = new DeviceProfile();
        d.manufacturer = "Test";
        d.model = "Device";
        d.socManufacturer = "test";
        d.socModel = "test-soc";
        d.androidRelease = "16";
        d.sdkInt = 36;
        d.abiList = "arm64-v8a";
        d.cpuCores = 8;
        d.ramMb = ramMb;
        d.pageSizeKb = 4;
        d.gpuRenderer = gpu;
        d.gpuVendor = "test";
        d.glVersion = "OpenGL ES 3.2 test";
        d.gpuKey = gpu.toLowerCase();
        d.hasVulkan = true;
        d.vulkanMajor = vkMajor;
        d.vulkanMinor = vkMinor;
        return d;
    }
}
