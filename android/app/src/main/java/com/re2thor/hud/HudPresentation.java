package com.re2thor.hud;

import android.app.Presentation;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.WindowManager;

import java.io.File;

/**
 * The tracker on the Thor's bottom screen: the game's own floor map, health and items, read
 * straight from the game's memory (re2_hud.c), in the design of RE3's tracker. A Presentation
 * owned by the game's activity, never focusable, so the controller stays with the game.
 *
 * The game keeps which rooms were seen and which floor maps were found in the save itself, so
 * there is nothing for the tracker to record (RE3's needs its Progress for that): a load shows
 * that save's map. The map pictures are the game's own, which it unpacks into tracker/ in the
 * game folder the first time it runs. Drag and pinch the map; double-tap (or the corner button)
 * to have the map fill the screen.
 */
public final class HudPresentation extends Presentation {
    private static final long POLL_MS = 66;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final File gameDir;
    private HudView view;
    private boolean mapsRead;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            GameState s = NativeState.read();
            if (s != null) {
                // the game (re)writes tracker/ once a run, a few seconds in: read it after that
                if (s.exported && !mapsRead) {
                    mapsRead = true;
                    view.setGameMap(GameMap.load(new File(gameDir, "tracker")));
                }
                view.setConnected(s.game);
                view.setState(s);
                if (!view.hasHeartbeat()) view.setHeartbeat(NativeState.readHeartbeat());
            } else {
                view.setConnected(false);
            }
            ui.postDelayed(this, POLL_MS);
        }
    };

    /** The bottom screen (a presentation display other than the one the game is on), or null.
     *  Not another app's private or switched-off display (an emulator may keep a hidden one). */
    public static Display findDisplay(Context ctx, Display gameDisplay) {
        DisplayManager dm = ctx.getSystemService(DisplayManager.class);
        Display fallback = null;
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (gameDisplay != null && d.getDisplayId() == gameDisplay.getDisplayId()) continue;
            if ((d.getFlags() & Display.FLAG_PRIVATE) != 0) continue;
            if (d.getState() == Display.STATE_ON) return d;
            if (fallback == null) fallback = d;
        }
        return fallback;
    }

    public HudPresentation(Context outer, Display display, File gameDir) {
        super(outer, display);
        this.gameDir = gameDir;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new HudView(getContext());
        setContentView(view);
        view.setItems(new File(gameDir, "Common/Datu/itemall.bin"));
        view.setArrows(new File(gameDir, "Common/Datu/st0_pl.tim"));
        view.setGameMap(GameMap.load(new File(gameDir, "tracker")));
    }

    @Override
    protected void onStart() {
        super.onStart();
        ui.post(poll);
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(poll);
        super.onStop();
    }
}
