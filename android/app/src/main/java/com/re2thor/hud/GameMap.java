package com.re2thor.hud;

import android.graphics.Bitmap;
import android.graphics.RectF;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The game's own floor maps (RE3's tracker has its GameMap too): per floor the rooms as the map
 * screen places them, and the pictures it draws them from, as re2_hud.c had the game unpack them
 * into tracker/ in the game folder (maps.json and map<NN>.tim).
 *
 * A room is a piece of the floor's pictures put at a place on the map: picture 0 (or 1 in the
 * room's second state, an opened shutter and the like) its walls and stairs, picture 2 its floor.
 * The tracker uses those only as shapes and colours them itself, as RE3's does.
 */
final class GameMap {
    /** The map screen's grid, in its pixels: the margin kept around a floor. */
    static final int GRID = 8;

    static final class Floor {
        int file, foundBit;
        /** u, v, w, h, x, y, ox, oy, seen bit, state bit, flags (Leon's in the low byte, Claire's in the high). */
        int[][] rooms;
        /** The walls (pictures 0, 1), the floor (picture 2) and the name and compass (picture 3). */
        Bitmap[] walls;
        /** The map's own door marks (the walls pictures' olive bars), per room entry, in map
         *  pixels: {x0, y0, x1, y1}. */
        List<float[]>[] marks;
        Bitmap floor, title;
        final RectF bounds = new RectF();
        /** The game's rooms on this floor: {stage, room, entry}. */
        int[][] ids = new int[0][];
        private boolean failed;
        /** The doors of each room entry, per character (0 Leon, 1 Claire); read when first wanted. */
        @SuppressWarnings("unchecked")
        private final List<Door>[][] doors = new List[2][];
        /** The item spots of each room entry, per character; read when first wanted. */
        @SuppressWarnings("unchecked")
        private final List<RoomItems.Spot>[][] items = new List[2][];
    }

    /** The item spots of room entry e of floor f in Leon's or Claire's game (RoomItems), from
     *  its room files. */
    List<RoomItems.Spot> items(Floor f, int e, boolean claire) {
        int who = claire ? 1 : 0;
        if (f.items[who] == null) {
            @SuppressWarnings("unchecked")
            List<RoomItems.Spot>[] all = new List[f.rooms.length];
            for (int i = 0; i < all.length; i++) all[i] = new java.util.ArrayList<>();
            for (int[] id : f.ids) {
                if (id[2] < 0 || id[2] >= all.length) continue;
                File rdt = new File(gameDir, String.format("Pl%d/Rdu/ROOM%X%02X%d.RDT", who, id[0] + 1, id[1], who));
                try (FileInputStream in = new FileInputStream(rdt)) {
                    all[id[2]].addAll(RoomItems.read(Io.readAll(in)));
                } catch (Exception ignored) {
                    // no such room for this character: no items
                }
            }
            f.items[who] = all;
        }
        return e >= 0 && e < f.items[who].length ? f.items[who][e] : java.util.Collections.emptyList();
    }

    /** A door of a room, on the map: its middle in map pixels, which way it lies, its lock. */
    static final class Door {
        final float x, y;
        final boolean wide;
        final int lock, key;
        /** Half its width and height on the map: the map's own mark when it has one. */
        final float hw, hh;

        Door(float x, float y, boolean wide, int lock, int key) {
            this(x, y, wide ? 2 : 1, wide ? 1 : 2, lock, key);
        }

        Door(float x, float y, float hw, float hh, int lock, int key) {
            this.x = x;
            this.y = y;
            this.hw = hw;
            this.hh = hh;
            this.wide = hw >= hh;
            this.lock = lock;
            this.key = key;
        }
    }

    /** The colour the map screen draws doors in (15-bit), in the walls pictures. */
    private static final int DOOR_MARK = 0x211;
    /** A door's place worked out from its room file is this close (map pixels) to its mark. */
    private static final float SNAP_PX = 7f;

    final Floor[] floors;
    private final File dir, gameDir;

    private GameMap(Floor[] floors, File dir) {
        this.floors = floors;
        this.dir = dir;
        this.gameDir = dir.getParentFile();
    }

    /** The doors of room entry e of floor f, for Leon's or Claire's game: every door the room's
     *  scripts can set (some only under conditions), read from its room file (Pl0/Rdu or
     *  Pl1/Rdu in the game folder). */
    List<Door> doors(Floor f, int e, boolean claire) {
        int who = claire ? 1 : 0;
        if (f.doors[who] == null) {
            @SuppressWarnings("unchecked")
            List<Door>[] all = new List[f.rooms.length];
            for (int i = 0; i < all.length; i++) all[i] = new java.util.ArrayList<>();
            for (int[] id : f.ids)
                if (id[2] >= 0 && id[2] < all.length) readDoors(f.rooms[id[2]], id[0], id[1], claire, all[id[2]]);
            if (pictures(f))
                for (int e2 = 0; e2 < all.length; e2++) all[e2] = snap(all[e2], f.marks[e2]);
            f.doors[who] = all;
        }
        return e >= 0 && e < f.doors[who].length ? f.doors[who][e] : java.util.Collections.emptyList();
    }

