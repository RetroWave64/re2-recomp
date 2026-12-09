package com.re2thor.game;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import com.re2thor.hud.HudPresentation;

import org.libsdl.app.SDLActivity;

/** Runs a lifted game (libleon.so or libclaire.so) on SDL2. The game files are the user's own GOG
 *  copy, copied to this app's external files folder. */
public class GameActivity extends SDLActivity {
    /** How long Select + Start are held for a soft reset. */
    private static final long RESET_HOLD_MS = 2000;
    /** How long the window gets to draw its first frame, and how many restarts that may take. */
    private static final long FIRST_FRAME_MS = 5000;
    private static final int FIRST_FRAME_TRIES = 2;
    static final String EXTRA_TRIES = "tries";
    /** Which game: LeonU.exe (the default) or ClaireU.exe. */
    public static final String EXTRA_EXE = "exe";
    public static final String EXE_LEON = "LeonU.exe", EXE_CLAIRE = "ClaireU.exe";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable reset = this::softReset;
    private final Runnable drawCheck = this::checkDrawn;
    private final Window.OnFrameMetricsAvailableListener frames = (w, metrics, dropped) -> ui.post(this::firstFrame);
    private boolean selectDown, startDown, resetArmed, drewFrame, started;
    private HudPresentation hud;

    /** Watches for Select + Start held together (the game still gets every key). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_BUTTON_SELECT || k == KeyEvent.KEYCODE_BUTTON_START) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if (k == KeyEvent.KEYCODE_BUTTON_SELECT) selectDown = down; else startDown = down;
            if (selectDown && startDown) {
                if (!resetArmed) { resetArmed = true; ui.postDelayed(reset, RESET_HOLD_MS); }
            } else if (resetArmed) {
                resetArmed = false;
                ui.removeCallbacks(reset);
            }
        }
        return super.dispatchKeyEvent(e);
    }

    /** Soft reset: the app starts again (the game has no way back to its title of its own). */
    private void softReset() {
        resetArmed = false;
        Log.i("re2", "soft reset");
        restart(0);
    }

    private void restart(int tries) {
        if (hud != null) hud.dismiss();
        startActivity(new Intent(this, RestartActivity.class)
                .putExtra(RestartActivity.EXTRA_PID, Process.myPid())
                .putExtra(EXTRA_TRIES, tries)
                .putExtra(EXTRA_EXE, exe())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Process.killProcess(Process.myPid());
    }

    /**
     * Now and then the window's first frame fails to draw (the graphics driver can't map its
     * buffer); Android then keeps the game's picture hidden for as long as the app runs. Nothing
     * brings that window back, so the app starts again, as for a soft reset.
     */
    private void checkDrawn() {
        if (drewFrame) return;
        if (!hasWindowFocus()) { ui.postDelayed(drawCheck, FIRST_FRAME_MS); return; }
        int tries = getIntent().getIntExtra(EXTRA_TRIES, 0);
        if (tries >= FIRST_FRAME_TRIES) { Log.w("re2", "the window has not drawn; giving up restarting"); showHud(); return; }
        Log.w("re2", "the window has not drawn: restarting");
        restart(tries + 1);
    }

    private void firstFrame() {
        if (drewFrame) return;
        drewFrame = true;
        ui.removeCallbacks(drawCheck);
        getWindow().removeOnFrameMetricsAvailableListener(frames);
        if (started) showHud();
    }

    private String exe() {
        String e = getIntent().getStringExtra(EXTRA_EXE);
        return EXE_CLAIRE.equals(e) ? EXE_CLAIRE : EXE_LEON;
    }

    /** libleon.so is LeonU.exe, libclaire.so ClaireU.exe: each its own lifted exe. */
    public static String library(String exe) { return EXE_CLAIRE.equals(exe) ? "claire" : "leon"; }

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL2", library(exe()) };
    }

