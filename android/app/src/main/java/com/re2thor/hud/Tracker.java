package com.re2thor.hud;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The tracker itself, apart from where it is shown: it reads the game's state from memory
 * (re2_hud.c) and feeds the views that show it, the bottom screen's (HudPresentation) and the
 * mini-map over the game (MiniMap).
 *
 * The game keeps which rooms were seen and which floor maps were found in the save itself, so
 * there is nothing for the tracker to record (RE3's needs its Progress for that): a load shows
 * that save's map. The map pictures are the game's own, which it unpacks into tracker/ in the
 * game folder the first time it runs.
 */
public final class Tracker {
    private static final long POLL_MS = 66;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final File gameDir;
    private final List<HudView> views = new ArrayList<>();
    private GameMap gameMap;
    private boolean mapsRead, running;

    public Tracker(File gameDir) {
        this.gameDir = gameDir;
        gameMap = GameMap.load(new File(gameDir, "tracker"));
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            GameState s = NativeState.read();
            if (s != null) {
                // the game (re)writes tracker/ once a run, a few seconds in: read it after that
                if (s.exported && !mapsRead) {
                    mapsRead = true;
                    gameMap = GameMap.load(new File(gameDir, "tracker"));
                    for (HudView v : views) v.setGameMap(gameMap);
                }
                for (HudView v : views) {
                    v.setConnected(s.game);
                    v.setState(s);
                    if (!v.hasHeartbeat()) v.setHeartbeat(NativeState.readHeartbeat());
                }
            } else {
                for (HudView v : views) v.setConnected(false);
            }
            ui.postDelayed(this, POLL_MS);
        }
    };

    public void start() {
        if (running) return;
        running = true;
        ui.post(poll);
    }

    public void stop() {
        ui.removeCallbacks(poll);
        running = false;
    }

    /** A view to feed: it gets the map pictures now and the game's state from the next poll on. */
    void attach(HudView v) {
        views.add(v);
        v.setItems(new File(gameDir, "Common/Datu/itemall.bin"));
        v.setArrows(new File(gameDir, "Common/Datu/st0_pl.tim"));
        v.setGameMap(gameMap);
    }

    void detach(HudView v) { views.remove(v); }
}
