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
import com.re2thor.hud.MiniMap;
import com.re2thor.hud.Tracker;

import org.libsdl.app.SDLActivity;

/** Runs a lifted game (libleon.so or libclaire.so) on SDL2. The game files are the user's own GOG
 *  copy, copied to this app's external files folder. */
public class GameActivity extends SDLActivity {
    /** How long Select + Start are held to bring up the leave panel. */
    private static final long LEAVE_HOLD_MS = 1000;
    /** How long the window gets to draw its first frame, and how many restarts that may take. */
    private static final long FIRST_FRAME_MS = 5000;
    private static final int FIRST_FRAME_TRIES = 2;
    static final String EXTRA_TRIES = "tries";
    /** Which game: LeonU.exe (the default) or ClaireU.exe. */
    public static final String EXTRA_EXE = "exe";
    public static final String EXE_LEON = "LeonU.exe", EXE_CLAIRE = "ClaireU.exe";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable holdLeave = this::askLeave;
    private final Runnable drawCheck = this::checkDrawn;
    private final Window.OnFrameMetricsAvailableListener frames = (w, metrics, dropped) -> ui.post(this::firstFrame);
    private boolean selectDown, startDown, leaveArmed, drewFrame, started;
    private HudPresentation hud;
    private Tracker tracker;
    private android.view.View miniMap;
    private TouchPad touch;

    /** Watches for Select + Start held together (the game still gets every key), and Back. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (touch != null && fromController(e.getSource())) touch.controllerUsed();
        int k = e.getKeyCode();
        // Back (the device's key or gesture, never the controller's B): ask whether to leave.
        // Taken when it is let go, so the panel doesn't see the same press.
        if (k == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) askLeave();
            return true;
        }
        if (k == KeyEvent.KEYCODE_BUTTON_SELECT || k == KeyEvent.KEYCODE_BUTTON_START) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            if (k == KeyEvent.KEYCODE_BUTTON_SELECT) selectDown = down; else startDown = down;
            if (selectDown && startDown) {
                if (!leaveArmed) { leaveArmed = true; ui.postDelayed(holdLeave, LEAVE_HOLD_MS); }
            } else if (leaveArmed) {
                leaveArmed = false;
                ui.removeCallbacks(holdLeave);
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent e) {
        if (touch != null && fromController(e.getSource())) touch.controllerUsed();
        return super.dispatchGenericMotionEvent(e);
    }

    private static boolean fromController(int source) {
        return (source & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD
                || (source & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK;
    }

    /**
     * The touch controls, laid out for RE2's buttons (re2_pad.c): A action and fire, B dash and
     * cancel, RB draw (aim) the weapon, Start the status screen, Y the map, Back skip a movie.
     * AIM FIRE aims, then fires while held. Back and dash together still turn the player round.
     */
    private static TouchPad.Control[] touchControls() {
        int aim = TouchPad.bit(TouchPad.RB), fire = TouchPad.bit(TouchPad.A);
        return new TouchPad.Control[] {
            TouchPad.Control.stick(0.13f, 0.66f, 0.38f),
            TouchPad.Control.button("action", "ACTION", fire, 0.90f, 0.70f, 0.19f),
            TouchPad.Control.button("run", "RUN", TouchPad.bit(TouchPad.B), 0.77f, 0.84f, 0.17f),
            TouchPad.Control.button("aim", "AIM", aim, 0.78f, 0.55f, 0.17f),
            TouchPad.Control.combo("aimfire", "AIM\nFIRE", aim, fire, 0.90f, 0.44f, 0.17f),
            TouchPad.Control.button("items", "ITEMS", TouchPad.bit(TouchPad.START), 0.94f, 0.10f, 0.12f),
            TouchPad.Control.button("map", "MAP", TouchPad.bit(TouchPad.Y), 0.82f, 0.10f, 0.12f),
            TouchPad.Control.button("skip", "SKIP", TouchPad.bit(TouchPad.BACK), 0.66f, 0.10f, 0.12f),
        };
    }


