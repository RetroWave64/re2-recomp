package com.re2thor.hud;

import android.graphics.Bitmap;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** A PlayStation TIM picture (4 or 8 bits a pixel, with a colour table), as the game keeps its
 *  map and item pictures. Turned into a Bitmap with one row of its colour table. */
final class Tim {
    final int width, height;
    private final int bpp, clutWidth, clutRows;
    private final byte[] pixels;     // the packed pixel data
    private final short[] clut;      // clutWidth x clutRows 15-bit colours

    private Tim(int width, int height, int bpp, byte[] pixels, short[] clut, int clutWidth, int clutRows) {
        this.width = width;
        this.height = height;
        this.bpp = bpp;
        this.pixels = pixels;
        this.clut = clut;
        this.clutWidth = clutWidth;
        this.clutRows = clutRows;
    }

    int rows() { return clutRows; }

    /** The TIMs one after another at the start of a file (the game's unpacked map file, itemall.bin). */
    static List<Tim> readAll(File f) throws IOException {
        byte[] data;
        try (FileInputStream in = new FileInputStream(f)) {
            data = Io.readAll(in);
        }
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        List<Tim> out = new ArrayList<>();
        int o = 0;
        while (o + 8 <= data.length && b.getInt(o) == 0x10) {
            int flag = b.getInt(o + 4), p = o + 8;
            int mode = flag & 7;
            if ((flag & 8) == 0 || mode > 1) break;              // only 4 and 8 bits with a colour table
            int clen = b.getInt(p), cw = b.getShort(p + 8) & 0xffff, ch = b.getShort(p + 10) & 0xffff;
            short[] clut = new short[cw * ch];
            for (int i = 0; i < clut.length; i++) clut[i] = b.getShort(p + 12 + i * 2);
            p += clen;
            int plen = b.getInt(p), pw = b.getShort(p + 8) & 0xffff, ph = b.getShort(p + 10) & 0xffff;
            if (plen < 12 || p + plen > data.length) break;
            byte[] px = new byte[plen - 12];
            System.arraycopy(data, p + 12, px, 0, px.length);
            int bpp = mode == 0 ? 4 : 8;
            out.add(new Tim(pw * (bpp == 4 ? 4 : 2), ph, bpp, px, clut, cw, ch));
            o = p + plen;
        }
        return out;
    }

    private static int argb(short v) {
        if (v == 0) return 0;                              // the game's see-through colour
        int r = v & 31, g = (v >> 5) & 31, bl = (v >> 10) & 31;
        return 0xff000000 | (r << 19 | (r >> 2) << 16) | (g << 11 | (g >> 2) << 8) | (bl << 3 | bl >> 2);
    }

    /** The rectangles (as {x0, y0, x1, y1}, exclusive) of the connected groups of pixels drawn in
     *  the given 15-bit colour, in colour table row 'row'. */
    List<int[]> groups(int row, int colour) {
        int base = Math.min(row, clutRows - 1) * clutWidth;
        boolean[] on = new boolean[width * height];
        for (int i = 0; i < on.length; i++) {
            int idx = bpp == 4 ? (pixels[i >> 1] >> ((i & 1) * 4)) & 15 : pixels[i] & 0xff;
            on[i] = (clut[base + Math.min(idx, clutWidth - 1)] & 0x7fff) == colour;
        }
        List<int[]> out = new ArrayList<>();
        int[] stack = new int[width * height];
        for (int s = 0; s < on.length; s++) {
            if (!on[s]) continue;
            int n = 0, x0 = width, y0 = height, x1 = 0, y1 = 0;
            stack[n++] = s;
            on[s] = false;
            while (n > 0) {
                int p = stack[--n], x = p % width, y = p / width;
                x0 = Math.min(x0, x); y0 = Math.min(y0, y); x1 = Math.max(x1, x + 1); y1 = Math.max(y1, y + 1);
                int[] nb = {x > 0 ? p - 1 : -1, x + 1 < width ? p + 1 : -1, y > 0 ? p - width : -1, y + 1 < height ? p + width : -1};
                for (int q : nb) if (q >= 0 && on[q]) { on[q] = false; stack[n++] = q; }
            }
            out.add(new int[]{x0, y0, x1, y1});
        }
        return out;
    }

    /** The picture in colour table row 'row'. */
    Bitmap bitmap(int row) {
        int base = Math.min(row, clutRows - 1) * clutWidth;
        int[] c = new int[width * height];
        for (int i = 0; i < c.length; i++) {
            int idx = bpp == 4 ? (pixels[i >> 1] >> ((i & 1) * 4)) & 15 : pixels[i] & 0xff;
            c[i] = argb(clut[base + Math.min(idx, clutWidth - 1)]);
        }
        return Bitmap.createBitmap(c, width, height, Bitmap.Config.ARGB_8888);
    }
}
