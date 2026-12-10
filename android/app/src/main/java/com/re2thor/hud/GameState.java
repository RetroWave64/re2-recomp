package com.re2thor.hud;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One snapshot from re2_hud.c. The same shape as RE3's tracker's GameState where the games
 *  agree (slots, equip, act, status), plus what RE2's own map needs (floor, room entry, the
 *  game's bit arrays of rooms seen and maps found). */
final class GameState {
    boolean game;
    int stage, room, hp, hpMax, poison, facing;
    int x, z;
    /** The floor map the room is on (an index into maps.json) and the room's entry there; -1 if none. */
    int map = -1, entry = -1;
    int[][] slots = new int[0][];
    /** The character's own item (Leon's lighter, Claire's lockpick): {id, count}. */
    int[] special = {0, 0};
    /** Equipped inventory slot and item id (slot -1 when it isn't in a slot, id 0 for none). */
    int equipSlot = -1, equipId;
    long gflags, pflags;
    /** A screen over play (status screen, map, door, event): re2_hud.c menu_open. */
    boolean menu;
    /** The game's bit arrays: rooms seen, rooms in their second state, floor maps found. */
    byte[] visited = new byte[0], roomState = new byte[0], found = new byte[0];
    /** The game's bit array of doors unlocked, by a door's lock byte (& 0x3F). */
    byte[] locks = new byte[0];
    /** The script's flag groups re2_hud.c sends (those rooms test before placing an item, and 8:
     *  the items picked up), by group number. */
    final java.util.Map<Integer, byte[]> flags = new java.util.HashMap<>();
    /** The game has unpacked its floor maps into tracker/ in the game folder. */
    boolean exported;
    /** The last tracker action the game answered: its number and outcome (ACT_*). */
    int actSeq = -1, actResult;
    int actOption1, actOption2;
    static final int ACT_DONE = 1, ACT_BAD = 2, ACT_BUSY = 3, ACT_NONEED = 4, ACT_FULL = 5, ACT_MENU = 6,
            ACT_LOADED = 7, ACT_NOMIX = 8, ACT_CHOOSE = 9, ACT_MINES = 10;

    static GameState parse(String line) throws JSONException {
        JSONObject o = new JSONObject(line);
        GameState s = new GameState();
        s.game = o.optBoolean("game", false);
        if (!s.game) return s;
        s.stage = o.getInt("stage");
        s.room = o.getInt("room");
        s.map = o.optInt("map", -1);
        s.entry = o.optInt("entry", -1);
        s.x = o.getInt("x");
        s.z = o.getInt("z");
        s.facing = o.getInt("facing");
        s.hp = o.getInt("hp");
        s.hpMax = o.optInt("hpmax", 200);
        s.poison = o.optInt("poison", 0);
        s.gflags = o.optLong("gflags");
        s.pflags = o.optLong("pflags");
        s.menu = o.optInt("menu") != 0;
        s.exported = o.optInt("exported") == 1;
        JSONArray eq = o.optJSONArray("equip");
        if (eq != null) { s.equipSlot = eq.getInt(0); s.equipId = eq.getInt(1); }
        JSONArray act = o.optJSONArray("act");
        if (act != null) {
            s.actSeq = act.getInt(0);
            s.actResult = act.getInt(1);
        }
        JSONArray sp = o.optJSONArray("special");
        if (sp != null) s.special = new int[]{sp.getInt(0), sp.getInt(1)};
        JSONArray sl = o.getJSONArray("slots");
        s.slots = new int[sl.length()][];
        for (int i = 0; i < sl.length(); i++) {
            JSONArray e = sl.getJSONArray(i);
            s.slots[i] = new int[]{e.getInt(0), e.getInt(1)};
        }
        s.visited = bytes(o.optString("visited", ""));
        s.roomState = bytes(o.optString("state", ""));
        s.found = bytes(o.optString("found", ""));
        s.locks = bytes(o.optString("locks", ""));
        JSONObject fl = o.optJSONObject("flags");
        if (fl != null)
            for (java.util.Iterator<String> it = fl.keys(); it.hasNext(); ) {
                String g = it.next();
                s.flags.put(Integer.parseInt(g), bytes(fl.getString(g)));
            }
        return s;
    }

    /** Script flag n of a group (as ck tests it), or null when that group wasn't sent. */
    Boolean flag(int group, int n) {
        byte[] b = flags.get(group);
        if (b == null || n < 0 || ((n >> 5) * 4 + 3) >= b.length) return null;
        return bit(b, n);
    }

    /** An item spot's item has been picked up (its flag in group 8). */
    boolean itemTaken(int flag) { return Boolean.TRUE.equals(flag(8, flag)); }

    private static byte[] bytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++)
            b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    /** Room id as the game's files name it, e.g. "10D" (stage 1, room 0x0D). */
    String roomId() {
        return String.format("%X%02X", stage + 1, room & 0xFF);
    }

    /** Out of play (the title, the menus before a game) the player has no health and no items. */
    boolean inPlay() {
        if (!game) return false;
        if (hp > 0) return true;
        for (int[] slot : slots) if (slot[0] != 0) return true;
        return false;
    }

    boolean claire() { return (pflags & 1) != 0; }

    /** The equipped weapon's slot {id, count}, or null with nothing equipped. */
    int[] weapon() {
        if (equipSlot < 0 || equipSlot >= slots.length) return null;
        int[] slot = slots[equipSlot];
        return slot[0] == equipId && Weapons.isWeapon(equipId) ? slot : null;
    }

    static final int FINE = 0, CAUTION = 1, CAUTION_LOW = 2, DANGER = 3, POISON = 4;

    /** Health status as the game's own condition function (0x508D70 in ClaireU.exe) picks it:
     *  poison first, then above half the most health, above 40, above 20. */
    int status() {
        if (poison != 0) return POISON;
        if (hp > hpMax / 2) return FINE;
        if (hp > 40) return CAUTION;
        return hp > 20 ? CAUTION_LOW : DANGER;
    }

    boolean seen(int n) { return bit(visited, n); }
    boolean altState(int n) { return bit(roomState, n); }
    boolean mapFound(int n) { return bit(found, n); }

    /** A door is locked while its lock byte has the top bit and its unlock flag isn't set yet,
     *  as the game's door handler (0x4ECEC0 in ClaireU.exe) decides. */
    boolean locked(int lock) { return (lock & 0x80) != 0 && !bit(locks, lock & 0x3F); }

    /** The game's bit order: bit n is 0x80000000 >> (n & 31) in little-endian dword n >> 5. */
    private static boolean bit(byte[] b, int n) {
        int i = (n >> 5) * 4;
        if (n < 0 || i + 3 >= b.length) return false;
        int v = (b[i] & 0xFF) | (b[i + 1] & 0xFF) << 8 | (b[i + 2] & 0xFF) << 16 | (b[i + 3] & 0xFF) << 24;
        return (v & (0x80000000 >>> (n & 31))) != 0;
    }
}
