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
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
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
 * The emulation hub: the user's game list plus "add a game" actions, the device/runtime status and
 * the pre-flight verdict for the selected entry. Launching opens {@link SessionActivity}, which
 * runs the pipeline for the chosen executable.
 *
 * No game is embedded or assumed: an empty install shows an empty library and an invitation to add
 * a folder, an .exe or a .zip.
 */
public final class MainActivity extends Activity {

    private static final int REQ_FOLDER = 2001;
    private static final int REQ_EXE = 2002;
    private static final int REQ_ZIP = 2003;
    private static final int REQ_NOTIF = 2004;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private DeviceProfile device;
    private List<GameEntry> games = new ArrayList<>();
    private GameEntry game;
    private BuildFacts facts;
    private RuntimePack pack;
    private CompatEngine.Report report;

    private LinearLayout libraryBody;
    private LinearLayout gameBody;
    private LinearLayout deviceBody;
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
        LogSink.i("hub", "launcher " + versionName()
                + " · targetSdk " + getApplicationInfo().targetSdkVersion);

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }

        refreshAsync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshAsync();
    }

    @Override
    protected void onDestroy() {
        LogSink.setListener(null);
        io.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));
        root.setFitsSystemWindows(true);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(18), dp(14), dp(18), dp(8));
        root.addView(header);

        TextView title = new TextView(this);
        title.setText(getString(R.string.app_name));
        title.setTextColor(getColor(R.color.accent));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        title.setLetterSpacing(0.18f);
        header.addView(title);

        TextView sub = new TextView(this);
        sub.setText("ARM64 Windows emulation layer · games run from your own files");
        sub.setTextColor(getColor(R.color.text_muted));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.addView(sub);

        statusChip = new TextView(this);
        statusChip.setText("Loading…");
        statusChip.setTextColor(getColor(R.color.text));
        statusChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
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

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        content.setPadding(p, dp(4), p, dp(8));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        libraryBody = cardBody(content);
        gameBody = cardBody(content);
        deviceBody = cardBody(content);
        runtimeBody = cardBody(content);
        verdictBody = cardBody(content);

        // Add actions
        LinearLayout addRow = new LinearLayout(this);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setPadding(dp(14), 0, dp(14), dp(2));
        root.addView(addRow);
        addRow.addView(secondary("Add folder", v -> pickFolder()), weighted());
        addRow.addView(secondary("Add .exe", v -> pickExe()), weighted());
        addRow.addView(secondary("Add .zip", v -> pickZip()), weighted());

        LinearLayout toolRow = new LinearLayout(this);
        toolRow.setOrientation(LinearLayout.HORIZONTAL);
        toolRow.setPadding(dp(14), 0, dp(14), dp(6));
        root.addView(toolRow);
        toolRow.addView(secondary("Re-scan", v -> refreshAsync()), weighted());
        toolRow.addView(secondary("Settings", v -> showSettings()), weighted());
        toolRow.addView(secondary("Report", v -> showReportDialog()), weighted());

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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        launchLp.setMargins(dp(14), 0, dp(14), dp(6));
        root.addView(launchBtn, launchLp);

        LinearLayout console = new LinearLayout(this);
        console.setOrientation(LinearLayout.VERTICAL);
        console.setBackgroundColor(getColor(R.color.card));
        console.setPadding(dp(12), dp(6), dp(12), dp(6));
        root.addView(console, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112)));

        LinearLayout consoleBar = new LinearLayout(this);
        consoleBar.setOrientation(LinearLayout.HORIZONTAL);
        consoleBar.setGravity(Gravity.CENTER_VERTICAL);
        console.addView(consoleBar);

        TextView consoleTitle = new TextView(this);
        consoleTitle.setText("LOG");
        consoleTitle.setTextColor(getColor(R.color.text_muted));
        consoleTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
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
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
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

    private Button secondary(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(getColor(R.color.text));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(getColor(R.color.card));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), getColor(R.color.card_stroke));
        b.setBackground(bg);
        b.setOnClickListener(l);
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
        io.execute(() -> {
            DeviceProfile d = DeviceProfile.collect(this);
            GameLibrary.rescan(this);
            List<GameEntry> all = GameLibrary.list(this);
            GameEntry sel = GameLibrary.selected(this);
            BuildFacts f = sel == null ? null : BuildInspector.inspectDirectory(sel.dir(), null);
            RuntimePack rp = RuntimePack.inspect(this);
            CompatEngine.Report rep = CompatEngine.evaluate(d, f, rp);
            ui.post(() -> {
                device = d;
                games = all;
                game = sel;
                facts = f;
                pack = rp;
                report = rep;
                render();
            });
        });
    }

    private void render() {
        renderLibrary();

        List<String[]> gameRows = new ArrayList<>();
        if (game == null) {
            gameRows.add(new String[]{"Selected", "—"});
        } else {
            gameRows.add(new String[]{"Selected", game.label});
            gameRows.add(new String[]{"Executable", game.exeRel.isEmpty() ? "—" : game.exeRel});
            gameRows.add(new String[]{"Engine", game.looksLikeUnity
                    ? "Unity " + (game.unityVersion == null ? "(version unknown)" : game.unityVersion)
                    : (facts != null && facts.hasUnityPlayer ? "Unity (incomplete)" : "native")});
            gameRows.add(new String[]{"Backend", game.backend});
            gameRows.add(new String[]{"Payload", game.fileCount + " files · "
                    + BuildFacts.humanBytes(game.bytes)});
            if (!game.hasDataFolder()) {
                gameRows.add(new String[]{"Layout", "no <Exe>_Data folder next to the executable"});
            }
            LaunchSettings s = LaunchSettings.load(this, game.id);
            gameRows.add(new String[]{"Launch options", s.mode + " · " + s.width + "x" + s.height
                    + (s.safeMode ? " · safe box64" : "")});
        }
        fillCard(gameBody, "SELECTED GAME", gameRows.toArray(new String[0][]));

        fillCard(deviceBody, "DEVICE", new String[][]{
                {"Model", device.manufacturer + " " + device.model},
                {"SoC", device.socManufacturer + " " + device.socModel},
                {"Android", device.androidRelease + "  (API " + device.sdkInt + ")"},
                {"ABIs", device.abiList},
                {"CPU / RAM", device.cpuCores + " cores · " + device.ramMb + " MB"},
                {"Page size", device.pageSizeKb + " KB"},
                {"GPU", device.gpuRenderer},
                {"GLES / Vulkan", device.glVersion + " · " + device.vulkanString()},
        });

        fillCard(runtimeBody, "EMULATION RUNTIME", new String[][]{
                {"Pack", pack.summary()},
                {"Binaries", pack.found.isEmpty() ? "—" : TextUtils.join("  ", pack.found)},
                {"Exec policy", LaunchProfile.canExecFromAppData(this)
                        ? "app-data exec allowed (targetSdk < 29)"
                        : "app-data exec BLOCKED (targetSdk ≥ 29)"},
                {"Input bridge", SessionInput.bridgeAvailable(this) ? "available" : "unavailable"},
                {"Flavor", getApplicationInfo().targetSdkVersion < 29 ? "legacy" : "shell"},
        });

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

            TextView dd = new TextView(this);
            dd.setText(c.detail);
            dd.setTextColor(getColor(R.color.text_muted));
            dd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            dd.setPadding(dp(12), dp(2), 0, 0);
            row.addView(dd);
        }

        boolean running = LaunchService.isRunning();
        statusChip.setText(running ? "Session running · " + SessionBus.gameLabel()
                : (game == null ? "No game added yet" : report.headline()));
        statusChip.setTextColor(running ? getColor(R.color.ok) : levelColor(report.overall));

        boolean canLaunch = running || (game != null && game.hasExe());
        launchBtn.setEnabled(canLaunch);
        launchBtn.setAlpha(canLaunch ? 1f : 0.45f);
        if (running) {
            launchBtn.setText("Open running session");
        } else if (game == null) {
            launchBtn.setText("Launch (add a game first)");
        } else if (!game.hasExe()) {
            launchBtn.setText("Launch (no executable)");
        } else {
            launchBtn.setText("Launch " + game.label);
        }
    }

    private void renderLibrary() {
        libraryBody.removeAllViews();
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        libraryBody.addView(titleRow);

        TextView title = new TextView(this);
        title.setText("LIBRARY");
        title.setTextColor(getColor(R.color.accent));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        title.setLetterSpacing(0.2f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(title, weighted());

        TextView count = new TextView(this);
        count.setText(games.size() + (games.size() == 1 ? " game" : " games"));
        count.setTextColor(getColor(R.color.text_muted));
        count.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        titleRow.addView(count);

        if (games.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No games yet.\n\nUse \"Add folder\" for a game directory (recommended), "
                    + "\"Add .exe\" to pick a single executable, or \"Add .zip\" to import an "
                    + "archive. Nothing is bundled with the app.");
            empty.setTextColor(getColor(R.color.text_muted));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setPadding(0, dp(10), 0, dp(4));
            libraryBody.addView(empty);
            return;
        }

        for (final GameEntry g : games) {
            boolean selected = game != null && g.id.equals(game.id);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(9), 0, dp(9));

            TextView dot = new TextView(this);
            dot.setText(selected ? "◉" : "○");
            dot.setTextColor(selected ? getColor(R.color.accent) : getColor(R.color.text_muted));
            dot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            dot.setPadding(0, 0, dp(10), 0);
            row.addView(dot);

            LinearLayout text = new LinearLayout(this);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(this);
            name.setText(g.label);
            name.setTextColor(getColor(R.color.text));
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            text.addView(name);

            TextView meta = new TextView(this);
            meta.setText((g.exeName().isEmpty() ? "no executable" : g.exeName())
                    + " · " + (g.looksLikeUnity ? "Unity" : "native")
                    + " · " + BuildFacts.humanBytes(g.bytes));
            meta.setTextColor(getColor(R.color.text_muted));
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            text.addView(meta);
            row.addView(text, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            row.setOnClickListener(v -> {
                GameLibrary.setSelectedId(this, g.id);
                refreshAsync();
            });
            row.setOnLongClickListener(v -> {
                confirmRemove(g);
                return true;
            });
            libraryBody.addView(row);

            View divider = new View(this);
            divider.setBackgroundColor(getColor(R.color.card_stroke));
            libraryBody.addView(divider, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }

        TextView hint = new TextView(this);
        hint.setText("Long-press an entry to remove it. Folders copied over MTP/adb into "
                + "Android/data/" + getPackageName() + "/files/games/ appear after Re-scan.");
        hint.setTextColor(0xFF6F655C);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hint.setPadding(0, dp(8), 0, 0);
        libraryBody.addView(hint);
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

    // ---------------------------------------------------------------- add / remove

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_FOLDER);
        } catch (Exception e) {
            toast("No folder picker available on this device");
        }
    }

    private void pickExe() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/x-msdownload", "application/octet-stream", "*/*"});
        try {
            startActivityForResult(i, REQ_EXE);
        } catch (Exception e) {
            toast("No file picker available on this device");
        }
    }

    private void pickZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_ZIP);
        } catch (Exception e) {
            toast("No file picker available on this device");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        switch (requestCode) {
            case REQ_FOLDER:
                importFolder(uri);
                break;
            case REQ_EXE:
                importExe(uri);
                break;
            case REQ_ZIP:
                importZip(uri);
                break;
            default:
                break;
        }
    }

    private void importFolder(Uri treeUri) {
        final String name = treeDisplayName(treeUri);
        LogSink.i("import", "folder: " + name + " (" + treeUri + ")");
        toast("Copying folder… this can take a while");
        io.execute(() -> {
            try {
                File dest = GameStore.newInstallDir(this, name);
                int files = SafImport.copyTree(this, treeUri, dest,
                        (bytes, count, current) -> {
                            if (count % 200 == 0) {
                                LogSink.i("import", count + " files · "
                                        + BuildFacts.humanBytes(bytes) + " · " + current);
                            }
                        });
                LogSink.i("import", "copied " + files + " files into " + dest.getName());
                GameEntry e = GameLibrary.register(this, name, dest, null);
                if (e == null || e.exeRel.isEmpty()) {
                    ui.post(() -> toast("Folder copied, but no .exe was found"));
                }
                ui.post(this::refreshAsync);
            } catch (Exception ex) {
                LogSink.i("import", "FAILED: " + ex);
                ui.post(() -> toast("Import failed: " + ex.getMessage()));
            }
        });
    }

    private void importExe(Uri fileUri) {
        final String name = displayName(fileUri);
        LogSink.i("import", "exe: " + name);
        io.execute(() -> {
            try {
                File dest = GameStore.newInstallDir(this, name);
                File copied = SafImport.copyFile(this, fileUri, name, dest, null);
                LogSink.i("import", "saved " + copied.getName() + " (" + copied.length() + " B)");
                GameLibrary.register(this, name, dest, copied.getName());
                ui.post(() -> {
                    toast("Added " + copied.getName()
                            + " — pick the whole game folder if it needs a _Data directory");
                    refreshAsync();
                });
            } catch (Exception ex) {
                LogSink.i("import", "FAILED: " + ex);
                ui.post(() -> toast("Import failed: " + ex.getMessage()));
            }
        });
    }

    private void importZip(Uri zipUri) {
        final String name = displayName(zipUri);
        LogSink.i("import", "zip: " + name);
        toast("Extracting archive…");
        io.execute(() -> {
            try {
                File dest = GameStore.newInstallDir(this, name);
                int n = SafeZip.extract(this, zipUri, dest, (bytes, count, current) -> {
                    if (count % 200 == 0) {
                        LogSink.i("import", count + " files · "
                                + BuildFacts.humanBytes(bytes) + " · " + current);
                    }
                });
                LogSink.i("import", "extracted " + n + " files");
                GameLibrary.register(this, name, dest, null);
                ui.post(this::refreshAsync);
            } catch (Exception ex) {
                LogSink.i("import", "FAILED: " + ex);
                ui.post(() -> toast("Import failed: " + ex.getMessage()));
            }
        });
    }

    private void confirmRemove(final GameEntry g) {
        new AlertDialog.Builder(this)
                .setTitle("Remove " + g.label + "?")
                .setMessage("This deletes the imported copy (" + BuildFacts.humanBytes(g.bytes)
                        + ") from app storage. Your original files are untouched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (d, w) -> {
                    GameLibrary.remove(this, g.id);
                    refreshAsync();
                })
                .show();
    }

    // ---------------------------------------------------------------- settings

    private void showSettings() {
        if (game == null) {
            toast("Add a game first");
            return;
        }
        final LaunchSettings s = LaunchSettings.load(this, game.id);
        String[] items = {
                "Translation mode: " + s.mode,
                "Resolution: " + s.width + "x" + s.height,
                "Box64 safe profile: " + (s.safeMode ? "on" : "off"),
                "Extra arguments: " + (s.extraArgs.isEmpty() ? "(none)" : s.extraArgs)
        };
        new AlertDialog.Builder(this)
                .setTitle("Launch options · " + game.label)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            pickMode(s);
                            break;
                        case 1:
                            pickResolution(s);
                            break;
                        case 2:
                            s.safeMode = !s.safeMode;
                            s.save(this, game.id);
                            refreshAsync();
                            break;
                        default:
                            editExtraArgs(s);
                            break;
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void pickMode(final LaunchSettings s) {
        final LaunchSettings.Mode[] modes = LaunchSettings.Mode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            labels[i] = modes[i].name();
        }
        new AlertDialog.Builder(this)
                .setTitle("Translation mode")
                .setItems(labels, (d, which) -> {
                    s.mode = modes[which];
                    s.save(this, game.id);
                    LogSink.i("settings", "mode=" + s.mode);
                    refreshAsync();
                })
                .show();
    }

    private void pickResolution(final LaunchSettings s) {
        final int[][] res = {{960, 540}, {1280, 720}, {1600, 900}, {1920, 1080}};
        String[] labels = new String[res.length];
        for (int i = 0; i < res.length; i++) {
            labels[i] = res[i][0] + "x" + res[i][1];
        }
        new AlertDialog.Builder(this)
                .setTitle("Window size")
                .setItems(labels, (d, which) -> {
                    s.width = res[which][0];
                    s.height = res[which][1];
                    s.save(this, game.id);
                    refreshAsync();
                })
                .show();
    }

    private void editExtraArgs(final LaunchSettings s) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(s.extraArgs);
        input.setHint("-windowed -someflag");
        new AlertDialog.Builder(this)
                .setTitle("Extra arguments")
                .setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    s.extraArgs = input.getText().toString().trim();
                    s.save(this, game.id);
                    refreshAsync();
                })
                .show();
    }

    // ---------------------------------------------------------------- launch / report

    private void launch() {
        if (LaunchService.isRunning()) {
            startActivity(new Intent(this, SessionActivity.class));
            return;
        }
        if (game == null) {
            toast("Add a game first");
            return;
        }
        if (!game.hasExe()) {
            toast("This entry has no executable");
            return;
        }
        Intent i = new Intent(this, SessionActivity.class);
        i.putExtra(SessionActivity.EXTRA_GAME_ID, game.id);
        startActivity(i);
    }

    private void showReportDialog() {
        if (device == null || report == null || pack == null) {
            toast("Still scanning — try again in a second");
            return;
        }
        String text = buildReport();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Pre-flight report", text));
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
        i.putExtra(Intent.EXTRA_SUBJECT, "Emulation pre-flight report");
        i.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(i, "Share report"));
    }

    private String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("ARM64 emulation layer — pre-flight report\n");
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
        sb.append("---- library (").append(games.size()).append(") ----\n");
        for (GameEntry g : games) {
            sb.append(g.id.equals(game == null ? "" : game.id) ? "* " : "  ")
                    .append(g.label).append(" · ").append(g.exeName())
                    .append(" · ").append(BuildFacts.humanBytes(g.bytes)).append('\n');
        }
        sb.append("---- build ----\n");
        if (facts != null) {
            for (String l : facts.toLines()) {
                sb.append(l).append('\n');
            }
        }
        sb.append("---- runtime ----\n").append(pack.summary()).append('\n');
        sb.append("exec policy: ")
                .append(LaunchProfile.canExecFromAppData(this) ? "allowed" : "blocked").append('\n');
        sb.append("---- verdict: ").append(report.overall).append(" ----\n");
        for (CompatEngine.Check c : report.checks) {
            sb.append('[').append(c.level).append("] ").append(c.title).append('\n')
                    .append("    ").append(c.detail).append('\n');
        }
        sb.append("---- launch plan ----\n");
        if (game != null) {
            LaunchSettings s = LaunchSettings.load(this, game.id);
            LaunchProfile p = LaunchProfile.forGame(game.looksLikeUnity, s);
            p.applyFacts(facts, s);
            sb.append(p.describe(this, pack, game)).append('\n');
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
        return "game";
    }

    private String treeDisplayName(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            String name = displayName(docUri);
            if (name != null && !name.isEmpty()) {
                return name;
            }
        } catch (Exception ignored) {
        }
        String s = treeUri.getLastPathSegment();
        if (s != null) {
            int colon = s.indexOf(':');
            if (colon >= 0 && colon + 1 < s.length()) {
                String tail = s.substring(colon + 1);
                int slash = tail.lastIndexOf('/');
                return slash >= 0 ? tail.substring(slash + 1) : tail;
            }
        }
        return "game";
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