    /** The door commands in a room file's scripts (its init script through the main scripts,
     *  offsets 16 to 18 of the header): opcode 0x3B, 32 bytes {op, id, type 1 (door), sat,
     *  floor, super, s16 x, z, u16 w, d, the place it leads to (next x, y, z, dir, u8 stage,
     *  room, cut, floor), u8 dtype, door type, knock, lock, key, free}, and 0x68, the same with
     *  four corners instead of x, z, w, d (40 bytes). */
    private void readDoors(int[] q, int stage, int room, boolean claire, List<Door> out) {
        File rdt = new File(gameDir, String.format("Pl%d/Rdu/ROOM%X%02X%d.RDT", claire ? 1 : 0, stage + 1, room, claire ? 1 : 0));
        byte[] d;
        try (FileInputStream in = new FileInputStream(rdt)) {
            d = Io.readAll(in);
        } catch (Exception e) {
            return;
        }
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(d).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if (d.length < 8 + 23 * 4) return;
        int from = b.getInt(8 + 16 * 4), to = b.getInt(8 + 18 * 4);
        if (to <= from || to > d.length) to = d.length;
        if (from <= 0 || from >= d.length) return;
        for (int i = from; i + 40 <= to; i++) {
            int op = d[i] & 0xFF;
            if ((op != 0x3B && op != 0x68) || d[i + 2] != 1) continue;
            int k = op == 0x3B ? 0 : 8;                  // the four-corner kind is 8 bytes longer
            int nextStage = d[i + 22 + k] & 0xFF, nextRoom = d[i + 23 + k] & 0xFF;
            if (nextStage > 6 || nextRoom > 0x30) continue;
            float x0, z0, x1, z1;
            if (op == 0x3B) {
                int w = b.getShort(i + 10) & 0xFFFF, dd = b.getShort(i + 12) & 0xFFFF;
                if (w == 0 || dd == 0 || w > 20000 || dd > 20000) continue;
                x0 = b.getShort(i + 6); z0 = b.getShort(i + 8);
                x1 = x0 + w; z1 = z0 + dd;
            } else {
                x0 = z0 = Float.MAX_VALUE; x1 = z1 = -Float.MAX_VALUE;
                for (int c = 0; c < 4; c++) {
                    float x = b.getShort(i + 6 + c * 4), z = b.getShort(i + 8 + c * 4);
                    x0 = Math.min(x0, x); x1 = Math.max(x1, x); z0 = Math.min(z0, z); z1 = Math.max(z1, z);
                }
                if (x1 - x0 > 20000 || z1 - z0 > 20000) continue;
            }
            float[] p = toMap(q, (x0 + x1) / 2, (z0 + z1) / 2);
            boolean wide = x1 - x0 >= z1 - z0;
            int lock = d[i + 29 + k] & 0xFF, key = d[i + 30 + k] & 0xFF;
            boolean same = false;                          // the same door set twice (under two conditions)
            for (Door o : out)
                if (Math.abs(o.x - p[0]) < 1 && Math.abs(o.y - p[1]) < 1) { same = true; break; }
            if (!same) out.add(new Door(p[0], p[1], wide, lock, key));
            i += (op == 0x3B ? 32 : 40) - 1;
        }
    }

    /** Each door moved onto the nearest of the map's own door marks in its room, if one is
     *  close: the room file gives where the door's trigger is, a little inside the room, and the
     *  map draws the doorway on the wall. */
    private static List<Door> snap(List<Door> doors, List<float[]> marks) {
        List<Door> out = new java.util.ArrayList<>();
        for (Door d : doors) {
            float[] best = null;
            double bd = SNAP_PX;
            for (float[] k : marks) {
                double dist = Math.hypot(Math.max(0, Math.max(k[0] - d.x, d.x - k[2])),
                        Math.max(0, Math.max(k[1] - d.y, d.y - k[3])));
                if (dist < bd) { bd = dist; best = k; }
            }
            if (best == null) { out.add(d); continue; }
            Door n = new Door((best[0] + best[2]) / 2, (best[1] + best[3]) / 2,
                    (best[2] - best[0]) / 2, (best[3] - best[1]) / 2, d.lock, d.key);
            boolean same = false;
            for (Door o : out)
                if (o.x == n.x && o.y == n.y) { same = true; break; }
            if (!same) out.add(n);
        }
        return out;
    }

    /** A place in a room (world x, z) on the map, as the map screen places the player. */
    static float[] toMap(int[] q, float x, float z) {
        return new float[]{q[6] + (x + 28000) / 450f + 6, q[7] - (z + 28000) / 450f + 6};
    }

