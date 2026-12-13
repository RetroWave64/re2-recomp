package com.re2thor.setup;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.re2thor.game.BuildConfig;
import com.re2thor.game.GameActivity;
import com.re2thor.game.GameFiles;
import com.re2thor.game.TouchPad;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The app's front door. With the game files in place (the app's external files folder) it shows
 * the start screen: Leon's game (LeonU.exe) or Claire's (ClaireU.exe), whichever this build has.
 * Otherwise it asks for the user's own GOG Resident Evil 2 folder (copied to the device), checks
 * it holds the exes this build was made from and copies the game files over. Saves already in the
 * app are never replaced.
 */
public final class SetupActivity extends Activity {
    /** Start with this extra set to show the setup screen even when the game is in place. */
    public static final String EXTRA_SETUP = "setup";
    private static final String TAG = "re2setup";
    private static final int PICK = 1;
    /** The game's folders (as GOG has them), copied whole. */
    private static final String[] DIRS = { "Common", "Pl0", "Pl1", "Zmovie", "Gallery" };
    /** The GOG exes' PE SizeOfImage (as tools/lift.py checks), for a clearer message. */
    private static final int GOG_SIZE_OF_IMAGE = 0x5AB000;

    private static final String PREFS = GameActivity.PREFS, PREF_LAST = "last";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private File gameDir;
    private TextView body, status, choose;
    private ProgressBar bar;
    private Menu menu;
    private boolean launching;
    private volatile boolean busy;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        gameDir = GameFiles.dir(this);
        prefs = getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE);
        boolean force = getIntent().getBooleanExtra(EXTRA_SETUP, false);
        if (!force && gameReady(gameDir)) { showMenu(); return; }
        buildUi();
        if (!force && BuildConfig.ON_DEVICE && filesReady(gameDir)) {
            // the public APK: the game files are in, the game isn't made yet (or this APK is newer)
            body.setText("Making the game from your game files. This takes a few minutes, once.");
            choose.setVisibility(View.GONE);
            bar.setVisibility(View.VISIBLE);
            run(() -> { buildGames(); return null; });
        }
    }

    // ---------------------------------------------------------------- screens

    // The look: black, blood-red titles, and a menu like the game's: spaced serif capitals, the
    // choice in white with a red glow, moved with the d-pad and taken with A (or a tap).
    private static final int RED = 0xFFC0141C, GLOW = 0xFFE0101A, DIM = 0xFF7E7A76, PALE = 0xFFD2CEC8;
    private static final Typeface SERIF = Typeface.create(Typeface.SERIF, Typeface.BOLD);

    private float dp() { return getResources().getDisplayMetrics().density; }

    /** A full-screen stage: the backdrop with the given content on top, faded in from black. */
    private FrameLayout stage(Backdrop bg, View content) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.addView(bg, new FrameLayout.LayoutParams(-1, -1));
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        content.setAlpha(0f);
        content.animate().alpha(1f).setDuration(500).start();
        setContentView(root);
        hideBars();
        return root;
    }

    private TextView title(LinearLayout root, String sub) {
        float dp = dp();
        TextView title = text(34, RED);
        title.setTypeface(SERIF);
        title.setLetterSpacing(0.22f);
        title.setShadowLayer(10 * dp, 0, 0, 0xFF000000);
        title.setText("RESIDENT EVIL 2");
        root.addView(title);
        TextView s = text(15, DIM);
        s.setTypeface(SERIF);
        s.setLetterSpacing(0.6f);
        s.setText(sub);
        root.addView(s);
        View rule = new View(this);
        rule.setBackgroundColor(0xA0C0141C);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams((int) (240 * dp), Math.max(1, (int) dp));
        rlp.topMargin = (int) (14 * dp);
        root.addView(rule, rlp);
        return title;
    }

    private void buildUi() {
        float dp = dp();
        menu = new Menu();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        int pad = (int) (48 * dp);
        root.setPadding(pad, pad / 2, pad, pad / 2);
        title(root, "SET UP");

        body = text(16, PALE);
        body.setLineSpacing(0, 1.2f);
        body.setMaxWidth((int) (720 * dp));
        body.setText("Choose the folder of your GOG copy of Resident Evil 2: the one with LeonU.exe, "
                + "ClaireU.exe and the Common, Pl0 and Pl1 folders in it. Copy it from your PC to this "
                + "device first, for example into Download/RE2.\n\nThe game files are copied into the "
                + "app (about 900 MB)."
                + (BuildConfig.ON_DEVICE ? " Then the game is made from your LeonU.exe and ClaireU.exe on "
                + "this device: a few minutes for each, once." : ""));
        body.setPadding(0, (int) (18 * dp), 0, (int) (22 * dp));
        root.addView(body);

        choose = menu.add("CHOOSE FOLDER", this::pick, null);
        root.addView(choose);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setVisibility(View.GONE);
        bar.setProgressTintList(ColorStateList.valueOf(RED));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF2A2626));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (560 * dp), (int) (6 * dp));
        lp.topMargin = (int) (22 * dp);
        root.addView(bar, lp);

        status = text(14, DIM);
        status.setPadding(0, (int) (10 * dp), 0, 0);
        root.addView(status);

        stage(new Backdrop(this, 0.55f, false), root);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        menu.select(0);
    }

    private TextView text(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private void hideBars() {
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        c.hide(WindowInsets.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    private void pick() {
        if (busy) return;
        // Start in Download: the picker can't use the storage root or Download itself,
        // so the game folder is one tap away from here.
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Download"));
        startActivityForResult(i, PICK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        choose.setEnabled(false);
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        menu.refresh();
        run(() -> { importFrom(tree); buildGames(); return null; });
    }

    /** Runs the work off the UI thread; on success shows the start screen, on failure says why. */
    private void run(Work w) {
        busy = true;
        new Thread(() -> {
            try {
                w.run();
                ui.post(() -> { busy = false; showMenu(); });
            } catch (Exception e) {
                Log.w(TAG, "setup failed", e);
                String msg = e instanceof SetupException ? e.getMessage() : "Something went wrong: " + e;
                ui.post(() -> {
                    busy = false;
                    if (status != null) { status.setTextColor(0xFFFF6B6B); status.setText(msg); }
                    if (choose != null) { choose.setVisibility(View.VISIBLE); choose.setEnabled(true); menu.select(0); }
                    if (bar != null) bar.setVisibility(View.GONE);
                });
            }
        }, "setup").start();
    }

    private interface Work { Object run() throws Exception; }

    private static final class SetupException extends Exception {
        SetupException(String m) { super(m); }
    }

    private void say(String s) { ui.post(() -> { status.setTextColor(DIM); status.setText(s); }); }

    private void progress(long done, long total) {
        int p = total > 0 ? (int) (done * 1000 / total) : 0;
        ui.post(() -> bar.setProgress(p));
    }

    // ---------------------------------------------------------------- start screen

    private void showMenu() {
        float dp = dp();
        menu = new Menu();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        title(col, "");

        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.topMargin = (int) (28 * dp);
        boolean leon = playable(GameActivity.EXE_LEON), claire = playable(GameActivity.EXE_CLAIRE);
        TextView l = leon ? menu.add("LEON", () -> launch(GameActivity.EXE_LEON),
                () -> "Leon S. Kennedy's game (LeonU.exe).") : null;
        TextView c = claire ? menu.add("CLAIRE", () -> launch(GameActivity.EXE_CLAIRE),
                () -> "Claire Redfield's game (ClaireU.exe).") : null;
        TextView options = menu.add("OPTIONS", this::showOptions,
                () -> "Picture, tracker, mini-map and touch controls.");
        TextView again = menu.add("SET UP AGAIN", () -> {
            startActivity(new Intent(this, SetupActivity.class).putExtra(EXTRA_SETUP, true));
            finish();
        }, () -> "Choose the game folder again.");
        boolean first = true;
        for (TextView t : new TextView[] { l, c, options, again }) {
            if (t == null) continue;
            if (first) { col.addView(t, gap); first = false; }
            else if (t == options) {
                LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(-2, -2);
                g.topMargin = (int) (10 * dp);
                col.addView(t, g);
            } else col.addView(t);
        }
        addFooter(col);

        // Behind the menu, from the game's own art gallery: the police station's main hall, and
        // Leon and Claire at the sides, the one chosen lit (Gallery; plain black without them).
        Backdrop bg = new Backdrop(this, 0.5f, true);
        FrameLayout root = stage(bg, col);
        bg.show(Gallery.hall(gameDir), true);
        android.widget.ImageView leonFig = figure(root, l != null ? Gallery.figure(gameDir, Gallery.LEON) : null, false);
        android.widget.ImageView claireFig = figure(root, c != null ? Gallery.figure(gameDir, Gallery.CLAIRE) : null, true);
        menu.onSelect = t -> {
            light(leonFig, t == l ? 1f : t == c ? 0.32f : 0.55f);
            light(claireFig, t == c ? 1f : t == l ? 0.32f : 0.55f);
        };
        boolean lastClaire = c != null && GameActivity.EXE_CLAIRE.equals(prefs.getString(PREF_LAST, ""));
        menu.select(backFromOptions ? menu.items.indexOf(options) : lastClaire && l != null ? 1 : 0);
        backFromOptions = false;
    }

    /** Set when the options page goes back, so the menu comes back with OPTIONS chosen. */
    private boolean backFromOptions;

    /** The settings, on a page of their own under the menu. */
    private void showOptions() {
        float dp = dp();
        menu = new Menu();
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        title(col, "OPTIONS");

        TextView picture = setting("PICTURE", GameActivity.PREF_ASPECT, GameActivity.ASPECTS,
                new String[] { "STRETCH", "4 : 3", "ZOOM" }, new String[] {
                        "The whole picture, stretched to fill the screen.",
                        "The whole picture at its own shape, with bars at the sides.",
                        "Fills the screen at its own shape: the top and bottom are cut off." });
        TextView scaling = setting("SCALING", GameActivity.PREF_SCALE, GameActivity.SCALES,
                new String[] { "SHARP", "SMOOTH", "CRT" }, new String[] {
                        "Crisp pixels, evenly sized.",
                        "Softened, without visible pixels.",
                        "Crisp, with the lines of an old television." });
        TextView resolution = setting("RESOLUTION", GameActivity.PREF_RESOLUTION, GameActivity.RESOLUTIONS,
                new String[] { "ORIGINAL", "2×  640 × 480", "3×  960 × 720", "4×  1280 × 960" }, new String[] {
                        "Models and effects drawn at the game's own 320 × 240.",
                        "Models and effects drawn at twice the size: smoother edges and finer detail. "
                                + "The work is the GPU's; backgrounds stay as they were made.",
                        "Models and effects at three times the size: smoother still. "
                                + "The work is the GPU's; backgrounds stay as they were made.",
                        "Models and effects at four times the size: the smoothest edges. "
                                + "The GPU works hardest; backgrounds stay as they were made." });
        TextView tracker = setting("TRACKER", GameActivity.PREF_TRACKER, GameActivity.TRACKERS,
                new String[] { "MAP", "STATUS", "OFF" }, new String[] {
                        "The map, your condition and your items on the bottom screen.",
                        "The bottom screen as the status screen: your condition, weapon and items. MAP turns it to the map.",
                        "The bottom screen stays black." });
        TextView mini = setting("MINI MAP", GameActivity.PREF_MINIMAP, GameActivity.MINIMAPS,
                new String[] { "AUTO", "ON", "OFF" }, new String[] {
                        "The map over the game when the device has no second screen.",
                        "The map in the top-left corner of the game. Tap it to make it bigger.",
                        "No map over the game." });
        TextView touch = setting("TOUCH", TouchPad.PREF_MODE, TouchPad.MODES,
                new String[] { "AUTO", "ON", "OFF" }, new String[] {
                        "On-screen controls when no controller is connected.",
                        "On-screen controls always. The gear at the top changes their layout.",
                        "No on-screen controls." });
        TextView quick = setting("QUICK TURN", GameActivity.PREF_QUICKTURN, GameActivity.QUICKTURNS,
                new String[] { "ON", "OFF" }, new String[] {
                        "Back and run together turn you round, as in RE3.",
                        "No quick turn: back and run walk you backwards, as in the original game." });
        TextView controls = setting("CONTROLS", GameActivity.PREF_CONTROLS, GameActivity.CONTROLS,
                new String[] { "CLASSIC", "MODERN" }, new String[] {
                        "Tank controls, as in the original game: up walks the way you face, left and right turn.",
                        "The left stick moves you the way it points on screen. The d-pad stays classic." });
        TextView perf = setting("PERFORMANCE", GameActivity.PREF_PERF, GameActivity.PERFS,
                new String[] { "OFF", "ON" }, new String[] {
                        "No frame counter over the game.",
                        "Frames a second and frame times in the top-right corner. The game runs at 30 (33 ms a frame)." });
        Runnable back = () -> { backFromOptions = true; showMenu(); };
        TextView done = menu.add("BACK", back, () -> "Back to the games.");
        menu.back = back;
        // The settings on a dark panel, names on the left and values lined up on the right.
        TextView[] rows = { picture, scaling, resolution, tracker, mini, touch, quick, controls, perf };
        int w = 0;
        for (TextView t : rows) w = Math.max(w, ((OptionRow) t).need(48 * dp));
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (10 * dp);
        panel.setPadding(pad, pad, pad, pad);
        android.graphics.drawable.GradientDrawable shade = new android.graphics.drawable.GradientDrawable();
        shade.setColor(0xB0000000);
        shade.setCornerRadius(12 * dp);
        panel.setBackground(shade);
        for (TextView t : rows) panel.addView(t, new LinearLayout.LayoutParams(w, -2));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.topMargin = (int) (18 * dp);
        col.addView(panel, gap);
        LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(-2, -2);
        g.topMargin = (int) (10 * dp);
        col.addView(done, g);
        addFooter(col);

        Backdrop bg = new Backdrop(this, 0.5f, true);
        stage(bg, col);
        bg.show(Gallery.hall(gameDir), true);
        menu.select(0);
    }

    /** The help line under the menu and the keys it takes. */
    private void addFooter(LinearLayout col) {
        float dp = dp();
        TextView help = text(13, PALE);
        help.setPadding(0, (int) (14 * dp), 0, (int) (4 * dp));
        help.setMinLines(1);
        col.addView(help);
        menu.help = help;

        TextView keys = text(11, DIM);
        keys.setLetterSpacing(0.15f);
        keys.setText(menu.back != null ? "▲ ▼  MOVE      ◀ ▶  CHANGE      Ⓐ  SELECT      Ⓑ  BACK"
                : "▲ ▼  MOVE      Ⓐ  SELECT");
        col.addView(keys);
    }

    /** A character's picture standing at one side of the start screen, under the menu; null when
     *  there is no picture. */
    private android.widget.ImageView figure(FrameLayout root, android.graphics.Bitmap bm, boolean right) {
        if (bm == null) return null;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int h = (int) (sh * 0.9f), w = h * bm.getWidth() / bm.getHeight();
        android.widget.ImageView v = new android.widget.ImageView(this);
        v.setImageBitmap(bm);
        v.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
        v.setAlpha(0f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h,
                Gravity.BOTTOM | (right ? Gravity.RIGHT : Gravity.LEFT));
        int side = (int) (sw * 0.07f);
        if (right) lp.rightMargin = side; else lp.leftMargin = side;
        root.addView(v, 1, lp);                         // over the backdrop, under the menu
        return v;
    }

    /** Each figure's light (1 lit, lower darker and greyer) and the change under way. */
    private final Map<View, float[]> lights = new java.util.HashMap<>();
    private final Map<View, android.animation.ValueAnimator> lighting = new java.util.HashMap<>();

    /** Brings a figure to a light, from 1 (as painted) down: darker and greyer, never see-through. */
    private void light(android.widget.ImageView v, float to) {
        if (v == null) return;
        if (v.getAlpha() == 0f) v.animate().alpha(1f).setDuration(500).start();
        float[] now = lights.computeIfAbsent(v, k -> new float[] { to });
        android.animation.ValueAnimator old = lighting.get(v);
        if (old != null) old.cancel();
        android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(now[0], to).setDuration(300);
        a.addUpdateListener(x -> {
            now[0] = (float) x.getAnimatedValue();
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setSaturation(0.25f + 0.75f * now[0]);
            android.graphics.ColorMatrix dark = new android.graphics.ColorMatrix();
            dark.setScale(now[0], now[0], now[0], 1f);
            m.postConcat(dark);
            v.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
        });
        lighting.put(v, a);
        a.start();
    }

    /** A start-screen setting: left, right, A or a tap steps through its values (kept in prefs,
     *  read by GameActivity). */
    private TextView setting(String name, String pref, String[] values, String[] shown, String[] helps) {
        java.util.function.IntSupplier at = () -> {
            String v = prefs.getString(pref, values[0]);
            for (int i = 0; i < values.length; i++) if (values[i].equals(v)) return i;
            return 0;
        };
        java.util.function.IntConsumer step = d -> {
            prefs.edit().putString(pref, values[(at.getAsInt() + d + values.length) % values.length]).apply();
            menu.refresh();
        };
        float dp = dp();
        OptionRow t = new OptionRow(this, name, () -> shown[at.getAsInt()], shown, PALE, 0x48C0141C);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setTextColor(DIM);
        t.setTypeface(SERIF);
        t.setLetterSpacing(0.12f);
        t.setPadding((int) (20 * dp), (int) (3 * dp), (int) (20 * dp), (int) (3 * dp));
        menu.add(t, () -> step.accept(1), () -> helps[at.getAsInt()]);
        menu.side(t, step, null);
        return t;
    }

    // ---------------------------------------------------------------- the menu

    /**
     * A menu like the game's: the choice glows, the d-pad (or stick) moves it, A, Start or Enter
     * takes it, and a tap does both. Android's own focus isn't used: in touch mode it would need
     * two taps.
     */
    private final class Menu {
        final List<TextView> items = new ArrayList<>();
        private final List<Runnable> takes = new ArrayList<>();
        private final List<java.util.function.Supplier<String>> helps = new ArrayList<>();
        private final Map<TextView, java.util.function.IntConsumer> sides = new java.util.HashMap<>();
        private final Map<TextView, java.util.function.Supplier<String>> labels = new java.util.HashMap<>();
        TextView help;
        /** B (or Back) on a page under the menu: back to it. Null on the menu itself. */
        Runnable back;
        private int sel = -1;
        private android.animation.ObjectAnimator pulse;

        TextView add(String label, Runnable take, java.util.function.Supplier<String> helpText) {
            float dp = dp();
            TextView t = text(20, DIM);
            t.setTypeface(SERIF);
            t.setLetterSpacing(0.2f);
            t.setText(label);
            t.setPadding((int) (24 * dp), (int) (3 * dp), (int) (24 * dp), (int) (3 * dp));
            return add(t, take, helpText);
        }

        /** An item made elsewhere (an OptionRow). */
        TextView add(TextView t, Runnable take, java.util.function.Supplier<String> helpText) {
            int i = items.size();
            t.setOnClickListener(v -> { if (usable(i)) { select(i); take.run(); } });
            t.setFocusable(false);
            t.setDefaultFocusHighlightEnabled(false);
            items.add(t);
            takes.add(take);
            helps.add(helpText);
            return t;
        }

        /** A setting: left and right step it, and its label shows the value. */
        void side(TextView t, java.util.function.IntConsumer step, java.util.function.Supplier<String> label) {
            sides.put(t, step);
            if (label == null) return;                   // an OptionRow draws its own value
            labels.put(t, label);
            t.setText(label.get());
        }

        private boolean usable(int i) {
            TextView t = items.get(i);
            return !launching && t.isEnabled() && t.getVisibility() == View.VISIBLE;
        }

        void select(int i) {
            if (i < 0 || i >= items.size()) return;
            sel = i;
            refresh();
            if (onSelect != null) onSelect.accept(items.get(i));
        }

        /** Told each time the choice moves, with the item chosen. */
        java.util.function.Consumer<TextView> onSelect;

        void refresh() {
            float dp = dp();
            for (int i = 0; i < items.size(); i++) {
                TextView t = items.get(i);
                if (labels.containsKey(t)) t.setText(labels.get(t).get());
                boolean on = i == sel && t.isEnabled();
                t.setTextColor(on ? Color.WHITE : t.isEnabled() ? DIM : 0xFF4A4644);
                t.setShadowLayer(on ? 14 * dp : 4 * dp, 0, 0, on ? GLOW : 0xFF000000);
                t.setAlpha(1f);
                if (t instanceof OptionRow) ((OptionRow) t).setChosen(on);
            }
            if (pulse != null) pulse.cancel();
            if (sel >= 0 && items.get(sel).isEnabled()) {
                pulse = android.animation.ObjectAnimator.ofFloat(items.get(sel), View.ALPHA, 1f, 0.72f);
                pulse.setDuration(900);
                pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                pulse.start();
            }
            if (help != null) help.setText(sel >= 0 && helps.get(sel) != null ? helps.get(sel).get() : "");
        }

        private void move(int d) {
            for (int i = sel + d; i >= 0 && i < items.size(); i += d)
                if (usable(i)) { select(i); return; }
        }

        boolean key(KeyEvent e) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_UP: if (down) move(-1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: if (down) move(1); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT: {
                    java.util.function.IntConsumer st = sel >= 0 && usable(sel) ? sides.get(items.get(sel)) : null;
                    if (down && st != null) st.accept(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                    return true;
                }
                case KeyEvent.KEYCODE_BUTTON_A:
                case KeyEvent.KEYCODE_BUTTON_START:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                    if (!down && sel >= 0 && usable(sel)) takes.get(sel).run();
                    return true;
                case KeyEvent.KEYCODE_BUTTON_B:
                case KeyEvent.KEYCODE_BACK:
                    if (back == null || launching) return false;
                    if (!down) back.run();
                    return true;
                default:
                    return false;
            }
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (menu != null && menu.key(e)) return true;
        return super.dispatchKeyEvent(e);
    }

    private void launch(String exe) {
        if (launching) return;
        launching = true;
        prefs.edit().putString(PREF_LAST, exe).apply();
        // Fade to black, as the game does between screens, then start it.
        View root = findViewById(android.R.id.content);
        root.animate().alpha(0f).setDuration(350).withEndAction(() -> {
            startActivity(new Intent(this, GameActivity.class)
                    .putExtra(GameActivity.EXTRA_EXE, exe)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            overridePendingTransition(0, 0);
        }).start();
    }

    /** The exe was copied, and this APK has its library (the public APK: made on this device). */
    private boolean playable(String exe) {
        if (!new File(gameDir, exe).isFile()) return false;
        if (BuildConfig.ON_DEVICE) return OnDeviceBuild.ready(this, OnDeviceBuild.Game.of(exe));
        return new File(getApplicationInfo().nativeLibraryDir, "lib" + GameActivity.library(exe) + ".so").isFile();
    }

    // ---------------------------------------------------------------- checks

    private boolean gameReady(File dir) {
        if (!playable(GameActivity.EXE_LEON) && !playable(GameActivity.EXE_CLAIRE)) return false;
        if (BuildConfig.ON_DEVICE && !gamesBuilt()) return false;
        return filesReady(dir);
    }

    /** The game files are in the app: an exe and the game's folders. */
    private static boolean filesReady(File dir) {
        if (!new File(dir, GameActivity.EXE_LEON).isFile() && !new File(dir, GameActivity.EXE_CLAIRE).isFile()) return false;
        for (String d : DIRS) if (!new File(dir, d).isDirectory()) return false;
        return true;
    }

    // ---------------------------------------------------------------- the game (public APK)

    /** Every exe in the app has its game: in the APK, or (the public APK) made on this device. */
    private boolean gamesBuilt() {
        if (!BuildConfig.ON_DEVICE) return true;
        for (OnDeviceBuild.Game g : OnDeviceBuild.Game.values())
            if (new File(gameDir, g.exe).isFile() && !OnDeviceBuild.ready(this, g)) return false;
        return true;
    }

    /** The public APK has no game code: it makes each game's library from its exe now in the app.
     *  Leon's and Claire's games are made side by side: the lifter runs on one core each, and
     *  their compiles share one pool. The bar shows both together, the words the first game's
     *  steps until it is done. */
    private void buildGames() throws Exception {
        if (!BuildConfig.ON_DEVICE) return;
        List<OnDeviceBuild.Game> todo = new ArrayList<>();
        for (OnDeviceBuild.Game g : OnDeviceBuild.Game.values())
            if (new File(gameDir, g.exe).isFile() && !OnDeviceBuild.ready(this, g)) todo.add(g);
        if (todo.isEmpty()) return;
        ui.post(() -> bar.setProgress(0));
        int n = todo.size();
        double[] frac = new double[n];
        boolean[] over = new boolean[n];
        java.util.concurrent.ExecutorService pool = OnDeviceBuild.compilePool(this);
        java.util.concurrent.ExecutorService games = java.util.concurrent.Executors.newFixedThreadPool(n);
        List<java.util.concurrent.Future<?>> running = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final int k = i;
            final OnDeviceBuild.Game g = todo.get(i);
            running.add(games.submit(() -> {
                buildGame(g, pool, new OnDeviceBuild.Progress() {
                    @Override public void step(String text) {
                        boolean mine;
                        synchronized (frac) { mine = k == 0 || over[0]; }
                        if (mine) say(text);
                    }
                    @Override public void fraction(double f) {
                        double sum = 0;
                        synchronized (frac) {
                            frac[k] = f;
                            if (f >= 1) over[k] = true;
                            for (double x : frac) sum += x;
                        }
                        progress((long) (sum / n * 1000), 1000);
                    }
                });
                return null;
            }));
        }
        try {
            for (java.util.concurrent.Future<?> f : running) f.get();
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        } finally {
            games.shutdownNow();
            pool.shutdownNow();
        }
    }

    private void buildGame(OnDeviceBuild.Game g, java.util.concurrent.ExecutorService pool,
                           OnDeviceBuild.Progress p) throws Exception {
        try {
            OnDeviceBuild.build(this, g, new File(gameDir, g.exe), pool, p);
        } catch (Exception e) {
            Log.w(TAG, "on-device build failed", e);
            throw new SetupException("Making " + g.shown + " failed: " + e.getMessage()
                    + "\nThe details are in Android/data/" + getPackageName() + "/files/" + g.log() + ".");
        }
    }

    // ---------------------------------------------------------------- import

    /** A file or folder in the chosen tree. */
    private static final class Doc {
        final String id, name; final boolean dir; final long size;
        Doc(String id, String name, boolean dir, long size) { this.id = id; this.name = name; this.dir = dir; this.size = size; }
    }

    private List<Doc> list(Uri tree, String parentId) {
        List<Doc> out = new ArrayList<>();
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
        try (Cursor c = getContentResolver().query(kids, cols, null, null, null)) {
            while (c != null && c.moveToNext())
                out.add(new Doc(c.getString(0), c.getString(1),
                        DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2)), c.isNull(3) ? -1 : c.getLong(3)));
        }
        return out;
    }

    private static Doc find(List<Doc> docs, String name) {
        for (Doc d : docs) if (d.name != null && d.name.equalsIgnoreCase(name)) return d;
        return null;
    }

    /** Every file under a folder, keyed by its path below the game folder. */
    private void addTree(Uri tree, Doc dir, String prefix, Map<String, Doc> out) {
        for (Doc d : list(tree, dir.id)) {
            String path = prefix + "/" + d.name;
            if (d.dir) addTree(tree, d, path, out); else out.put(path, d);
        }
    }

    private void importFrom(Uri tree) throws Exception {
        say("Looking at the folder…");
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        List<Doc> top = list(tree, rootId);
        if (find(top, GameActivity.EXE_LEON) == null && find(top, GameActivity.EXE_CLAIRE) == null)
            for (Doc d : top)                               // the folder above the game's?
                if (d.dir) {
                    List<Doc> sub = list(tree, d.id);
                    if (find(sub, GameActivity.EXE_LEON) != null) { top = sub; break; }
                }
        Doc leon = find(top, GameActivity.EXE_LEON), claire = find(top, GameActivity.EXE_CLAIRE);
        if (leon == null && claire == null)
            throw new SetupException("No LeonU.exe in that folder. Choose the folder of your GOG "
                    + "Resident Evil 2 (the one with LeonU.exe, ClaireU.exe and the Common folder).");
        boolean leonOk = leon != null && accepted(readAll(tree, leon), BuildConfig.LEON_EXE_SHA256);
        boolean claireOk = claire != null && accepted(readAll(tree, claire), BuildConfig.CLAIRE_EXE_SHA256);
        if (!leonOk && !claireOk) {
            byte[] any = readAll(tree, leon != null ? leon : claire);
            throw new SetupException("That LeonU.exe isn't the GOG one this app was built from. "
                    + (sizeOfImage(any) == GOG_SIZE_OF_IMAGE ? "It may be a different version or patched."
                    : "Only the GOG release is supported."));
        }

        Map<String, Doc> copy = new LinkedHashMap<>();
        if (leonOk) copy.put(GameActivity.EXE_LEON, leon);
        if (claireOk) copy.put(GameActivity.EXE_CLAIRE, claire);
        for (String name : DIRS) {
            Doc d = find(top, name);
            if (d == null || !d.dir) throw new SetupException("The " + name + " folder is missing from that folder: the copy isn't complete.");
            addTree(tree, d, name, copy);
        }
        Doc sv = find(top, "Saves");
        if (sv != null && sv.dir && !hasSaves(new File(gameDir, "Saves"))) addTree(tree, sv, "Saves", copy);

        long total = 0;
        for (Doc d : copy.values()) total += Math.max(d.size, 0);
        long free = new StatFs(gameDir.getPath()).getAvailableBytes();
        if (free < total + (50L << 20))
            throw new SetupException(String.format(Locale.ROOT, "Not enough space: %d MB needed, %d MB free.",
                    (total >> 20) + 50, free >> 20));

        long done = 0;
        int n = 0;
        for (Map.Entry<String, Doc> e : copy.entrySet()) {
            File dst = new File(gameDir, e.getKey());
            Doc d = e.getValue();
            if (++n % 25 == 0 || e.getKey().endsWith(".exe")) say("Copying " + e.getKey() + "…");
            if (dst.isFile() && d.size >= 0 && dst.length() == d.size && !e.getKey().endsWith(".exe")) {
                done += d.size;                              // already here (an earlier, interrupted setup)
                progress(done, total);
                continue;
            }
            final long base = done;
            final long all = total;
            copyDoc(tree, d, dst, b -> progress(base + b, all));
            done += Math.max(d.size, 0);
            progress(done, total);
        }
        new File(gameDir, "Saves").mkdirs();
        say("Game files copied.");
        Log.i(TAG, "imported " + copy.size() + " files, " + (total >> 20) + " MB");
    }

    private static boolean hasSaves(File dir) {
        String[] names = dir.list();
        return names != null && names.length > 0;
    }

    /** Only the exe this build was made from (its library is that exe, recompiled). */
    private static boolean accepted(byte[] exe, String want) throws Exception {
        if (want.isEmpty()) return BuildConfig.ON_DEVICE && sizeOfImage(exe) == GOG_SIZE_OF_IMAGE;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest(exe)) hex.append(String.format("%02x", b));
        return hex.toString().equals(want);
    }

    private static int sizeOfImage(byte[] d) {
        if (d.length < 0x40) return -1;
        int pe = s32(d, 0x3C);
        return pe > 0 && pe + 0x54 <= d.length ? s32(d, pe + 0x50) : -1;
    }

    private static int s32(byte[] d, int o) {
        return (d[o] & 0xFF) | (d[o + 1] & 0xFF) << 8 | (d[o + 2] & 0xFF) << 16 | (d[o + 3] & 0xFF) << 24;
    }

    private interface Progress { void at(long bytes); }

    private void copyDoc(Uri tree, Doc d, File dst, Progress p) throws IOException {
        dst.getParentFile().mkdirs();
        File tmp = new File(dst.getPath() + ".part");
        ContentResolver cr = getContentResolver();
        try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id));
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IOException("can't open " + d.name);
            byte[] buf = new byte[1 << 20];
            long n = 0, shown = 0;
            for (int r; (r = in.read(buf)) > 0; ) {
                out.write(buf, 0, r);
                n += r;
                if (n - shown >= (4 << 20)) { p.at(n); shown = n; }
            }
        }
        if (dst.exists() && !dst.delete()) throw new IOException("can't replace " + dst);
        if (!tmp.renameTo(dst)) throw new IOException("can't write " + dst);
    }

    private byte[] readAll(Uri tree, Doc d) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, d.id))) {
            if (in == null) throw new IOException("can't open " + d.name);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            for (int r; (r = in.read(buf)) > 0; ) out.write(buf, 0, r);
            return out.toByteArray();
        }
    }
}
