package com.re2thor.hud;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The item spots in a room file's scripts (RDT header offsets 16, the init script, and 17, the
 * main script: each a table of u16 procedure offsets), and the conditions each item is placed
 * under. The scripts are walked op by op with the sizes below (checked against every room file
 * of both games: each procedure ends where the next begins, and the walk meets every item).
 *
 * if (0x06) is {op, -, u16 length}: its block runs length bytes from the end of the op, to just
 * after its else when it has one. else (0x07) is the same; its block ends length bytes from the
 * op, at the endif. The conditions are the ops at the start of an if block: ck (0x21: {op,
 * group, flag, value}) is tested against the game's flags; any other condition (a compare, a key
 * check) can't be, and the item then counts as placed. An item spot is item_aot_set (0x4E, 22
 * bytes: {op, id, type 2, sat, floor, super, s16 x, z, u16 w, d, item, count, flag, md1,
 * action}) or its four-corner kind (0x69, 30 bytes, item, count and flag 8 bytes later); the
 * flag is the item's bit in flag group 8 once it is picked up. Alternatives (one item for each
 * story branch) share a flag: they are one spot.
 */
final class RoomItems {
    private RoomItems() {}

    private static final int[] SIZES = {
        1, 2, 1, 2, 4, 2, 4, 4, 2, 4, 3, 1, 1, 6, 2, 4,
        2, 4, 2, 4, 6, 2, 2, 6, 2, 2, 2, 6, 1, 4, 1, 1,
        1, 4, 4, 6, 4, 3, 6, 4, 1, 2, 1, 6, 20, 38, 3, 4,
        1, 1, 8, 8, 4, 3, 12, 4, 3, 8, 16, 32, 2, 3, 6, 4,
        8, 10, 1, 4, 22, 5, 10, 2, 16, 8, 2, 3, 5, 22, 22, 4,
        4, 6, 6, 6, 22, 6, 4, 8, 4, 4, 2, 2, 3, 2, 2, 2,
        14, 4, 2, 1, 16, 2, 1, 28, 40, 30, 6, 4, 1, 4, 6, 2,
        1, 1, 16, 8, 4, 22, 3, 4, 6, 1, 16, 16, 6, 6, 6, 6,
        2, 3, 3, 1, 1, 6, 1, 1, 3, 1, 6, 6, 8, 24, 24,
    };
    private static final int IF = 0x06, ELSE = 0x07, CK = 0x21, ITEM = 0x4E, ITEM4P = 0x69;
    /** Ops that can be an if's condition: ck, cmp, member_cmp, keep_item_ck, key and trigger
     *  checks, dir_ck, em_pos_ck, poison_ck, item_cmp. */
    private static final int[] CONDITIONS = { CK, 0x23, 0x3E, 0x5E, 0x4F, 0x50, 0x39, 0x85, 0x86, 0x81 };

    /** An item spot: its pickup flag, and for each item a script can place there the conditions
     *  it is placed under: per if/else block {else ? 1 : 0, group, flag, value, ...}. */
    static final class Spot {
        final int flag;
        final List<int[][]> alternatives = new ArrayList<>();
        Spot(int flag) { this.flag = flag; }
    }

    private static final class Block {
        final int end; List<int[]> ck; final boolean isElse;
        Block(int end, List<int[]> ck, boolean isElse) { this.end = end; this.ck = ck; this.isElse = isElse; }
    }

    static List<Spot> read(byte[] d) {
        Map<Integer, Spot> spots = new LinkedHashMap<>();
        if (d.length < 8 + 23 * 4) return new ArrayList<>();
        int[] offs = new int[23];
        for (int k = 0; k < 23; k++) offs[k] = s32(d, 8 + 4 * k);
        for (int region = 16; region <= 17; region++) {
            int base = offs[region];
            if (base <= 0 || base + 2 > d.length) continue;
            int end = d.length;
            for (int o : offs) if (o > base && o < end) end = o;
            walk(d, base, end, spots);
        }
        return new ArrayList<>(spots.values());
    }