    /** The public APK (ON_DEVICE) runs the library the setup screen made on this device. */
    private String builtGame() { return getFilesDir() + "/game/lib" + library(exe()) + ".so"; }

    @Override
    public void loadLibraries() {
        if (!BuildConfig.ON_DEVICE) { super.loadLibraries(); return; }
        org.libsdl.app.SDL.loadLibrary("SDL2", this);
        System.load(builtGame());
    }

    @Override
    protected String getMainSharedObject() {
        return BuildConfig.ON_DEVICE ? builtGame() : super.getMainSharedObject();
    }

    /** The start screen's picture settings (SharedPreferences "start"). */
    public static final String PREFS = "start", PREF_ASPECT = "aspect", PREF_SCALE = "scale";
    public static final String[] ASPECTS = { "stretch", "4:3", "zoom" }, SCALES = { "sharp", "smooth", "crt" };
    /** The TRACKER setting: off leaves the bottom screen black. */
    public static final String PREF_TRACKER = "tracker", TRACKER_OFF = "off";
    public static final String[] TRACKERS = { "on", TRACKER_OFF };

    /** The exe the host runs (re2_main.c), then the picture settings as RE2_ASPECT and RE2_SCALE. */
    @Override
    protected String[] getArguments() {
        android.content.SharedPreferences p = getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE);
        return new String[] { exe(),
                "RE2_ASPECT=" + p.getString(PREF_ASPECT, ASPECTS[0]),
                "RE2_SCALE=" + p.getString(PREF_SCALE, SCALES[0]) };
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // The game's folder, for the native side: set before SDL starts the game's thread.
        try {
            android.system.Os.setenv(GameFiles.ENV_DIR, String.valueOf(GameFiles.dir(this)), true);
        } catch (android.system.ErrnoException e) {
            Log.w("game", "cannot set " + GameFiles.ENV_DIR, e);
        }
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Only frames the window really drew are reported.
        getWindow().addOnFrameMetricsAvailableListener(frames, ui);
        hideBars();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        // The tracker opens once the game's window has drawn, so the two don't start together.
        if (drewFrame) showHud();
    }

    @Override
    protected void onStop() {
        started = false;
        if (hud != null) hud.dismiss();
        hud = null;
        super.onStop();
    }

    /** The tracker on the bottom screen (com.re2thor.hud), when there is one. */
    private void showHud() {
        if (hud != null) return;
        Display bottom = HudPresentation.findDisplay(this, getDisplay());
        if (bottom == null) { Log.i("re2", "no second screen: no tracker"); return; }
        try {
            hud = new HudPresentation(this, bottom, GameFiles.dir(this));
            hud.setOnDismissListener(d -> { if (hud == d) hud = null; });
            hud.show();
            if (!trackerShown(this)) hide(hud);
        } catch (WindowManager.InvalidDisplayException e) {
            Log.w("re2", "tracker could not open on display " + bottom.getDisplayId(), e);
            hud = null;
        }
    }

    public static boolean trackerShown(android.content.Context c) {
        return !TRACKER_OFF.equals(c.getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE)
                .getString(PREF_TRACKER, TRACKERS[0]));
    }

    /** The tracker unseen: a black screen. It still follows the game, as when it is shown. */
    private static void hide(android.app.Presentation p) {
        p.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK));
        android.view.ViewGroup content = p.findViewById(android.R.id.content);
        if (content != null) for (int i = 0; i < content.getChildCount(); i++)
            content.getChildAt(i).setVisibility(android.view.View.INVISIBLE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!drewFrame) { ui.removeCallbacks(drawCheck); ui.postDelayed(drawCheck, FIRST_FRAME_MS); }
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(drawCheck);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideBars();
    }

    /** Full screen: the status and navigation bars away, back for a swipe from the edge. */
    private void hideBars() {
        getWindow().setDecorFitsSystemWindows(false);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        c.hide(WindowInsets.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }
}
