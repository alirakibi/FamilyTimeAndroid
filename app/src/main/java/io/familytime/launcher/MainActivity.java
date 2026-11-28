package io.familytime.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Single-screen launcher: detect device -> import build -> pre-flight -> (optionally) launch.
 *
 * Deliberately built on the framework only (no AndroidX, no Compose): the app is small, the
 * dependency graph is empty, and the APK stays tiny — which matters when the runtime pack that
 * may later be bundled alongside it is hundreds of megabytes.
 */
public final class MainActivity extends Activity {

    private static final int REQ_IMPORT_ZIP = 1001;
    private static final int REQ_NOTIF = 1002;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private DeviceProfile device;
    private BuildFacts facts;
    private RuntimePack pack;
    private CompatEngine.Report report;

    private LinearLayout deviceBody;
    private LinearLayout buildBody;
    private LinearLayout runtimeBody;
    private LinearLayout verdictBody;
    private TextView statusChip;
    private TextView logView;
    private ScrollView logScroll;
    private Button launchBtn;
    private boolean autoScroll = true;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildRoot());

        LogSink.attach(GameStore.launcherLog(this));
        LogSink.setListener(this::appendLog);
        LogSink.i("app", "Family Time Mobile " + versionName()
                + " · targetSdk " + getApplicationInfo().targetSdkVersion);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }

        refreshAsync();
    }

    @Override
    protected void onDestroy() {
        LogSink.setListener(null);
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pack == null) {
            refreshAsync();
        }
    }

    // ---------------------------------------------------------------- UI construction

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));
        root.setFitsSystemWindows(true);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        int hp = dp(18);
        header.setPadding(hp, dp(14), hp, dp(10));
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("FAMILY TIME");
        title.setTextColor(getColor(R.color.accent));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        title.setLetterSpacing(0.18f);
        header.addView(title);

        TextView sub = new TextView(this);
        sub.setText("ARM64 emulation launcher · shell build");
        sub.setTextColor(getColor(R.color.text_muted));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.addView(sub);

        statusChip = new TextView(this);
        statusChip.setText("Checking device…");
        statusChip.setTextColor(getColor(R.color.text));
        statusChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusChip.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable chip = new GradientDrawable();
        chip.setColor(getColor(R.color.card));
        chip.setCornerRadius(dp(20));
        chip.setStroke(dp(1), getColor(R.color.card_stroke));
        statusChip.setBackground(chip);
        statusChip.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.topMargin = dp(12);
        header.addView(statusChip, chipLp);

        // Scrolling content
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        content.setPadding(p, dp(4), p, dp(8));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        deviceBody = cardBody(content);
        buildBody = cardBody(content);
        runtimeBody = cardBody(content);
        verdictBody = cardBody(content);

        // Action row
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(dp(16), 0, dp(16), dp(8));
        root.addView(actions);

        Button importBtn = secondaryButton("Import .zip");
        importBtn.setOnClickListener(v -> pickZip());
        actions.addView(importBtn, weighted());

        Button rescanBtn = secondaryButton("Re-scan");
        rescanBtn.setOnClickListener(v -> refreshAsync());
        actions.addView(rescanBtn, weighted());

        Button reportBtn = secondaryButton("Report");
        reportBtn.setOnClickListener(v -> showReportDialog());
        actions.addView(reportBtn, weighted());

        // Launch
        launchBtn = new Button(this);
        launchBtn.setText("Launch");
        launchBtn.setAllCaps(false);
        launchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        launchBtn.setTextColor(getColor(R.color.bg));
        GradientDrawable primary = new GradientDrawable();
        primary.setColor(getColor(R.color.accent));
        primary.setCornerRadius(dp(12));
        launchBtn.setBackground(primary);
        launchBtn.setEnabled(false);
        launchBtn.setOnClickListener(v -> launch());
        LinearLayout.LayoutParams launchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        launchLp.setMargins(dp(16), 0, dp(16), dp(8));
        root.addView(launchBtn, launchLp);

        // Console
        LinearLayout console = new LinearLayout(this);
        console.setOrientation(LinearLayout.VERTICAL);
        console.setBackgroundColor(getColor(R.color.card));
        console.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.addView(console, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(180)));

        LinearLayout consoleBar = new LinearLayout(this);
        consoleBar.setOrientation(LinearLayout.HORIZONTAL);
        consoleBar.setGravity(Gravity.CENTER_VERTICAL);
        console.addView(consoleBar);

        TextView consoleTitle = new TextView(this);
        consoleTitle.setText("CONSOLE");
        consoleTitle.setTextColor(getColor(R.color.text_muted));
        consoleTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        consoleTitle.setLetterSpacing(0.2f);
        consoleBar.addView(consoleTitle, weighted());

        TextView clear = new TextView(this);
        clear.setText("clear");
        clear.setTextColor(getColor(R.color.accent));
        clear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        clear.setPadding(dp(8), dp(2), dp(2), dp(2));
        clear.setOnClickListener(v -> {
            LogSink.clear();
            logView.setText("");
        });
        consoleBar.addView(clear);

        logScroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextColor(0xFFB9AFA4);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logScroll.addView(logView);
        console.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        logScroll.setOnTouchListener((v, e) -> {
            autoScroll = false;
            return false;
        });

        return root;
    }

    private LinearLayout cardBody(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.card));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), getColor(R.color.card_stroke));
        card.setBackground(bg);
        int p = dp(14);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        parent.addView(card, lp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        card.addView(body);
        return body;
    }

    private Button secondaryButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTextColor(getColor(R.color.text));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.card));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), getColor(R.color.card_stroke));
        b.setBackground(bg);
        return b;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    // ---------------------------------------------------------------- data flow

    private void refreshAsync() {
        statusChip.setText("Scanning…");
        io.execute(() -> {
            DeviceProfile d = DeviceProfile.collect(this);
            File gameDir = GameStore.currentGame(this);
            BuildFacts f = gameDir == null ? new BuildFacts() : BuildInspector.inspectDirectory(gameDir, null);
            RuntimePack rp = RuntimePack.inspect(this);
            CompatEngine.Report rep = CompatEngine.evaluate(d, f, rp);
            ui.post(() -> {
                device = d;
                facts = f;
                pack = rp;
                report = rep;
                render();
            });
        });
    }

    private void render() {
        // Device
        fillCard(deviceBody, "DEVICE", new String[][]{
                {"Model", device.manufacturer + " " + device.model},
                {"SoC", device.socManufacturer + " " + device.socModel},
                {"Android", device.androidRelease + "  (API " + device.sdkInt + ")"},
                {"ABIs", device.abiList},
                {"CPU / RAM", device.cpuCores + " cores · " + device.ramMb + " MB"},
                {"Page size", device.pageSizeKb + " KB"},
                {"GPU", device.gpuRenderer},
                {"GLES", device.glVersion},
                {"Vulkan", device.vulkanString()},
        });

        // Build
        List<String[]> buildRows = new ArrayList<>();
        buildRows.add(new String[]{"Status", facts.headline()});
        if (facts.source != null && !"none".equals(facts.source)) {
            buildRows.add(new String[]{"Source", facts.source});
        }
        buildRows.add(new String[]{"Payload", facts.fileCount + " files · "
                + BuildFacts.humanBytes(facts.totalBytes)});
        buildRows.add(new String[]{"Backend", facts.scriptingBackend()});
        fillCard(buildBody, "GAME BUILD", buildRows.toArray(new String[0][]));

        // Runtime
        fillCard(runtimeBody, "EMULATION RUNTIME", new String[][]{
                {"Pack", pack.summary()},
                {"Binaries", pack.found.isEmpty() ? "—" : TextUtils.join("  ", pack.found)},
                {"Exec policy", LaunchProfile.canExecFromAppData(this)
                        ? "app-data exec allowed (targetSdk < 29)"
                        : "app-data exec BLOCKED (targetSdk ≥ 29)"},
                {"Flavor", getApplicationInfo().targetSdkVersion < 29 ? "legacy" : "shell"},
        });

        // Verdict
        verdictBody.removeAllViews();
        addSectionTitle(verdictBody, "PRE-FLIGHT");
        TextView head = new TextView(this);
        head.setText(report.headline());
        head.setTextColor(levelColor(report.overall));
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setPadding(0, dp(4), 0, dp(8));
        verdictBody.addView(head);

        for (CompatEngine.Check c : report.checks) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(5), 0, dp(5));
            verdictBody.addView(row);

            TextView t = new TextView(this);
            t.setText("• " + label(c.level) + " " + c.title);
            t.setTextColor(levelColor(c.level));
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(t);

            TextView d = new TextView(this);
            d.setText(c.detail);
            d.setTextColor(getColor(R.color.text_muted));
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            d.setPadding(dp(12), dp(2), 0, 0);
            row.addView(d);
        }

        // Status chip + launch button
        statusChip.setText(report.headline() + "  ·  "
                + report.count(CompatEngine.Level.BLOCK) + " blockers");
        statusChip.setTextColor(levelColor(report.overall));

        boolean canLaunch = report.launchPermitted && pack.bundled
                && LaunchProfile.canExecFromAppData(this) && facts.looksLikeUnity();
        launchBtn.setEnabled(canLaunch);
        launchBtn.setAlpha(canLaunch ? 1f : 0.45f);
        launchBtn.setText(canLaunch ? "Launch"
                : (pack.bundled ? "Launch unavailable" : "Launch (runtime missing)"));
    }

    private void fillCard(LinearLayout body, String title, String[][] rows) {
        body.removeAllViews();
        addSectionTitle(body, title);
        for (String[] row : rows) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.VERTICAL);
            line.setPadding(0, dp(4), 0, dp(4));

            TextView k = new TextView(this);
            k.setText(row[0].toUpperCase(Locale.US));
            k.setTextColor(getColor(R.color.text_muted));
            k.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            k.setLetterSpacing(0.12f);
            line.addView(k);

            TextView v = new TextView(this);
            v.setText(row[1]);
            v.setTextColor(getColor(R.color.text));
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            line.addView(v);

            body.addView(line);
        }
    }

    private void addSectionTitle(LinearLayout parent, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.accent));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        t.setLetterSpacing(0.2f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(2));
        parent.addView(t);
    }

    private int levelColor(CompatEngine.Level level) {
        switch (level) {
            case BLOCK:
                return getColor(R.color.danger);
            case WARN:
                return getColor(R.color.warn);
            case OK:
                return getColor(R.color.ok);
            default:
                return getColor(R.color.text_muted);
        }
    }

    private String label(CompatEngine.Level level) {
        switch (level) {
            case BLOCK:
                return "BLOCK";
            case WARN:
                return "WARN";
            case OK:
                return "OK";
            default:
                return "INFO";
        }
    }

    // ---------------------------------------------------------------- actions

    private void pickZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_IMPORT_ZIP);
        } catch (Exception e) {
            toast("No file picker available");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT_ZIP || resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        String name = displayName(uri);
        LogSink.i("import", "selected " + name);
        statusChip.setText("Importing…");

        io.execute(() -> {
            try {
                File dest = GameStore.newInstallDir(this, stripExtension(name));
                LogSink.i("import", "extracting to " + dest.getAbsolutePath());
                long t0 = System.currentTimeMillis();
                int n = SafeZip.extract(this, uri, dest, (written, entries, current) -> {
                    if (entries % 200 == 0) {
                        LogSink.i("import", entries + " files · "
                                + BuildFacts.humanBytes(written) + " · " + current);
                    }
                });
                LogSink.i("import", "extracted " + n + " files in "
                        + ((System.currentTimeMillis() - t0) / 1000) + "s");

                BuildFacts f = BuildInspector.inspectDirectory(dest, msg -> LogSink.i("inspect", msg));
                for (String line : f.toLines()) {
                    LogSink.i("inspect", line);
                }
                if (f.looksLikeUnity() || f.hasExe) {
                    GameStore.setCurrentGame(this, dest, name);
                } else {
                    LogSink.i("import", "WARNING: no executable/Unity layout found — keeping files "
                            + "but not marking them as the current game.");
                    GameStore.setCurrentGame(this, dest, name);
                }
                ui.post(this::refreshAsync);
            } catch (Exception e) {
                LogSink.i("import", "FAILED: " + e);
                ui.post(() -> toast("Import failed: " + e.getMessage()));
            }
        });
    }

    private void launch() {
        if (report == null) {
            return;
        }
        if (!pack.bundled) {
            new AlertDialog.Builder(this)
                    .setTitle("Emulation runtime not bundled")
                    .setMessage("This APK contains the launcher, the inspector and the launch "
                            + "pipeline — but not the Wine/Box64 binaries themselves.\n\n"
                            + "Missing: " + TextUtils.join(", ", pack.missing) + "\n\n"
                            + "Stage a runtime pack into runtime-pack/arm64-v8a/ and rebuild; "
                            + "docs/RUNTIME_PACK.md walks through it.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        if (!LaunchProfile.canExecFromAppData(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Blocked by Android W^X")
                    .setMessage("This build targets API " + getApplicationInfo().targetSdkVersion
                            + ", so execve() on files in app storage is refused by the kernel. "
                            + "Install the `legacy` flavor (targetSdk 28) built by this project.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        if (!report.launchPermitted) {
            new AlertDialog.Builder(this)
                    .setTitle("Pre-flight failed")
                    .setMessage(report.headline() + ".\n\nThe blocking item is: "
                            + firstBlocker() + "\n\nYou can still launch, but expect the failure "
                            + "mode described above.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Launch anyway", (d, w) -> startSession())
                    .show();
            return;
        }
        startSession();
    }

    private void startSession() {
        Intent i = new Intent(this, LaunchService.class);
        i.putExtra(LaunchService.EXTRA_LABEL, GameStore.currentLabel(this));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        toast("Launching…");
    }

    private String firstBlocker() {
        for (CompatEngine.Check c : report.checks) {
            if (c.level == CompatEngine.Level.BLOCK) {
                return c.title;
            }
        }
        return "none";
    }

    private void showReportDialog() {
        if (device == null || report == null || pack == null || facts == null) {
            toast("Still scanning — try again in a second");
            return;
        }
        String text = buildReport();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Family Time pre-flight", text));
        }
        new AlertDialog.Builder(this)
                .setTitle("Pre-flight report (copied)")
                .setMessage(text)
                .setPositiveButton("Share", (d, w) -> share(text))
                .setNeutralButton("Close", null)
                .show();
    }

    private void share(String text) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "Family Time pre-flight report");
        i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, "Share report"));
    }

    private String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("Family Time Mobile — pre-flight report\n");
        sb.append("app ").append(versionName())
                .append(" · targetSdk ").append(getApplicationInfo().targetSdkVersion).append('\n');
        sb.append("---- device ----\n");
        sb.append("model: ").append(device.manufacturer).append(' ').append(device.model).append('\n');
        sb.append("soc: ").append(device.socModel).append('\n');
        sb.append("android: ").append(device.androidRelease).append(" (API ")
                .append(device.sdkInt).append(")\n");
        sb.append("abis: ").append(device.abiList).append('\n');
        sb.append("page size: ").append(device.pageSizeKb).append(" KB\n");
        sb.append("ram: ").append(device.ramMb).append(" MB\n");
        sb.append("gpu: ").append(device.gpuRenderer).append(" | ").append(device.glVersion)
                .append(" | vulkan ").append(device.vulkanString()).append('\n');
        sb.append("---- build ----\n");
        if (facts != null) {
            for (String l : facts.toLines()) {
                sb.append(l).append('\n');
            }
        }
        sb.append("---- runtime ----\n").append(pack.summary()).append('\n');
        sb.append("exec policy: ")
                .append(LaunchProfile.canExecFromAppData(this) ? "allowed" : "blocked")
                .append('\n');
        sb.append("---- verdict: ").append(report.overall).append(" ----\n");
        for (CompatEngine.Check c : report.checks) {
            sb.append('[').append(c.level).append("] ").append(c.title).append('\n')
                    .append("    ").append(c.detail).append('\n');
        }
        sb.append("---- launch plan ----\n");
        if (facts != null) {
            sb.append(LaunchProfile.forReport(report).describe(this, pack, facts)).append('\n');
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- misc

    private void appendLog(String line) {
        logView.append(line);
        logView.append("\n");
        if (autoScroll) {
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && !c.isNull(idx)) {
                    return c.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return "import.zip";
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
