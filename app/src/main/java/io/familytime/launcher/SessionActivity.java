package io.familytime.launcher;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The emulation session screen: shows what the launch pipeline is doing for the chosen executable
 * and carries the on-screen control pad.
 *
 * Entering this screen is what starts a session (if one is not already running). Leaving it does
 * not stop the session — the foreground service owns the process tree, and the notification
 * reopens this screen.
 */
public final class SessionActivity extends Activity implements SessionBus.Listener {

    public static final String EXTRA_GAME_ID = "game_id";

    private static final String[][] PAD_ROWS = {
            {"ESC", "TAB", "ENTER"},
            {"W"},
            {"A", "S", "D"},
            {"SPACE", "SHIFT"}
    };

    private final Handler ticker = new Handler(Looper.getMainLooper());

    private TextView stateChip;
    private TextView elapsedView;
    private TextView logView;
    private TextView bridgeView;
    private TextView titleView;
    private ScrollView logScroll;
    private Button stopBtn;

    private GameEntry game;
    private boolean autoScroll = true;
    private long startedAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());

        game = resolveGame();
        // When a session is already running its label wins: the log below belongs to it.
        String header = LaunchService.isRunning() && !SessionBus.gameLabel().isEmpty()
                ? SessionBus.gameLabel()
                : (game == null ? SessionBus.gameLabel() : game.label);
        titleView.setText(header);
        if (game != null) {
            exeView.setText(game.exeName());
        }

        logView.setText(SessionBus.tail());
        SessionBus.addListener(this);

        bridgeView.setText(SessionInput.bridgeAvailable(this)
                ? "input bridge: available (xdotool via the runtime pack)"
                : "input bridge: unavailable — presses are journaled to work/session/input.log");

        String requested = getIntent().getStringExtra(EXTRA_GAME_ID);
        if (!LaunchService.isRunning()) {
            if (game == null || !game.hasExe()) {
                SessionBus.setState(SessionBus.State.ERROR, "no executable selected");
            } else {
                startedAt = System.currentTimeMillis();
                LaunchService.start(this, game.id);
            }
        } else {
            startedAt = System.currentTimeMillis();
        }

        onState(SessionBus.state(), SessionBus.detail());
        ticker.post(tick);
    }

    @Override
    protected void onDestroy() {
        SessionBus.removeListener(this);
        ticker.removeCallbacks(tick);
        super.onDestroy();
    }

    private TextView exeView;

    private GameEntry resolveGame() {
        String id = getIntent().getStringExtra(EXTRA_GAME_ID);
        GameEntry e = id == null ? null : GameLibrary.find(this, id);
        return e != null ? e : GameLibrary.selected(this);
    }

    // ---------------------------------------------------------------- UI

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.bg));
        root.setFitsSystemWindows(true);

        // Top bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(8));
        root.addView(bar);

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        back.setTextColor(getColor(R.color.text));
        back.setPadding(dp(8), 0, dp(12), 0);
        back.setOnClickListener(v -> finish());
        bar.addView(back);

        titleView = new TextView(this);
        titleView.setText("Session");
        titleView.setTextColor(getColor(R.color.text));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setSingleLine(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(titleView, titleLp);

        stopBtn = new Button(this);
        stopBtn.setText("Stop");
        stopBtn.setAllCaps(false);
        stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        stopBtn.setTextColor(getColor(R.color.bg));
        GradientDrawable stopBg = new GradientDrawable();
        stopBg.setColor(getColor(R.color.danger));
        stopBg.setCornerRadius(dp(20));
        stopBtn.setBackground(stopBg);
        stopBtn.setPadding(dp(16), 0, dp(16), 0);
        stopBtn.setOnClickListener(v -> {
            LaunchService.stop(this);
            SessionBus.setState(SessionBus.State.EXITED, "stopped by user");
        });
        bar.addView(stopBtn);

        // Status strip
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(dp(16), 0, dp(16), dp(8));
        root.addView(strip);

        stateChip = new TextView(this);
        stateChip.setText("starting");
        stateChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        stateChip.setTypeface(Typeface.DEFAULT_BOLD);
        stateChip.setTextColor(getColor(R.color.accent));
        GradientDrawable chip = new GradientDrawable();
        chip.setColor(getColor(R.color.card));
        chip.setCornerRadius(dp(14));
        chip.setStroke(dp(1), getColor(R.color.card_stroke));
        stateChip.setBackground(chip);
        stateChip.setPadding(dp(10), dp(4), dp(10), dp(4));
        strip.addView(stateChip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        elapsedView = new TextView(this);
        elapsedView.setText("00:00");
        elapsedView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        elapsedView.setTextColor(getColor(R.color.text_muted));
        elapsedView.setPadding(dp(10), 0, 0, 0);
        strip.addView(elapsedView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        exeView = new TextView(this);
        exeView.setText("");
        exeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        exeView.setTextColor(getColor(R.color.text_muted));
        strip.addView(exeView);

        // "Display" area
        LinearLayout display = new LinearLayout(this);
        display.setOrientation(LinearLayout.VERTICAL);
        display.setGravity(Gravity.CENTER);
        display.setBackgroundColor(0xFF070605);
        display.setPadding(dp(24), dp(16), dp(24), dp(16));
        LinearLayout.LayoutParams displayLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        displayLp.setMargins(dp(12), 0, dp(12), dp(8));
        root.addView(display, displayLp);

        TextView displayTitle = new TextView(this);
        displayTitle.setText("Emulation surface");
        displayTitle.setTextColor(getColor(R.color.text_muted));
        displayTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        displayTitle.setGravity(Gravity.CENTER);
        display.addView(displayTitle);

        TextView displayNote = new TextView(this);
        displayNote.setText("The game window is drawn by the guest X/Wayland server (for example "
                + "Termux:X11) on DISPLAY=:0. This screen stays on top and carries the controls; "
                + "the embedded surface arrives with the runtime pack.\n\n"
                + "The launch pipeline below is real: if the runtime is staged, it is already "
                + "running your executable.");
        displayNote.setTextColor(0xFF6F655C);
        displayNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        displayNote.setGravity(Gravity.CENTER);
        displayNote.setPadding(0, dp(8), 0, 0);
        display.addView(displayNote);

        bridgeView = new TextView(this);
        bridgeView.setTextColor(getColor(R.color.text_muted));
        bridgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        bridgeView.setGravity(Gravity.CENTER);
        bridgeView.setPadding(0, dp(10), 0, 0);
        display.addView(bridgeView);

        // Console
        LinearLayout console = new LinearLayout(this);
        console.setOrientation(LinearLayout.VERTICAL);
        console.setBackgroundColor(getColor(R.color.card));
        console.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams consoleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150));
        consoleLp.setMargins(dp(12), 0, dp(12), dp(8));
        root.addView(console, consoleLp);

        LinearLayout consoleBar = new LinearLayout(this);
        consoleBar.setOrientation(LinearLayout.HORIZONTAL);
        consoleBar.setGravity(Gravity.CENTER_VERTICAL);
        console.addView(consoleBar);

        TextView consoleTitle = new TextView(this);
        consoleTitle.setText("SESSION LOG");
        consoleTitle.setTextColor(getColor(R.color.text_muted));
        consoleTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        consoleTitle.setLetterSpacing(0.2f);
        consoleBar.addView(consoleTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView follow = new TextView(this);
        follow.setText("follow");
        follow.setTextColor(getColor(R.color.accent));
        follow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        follow.setPadding(dp(8), dp(2), dp(2), dp(2));
        follow.setOnClickListener(v -> {
            autoScroll = true;
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
        consoleBar.addView(follow);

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

        // Control pad
        root.addView(buildPad());
        return root;
    }

    private View buildPad() {
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setPadding(dp(10), dp(4), dp(10), dp(14));
        pad.setBackgroundColor(getColor(R.color.card));

        for (String[] row : PAD_ROWS) {
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER);
            r.setPadding(0, dp(3), 0, dp(3));
            pad.addView(r);
            for (String key : row) {
                r.addView(padButton(key), padParams());
            }
        }
        return pad;
    }

    private Button padButton(final String key) {
        Button b = new Button(this);
        b.setText(key);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTextColor(getColor(R.color.text));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A2520);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), getColor(R.color.card_stroke));
        b.setBackground(bg);
        b.setPadding(0, 0, 0, 0);
        b.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    SessionInput.send(this, key, true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    SessionInput.send(this, key, false);
                    return true;
                default:
                    return false;
            }
        });
        b.setOnClickListener(v -> {
            // Accessibility / keyboard fallback: a single tap sends one press.
        });
        return b;
    }

    private LinearLayout.LayoutParams padParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    // ---------------------------------------------------------------- session events

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long secs = startedAt == 0 ? 0 : (System.currentTimeMillis() - startedAt) / 1000;
            elapsedView.setText(String.format(java.util.Locale.US, "%02d:%02d", secs / 60, secs % 60));
            ticker.postDelayed(this, 500);
        }
    };

    @Override
    public void onState(SessionBus.State state, String detail) {
        String label;
        int color;
        switch (state) {
            case RUNNING:
                label = "running";
                color = getColor(R.color.ok);
                break;
            case STARTING:
                label = "starting";
                color = getColor(R.color.warn);
                break;
            case EXITED:
                label = "exited";
                color = getColor(R.color.text_muted);
                break;
            case ERROR:
                label = "error";
                color = getColor(R.color.danger);
                break;
            default:
                label = "idle";
                color = getColor(R.color.text_muted);
        }
        stateChip.setText(label);
        stateChip.setTextColor(color);
        if (detail != null && !detail.isEmpty()) {
            elapsedView.setText(detail);
        }
        stopBtn.setEnabled(state == SessionBus.State.RUNNING
                || state == SessionBus.State.STARTING);
        if (state == SessionBus.State.RUNNING && startedAt == 0) {
            startedAt = System.currentTimeMillis();
        }
    }

    @Override
    public void onLine(String line) {
        logView.append(line);
        logView.append("\n");
        if (autoScroll) {
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