    private void restart(int tries) {
        closeHud();
        startActivity(new Intent(this, RestartActivity.class)
                .putExtra(RestartActivity.EXTRA_PID, Process.myPid())
                .putExtra(EXTRA_TRIES, tries)
                .putExtra(EXTRA_EXE, exe())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Process.killProcess(Process.myPid());
    }

    private LeaveDialog leaveDialog;

    /** The leave panel: Back, or Select + Start held. The panel takes the keys from here on, so
     *  the held pair is forgotten (their releases still reach the game, through the panel). */
    private void askLeave() {
        leaveArmed = selectDown = startDown = false;
        if (!drewFrame || (leaveDialog != null && leaveDialog.isShowing())) return;
        leaveDialog = new LeaveDialog(this, this::leave);
        leaveDialog.show();
    }

    /** Back to the app's menu (the start screen, or the Collection's): the game's process ends,
     *  and RestartActivity opens the menu once it is gone. */
    private void leave() {
        Log.i("re2", "back to the menu");
        closeHud();
        startActivity(new Intent(this, RestartActivity.class)
                .putExtra(RestartActivity.EXTRA_PID, Process.myPid())
                .putExtra(RestartActivity.EXTRA_MENU, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Process.killProcess(Process.myPid());
    }

    /**
     * Now and then the window's first frame fails to draw (the graphics driver can't map its
     * buffer); Android then keeps the game's picture hidden for as long as the app runs. Nothing
     * brings that window back, so the app starts again.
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
    /** The TRACKER setting: the map page ("on", as it was stored before STATUS), the status page,
     *  or off, which leaves the bottom screen black. */
    public static final String PREF_TRACKER = "tracker", TRACKER_STATUS = "status", TRACKER_OFF = "off";
    public static final String[] TRACKERS = { "on", TRACKER_STATUS, TRACKER_OFF };

    static boolean trackerStatus(android.content.Context c) {
        return TRACKER_STATUS.equals(c.getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE)
                .getString(PREF_TRACKER, TRACKERS[0]));
    }

    /** RESOLUTION: Direct3D drawn 1 to 4 times the game's 320x240 on the GPU (re2_gles.c,
     *  RE2_RESOLUTION; pcrecomp patch 0016). The game's own size by default. */
    public static final String PREF_RESOLUTION = "resolution";
    public static final String[] RESOLUTIONS = { "1", "2", "3", "4" };

    /** QUICK TURN: back and dash together turn the player round (re2_pad.c). On by default. */
    public static final String PREF_QUICKTURN = "quickturn";
    public static final String[] QUICKTURNS = { "on", "off" };

    /** CONTROLS: CLASSIC (tank) or MODERN, where the left stick moves the player the way it
     *  points on screen (re2_pad.c). Classic by default. */
    public static final String PREF_CONTROLS = "controls";
    public static final String[] CONTROLS = { "classic", "modern" };

    /** The exe the host runs (re2_main.c), then the picture settings as RE2_ASPECT, RE2_SCALE and
     *  RE2_RESOLUTION, QUICK TURN as RE2_QUICKTURN and CONTROLS as RE2_CONTROLS (re2.env still
     *  has the last word). */
    @Override
    protected String[] getArguments() {
        android.content.SharedPreferences p = getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE);
        return new String[] { exe(),
                "RE2_ASPECT=" + p.getString(PREF_ASPECT, ASPECTS[0]),
                "RE2_SCALE=" + p.getString(PREF_SCALE, SCALES[0]),
                "RE2_RESOLUTION=" + p.getString(PREF_RESOLUTION, RESOLUTIONS[0]),
                "RE2_QUICKTURN=" + ("off".equals(p.getString(PREF_QUICKTURN, QUICKTURNS[0])) ? "0" : "1"),
                "RE2_CONTROLS=" + p.getString(PREF_CONTROLS, CONTROLS[0]) };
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
        if (!TouchPad.MODE_OFF.equals(TouchPad.mode(this))) {
            touch = new TouchPad(this, touchControls());
            addContentView(touch, new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (perfShown(this))
            addContentView(new PerfOverlay(this), new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.TOP | android.view.Gravity.END));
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
        closeHud();
        super.onStop();
    }

    private void closeHud() {
        if (hud != null) hud.dismiss();
        hud = null;
        if (miniMap != null) {
            MiniMap.release(tracker, miniMap);
            ((android.view.ViewGroup) miniMap.getParent()).removeView(miniMap);
            miniMap = null;
        }
        if (tracker != null) tracker.stop();
    }

    /** The tracker (com.re2thor.hud): on the bottom screen when there is one, and as the
     *  mini-map over the game when MINI MAP asks for it. Both are fed by one Tracker. */
    private void showHud() {
        if (hud != null || miniMap != null) return;
        Display bottom = HudPresentation.findDisplay(this, getDisplay());
        String mm = miniMapMode(this);
        boolean mini = MINIMAP_ON.equals(mm) || (MINIMAP_AUTO.equals(mm) && bottom == null);
        if (bottom == null && !mini) { Log.i("re2", "no second screen and no mini-map: no tracker"); return; }
        if (tracker == null) tracker = new Tracker(GameFiles.dir(this));
        tracker.start();
        if (bottom != null) {
            try {
                hud = new HudPresentation(this, bottom, tracker, trackerStatus(this));
                hud.setOnDismissListener(d -> { if (hud == d) hud = null; });
                hud.show();
                if (!trackerShown(this)) hide(hud);
            } catch (WindowManager.InvalidDisplayException e) {
                Log.w("re2", "tracker could not open on display " + bottom.getDisplayId(), e);
                hud = null;
            }
        }
        if (mini) {
            miniMap = MiniMap.create(this, tracker);
            android.view.ViewGroup content = findViewById(android.R.id.content);
            // over the touch controls (clear of them): a tap on the panel is the map's, the rest goes through
            content.addView(miniMap, new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    /** MINI MAP: the tracker's map over the game, in its top-left corner. AUTO when there is no
     *  bottom screen, ON always, OFF never. */
    public static final String PREF_MINIMAP = "minimap", MINIMAP_AUTO = "auto", MINIMAP_ON = "on", MINIMAP_OFF = "off";
    public static final String[] MINIMAPS = { MINIMAP_AUTO, MINIMAP_ON, MINIMAP_OFF };

    public static String miniMapMode(android.content.Context c) {
        String m = c.getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE).getString(PREF_MINIMAP, MINIMAP_AUTO);
        for (String s : MINIMAPS) if (s.equals(m)) return s;
        return MINIMAP_AUTO;
    }

    /** PERFORMANCE: the frame rate over the game (PerfOverlay). Off by default. */
    public static final String PREF_PERF = "perf";
    public static final String[] PERFS = { "off", "on" };

    public static boolean perfShown(android.content.Context c) {
        return "on".equals(c.getSharedPreferences(GameFiles.prefs(PREFS), MODE_PRIVATE).getString(PREF_PERF, "off"));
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
