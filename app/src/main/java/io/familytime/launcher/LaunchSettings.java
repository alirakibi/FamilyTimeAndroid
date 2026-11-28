package io.familytime.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

/** Per-game launch options, persisted by game id so different titles can keep different setups. */
public final class LaunchSettings {

    public enum Mode {
        /** D3D11 unless the payload only ships a DX12 build. */
        AUTO,
        /** Force the Direct3D 11 path (DXVK). */
        D3D11,
        /** Force the Direct3D 12 path (VKD3D-Proton). */
        D3D12
    }

    public Mode mode = Mode.AUTO;
    public int width = 1280;
    public int height = 720;
    public boolean safeMode = true;
    /** Extra argv appended after the launcher's own arguments. */
    public String extraArgs = "";

    private static final String PREFS = "launch_settings";

    public static LaunchSettings load(Context ctx, String gameId) {
        LaunchSettings s = new LaunchSettings();
        String raw = prefs(ctx).getString(key(gameId), null);
        if (raw == null) {
            return s;
        }
        try {
            JSONObject o = new JSONObject(raw);
            s.mode = Mode.valueOf(o.optString("mode", "AUTO"));
            s.width = o.optInt("w", 1280);
            s.height = o.optInt("h", 720);
            s.safeMode = o.optBoolean("safe", true);
            s.extraArgs = o.optString("args", "");
        } catch (Exception ignored) {
        }
        return s;
    }

    public void save(Context ctx, String gameId) {
        JSONObject o = new JSONObject();
        try {
            o.put("mode", mode.name());
            o.put("w", width);
            o.put("h", height);
            o.put("safe", safeMode);
            o.put("args", extraArgs == null ? "" : extraArgs);
        } catch (Exception ignored) {
        }
        prefs(ctx).edit().putString(key(gameId), o.toString()).apply();
    }

    /** Resolves the translation mode actually used for this payload. */
    public LaunchProfile.Mode resolve(BuildFacts facts) {
        switch (mode) {
            case D3D11:
                return LaunchProfile.Mode.DXVK_D3D11;
            case D3D12:
                return LaunchProfile.Mode.VKD3D_D3D12;
            default:
                if (facts != null && facts.hasDx12Folder && !facts.hasDx11Folder) {
                    return LaunchProfile.Mode.VKD3D_D3D12;
                }
                return LaunchProfile.Mode.DXVK_D3D11;
        }
    }

    private static String key(String gameId) {
        return "game." + (gameId == null ? "" : gameId);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
