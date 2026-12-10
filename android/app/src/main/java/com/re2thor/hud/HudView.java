package com.re2thor.hud;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bottom-screen status display: live map on top, room plate + health + weapon box below. The
 * same design as RE3's tracker (com.re3thor.hud.HudView): its colours, layout, buttons and
 * gestures, so the games' trackers look and work alike. The map is RE2's own floor map, the
 * game's room shapes coloured as RE3's tracker colours its map.
 */
final class HudView extends View {
    private static final int BG = 0xFF101114, PANEL = 0xFF1C1D22, TEXT = 0xFFEDEDED, DIM = 0xFF8A8A90;
    private static final int CLEARED = 0xFF2E8B57, ITEMS_LEFT = 0xFFB23A3A;
    private static final int CURRENT = 0xFFF0A030, PLAYER = 0xFFFFD27A;
    private static final int FINE = 0xFF4CAF50, CAUTION = 0xFFD8C040, CAUTION_LOW = 0xFFE08030,
            DANGER = 0xFFD84040, POISON = 0xFFA070D8;

    private GameMap gameMap;
    private GameState state;
    private boolean connected;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG);
    /** The game's map pictures, as shapes in one colour (pixel-sharp). */
    private final Paint shape = new Paint();
    private final Map<Integer, PorterDuffColorFilter> tints = new HashMap<>();
    /** The game's item pictures (itemall.bin: three pages of 40 x 30 cells); null = not loaded. */
    private Bitmap[] itemPages;
    private final Map<Integer, Bitmap> pictures = new HashMap<>();
    private final Matrix m = new Matrix();
    private final RectF tmp = new RectF();
    private final Rect src = new Rect();

    HudView(Context ctx) { this(ctx, false); }

    /** mini: the mini-map over the game (MiniMap), the map alone in a corner. */
    HudView(Context ctx, boolean mini) {
        super(ctx);
        this.mini = mini;
        setFocusable(false);
        stroke.setStyle(Paint.Style.STROKE);
        text.setColor(TEXT);
        text.setTypeface(SANS);
        shape.setFilterBitmap(false);
        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (!pinch.isInProgress() && !items) pan(dx, dy);
                return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent e) { button(e); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (!button(e) && !(statusLayout && items)) { big = !big; invalidate(); }
                return true;
            }
            @Override public void onLongPress(MotionEvent e) {
                if (items) showName(e.getX(), e.getY());
                else performLongClick();
            }
        });
        pinch = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                if (!items) zoomBy(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
    }

    // ---------------------------------------------------------------- touch
    // Drag moves the map, pinch zooms it, double-tap (or the corner button) makes it fill the
    // whole screen. After a drag the map stays put until the follow button is tapped or the
    // player goes through a door. On the Items page a tap uses a slot, a drag from one slot onto
    // another combines them, a long-press shows the item's name and the button beside the
    // full-screen one sorts the slots.

    private final GestureDetector gestures;
    private final ScaleGestureDetector pinch;
    private boolean big;                          // map over the whole screen, status strip hidden
    private boolean items;                        // the inventory page instead of the map
    /** Inventory cells as last drawn, by slot. */
    private final List<RectF> cells = new ArrayList<>();
    private int askSlot = -1, askSeq = -1;        // the request waiting for the game
    private long askTime, refusedTime;            // when it was sent; when the game said not now
    private int refusedSlot = -1;
    private String refusedText;
    private static final long ASK_MS = 1500, REFUSED_MS = 1200;
    private final float slop;
    private int dragSlot = -1;                    // the slot under the finger since it went down
    private boolean dragging;                     // ... and it has moved: the item follows it
    private float downX, downY, dragX, dragY;
    private int askFrom = -1;                     // the dragged slot of the waiting combine
    private int doneSlot = -1, doneFrom = -1;     // the slots of the last action the game carried out
    private long doneTime;
    private static final long DONE_MS = 700;
    private int nameSlot = -1, nameId;            // the long-pressed slot, its item and name
    private String nameText;
    private long nameTime;
    private static final long NAME_MS = 2500;
    private boolean follow = true;                // centred on the player
    private float zoom = 1;                       // times the automatic scale
    private float viewX, viewY;                   // map centre (map pixels) while not following
    private float drawnScale = 1, drawnX, drawnY; // the last frame's transform
    private String lastRoom;
    private final RectF mapArea = new RectF(), bigButton = new RectF(), followButton = new RectF(),
            itemsButton = new RectF(), sortButton = new RectF();
    private boolean askSort;                      // a sort request waiting for the game
    private boolean doneAll;                      // ... done: every slot flashes
    private long sortRefusedTime;
    private String sortRefusedText;

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (mini) return miniTouch(e);
        if (items && dragTouch(e)) return true;
        pinch.onTouchEvent(e);
        gestures.onTouchEvent(e);
        return true;
    }

    /** Dragging an item on the Items page; true while it is the drag's (the other gestures
     *  then see a cancel, so a drag is never also a tap). */
    private boolean dragTouch(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int i = slotAt(x, y);
                int[][] slots = shownSlots();
                dragSlot = i >= 0 && i < slots.length && slots[i][0] != 0 ? i : -1;
                dragging = false;
                downX = x;
                downY = y;
                return false;
            }
            case MotionEvent.ACTION_MOVE:
                if (dragSlot < 0) return false;
                if (!dragging && Math.hypot(x - downX, y - downY) > slop) {
                    dragging = true;
                    MotionEvent c = MotionEvent.obtain(e);
                    c.setAction(MotionEvent.ACTION_CANCEL);
                    gestures.onTouchEvent(c);
                    pinch.onTouchEvent(c);
                    c.recycle();
                }
                if (dragging) { dragX = x; dragY = y; invalidate(); }
                return dragging;
            case MotionEvent.ACTION_UP: {
                boolean was = dragging;
                int from = dragSlot, to = slotAt(x, y);
                dragging = false;
                dragSlot = -1;
                if (was) {
                    if (to >= 0 && to != from) combineSlots(from, to);
                    invalidate();
                }
                return was;
            }
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN: {
                boolean was = dragging;
                dragging = false;
                dragSlot = -1;
                invalidate();
                return was;
            }
            default:
                return dragging;
        }
    }

    private int slotAt(float x, float y) {
        for (int i = 0; i < cells.size(); i++) if (cells.get(i).contains(x, y)) return i;
        return -1;
    }

    /** Runs the button under the tap, if there is one. */
    private boolean button(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (bigButton.contains(x, y)) { big = !big; invalidate(); return true; }
        if (itemsButton.contains(x, y)) { items = !items; invalidate(); return true; }
        if (items && sortButton.contains(x, y)) { sortSlots(); return true; }
        if (statusLayout && items) {
            if (equipButton.contains(x, y)) { if (canEquip()) tapSlot(selSlot); return true; }
            if (useButton.contains(x, y)) { if (canUse()) tapSlot(selSlot); return true; }
            if (combineButton.contains(x, y)) {
                if (chosenId() != 0) combineMode = !combineMode;
                invalidate();
                return true;
            }
        }
        if (items) for (int i = 0; i < cells.size(); i++)
            if (cells.get(i).contains(x, y)) {
                if (statusLayout) chooseSlot(i); else tapSlot(i);
                return true;
            }
        if (followButton.contains(x, y)) { follow = true; invalidate(); return true; }
        return false;
    }

    private void pan(float dx, float dy) {
        if (follow) { follow = false; viewX = drawnX; viewY = drawnY; }
        viewX += dx / drawnScale;
        viewY += dy / drawnScale;
        invalidate();
    }

    private void zoomBy(float f, float fx, float fy) {
        float old = drawnScale, now = old * f;
        zoom = Math.max(0.2f, Math.min(8f, zoom * f));
        if (!follow) {                            // keep the spot under the fingers where it is
            float ox = fx - mapArea.centerX(), oy = fy - mapArea.centerY();
            viewX += ox / old - ox / now;
            viewY += oy / old - oy / now;
        }
        invalidate();
    }

    private void drawButtons(Canvas c, RectF area, float u) {
        float s = 7 * u, gap = 1.5f * u;
        bigButton.set(area.right - gap - s, area.top + gap, area.right - gap, area.top + gap + s);
        buttonBack(c, bigButton);
        stroke.setColor(TEXT);
        stroke.setStrokeWidth(0.5f * u);
        float d = s * 0.28f, k = s * 0.16f;
        for (int sx = -1; sx <= 1; sx += 2) for (int sy = -1; sy <= 1; sy += 2) {
            if (!big) {                           // enlarge: corners pointing out
                float x = bigButton.centerX() + sx * d, y = bigButton.centerY() + sy * d;
                c.drawLine(x, y, x - sx * k, y, stroke);
                c.drawLine(x, y, x, y - sy * k, stroke);
            } else {                              // shrink: corners pointing in
                float x = bigButton.centerX() + sx * (d - k), y = bigButton.centerY() + sy * (d - k);
                c.drawLine(x, y, x + sx * k, y, stroke);
                c.drawLine(x, y, x, y + sy * k, stroke);
            }
        }
        drawItemsButton(c, area, u);
        drawSortButton(c, u);
        if (follow || items) { followButton.setEmpty(); return; }
        followButton.set(bigButton.left - gap - s, bigButton.top, bigButton.left - gap, bigButton.bottom);
        buttonBack(c, followButton);
        float cx = followButton.centerX(), cy = followButton.centerY(), r = s * 0.2f;
        stroke.setColor(PLAYER);
        c.drawCircle(cx, cy, r, stroke);
        c.drawLine(cx - r * 1.6f, cy, cx - r * 0.6f, cy, stroke);
        c.drawLine(cx + r * 0.6f, cy, cx + r * 1.6f, cy, stroke);
        c.drawLine(cx, cy - r * 1.6f, cx, cy - r * 0.6f, stroke);
        c.drawLine(cx, cy + r * 0.6f, cx, cy + r * 1.6f, stroke);
        fill.setColor(PLAYER);
        c.drawCircle(cx, cy, r * 0.35f, fill);
    }

    /** Top-left corner: switches between the map and the inventory. Shows the page it opens:
     *  four item cells on the map page, a folded map on the inventory page. */
    private void drawItemsButton(Canvas c, RectF area, float u) {
        if (state == null || !state.inPlay()) { itemsButton.setEmpty(); return; }
        float s = 7 * u, gap = 1.5f * u;
        itemsButton.set(area.left + gap, area.top + gap, area.left + gap + s, area.top + gap + s);
        buttonBack(c, itemsButton);
        stroke.setColor(TEXT);
        stroke.setStrokeWidth(0.5f * u);
        float cx = itemsButton.centerX(), cy = itemsButton.centerY(), d = s * 0.27f;
        if (!items) {
            float k = d * 0.85f, g = d * 0.15f;
            for (int sx = -1; sx <= 1; sx += 2) for (int sy = -1; sy <= 1; sy += 2) {
                float x0 = sx < 0 ? cx - g - k : cx + g, y0 = sy < 0 ? cy - g - k : cy + g;
                c.drawRoundRect(x0, y0, x0 + k, y0 + k, 0.4f * u, 0.4f * u, stroke);
            }
        } else {
            Path p = new Path();
            float t = d * 0.75f;
            p.moveTo(cx - d, cy - t); p.lineTo(cx - d / 3, cy - d); p.lineTo(cx + d / 3, cy - t);
            p.lineTo(cx + d, cy - d); p.lineTo(cx + d, cy + t); p.lineTo(cx + d / 3, cy + d);
            p.lineTo(cx - d / 3, cy + t); p.lineTo(cx - d, cy + d); p.close();
            c.drawPath(p, stroke);
            c.drawLine(cx - d / 3, cy - d, cx - d / 3, cy + t, stroke);
            c.drawLine(cx + d / 3, cy - t, cx + d / 3, cy + d, stroke);
        }
    }

    /** Items page, left of the full-screen button: sorts the slots. Three bars, longest first;
     *  a refusal shows beside it for a moment. */
    private void drawSortButton(Canvas c, float u) {
        if (!items || state == null || !state.inPlay() || state.slots.length == 0) { sortButton.setEmpty(); return; }
        float s = bigButton.width(), gap = 1.5f * u;
        sortButton.set(bigButton.left - gap - s, bigButton.top, bigButton.left - gap, bigButton.bottom);
        buttonBack(c, sortButton);
        long now = SystemClock.uptimeMillis();
        boolean refused = now - sortRefusedTime < REFUSED_MS;
        stroke.setColor(askSort ? PLAYER : refused ? DANGER : TEXT);
        stroke.setStrokeWidth(0.6f * u);
        float x0 = sortButton.left + s * 0.25f, w = s * 0.5f, cy = sortButton.centerY(), dy = s * 0.18f;
        for (int k = 0; k < 3; k++) c.drawLine(x0, cy + (k - 1) * dy, x0 + w * (1 - k * 0.3f), cy + (k - 1) * dy, stroke);
        if (refused) {
            text.setTextSize(3.6f * u);
            float tw = text.measureText(sortRefusedText), th = text.getTextSize();
            tmp.set(sortButton.left - gap - tw - 2 * u, sortButton.centerY() - th * 0.5f - 1.2f * u,
                    sortButton.left - gap, sortButton.centerY() + th * 0.5f + 1.2f * u);
            fill.setColor(0xD0000000);
            c.drawRoundRect(tmp, 0.8f * u, 0.8f * u, fill);
            text.setColor(DANGER);
            c.drawText(sortRefusedText, tmp.left + u, sortButton.centerY() + th * 0.35f, text);
        }
    }

    private void sortSlots() {
        if (askSlot >= 0 || askSort) return;
        askSeq = NativeState.requestSort();
        askSort = askSeq >= 0;
        askTime = SystemClock.uptimeMillis();
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        invalidate();
    }

    private void buttonBack(Canvas c, RectF r) {
        fill.setColor(PANEL);
        fill.setAlpha(220);
        c.drawRoundRect(r, r.width() * 0.2f, r.width() * 0.2f, fill);
        fill.setAlpha(255);
    }

    /** The game's item pictures: itemall.bin in the game folder (Common/Datu). */
    void setItems(File itemall) {
        try {
            List<Tim> t = Tim.readAll(itemall);
            Bitmap[] pages = new Bitmap[t.size()];
            for (int i = 0; i < pages.length; i++) pages[i] = t.get(i).bitmap(0);
            itemPages = pages;
        } catch (Exception e) {
            itemPages = null;
        }
        pictures.clear();
        invalidate();
    }

    /** The game's picture of an item (its 40 x 30 cell in itemall.bin: six to a row on the two
     *  big pages, three on the small one), or null. */
    private Bitmap picture(int id) {
        if (itemPages == null || id <= 0) return null;
        if (!pictures.containsKey(id)) {
            int page, col, row;
            if (id < 96) { page = id / 48; col = id % 48 % 6; row = id % 48 / 6; }
            else { page = 2; col = (id - 96) % 3; row = (id - 96) / 3; }
            Bitmap b = null;
            if (page < itemPages.length && (col + 1) * 40 <= itemPages[page].getWidth()
                    && (row + 1) * 30 <= itemPages[page].getHeight())
                b = Bitmap.createBitmap(itemPages[page], col * 40, row * 30, 40, 30);
            pictures.put(id, b);
        }
        return pictures.get(id);
    }

    void setGameMap(GameMap g) { gameMap = g; invalidate(); }
    boolean hasMap() { return gameMap != null; }
    void setState(GameState s) { state = s; invalidate(); }
    void setConnected(boolean c) { connected = c; invalidate(); }

    // ---------------------------------------------------------------- mini-map
    // Over the game, in its top-left corner: the floor map around the player and the room's name
    // on a dark glass panel, only while in play (not with the game's map, status screen, a door
    // or an event over it). A tap on it makes it bigger, another smaller again. The view covers
    // the whole game; touches outside the panel go through to what's below.

    private final boolean mini;
    private boolean miniLarge;
    private final RectF miniRect = new RectF();
    private float miniDownX, miniDownY;

    private boolean miniTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!miniRect.contains(e.getX(), e.getY())) return false;
                miniDownX = e.getX();
                miniDownY = e.getY();
                return true;
            case MotionEvent.ACTION_UP:
                if (Math.hypot(e.getX() - miniDownX, e.getY() - miniDownY) < 3 * slop) {
                    miniLarge = !miniLarge;
                    invalidate();
                }
                return true;
            default:
                return true;
        }
    }

    private void drawMini(Canvas c) {
        int w = getWidth(), h = getHeight();
        GameState s = state;
        miniRect.setEmpty();
        if (gameMap == null || s == null || !s.inPlay() || s.menu
                || s.map < 0 || s.map >= gameMap.floors.length) { postInvalidateDelayed(250); return; }
        // large stays above the touch stick (its top at 0.47 of the height)
        float rw = w * (miniLarge ? 0.42f : 0.25f), rh = h * (miniLarge ? 0.44f : 0.36f);
        miniRect.set(w * 0.012f, h * 0.02f, w * 0.012f + rw, h * 0.02f + rh);
        float u = rh / 60f;
        fill.setColor(0xC8101114);
        c.drawRoundRect(miniRect, 2 * u, 2 * u, fill);
        float titleH = 7 * u;
        RectF area = new RectF(miniRect.left + u, miniRect.top + u, miniRect.right - u, miniRect.bottom - titleH - u);
        drawGameMap(c, area, u);
        // the floor's name as the game's map screen writes it, then the room
        float x = miniRect.left + 2 * u, base = miniRect.bottom - u - titleH * 0.3f;
        Bitmap title = floorTitle(s);
        text.setColor(TEXT);
        if (title != null) {
            float th = titleH * 0.55f, tw = th * TITLE_W / TITLE_H;
            src.set(0, 0, TITLE_W, TITLE_H);
            tmp.set(x, base - th * 0.85f, x + tw, base + th * 0.15f);
            shape.setColorFilter(tint(TEXT));
            c.drawBitmap(title, src, tmp, shape);
            x = tmp.right + 2 * u;
            text.setColor(DIM);
        }
        String name = gameMap.roomName(s.roomId());
        String room = name != null ? name : "Room " + s.roomId();
        fitText(room, miniRect.right - 2 * u - x, titleH * 0.55f);
        c.drawText(room, x, base, text);
        stroke.setColor(0x55FFFFFF);
        stroke.setStrokeWidth(Math.max(1f, 0.3f * u));
        c.drawRoundRect(miniRect, 2 * u, 2 * u, stroke);
        postInvalidateDelayed(66);
    }

    @Override
    protected void onDraw(Canvas c) {
        if (mini) { drawMini(c); return; }
        int w = getWidth(), h = getHeight();
        float u = Math.min(w, h) / 100f;                    // layout unit: 1% of the short side
        c.drawColor(BG);
        float mapBottom = big ? h - 2 * u : h * 0.66f;
        RectF mapRect = new RectF(2 * u, 2 * u, w - 2 * u, mapBottom);
        mapArea.set(mapRect);
        bigButton.setEmpty();
        followButton.setEmpty();
        itemsButton.setEmpty();
        sortButton.setEmpty();
        boolean play = state != null && state.inPlay();
        if (play && !state.roomId().equals(lastRoom)) {
            lastRoom = state.roomId();                       // through a door: follow the player again
            follow = true;
        }
        if (play && statusLayout && items) {
            drawStatusPage(c, w, h, u);
            postInvalidateDelayed(33);
            return;
        }

        if (!play) {
            centered(c, connected ? "Waiting for gameplay…" : "Waiting for the game…", mapRect, 4.5f * u, DIM);
        } else if (items) {
            drawInventory(c, mapRect, u, 0, 10 * u);              // under the corner buttons
        } else if (gameMap == null) {
            centered(c, "The map appears once the game has run a moment", mapRect, 4 * u, DIM);
        } else if (state.map < 0 || state.map >= gameMap.floors.length) {
            centered(c, "No map for this room", mapRect, 4.5f * u, DIM);
        } else {
            drawGameMap(c, mapRect, u);
        }
        if (play) drawButtons(c, mapRect, u);
        if (!big) drawStatusStrip(c, new RectF(2 * u, mapBottom + 2 * u, w - 2 * u, h - 2 * u), u);
        postInvalidateDelayed(33);                          // heartbeat line and player pulse
    }

    // ---------------------------------------------------------------- map

    /** Map pixels shown across the map area's width when zoomed in on the player. */
    private static final float VIEW_WIDTH = 190f;
    private static final int UNVISITED = 0xFF1E2126, UNVISITED_WALLS = 0xFF3A3F46;

    /** The game's own map of the player's floor: the rooms the game's map screen shows, the
     *  ones the player has been in coloured as RE3's tracker colours explored rooms. */
    private void drawGameMap(Canvas c, RectF area, float u) {
        GameState s = state;
        GameMap.Floor f = gameMap.floors[s.map];
        if (!gameMap.pictures(f)) {
            centered(c, "This floor's map is missing", area, 4.5f * u, DIM);
            return;
        }
        RectF bounds = f.bounds;
        float[] p = GameMap.player(f, s);
        float fit = Math.min(area.width() / bounds.width(), area.height() / bounds.height());
        float auto = Math.max(area.width() / VIEW_WIDTH, fit);
        // pinched: from a little smaller than the whole area up to 8 times closer
        float scale = Math.max(Math.min(fit * 0.9f, auto), Math.min(auto * 8, auto * zoom));
        zoom = scale / auto;
        float cx = p != null ? p[0] : bounds.centerX();
        float cy = p != null ? p[1] : bounds.centerY();
        if (!follow) { cx = viewX; cy = viewY; }
        // keep the view inside the map where possible
        float halfW = area.width() / scale / 2, halfH = area.height() / scale / 2;
        cx = clamp(cx, bounds.left + halfW, bounds.right - halfW, bounds.centerX());
        cy = clamp(cy, bounds.top + halfH, bounds.bottom - halfH, bounds.centerY());
        if (!follow) { viewX = cx; viewY = cy; }
        drawnScale = scale; drawnX = cx; drawnY = cy;
        m.reset();
        m.postTranslate(-cx, -cy);
        m.postScale(scale, scale);
        m.postTranslate(area.centerX(), area.centerY());

        c.save();
        c.clipRect(area);
        c.concat(m);
        // floors first, then every room's walls over them (rooms share their walls)
        for (int pass = 0; pass < 2; pass++)
            for (int i = 0; i < f.rooms.length; i++) {
                int[] q = f.rooms[i];
                if (!GameMap.shown(f, q, s)) continue;
                boolean seen = s.seen(q[8]), current = i == s.entry;
                // a room seen: red while an item is left in it, as RE3's tracker shows it
                int base = !seen ? UNVISITED : RoomItems.left(gameMap.items(f, i, s.claire()), s) > 0 ? ITEMS_LEFT : CLEARED;
                src.set(q[0], q[1], q[0] + q[2], q[1] + q[3]);
                tmp.set(q[4], q[5], q[4] + q[2], q[5] + q[3]);
                if (pass == 0) {
                    shape.setColorFilter(tint(current ? lighten(base, 0.25f) : base));
                    c.drawBitmap(f.floor, src, tmp, shape);
                } else {
                    shape.setColorFilter(tint(seen ? shade(base, 0.45f) : UNVISITED_WALLS));
                    c.drawBitmap(f.walls[s.altState(q[9]) ? 1 : 0], src, tmp, shape);
                }
            }
        c.restore();

        c.save();
        c.clipRect(area);
        drawDoors(c, f, u);
        c.restore();

        if (p != null) {
            c.save();
            c.clipRect(area);
            float[] q = {p[0], p[1]};
            m.mapPoints(q);
            drawArrow(c, q[0], q[1], Math.max(ARROW * scale, 6 * u), s.facing);
            c.restore();
        }
    }

    // ---- the player's arrow ----
    // The game's map screen (0x500E60 in ClaireU.exe) draws the player as a 12 x 12 sprite from
    // the status screen's picture (Common/Datu/st0_pl.tim): eight arrows, picked by
    // ((facing + 0x100) >> 9) & 7, so facing 0 is east and 1024 a quarter turn clockwise.

    private static final int ARROW = 12;                    // the game's arrow, in map pixels
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** The player: a bright green dart with a dark edge, turned to the player's facing (0 east,
     *  a quarter turn of 1024 clockwise on the map, as the game's own eight arrows are picked).
     *  The game's sprite is drawn for its dark map screen; enlarged over the tracker's coloured
     *  rooms its shading read as a blot. Its brightness pulses gently, as the game's does. */
    private void drawArrow(Canvas c, float x, float y, float size, int facing) {
        float h = size * 0.62f;                             // tip to centre
        arrowPath.reset();
        arrowPath.moveTo(h, 0);
        arrowPath.lineTo(-h * 0.8f, h * 0.72f);
        arrowPath.lineTo(-h * 0.38f, 0);
        arrowPath.lineTo(-h * 0.8f, -h * 0.72f);
        arrowPath.close();
        float t = (SystemClock.uptimeMillis() % 1000) / 1000f;
        float k = 0.8f + 0.2f * (t < 0.5f ? t * 2 : 2 - t * 2);      // up and down once a second
        c.save();
        c.translate(x, y);
        c.rotate((facing & 4095) * 360f / 4096f);
        arrowPaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStrokeJoin(Paint.Join.ROUND);
        arrowPaint.setStrokeWidth(Math.max(2f, size * 0.16f));
        arrowPaint.setColor(0xFF0A1F0A);
        c.drawPath(arrowPath, arrowPaint);
        arrowPaint.setStyle(Paint.Style.FILL);
        arrowPaint.setColor(Color.rgb((int) (70 * k), (int) (255 * k), (int) (70 * k)));
        c.drawPath(arrowPath, arrowPaint);
        c.restore();
    }

    private final android.graphics.Path arrowPath = new android.graphics.Path();

    /** Doors: red while locked, yellow when they open, as RE3's tracker draws them. */
    private static final int DOOR_LOCKED = 0xFFFF4040, DOOR_UNLOCKED = 0xFFF2B03A, DOOR_EDGE = 0xFF101114;
    /** Door markers this close (map pixels) are one doorway: its two sides, from the two rooms. */
    private static final float DOOR_SAME_PX = 8f;

    /** The doors of the rooms the player has been in, each a bar over the map's own door mark
     *  (4 x 2 map pixels, as RE3's), red while locked and yellow when it opens. A doorway is in the door
     *  lists of both rooms it joins: those become one, locked if either side is. */
    private void drawDoors(Canvas c, GameMap.Floor f, float u) {
        GameState s = state;
        List<float[]> marks = new ArrayList<>();               // x, y, locked, half width, half height
        for (int i = 0; i < f.rooms.length; i++) {
            if (!s.seen(f.rooms[i][8])) continue;
            for (GameMap.Door d : gameMap.doors(f, i, s.claire())) {
                float[] k = {d.x, d.y, s.locked(d.lock) ? 1 : 0, d.hw, d.hh};
                float[] near = null;
                for (float[] o : marks)
                    if (Math.hypot(o[0] - k[0], o[1] - k[1]) <= DOOR_SAME_PX) { near = o; break; }
                if (near != null) {
                    near[0] = (near[0] + k[0]) / 2;
                    near[1] = (near[1] + k[1]) / 2;
                    near[2] = Math.max(near[2], k[2]);
                } else marks.add(k);
            }
        }
        float scale = m.mapRadius(1);                           // screen pixels per map pixel
        float grow = Math.max(1, 0.9f * u / (2 * scale));      // at least about a finger-tip line thick
        c.save();
        c.concat(m);
        stroke.setColor(DOOR_EDGE);
        stroke.setStrokeWidth(0.6f * u / scale / grow);
        for (float[] k : marks) {
            float hw = k[3], hh = k[4];
            c.save();
            c.scale(grow, grow, k[0], k[1]);
            tmp.set(k[0] - hw, k[1] - hh, k[0] + hw, k[1] + hh);
            fill.setColor(k[2] > 0 ? DOOR_LOCKED : DOOR_UNLOCKED);
            c.drawRect(tmp, stroke);
            c.drawRect(tmp, fill);
            c.restore();
        }
        c.restore();
    }

    /** A filter that draws a picture's shape (its non-see-through pixels) in one colour. */
    private PorterDuffColorFilter tint(int col) {
        PorterDuffColorFilter f = tints.get(col);
        if (f == null) tints.put(col, f = new PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN));
        return f;
    }

    private static float clamp(float v, float lo, float hi, float mid) {
        return lo > hi ? mid : Math.max(lo, Math.min(hi, v));
    }

    private static int shade(int col, float f) {
        return Color.argb(Color.alpha(col), (int) (Color.red(col) * f), (int) (Color.green(col) * f), (int) (Color.blue(col) * f));
    }

    private static int lighten(int col, float f) {
        return Color.argb(Color.alpha(col), (int) (Color.red(col) + (255 - Color.red(col)) * f),
                (int) (Color.green(col) + (255 - Color.green(col)) * f), (int) (Color.blue(col) + (255 - Color.blue(col)) * f));
    }

    // ---------------------------------------------------------------- status strip

    private void drawStatusStrip(Canvas c, RectF area, float u) {
        GameState s = state != null && state.inPlay() ? state : null;
        float split = area.left + area.width() * 0.58f;

        // Room plate: the floor's name as the game's map screen writes it, and the room
        RectF plate = new RectF(area.left, area.top, split - 2 * u, area.top + area.height() * 0.42f);
        fill.setColor(PANEL);
        c.drawRoundRect(plate, 1.5f * u, 1.5f * u, fill);
        text.setColor(TEXT);
        float x = plate.left + 2.5f * u;
        Bitmap title = s == null ? null : floorTitle(s);
        if (title != null) {
            float th = plate.height() * 0.5f, tw = th * TITLE_W / TITLE_H;
            src.set(0, 0, TITLE_W, TITLE_H);
            tmp.set(x, plate.centerY() - th / 2, x + tw, plate.centerY() + th / 2);
            shape.setColorFilter(tint(TEXT));
            c.drawBitmap(title, src, tmp, shape);
            x = tmp.right + 2.5f * u;
            text.setColor(DIM);
        }
        String name = s == null || gameMap == null ? null : gameMap.roomName(s.roomId());
        String room = s == null ? "—" : name != null ? name : "Room " + s.roomId();
        fitText(room, plate.right - 2.5f * u - x, plate.height() * (title != null ? 0.32f : 0.42f));
        c.drawText(room, x, plate.centerY() + text.getTextSize() * 0.35f, text);

        // Health: status pill + heartbeat line
        RectF hr = new RectF(area.left, plate.bottom + 2 * u, split - 2 * u, area.bottom);
        int status = s == null ? -1 : s.status();
        int col = conditionColour(status);
        String label = conditionLabel(status);
        float pillH = Math.min(hr.height() * 0.6f, 9 * u);
        RectF pill = new RectF(hr.left, hr.centerY() - pillH / 2, hr.left + pillH * 3f, hr.centerY() + pillH / 2);
        fill.setColor(col);
        fill.setAlpha(60);
        c.drawRoundRect(pill, pillH / 2, pillH / 2, fill);
        fill.setAlpha(255);
        text.setTextSize(pillH * 0.5f);
        text.setColor(col);
        float tw = text.measureText(label);
        c.drawText(label, pill.centerX() - tw / 2, pill.centerY() + text.getTextSize() * 0.35f, text);
        drawHeartbeat(c, new RectF(pill.right + 2 * u, hr.top, hr.right, hr.bottom), status, u);

        drawWeaponBox(c, new RectF(split, area.top, area.right, area.bottom), u, s);
    }

    /** The condition's name and colour, in the game's own bands (poison, above half, >40, >20);
     *  -1: out of play. */
    private static String conditionLabel(int status) {
        switch (status) {
            case -1: return "—";
            case GameState.FINE: return "Fine";
            case GameState.CAUTION: case GameState.CAUTION_LOW: return "Caution";
            case GameState.POISON: return "Poison";
            default: return "Danger";
        }
    }

    private int conditionColour(int status) {
        if (status < 0) return DIM;
        if (ecg != null) return ecgColour(status, 0);
        switch (status) {
            case GameState.FINE: return FINE;
            case GameState.CAUTION: return CAUTION;
            case GameState.CAUTION_LOW: return CAUTION_LOW;
            case GameState.POISON: return POISON;
            default: return DANGER;
        }
    }

    /** The weapon in hand: its name, its picture, its rounds and the spare ammo for it, and the
     *  link to the game as a dot in the corner. s: null out of play. */
    private void drawWeaponBox(Canvas c, RectF box, float u, GameState s) {
        fill.setColor(PANEL);
        c.drawRoundRect(box, 1.5f * u, 1.5f * u, fill);
        int[] weapon = null;
        if (s != null) weapon = s.weapon();
        text.setColor(DIM);
        String wn = weapon == null ? "No weapon" : Weapons.name(weapon[0]);
        fitText(wn, box.width() - 9 * u, box.height() * 0.15f);
        c.drawText(wn, box.left + 2.5f * u, box.top + box.height() * 0.24f, text);
        float countW = 0;
        if (weapon != null && Weapons.showsCount(weapon[0])) {
            text.setTextSize(box.height() * 0.42f);
            countW = text.measureText(Integer.toString(weapon[1]));
        }
        Bitmap pic = weapon == null ? null : picture(weapon[0]);
        if (pic != null) {
            // Left part of the box, under the name; keeps the picture's shape.
            RectF space = new RectF(box.left + 2.5f * u, box.top + box.height() * 0.32f,
                    box.right - 4.5f * u - countW, box.bottom - 2.5f * u);
            float k = Math.min(space.width() / pic.getWidth(), space.height() / pic.getHeight());
            float pw = pic.getWidth() * k, ph = pic.getHeight() * k;
            RectF dst = new RectF(space.left, space.centerY() - ph / 2, space.left + pw, space.centerY() + ph / 2);
            c.drawBitmap(pic, null, dst, picture);
        }
        if (weapon != null && Weapons.showsCount(weapon[0])) {
            String n = Integer.toString(weapon[1]);
            text.setColor(TEXT);
            text.setTextSize(box.height() * 0.42f);
            c.drawText(n, box.right - 2.5f * u - text.measureText(n), box.top + box.height() * 0.68f, text);
            int ammo = Weapons.ammoFor(weapon[0]);
            if (ammo >= 0) {
                int spare = 0;
                for (int[] slot : s.slots) if (slot[0] == ammo) spare += slot[1];
                String sp = spare + " spare";
                text.setColor(DIM);
                text.setTextSize(box.height() * 0.13f);
                c.drawText(sp, box.right - 2.5f * u - text.measureText(sp), box.bottom - 2 * u, text);
            }
        }
        // Connection status: small dot in the weapon box's top-right corner (red + label when down)
        fill.setColor(connected ? FINE : DANGER);
        float r = 1.1f * u;
        c.drawCircle(box.right - 2.5f * u, box.top + 2.5f * u, r, fill);
        if (!connected) {
            text.setTextSize(2.6f * u);
            text.setColor(DANGER);
            String st = "no link";
            c.drawText(st, box.right - 4.5f * u - text.measureText(st), box.top + 3.4f * u, text);
        }
    }

    // ---------------------------------------------------------------- status page
    // TRACKER STATUS: the bottom screen laid out as the game's status screen. Across the top
    // the character's face (the status screen's own, st0_pl.tim / st1_pl.tim), the condition with
    // its heartbeat and the weapon in hand; then the slots; then EQUIP, USE, COMBINE and SORT for
    // the chosen slot; at the bottom the chosen item's name (the room's when none is chosen) and
    // MAP, which turns the page to the map (its corner button turns it back). A tap chooses a
    // slot; with COMBINE on, the next slot tapped is combined with it. Dragging one item onto
    // another combines them here too.

    private boolean statusLayout;
    private int selSlot = -1;
    private boolean combineMode;
    /** The faces: Leon's (st0_pl.tim) and Claire's (st1_pl.tim); null where not found. */
    private final Bitmap[] faces = new Bitmap[2];
    private final Paint facePaint = new Paint();
    private final RectF equipButton = new RectF(), useButton = new RectF(), combineButton = new RectF();

    /** Opens on the status page instead of the map (TRACKER STATUS). */
    void setStatusLayout(boolean on) {
        statusLayout = on;
        items = on;
        invalidate();
    }

    /** The status screen's pictures (Common/Datu in the game folder): its face sheet, the second
     *  TIM, holds the character's face 40 x 47 at its bottom-left. */
    void setFaces(File datu) {
        String[] files = { "st0_pl.tim", "st1_pl.tim" };
        for (int i = 0; i < 2; i++) {
            faces[i] = null;
            try {
                List<Tim> t = Tim.readAll(new File(datu, files[i]));
                if (t.size() > 1 && t.get(1).width >= 40 && t.get(1).height >= 128)
                    faces[i] = Bitmap.createBitmap(t.get(1).bitmap(0), 0, 81, 40, 47);
            } catch (Exception ignored) {
                // no face: the box stays empty
            }
        }
        facePaint.setFilterBitmap(false);
        invalidate();
    }

    private int chosenId() {
        int[][] slots = shownSlots();
        return selSlot >= 0 && selSlot < slots.length ? slots[selSlot][0] : 0;
    }

    private boolean canEquip() {
        int id = chosenId();
        return Weapons.isWeapon(id) && !(selSlot == state.equipSlot && id == state.equipId);
    }

    private boolean canUse() { return Weapons.isHealing(chosenId()); }

    /** A tap on a slot: chooses it, or with COMBINE on combines the chosen item with it. */
    private void chooseSlot(int i) {
        if (combineMode && i != selSlot && chosenId() != 0) {
            combineMode = false;
            combineSlots(selSlot, i);
        } else {
            combineMode = false;
            selSlot = i;
            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        }
        invalidate();
    }

    /** What the game calls an item. */
    private static String itemName(int id) {
        String name = NativeState.nameOf(id);
        if (name == null || name.isEmpty()) name = Weapons.isWeapon(id) ? Weapons.name(id) : String.format("#%02X", id);
        return name;
    }

    private void drawStatusPage(Canvas c, int w, int h, float u) {
        GameState s = state;
        float pad = 2.5f * u;
        if (selSlot >= s.slots.length) { selSlot = -1; combineMode = false; }
        if (chosenId() == 0) combineMode = false;
        c.drawColor(ST_BG);

        // the top: face, condition with its heartbeat across, the weapon in hand
        float headH = h * 0.25f;
        RectF fr = new RectF(pad, pad, pad + headH * 40 / 47f, pad + headH);
        box(c, fr, u);
        Bitmap f = faces[s.claire() ? 1 : 0];
        if (f != null) {
            tmp.set(fr);
            tmp.inset(0.8f * u, 0.8f * u);
            c.drawBitmap(f, null, tmp, facePaint);
        }
        float ws = headH * 0.72f;
        RectF wbox = new RectF(w - pad - ws * 1.25f, pad, w - pad, pad + ws);
        box(c, wbox, u);
        int[] weapon = s.weapon();
        Bitmap wp = weapon == null ? null : picture(weapon[0]);
        if (wp != null) fitPicture(c, wp, wbox, 0.8f * u);
        text.setTypeface(ST_FONT);
        if (weapon != null && Weapons.showsCount(weapon[0])) {    // its rounds under it, as the status screen shows them
            String n = Integer.toString(weapon[1]);
            int ammo = Weapons.ammoFor(weapon[0]), spare = 0;
            if (ammo >= 0) for (int[] slot : s.slots) if (slot[0] == ammo) spare += slot[1];
            text.setTextSize(headH * 0.17f);
            text.setColor(ST_GREEN);
            c.drawText(n, wbox.right - text.measureText(n), pad + headH * 0.97f, text);
            if (ammo >= 0 && spare > 0) {
                String sp = spare + " spare";
                float nw = text.measureText(n);
                text.setTextSize(headH * 0.1f);
                text.setColor(ST_DIM);
                c.drawText(sp, wbox.right - nw - 1.5f * u - text.measureText(sp), pad + headH * 0.97f, text);
            }
        }
        fill.setColor(connected ? ST_GREEN : DANGER);              // the link to the game
        c.drawCircle(wbox.left - 2 * u, wbox.top + 1.2f * u, 0.8f * u, fill);
        float x = fr.right + 3 * u;
        int status = s.status();
        text.setTextSize(headH * 0.12f);
        text.setColor(ST_TEXT);
        c.drawText("CONDITION", x, pad + headH * 0.16f, text);
        text.setColor(conditionColour(status));
        c.drawText(conditionLabel(status).toUpperCase(java.util.Locale.ROOT), x, pad + headH * 0.34f, text);
        drawHeartbeatLine(c, new RectF(x, pad + headH * 0.4f, wbox.left - 3 * u, pad + headH * 0.98f), status);

        // the bottom: the name bar with MAP, and over it the four commands
        float barH = 8.5f * u, gap = 1.5f * u;
        RectF bar = new RectF(pad, h - pad - barH, w - pad, h - pad);
        RectF buttons = new RectF(pad, bar.top - gap - barH * 0.95f, w - pad, bar.top - gap);
        float bw = (buttons.width() - 3 * gap) / 4;
        equipButton.set(buttons.left, buttons.top, buttons.left + bw, buttons.bottom);
        useButton.set(equipButton.right + gap, buttons.top, equipButton.right + gap + bw, buttons.bottom);
        combineButton.set(useButton.right + gap, buttons.top, useButton.right + gap + bw, buttons.bottom);
        sortButton.set(combineButton.right + gap, buttons.top, buttons.right, buttons.bottom);
        drawPageButton(c, equipButton, "EQUIP", canEquip(), false, u);
        drawPageButton(c, useButton, "USE", canUse(), false, u);
        drawPageButton(c, combineButton, "COMBINE", chosenId() != 0, combineMode, u);
        drawPageButton(c, sortButton, "SORT", s.slots.length > 0, askSort, u);

        // the slots between
        RectF grid = new RectF(pad + 2 * u, pad + headH + 3 * u, w - pad - 2 * u, buttons.top - 3 * u);
        int n = s.slots.length;
        drawInventory(c, grid, u, n > 8 ? (n + 1) / 2 : 4, 0);

        // the name bar: what is chosen (or what COMBINE waits for, or a refusal), else the room
        itemsButton.set(bar.right - barH * 2.4f, bar.top, bar.right, bar.bottom);
        RectF name = new RectF(bar.left, bar.top, itemsButton.left - gap, bar.bottom);
        box(c, name, u);
        drawPageButton(c, itemsButton, "MAP", true, false, u);
        long now = SystemClock.uptimeMillis();
        int id = chosenId();
        String line;
        int tc = ST_TEXT;
        if (now - sortRefusedTime < REFUSED_MS) { line = sortRefusedText; tc = DANGER; }
        else if (combineMode) { line = "Combine " + itemName(id) + " with?"; tc = ST_GREEN; }
        else if (id != 0) line = itemName(id);
        else {
            String room = gameMap == null ? null : gameMap.roomName(s.roomId());
            line = room != null ? room : "Room " + s.roomId();
            tc = ST_DIM;
        }
        text.setTypeface(ST_FONT);
        text.setColor(tc);
        fitText(line, name.width() - 4 * u, name.height() * 0.5f);
        c.drawText(line, name.left + 2 * u, name.centerY() + text.getTextSize() * 0.36f, text);
        text.setTypeface(SANS);
    }

    private static final Typeface SANS = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
    /** The status page's look: the game's status screen as a handheld shows it, black with thin
     *  grey boxes, a blocky font, green for the condition, the heartbeat and the chosen slot. */
    private static final Typeface ST_FONT = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
    private static final int ST_BG = 0xFF000000, ST_EDGE = 0xFF6B7180, ST_EDGE_DIM = 0xFF2E323A,
            ST_TEXT = 0xFFD6DCE8, ST_DIM = 0xFF7C8290, ST_GREEN = 0xFF4CD964, ST_BUTTON = 0xFF0C1424;

    /** A thin grey box, square-cornered. */
    private void box(Canvas c, RectF r, float u) {
        stroke.setColor(ST_EDGE);
        stroke.setStrokeWidth(Math.max(2f, 0.25f * u));
        c.drawRect(r, stroke);
    }

    /** A slot on the status page: an empty square with a thin edge, the item filling it. */
    private void slotBack(Canvas c, RectF r, boolean empty, float u) {
        stroke.setColor(empty ? ST_EDGE_DIM : ST_EDGE);
        stroke.setStrokeWidth(Math.max(2f, 0.25f * u));
        c.drawRect(r, stroke);
    }

    /** A picture fitted into a box, its shape kept, `inset` in from the edge. */
    private void fitPicture(Canvas c, Bitmap pic, RectF r, float inset) {
        float aw = r.width() - 2 * inset, ah = r.height() - 2 * inset;
        float k = Math.min(aw / pic.getWidth(), ah / pic.getHeight());
        float pw = pic.getWidth() * k, ph = pic.getHeight() * k;
        tmp.set(r.centerX() - pw / 2, r.centerY() - ph / 2, r.centerX() + pw / 2, r.centerY() + ph / 2);
        c.drawBitmap(pic, null, tmp, picture);
    }

    /** One of the status page's commands: a boxed word; greyed when it can't act, green while it
     *  is on (COMBINE waiting for its second item, SORT waiting for the game). */
    private void drawPageButton(Canvas c, RectF r, String label, boolean enabled, boolean on, float u) {
        fill.setColor(on ? 0xFF0E2A16 : ST_BUTTON);
        c.drawRect(r, fill);
        stroke.setColor(on ? ST_GREEN : enabled ? ST_EDGE : ST_EDGE_DIM);
        stroke.setStrokeWidth(Math.max(2f, 0.25f * u));
        c.drawRect(r, stroke);
        text.setTypeface(ST_FONT);
        text.setColor(on ? ST_GREEN : enabled ? ST_TEXT : 0xFF454A55);
        fitText(label, r.width() - 3 * u, r.height() * 0.5f);
        c.drawText(label, r.centerX() - text.measureText(label) / 2, r.centerY() + text.getTextSize() * 0.36f, text);
        text.setTypeface(SANS);
    }

    /** The heartbeat as the status screen draws it, without the monitor behind it: the trail
     *  stretched to fill `r` (see drawHeartbeat). */
    private void drawHeartbeatLine(Canvas c, RectF r, int status) {
        if (ecg == null || status < 0 || status > 5) return;
        float pxX = r.width() / ECG_COLUMNS, pxY = r.height() / ECG_ROWS;
        int cycle = ECG_END - ECG_START + 1;
        int pen = ECG_START + (int) ((SystemClock.uptimeMillis() / ECG_FRAME_MS) % cycle);
        int wave = 36 + status * ECG_COLUMNS * 2;
        float thick = Math.max(pxY, 2.5f);
        fill.setColor(ecgColour(status, 0));                 // the whole wave, faint, under the pen's trail
        fill.setAlpha(70);
        for (int col = 0; col < ECG_COLUMNS; col++) {
            int y = ecg[wave + col * 2] & 0xFF, len = ecg[wave + col * 2 + 1] & 0xFF;
            c.drawRect(r.left + col * pxX, r.top + y * pxY, r.left + (col + 1) * pxX + 0.5f,
                    r.top + y * pxY + Math.max((len + 1) * pxY, thick), fill);
        }
        fill.setAlpha(255);
        for (int i = 0; i < ECG_TRAIL; i++) {
            int col = pen + i;
            if (col < 0 || col >= ECG_COLUMNS) continue;
            int y = ecg[wave + col * 2] & 0xFF, len = ecg[wave + col * 2 + 1] & 0xFF;
            fill.setColor(ecgColour(status, ECG_TRAIL - 1 - i));
            c.drawRect(r.left + col * pxX, r.top + y * pxY, r.left + (col + 1) * pxX + 0.5f,
                    r.top + y * pxY + Math.max((len + 1) * pxY, thick), fill);
        }
    }

    /** The chosen slot on the status page: a green edge (pulsing while COMBINE waits). */
    private void chosenEdge(Canvas c, RectF cell, float u, long now) {
        float k = combineMode ? 0.5f + 0.5f * (float) Math.sin(now / 120.0) : 1;
        stroke.setColor(ST_GREEN);
        stroke.setAlpha((int) (110 + 145 * k));
        stroke.setStrokeWidth(Math.max(3f, 0.55f * u));
        c.drawRect(cell, stroke);
        stroke.setAlpha(255);
    }

    /** The floor name in the map's picture 3 (its top-left corner; the compass is right of it). */
    private static final int TITLE_W = 96, TITLE_H = 33;

    private Bitmap floorTitle(GameState s) {
        if (gameMap == null || s.map < 0 || s.map >= gameMap.floors.length) return null;
        GameMap.Floor f = gameMap.floors[s.map];
        if (!gameMap.pictures(f) || f.title.getWidth() < TITLE_W || f.title.getHeight() < TITLE_H) return null;
        return f.title;
    }

    // ---------------------------------------------------------------- inventory
    // The slots as the game holds them (8, or 10 with the side pack): the item's picture, its
    // count where the game keeps one, the equipped weapon outlined. The character's own item
    // (Leon's lighter, Claire's lockpick) isn't shown: it never leaves them.

    /** The slots the player has. */
    private int[][] shownSlots() {
        GameState s = state;
        return s == null ? new int[0][] : s.slots;
    }

    /** The slots in `area`, two rows of them (cols 0), or `cols` to a row; `topPad` keeps the
     *  top clear (of the corner buttons). */
    private void drawInventory(Canvas c, RectF area, float u, int cols, float topPad) {
        int[][] slots = shownSlots();
        int n = slots.length;
        cells.clear();
        followAsk();
        if (n == 0) { centered(c, "No inventory", area, 4.5f * u, DIM); return; }
        if (cols <= 0) cols = (n + 1) / 2;
        int rows = (n + cols - 1) / cols;
        float gap = 1.5f * u, top = area.top + topPad;
        float cw = (area.width() - gap * (cols - 1)) / cols;
        float ch = Math.min((area.bottom - top - gap * (rows - 1)) / rows, cw * 0.9f);
        float y0 = top + (area.bottom - top - (ch * rows + gap * (rows - 1))) / 2;
        long now = SystemClock.uptimeMillis();
        for (int i = 0; i < n; i++) {
            int col = i % cols, row = i / cols;
            RectF cell = new RectF(area.left + col * (cw + gap), y0 + row * (ch + gap), 0, 0);
            cell.right = cell.left + cw;
            cell.bottom = cell.top + ch;
            cells.add(cell);
            int id = slots[i][0], count = slots[i][1];
            if (statusLayout) slotBack(c, cell, id == 0, u);
            else {
                fill.setColor(PANEL);
                if (id == 0) fill.setAlpha(110);
                c.drawRoundRect(cell, 1.5f * u, 1.5f * u, fill);
                fill.setAlpha(255);
            }
            if (dragging && i != dragSlot && i == slotAt(dragX, dragY)) {   // where it would drop
                stroke.setColor(PLAYER);
                stroke.setStrokeWidth(0.6f * u);
                tmp.set(cell);
                tmp.inset(0.3f * u, 0.3f * u);
                c.drawRoundRect(tmp, 1.3f * u, 1.3f * u, stroke);
            }
            if ((doneAll ? id != 0 : i == doneSlot || i == doneFrom) && now - doneTime < DONE_MS) {   // done: a green flash
                float k = 1 - (now - doneTime) / (float) DONE_MS;
                fill.setColor(FINE);
                fill.setAlpha((int) (70 * k));
                c.drawRoundRect(cell, 1.5f * u, 1.5f * u, fill);
                fill.setAlpha(255);
                stroke.setColor(FINE);
                stroke.setAlpha((int) (255 * k));
                stroke.setStrokeWidth(0.8f * u);
                tmp.set(cell);
                tmp.inset(0.4f * u, 0.4f * u);
                c.drawRoundRect(tmp, 1.3f * u, 1.3f * u, stroke);
                stroke.setAlpha(255);
            }
            if (id == 0) {
                if (statusLayout && i == selSlot) chosenEdge(c, cell, u, now);
                continue;
            }
            if (!statusLayout && i == state.equipSlot && id == state.equipId) {   // (the status page shows it at the top)
                stroke.setColor(CURRENT);
                stroke.setStrokeWidth(0.6f * u);
                tmp.set(cell);
                tmp.inset(0.3f * u, 0.3f * u);
                c.drawRoundRect(tmp, 1.3f * u, 1.3f * u, stroke);
            }
            boolean lifted = dragging && i == dragSlot;
            Bitmap pic = picture(id);
            if (pic != null) {
                RectF space = statusLayout                    // the status page: the picture fills its slot
                        ? new RectF(cell.left + 0.9f * u, cell.top + 0.9f * u, cell.right - 0.9f * u, cell.bottom - 0.9f * u)
                        : new RectF(cell.left + 2 * u, cell.top + 2 * u, cell.right - 2 * u, cell.bottom - ch * 0.28f);
                float k = Math.min(space.width() / pic.getWidth(), space.height() / pic.getHeight());
                float pw = pic.getWidth() * k, ph = pic.getHeight() * k;
                tmp.set(space.centerX() - pw / 2, space.centerY() - ph / 2, space.centerX() + pw / 2, space.centerY() + ph / 2);
                if (lifted) picture.setAlpha(70);
                c.drawBitmap(pic, null, tmp, picture);
                picture.setAlpha(255);
            } else {
                text.setColor(DIM);
                text.setTextSize(ch * 0.16f);
                String hex = String.format("#%02X", id);
                c.drawText(hex, cell.centerX() - text.measureText(hex) / 2, cell.centerY(), text);
            }
            if (i == askSlot) {                              // waiting for the game: pulse
                float k = 0.5f + 0.5f * (float) Math.sin(now / 90.0);
                stroke.setColor(PLAYER);
                stroke.setAlpha((int) (90 + 165 * k));
                stroke.setStrokeWidth(0.6f * u);
                tmp.set(cell);
                tmp.inset(0.3f * u, 0.3f * u);
                c.drawRoundRect(tmp, 1.3f * u, 1.3f * u, stroke);
                stroke.setAlpha(255);
            } else if (i == refusedSlot && now - refusedTime < REFUSED_MS) {   // not done
                stroke.setColor(DANGER);
                stroke.setStrokeWidth(0.6f * u);
                tmp.set(cell);
                tmp.inset(0.3f * u, 0.3f * u);
                c.drawRoundRect(tmp, 1.3f * u, 1.3f * u, stroke);
                text.setTextSize(ch * 0.14f);                       // fitted to the cell, on a dark band
                float room = cell.width() - 4 * u, tw = text.measureText(refusedText);
                if (tw > room) { text.setTextSize(text.getTextSize() * room / tw); tw = room; }
                float th = text.getTextSize();
                tmp.set(cell.left + 1.2f * u, cell.top + 1.2f * u, cell.left + 2.8f * u + tw, cell.top + 2.6f * u + th);
                fill.setColor(0xD0000000);
                c.drawRoundRect(tmp, 0.8f * u, 0.8f * u, fill);
                text.setColor(DANGER);
                c.drawText(refusedText, cell.left + 2 * u, cell.top + 1.6f * u + th, text);
            }
            if (showsCount(id, count)) {
                String cs = Integer.toString(count);
                text.setColor(TEXT);
                text.setTextSize(ch * 0.22f);
                if (statusLayout) {
                    text.setTypeface(ST_FONT);
                    text.setShadowLayer(0.5f * u, 0.2f * u, 0.2f * u, 0xFF000000);
                }
                c.drawText(cs, cell.right - 2 * u - text.measureText(cs), cell.bottom - 2 * u, text);
                text.clearShadowLayer();
                text.setTypeface(SANS);
            }
            if (statusLayout && i == selSlot) chosenEdge(c, cell, u, now);
        }
        if (dragging && dragSlot >= 0 && dragSlot < n) {     // the dragged item under the finger
            Bitmap pic = picture(slots[dragSlot][0]);
            if (pic != null) {
                float k = Math.min(cw * 0.8f / pic.getWidth(), ch * 0.6f / pic.getHeight());
                float pw = pic.getWidth() * k, ph = pic.getHeight() * k;
                tmp.set(dragX - pw / 2, dragY - ph / 2, dragX + pw / 2, dragY + ph / 2);
                picture.setAlpha(220);
                c.drawBitmap(pic, null, tmp, picture);
                picture.setAlpha(255);
            }
        }
        if (!dragging && nameSlot >= 0 && nameSlot < n && slots[nameSlot][0] == nameId && now - nameTime < NAME_MS)
            drawName(c, area, u, cells.get(nameSlot));
    }

    /** The long-pressed item's name, on a label over its slot (under it on the top row). */
    private void drawName(Canvas c, RectF area, float u, RectF cell) {
        text.setTextSize(4.2f * u);
        float tw = text.measureText(nameText), th = text.getTextSize(), pad = 1.8f * u;
        float w = tw + 2 * pad, h = th + 2 * pad;
        float x = Math.max(area.left, Math.min(cell.centerX() - w / 2, area.right - w));
        float y = cell.top - h - 1 * u;
        if (y < area.top) y = cell.bottom + 1 * u;
        tmp.set(x, y, x + w, y + h);
        fill.setColor(0xF0101014);
        c.drawRoundRect(tmp, 1.2f * u, 1.2f * u, fill);
        stroke.setColor(DIM);
        stroke.setStrokeWidth(0.3f * u);
        c.drawRoundRect(tmp, 1.2f * u, 1.2f * u, stroke);
        text.setColor(TEXT);
        c.drawText(nameText, x + pad, y + pad + th * 0.85f, text);
    }

    /** Long-press on a slot: what the game calls the item in it. */
    private void showName(float x, float y) {
        int[][] slots = shownSlots();
        int i = slotAt(x, y);
        if (i < 0 || i >= slots.length || slots[i][0] == 0) return;
        int id = slots[i][0];
        String name = NativeState.nameOf(id);
        if (name == null || name.isEmpty()) name = Weapons.isWeapon(id) ? Weapons.name(id) : String.format("#%02X", id);
        nameSlot = i;
        nameId = id;
        nameText = name;
        nameTime = SystemClock.uptimeMillis();
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    }

    /** A tap on a slot: a weapon not already in hand is to be equipped, a healing item used (the
     *  game does it between frames); other items do nothing. Taps while a request is out are
     *  ignored, so a double tap can't use two herbs. */
    private void tapSlot(int i) {
        GameState s = state;
        if (s == null || i >= s.slots.length || askSlot >= 0 || askSort) return;
        int id = s.slots[i][0];
        boolean weapon = Weapons.isWeapon(id), heal = Weapons.isHealing(id);
        if (!(weapon || heal) || (weapon && i == s.equipSlot && id == s.equipId)) return;
        askSeq = NativeState.requestUse(i);
        askSlot = askSeq < 0 ? -1 : i;
        askFrom = -1;
        askTime = SystemClock.uptimeMillis();
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        invalidate();
    }

    /** An item dragged onto another: to be combined as the item menu's Combine does (reload,
     *  merge ammo, mix herbs or parts). Only the inventory's own slots take part. */
    private void combineSlots(int from, int to) {
        GameState s = state;
        if (s == null || askSlot >= 0 || askSort || from >= s.slots.length || to >= s.slots.length) return;
        if (s.slots[from][0] == 0) return;
        askSeq = NativeState.requestCombine(from, to, 0);
        askSlot = askSeq < 0 ? -1 : to;
        askFrom = from;
        askTime = SystemClock.uptimeMillis();
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
    }

    /** Follows the game's answer to the waiting request. */
    private void followAsk() {
        if (askSlot < 0 && !askSort) return;
        long now = SystemClock.uptimeMillis();
        if (askSort) {
            if (state != null && state.actSeq == askSeq) {
                int r = state.actResult;
                if (r == GameState.ACT_DONE) { doneAll = true; doneTime = now; }
                else {
                    sortRefusedText = r == GameState.ACT_NONEED ? "Already sorted" : refusal(r);
                    if (sortRefusedText != null) sortRefusedTime = now;
                }
                askSort = false;
            } else if (now - askTime > ASK_MS) askSort = false;
            return;
        }
        if (state != null && state.actSeq == askSeq) {
            int r = state.actResult;
            if (r == GameState.ACT_DONE) {
                doneAll = false;
                doneSlot = askSlot;
                doneFrom = askFrom;
                doneTime = now;
            }
            String why = refusal(r);
            if (why != null) {
                refusedSlot = askSlot;
                refusedTime = now;
                refusedText = why;
            }
            askSlot = -1;
        } else if (now - askTime > ASK_MS) {
            askSlot = -1;                                    // no answer: let it go
        }
    }

    private static String refusal(int r) {
        switch (r) {
            case GameState.ACT_BUSY: return "Not now";
            case GameState.ACT_NONEED: return "No need";
            case GameState.ACT_BAD: return "Can't use";
            case GameState.ACT_FULL: return "Full";
            case GameState.ACT_MENU: return "Use menu";
            case GameState.ACT_LOADED: return "Still loaded";
            case GameState.ACT_NOMIX: return "Can't combine";
            default: return null;
        }
    }

    /** Weapons with ammo and the ammo itself always show their count; other items when they stack. */
    private static boolean showsCount(int id, int count) {
        if (Weapons.isWeapon(id)) return Weapons.showsCount(id);
        return Weapons.isAmmo(id) || count > 1;
    }

    // ---------------------------------------------------------------- heartbeat
    // As the status screen draws it (0x506320 in ClaireU.exe), the same monitor as RE3's: 74
    // columns wide; a pen moves one column a game frame from -32 to 80 and starts again; behind
    // it a trail of 32 columns, each a vertical line <y, height> from the condition's waveform,
    // the newest in the condition's colour and each older one darker by its fade step (byte
    // arithmetic, as the game does it). The tables come from the running game.

    private static final int ECG_COLUMNS = 74, ECG_TRAIL = 32, ECG_ROWS = 36;
    private static final int ECG_START = -32, ECG_END = 80;
    private static final float ECG_FRAME_MS = 1000f / 30f;
    private static final int MONITOR = 0xFF000000, MONITOR_LINE = 0xFF0A2A10;
    private byte[] ecg;

    boolean hasHeartbeat() { return ecg != null; }
    void setHeartbeat(byte[] b) { if (b != null && b.length == 36 + 6 * ECG_COLUMNS * 2) ecg = b; }

    /** The condition's colour `k` columns behind the pen. */
    private int ecgColour(int status, int k) {
        int o = status * 6;
        int r = (ecg[o] & 0xFF) - (ecg[o + 3] & 0xFF) * k;
        int g = (ecg[o + 1] & 0xFF) - (ecg[o + 4] & 0xFF) * k;
        int b = (ecg[o + 2] & 0xFF) - (ecg[o + 5] & 0xFF) * k;
        return 0xFF000000 | (r & 0xFF) << 16 | (g & 0xFF) << 8 | (b & 0xFF);
    }

    private void drawHeartbeat(Canvas c, RectF r, int status, float u) {
        float px = Math.min(r.width() / ECG_COLUMNS, r.height() / ECG_ROWS);
        float w = ECG_COLUMNS * px, h = ECG_ROWS * px;
        RectF box = new RectF(r.centerX() - w / 2, r.centerY() - h / 2, r.centerX() + w / 2, r.centerY() + h / 2);
        fill.setColor(MONITOR);
        c.drawRect(box, fill);
        fill.setColor(MONITOR_LINE);                         // the monitor's scan lines
        for (int y = 1; y < ECG_ROWS; y += 2)
            c.drawRect(box.left, box.top + y * px, box.right, box.top + y * px + px * 0.5f, fill);
        if (ecg == null || status < 0 || status > 5) return;
        int cycle = ECG_END - ECG_START + 1;
        int pen = ECG_START + (int) ((SystemClock.uptimeMillis() / ECG_FRAME_MS) % cycle);
        int wave = 36 + status * ECG_COLUMNS * 2;
        for (int i = 0; i < ECG_TRAIL; i++) {
            int col = pen + i;
            if (col < 0 || col >= ECG_COLUMNS) continue;
            int y = ecg[wave + col * 2] & 0xFF, len = ecg[wave + col * 2 + 1] & 0xFF;
            fill.setColor(ecgColour(status, ECG_TRAIL - 1 - i));
            c.drawRect(box.left + col * px, box.top + y * px, box.left + (col + 1) * px,
                    box.top + (y + len + 1) * px, fill);
        }
    }

    /** Sets the text size to `max`, or smaller so `s` fits in `width`. */
    private void fitText(String s, float width, float max) {
        text.setTextSize(max);
        float w = text.measureText(s);
        if (w > width) text.setTextSize(max * width / w);
    }

    private void centered(Canvas c, String s, RectF r, float size, int color) {
        text.setTextSize(size);
        text.setColor(color);
        c.drawText(s, r.centerX() - text.measureText(s) / 2, r.centerY(), text);
    }
}
