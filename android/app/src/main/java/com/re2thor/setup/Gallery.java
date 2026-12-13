package com.re2thor.setup;

import android.graphics.Bitmap;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Pictures for the start screen from the game's own art gallery: the Gallery folder of the user's
 * game files holds its pictures as PlayStation TIM files (8 or 4 bits a pixel with a palette).
 * Nothing of them is in this app: they are read where setup copied the game.
 */
final class Gallery {
    /** The concept painting of the police station's main hall, and where its painting is (the
     *  sheet around it is blank paper with a note). */
    private static final String HALL = "ROUGH49.dat";
    private static final int[] HALL_CROP = { 36, 14, 466, 326 };
    /** The character renders: front and back side by side, on white. */
    static final String LEON = "ILLUST01.dat", CLAIRE = "ILLUST03.dat";

    private Gallery() {}

    /** The main hall painting, or null when the game files don't have it. */
    static Bitmap hall(File gameDir) {
        Tim t = read(gameDir, HALL);
        if (t == null) return null;
        int x0 = HALL_CROP[0], y0 = HALL_CROP[1], x1 = Math.min(HALL_CROP[2], t.w), y1 = Math.min(HALL_CROP[3], t.h);
        if (x1 - x0 < 64 || y1 - y0 < 64) return t.bitmap();
        return Bitmap.createBitmap(t.bitmap(), x0, y0, x1 - x0, y1 - y0);
    }