    /** The room lists in dir (tracker/), or null when the game hasn't unpacked them yet. */
    static GameMap load(File dir) {
        try {
            String js;
            try (FileInputStream in = new FileInputStream(new File(dir, "maps.json"))) {
                js = new String(Io.readAll(in), StandardCharsets.UTF_8);
            }
            JSONArray maps = new JSONObject(js).getJSONArray("maps");
            Floor[] fs = new Floor[maps.length()];
            for (int i = 0; i < fs.length; i++) {
                JSONObject m = maps.getJSONObject(i);
                Floor f = new Floor();
                f.file = m.getInt("file");
                f.foundBit = m.getInt("found");
                JSONArray rs = m.getJSONArray("rooms");
                f.rooms = new int[rs.length()][];
                boolean any = false;
                for (int r = 0; r < f.rooms.length; r++) {
                    JSONArray a = rs.getJSONArray(r);
                    int[] q = new int[a.length()];
                    for (int k = 0; k < q.length; k++) q[k] = a.getInt(k);
                    f.rooms[r] = q;
                    if (any) f.bounds.union(q[4], q[5], q[4] + q[2], q[5] + q[3]);
                    else { f.bounds.set(q[4], q[5], q[4] + q[2], q[5] + q[3]); any = true; }
                }
                f.bounds.inset(-GRID, -GRID);
                JSONArray ids = m.optJSONArray("ids");
                if (ids != null) {
                    f.ids = new int[ids.length()][];
                    for (int r = 0; r < f.ids.length; r++) {
                        JSONArray a = ids.getJSONArray(r);
                        f.ids[r] = new int[]{a.getInt(0), a.getInt(1), a.getInt(2)};
                    }
                }
                fs[i] = f;
            }
            GameMap g = new GameMap(fs, dir);
            g.readNames(new File(dir, "names.json"));
            return g;
        } catch (Exception e) {
            return null;
        }
    }

    /** Room names by room id ("10F"), when the tracker folder has a names.json: the game itself
     *  names only its save rooms, so these are made on the PC (tools/room_names.py) and kept out
     *  of the repository, like RE3's. */
    private final java.util.Map<String, String> names = new java.util.HashMap<>();

    private void readNames(File f) {
        if (!f.isFile()) return;
        try (FileInputStream in = new FileInputStream(f)) {
            JSONObject o = new JSONObject(new String(Io.readAll(in), StandardCharsets.UTF_8));
            JSONObject n = o.optJSONObject("names");
            if (n == null) n = o;
            for (java.util.Iterator<String> it = n.keys(); it.hasNext(); ) {
                String k = it.next();
                String v = n.optString(k, "");
                if (!v.isEmpty()) names.put(k.toUpperCase(java.util.Locale.ROOT), v);
            }
        } catch (Exception ignored) {
        }
    }

    /** The room's name, or null when there is none. */
    String roomName(String id) {
        return names.get(id);
    }

    /** The floor's pictures, read the first time they're wanted; false if they can't be. */
    boolean pictures(Floor f) {
        if (f.walls != null) return true;
        if (f.failed) return false;
        try {
            List<Tim> t = Tim.readAll(new File(dir, String.format("map%02d.tim", f.file)));
            f.walls = new Bitmap[]{t.get(0).bitmap(0), t.get(1).bitmap(0)};
            f.floor = t.get(2).bitmap(0);
            f.title = t.get(3).bitmap(0);
            @SuppressWarnings("unchecked")
            List<float[]>[] marks = new List[f.rooms.length];
            List<int[]> g0 = t.get(0).groups(0, DOOR_MARK), g1 = t.get(1).groups(0, DOOR_MARK);
            for (int r = 0; r < marks.length; r++) {
                int[] q = f.rooms[r];
                marks[r] = new java.util.ArrayList<>();
                for (List<int[]> gs : java.util.Arrays.asList(g0, g1))
                    for (int[] g : gs) {
                        if (g[0] < q[0] || g[1] < q[1] || g[2] > q[0] + q[2] || g[3] > q[1] + q[3]) continue;
                        float[] k = {g[0] - q[0] + q[4], g[1] - q[1] + q[5], g[2] - q[0] + q[4], g[3] - q[1] + q[5]};
                        boolean dup = false;
                        for (float[] o : marks[r])
                            if (o[0] == k[0] && o[1] == k[1] && o[2] == k[2] && o[3] == k[3]) { dup = true; break; }
                        if (!dup) marks[r].add(k);
                    }
            }
            f.marks = marks;
            return true;
        } catch (Exception e) {
            f.failed = true;
            return false;
        }
    }

    /** Whether the map screen draws room r of floor f now: a room the player has been in always;
     *  one not yet seen only once the floor's map has been picked up, and then only if it belongs
     *  to this character and to the scenario's version of the floor. */
    static boolean shown(Floor f, int[] r, GameState s) {
        if (s.seen(r[8])) return true;
        if (!s.mapFound(f.foundBit)) return false;
        int fl = s.claire() ? r[10] >> 8 : r[10] & 0xFF;
        boolean variant = (s.gflags & 0x40000000L) != 0;
        return !((fl & 1) != 0 && !variant) && !((fl & 2) != 0 && variant);
    }

    /** Where the map screen puts the player's arrow (the middle of its 12-pixel sprite), in map
     *  pixels, or null when the room isn't on this floor's list. */
    static float[] player(Floor f, GameState s) {
        if (s.entry < 0 || s.entry >= f.rooms.length) return null;
        int[] q = f.rooms[s.entry];
        return new float[]{q[6] + (s.x + 28000) / 450 + 6, q[7] - (s.z + 28000) / 450 + 6};
    }
}