    private static void walk(byte[] d, int base, int regionEnd, Map<Integer, Spot> spots) {
        int n = u16(d, base) / 2;
        if (n <= 0 || base + 2 * n > regionEnd) return;
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
        for (int k = 0; k < n; k++) set.add(u16(d, base + 2 * k));
        Integer[] starts = set.toArray(new Integer[0]);
        for (int pi = 0; pi < starts.length; pi++) {
            int pos = base + starts[pi];
            int stop = pi + 1 < starts.length ? base + starts[pi + 1] : regionEnd;
            List<Block> blocks = new ArrayList<>();
            Block reading = null;
            while (pos < stop && pos < d.length) {
                int op = d[pos] & 0xFF;
                if (op >= SIZES.length || pos + SIZES[op] > d.length) break;
                while (!blocks.isEmpty() && pos >= blocks.get(blocks.size() - 1).end) blocks.remove(blocks.size() - 1);
                if (reading != null && isCondition(op)) {
                    if (op != CK) reading.ck = null;          // can't be tested: counts as placed
                    else if (reading.ck != null) reading.ck.add(new int[] { d[pos + 1] & 0xFF, d[pos + 2] & 0xFF, d[pos + 3] & 0xFF });
                } else {
                    reading = null;
                }
                if (op == IF) {
                    reading = new Block(pos + 4 + u16(d, pos + 2), new ArrayList<>(), false);
                    blocks.add(reading);
                } else if (op == ELSE) {
                    List<int[]> ck = null;
                    Block top = blocks.isEmpty() ? null : blocks.get(blocks.size() - 1);
                    if (top != null && !top.isElse && top.end == pos + 4) {
                        ck = top.ck;
                        blocks.remove(blocks.size() - 1);
                    }
                    blocks.add(new Block(pos + u16(d, pos + 2), ck, true));
                } else if ((op == ITEM || op == ITEM4P) && (d[pos + 2] & 0xFF) == 2) {
                    int k = op == ITEM ? 0 : 8;
                    int item = u16(d, pos + 14 + k), flag = u16(d, pos + 18 + k);
                    if (item > 0 && item < 0x80 && !placeholder(d, pos, op)) {
                        Spot s = spots.get(flag);
                        if (s == null) spots.put(flag, s = new Spot(flag));
                        s.alternatives.add(when(blocks));
                    }
                }
                pos += SIZES[op];
            }
        }
    }

    /** An item put out of reach for an event to give later (the developed photos, a reward):
     *  parked at 20000, 20000 or 32000, 32000, outside every room, or 1 x 1 units in size (four
     *  corners all in one place). It is not lying in the room, so it doesn't count. */
    private static boolean placeholder(byte[] d, int pos, int op) {
        int x = s16(d, pos + 6), z = s16(d, pos + 8);
        if ((x == 20000 && z == 20000) || (x == 32000 && z == 32000)) return true;
        if (op == ITEM) return u16(d, pos + 10) <= 1 || u16(d, pos + 12) <= 1;
        for (int c = 1; c < 4; c++)                          // the four-corner kind: corners at +6
            if (s16(d, pos + 6 + 4 * c) != x || s16(d, pos + 8 + 4 * c) != z) return false;
        return true;
    }

    private static int s16(byte[] d, int i) { return (short) u16(d, i); }

    private static int[][] when(List<Block> blocks) {
        List<int[]> out = new ArrayList<>();
        for (Block b : blocks) {
            if (b.ck == null || b.ck.isEmpty()) continue;
            int[] w = new int[1 + 3 * b.ck.size()];
            w[0] = b.isElse ? 1 : 0;
            for (int i = 0; i < b.ck.size(); i++) System.arraycopy(b.ck.get(i), 0, w, 1 + 3 * i, 3);
            out.add(w);
        }
        return out.toArray(new int[0][]);
    }

    private static boolean isCondition(int op) {
        for (int c : CONDITIONS) if (c == op) return true;
        return false;
    }

    /** Whether the room's scripts would place an item now, as RE3's tracker decides it: an if
     *  block is passed when all its ck hold (an else block when not all do); a flag not sent
     *  counts as placed. */
    static boolean placed(int[][] when, GameState s) {
        for (int[] b : when) {
            boolean all = true, known = true;
            for (int k = 1; k + 2 < b.length; k += 3) {
                Boolean bit = s.flag(b[k], b[k + 1]);
                if (bit == null) { known = false; break; }
                if (bit != (b[k + 2] != 0)) all = false;
            }
            if (known && all == (b[0] != 0)) return false;
        }
        return true;
    }

    /** The spots that still hold an item: not picked up, and one of its items placed now. */
    static int left(List<Spot> spots, GameState s) {
        int left = 0;
        for (Spot sp : spots) {
            if (s.itemTaken(sp.flag)) continue;
            for (int[][] w : sp.alternatives) if (placed(w, s)) { left++; break; }
        }
        return left;
    }

    private static int u16(byte[] d, int i) { return (d[i] & 0xFF) | (d[i + 1] & 0xFF) << 8; }
    private static int s32(byte[] d, int i) { return u16(d, i) | u16(d, i + 2) << 16; }
}