    /**
     * A character's render from the front, its white paper made transparent: the near-white
     * reached from the edges goes, and the pixels along the outline lose the white mixed into
     * them, so they sit cleanly on a dark screen. Paper shut in by the figure goes too (see
     * enclosedPaper); the figure's own white stays.
     */
    static Bitmap figure(File gameDir, String name) {
        Tim t = read(gameDir, name);
        if (t == null) return null;
        int w = t.w / 2, h = t.h;                      // the left half: the front view
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) System.arraycopy(t.argb, y * t.w, px, y * w, w);
        boolean[] paper = new boolean[w * h];
        ArrayDeque<Integer> todo = new ArrayDeque<>();
        for (int x = 0; x < w; x++) { todo.add(x); todo.add((h - 1) * w + x); }
        for (int y = 0; y < h; y++) { todo.add(y * w); todo.add(y * w + w - 1); }
        while (!todo.isEmpty()) {
            int i = todo.poll();
            if (paper[i] || !nearWhite(px[i])) continue;
            paper[i] = true;
            int x = i % w, y = i / w;
            if (x > 0) todo.add(i - 1);
            if (x < w - 1) todo.add(i + 1);
            if (y > 0) todo.add(i - w);
            if (y < h - 1) todo.add(i + w);
        }
        enclosedPaper(px, paper, w, h);
        int bx0 = w, by0 = h, bx1 = -1, by1 = -1;
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (paper[i]) continue;
                boolean edge = (x > 0 && paper[i - 1]) || (x < w - 1 && paper[i + 1])
                        || (y > 0 && paper[i - w]) || (y < h - 1 && paper[i + w]);
                out[i] = edge ? unwhite(px[i]) : px[i];
                if (out[i] >>> 24 == 0) continue;
                bx0 = Math.min(bx0, x); bx1 = Math.max(bx1, x);
                by0 = Math.min(by0, y); by1 = Math.max(by1, y);
            }
        }
        if (bx1 < 0) return null;
        Bitmap all = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
        return Bitmap.createBitmap(all, bx0, by0, bx1 - bx0 + 1, by1 - by0 + 1);
    }

    /**
     * Paper the edges can't reach: the gaps between an arm and the body (Claire's, beside her
     * waist). A shut-in patch of near-white is paper when it is big, plain grey-white and
     * nearly all pure white; the white on a figure (Leon's R.P.D. letters and sleeves, a
     * highlight on a face) is small, tinted or shaded.
     */
    private static void enclosedPaper(int[] px, boolean[] paper, int w, int h) {
        boolean[] seen = new boolean[w * h];
        ArrayDeque<Integer> todo = new ArrayDeque<>();
        List<Integer> patch = new ArrayList<>();
        for (int s = 0; s < w * h; s++) {
            if (seen[s] || paper[s] || !nearWhite(px[s])) continue;
            patch.clear();
            seen[s] = true;
            todo.add(s);
            int pure = 0;
            boolean grey = true;
            while (!todo.isEmpty()) {
                int i = todo.poll();
                patch.add(i);
                int c = px[i], low = Math.min(c >> 16 & 255, Math.min(c >> 8 & 255, c & 255));
                if (low >= 247) pure++;
                if (low < 238) grey = false;
                int x = i % w, y = i / w;
                int[] next = { x > 0 ? i - 1 : -1, x < w - 1 ? i + 1 : -1, y > 0 ? i - w : -1, y < h - 1 ? i + w : -1 };
                for (int j : next) {
                    if (j < 0 || seen[j] || paper[j] || !nearWhite(px[j])) continue;
                    seen[j] = true;
                    todo.add(j);
                }
            }
            if (grey && patch.size() >= 200 && pure * 100 >= patch.size() * 85)
                for (int i : patch) paper[i] = true;
        }
    }

    private static boolean nearWhite(int c) {
        return (c >> 16 & 255) >= 226 && (c >> 8 & 255) >= 226 && (c & 255) >= 226;
    }

    /** c seen as a colour laid over white with some transparency: that colour and transparency. */
    private static int unwhite(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        int a = 255 - Math.min(r, Math.min(g, b));
        if (a <= 8) return 0;
        r = Math.max(0, 255 - (255 - r) * 255 / a);
        g = Math.max(0, 255 - (255 - g) * 255 / a);
        b = Math.max(0, 255 - (255 - b) * 255 / a);
        return a << 24 | r << 16 | g << 8 | b;
    }

    /** A TIM picture as ARGB. */
    private static final class Tim {
        final int w, h;
        final int[] argb;

        Tim(int w, int h, int[] argb) { this.w = w; this.h = h; this.argb = argb; }

        Bitmap bitmap() { return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888); }
    }

    private static Tim read(File gameDir, String name) {
        File f = new File(new File(gameDir, "Gallery"), name);
        if (!f.isFile()) return null;
        try {
            return tim(Files.readAllBytes(f.toPath()));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static int u16(byte[] d, int o) { return (d[o] & 255) | (d[o + 1] & 255) << 8; }

    private static int u32(byte[] d, int o) { return u16(d, o) | u16(d, o + 2) << 16; }

    /** A TIM file with a palette (4 or 8 bits a pixel); null for anything else. */
    private static Tim tim(byte[] d) {
        if (d.length < 20 || u32(d, 0) != 0x10) return null;
        int flag = u32(d, 4);
        if (flag != 8 && flag != 9) return null;
        int o = 8, clen = u32(d, o), cw = u16(d, o + 8), ch = u16(d, o + 10);
        int[] clut = new int[cw * ch];
        for (int i = 0; i < clut.length; i++) clut[i] = rgb(u16(d, o + 12 + 2 * i));
        o += clen;
        int pw = u16(d, o + 8), h = u16(d, o + 10), at = o + 12;
        int w = flag == 9 ? pw * 2 : pw * 4;
        if (at + (flag == 9 ? w : w / 2) * h > d.length) return null;
        int[] px = new int[w * h];
        for (int i = 0; i < px.length; i++) {
            int v = flag == 9 ? d[at + i] & 255 : (d[at + i / 2] >> ((i & 1) * 4)) & 15;
            px[i] = clut[v % clut.length];
        }
        return new Tim(w, h, px);
    }

    /** A PlayStation colour (5 bits each of red, green, blue) as opaque ARGB. */
    private static int rgb(int v) {
        int r = (v & 31) * 255 / 31, g = (v >> 5 & 31) * 255 / 31, b = (v >> 10 & 31) * 255 / 31;
        return 0xFF000000 | r << 16 | g << 8 | b;
    }
}
