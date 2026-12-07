/* ttf_stb.c - the SDL2_ttf calls win32hle makes (runtime/compat/SDL2/SDL_ttf.h), on
 * stb_truetype (Sean Barrett's; MIT or public domain; STB, default dev-tools/stb, not in
 * this repository). The Android build has no FreeType, so without this the game's GDI
 * text (the save and load lists, some messages) is never drawn.
 *
 * As SDL_ttf: a font opened at `ptsize` has an em of that many pixels; text is one line,
 * TTF_FontHeight high, the baseline at TTF_FontAscent; Blended is ARGB8888 with the
 * coverage in alpha, Solid 8-bit with 1 where the coverage is half or more. Glyphs
 * 0-255 are kept once made. No hinting, no kerning (GDI's TextOut does not kern), no
 * styles (the callers make bold and italic themselves, or ask for a face that has them).
 * Without stb_truetype.h (no HAVE_STB_TRUETYPE) no font opens.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <SDL2/SDL.h>
#include "SDL2/SDL_ttf.h"

static char g_error[256] = "no font opened yet";
static int g_init;
int TTF_Init(void) { g_init = 1; return 0; }
int TTF_WasInit(void) { return g_init; }
const char *TTF_GetError(void) { return g_error; }

#ifdef HAVE_STB_TRUETYPE
#define STB_TRUETYPE_IMPLEMENTATION
#define STBTT_STATIC
#include "stb_truetype.h"

typedef struct {
    int made, w, h, xoff, yoff, adv;
    unsigned char *bmp;
} glyph_t;

struct TTF_Font {
    unsigned char *data;
    stbtt_fontinfo info;
    float scale;
    int asc, desc, height;                 /* desc is below the baseline: negative, as SDL_ttf's */
    char family[64];
    glyph_t g[256];
};

/* Codepoint cp's bitmap and metrics: from the cache for 0-255, else made into *tmp (free it). */
static const glyph_t *glyph(TTF_Font *f, uint32_t cp, glyph_t *tmp) {
    glyph_t *g = cp < 256 ? &f->g[cp] : tmp;
    if (cp < 256 && g->made) return g;
    memset(g, 0, sizeof *g);
    int adv = 0, lsb = 0;
    stbtt_GetCodepointHMetrics(&f->info, (int)cp, &adv, &lsb);
    g->adv = (int)lroundf((float)adv * f->scale);
    g->bmp = stbtt_GetCodepointBitmap(&f->info, 0, f->scale, (int)cp, &g->w, &g->h, &g->xoff, &g->yoff);
    if (!g->bmp) g->w = g->h = 0;
    g->made = 1;
    return g;
}
static void glyph_done(const glyph_t *g, const glyph_t *tmp) { if (g == tmp && tmp->bmp) stbtt_FreeBitmap(tmp->bmp, NULL); }

/* The next codepoint of text: a byte (Latin-1) or, with utf8, a UTF-8 sequence. */
static uint32_t next_cp(const char **s, int utf8) {
    const unsigned char *p = (const unsigned char *)*s;
    uint32_t c = *p++;
    if (utf8 && c >= 0xC0) {
        int more = c >= 0xF0 ? 3 : c >= 0xE0 ? 2 : 1;
        c &= 0x3Fu >> more;
        for (; more && (*p & 0xC0) == 0x80; more--) c = c << 6 | (*p++ & 0x3F);
    }
    *s = (const char *)p;
    return c;
}

static TTF_Font *open_mem(unsigned char *data, int ptsize) {
    int off = stbtt_GetFontOffsetForIndex(data, 0);
    TTF_Font *f = calloc(1, sizeof *f);
    if (!f || off < 0 || !stbtt_InitFont(&f->info, data, off)) {
        snprintf(g_error, sizeof g_error, "not a TrueType font");
        free(f), free(data);
        return NULL;
    }
    f->data = data;
    f->scale = stbtt_ScaleForMappingEmToPixels(&f->info, (float)(ptsize > 0 ? ptsize : 1));
    int a, d, gap;
    stbtt_GetFontVMetrics(&f->info, &a, &d, &gap);
    f->asc = (int)ceilf((float)a * f->scale);
    f->desc = (int)floorf((float)d * f->scale);
    f->height = f->asc - f->desc;
    int len = 0;                           /* the family (name 1): Windows' UTF-16BE, else the Mac's bytes */
    const char *n = stbtt_GetFontNameString(&f->info, &len, STBTT_PLATFORM_ID_MICROSOFT, STBTT_MS_EID_UNICODE_BMP, STBTT_MS_LANG_ENGLISH, 1);
    if (n) for (int i = 0, k = 0; i + 1 < len && k < (int)sizeof f->family - 1; i += 2) f->family[k++] = n[i] ? '?' : n[i + 1];
    else if ((n = stbtt_GetFontNameString(&f->info, &len, STBTT_PLATFORM_ID_MAC, 0, 0, 1)) != NULL)
        snprintf(f->family, sizeof f->family, "%.*s", len, n);
    return f;
}

TTF_Font *TTF_OpenFont(const char *file, int ptsize) {
    FILE *fp = file ? fopen(file, "rb") : NULL;
    if (!fp) { snprintf(g_error, sizeof g_error, "cannot open %s", file ? file : "(null)"); return NULL; }
    fseek(fp, 0, SEEK_END);
    long n = ftell(fp);
    fseek(fp, 0, SEEK_SET);
    unsigned char *data = n > 0 ? malloc((size_t)n) : NULL;
    if (!data || fread(data, 1, (size_t)n, fp) != (size_t)n) {
        fclose(fp), free(data);
        snprintf(g_error, sizeof g_error, "cannot read %s", file);
        return NULL;
    }
    fclose(fp);
    return open_mem(data, ptsize);
}
TTF_Font *TTF_OpenFontRW(SDL_RWops *src, int freesrc, int ptsize) {
    if (!src) { snprintf(g_error, sizeof g_error, "no source"); return NULL; }
    Sint64 n = SDL_RWsize(src);
    unsigned char *data = n > 0 ? malloc((size_t)n) : NULL;
    size_t got = data ? SDL_RWread(src, data, 1, (size_t)n) : 0;
    if (freesrc) SDL_RWclose(src);
    if (!data || got != (size_t)n) { free(data); snprintf(g_error, sizeof g_error, "cannot read the font"); return NULL; }
    return open_mem(data, ptsize);
}
void TTF_CloseFont(TTF_Font *f) {
    if (!f) return;
    for (int i = 0; i < 256; i++) if (f->g[i].bmp) stbtt_FreeBitmap(f->g[i].bmp, NULL);
    free(f->data);
    free(f);
}
int TTF_FontAscent(const TTF_Font *f) { return f ? f->asc : 0; }
int TTF_FontDescent(const TTF_Font *f) { return f ? f->desc : 0; }
int TTF_FontHeight(const TTF_Font *f) { return f ? f->height : 0; }
const char *TTF_FontFaceFamilyName(const TTF_Font *f) { return f ? f->family : ""; }
void TTF_SetFontHinting(TTF_Font *f, int h) { (void)f; (void)h; }
void TTF_SetFontKerning(TTF_Font *f, int k) { (void)f; (void)k; }
void TTF_SetFontStyle(TTF_Font *f, int s) { (void)f; (void)s; }

int TTF_GlyphMetrics(TTF_Font *f, Uint16 ch, int *minx, int *maxx, int *miny, int *maxy, int *advance) {
    if (!f) return -1;
    glyph_t tmp;
    const glyph_t *g = glyph(f, ch, &tmp);
    if (minx) *minx = g->xoff;
    if (maxx) *maxx = g->xoff + g->w;
    if (miny) *miny = -(g->yoff + g->h);
    if (maxy) *maxy = -g->yoff;
    if (advance) *advance = g->adv;
    glyph_done(g, &tmp);
    return 0;
}

/* The line's width: the advances, and as far as the last glyph's ink reaches. */
static int width_of(TTF_Font *f, const char *s, int utf8) {
    int pen = 0, right = 0;
    while (*s) {
        glyph_t tmp;
        const glyph_t *g = glyph(f, next_cp(&s, utf8), &tmp);
        if (g->w && pen + g->xoff + g->w > right) right = pen + g->xoff + g->w;
        pen += g->adv;
        glyph_done(g, &tmp);
    }
    return pen > right ? pen : right;
}
static int size_of(TTF_Font *f, const char *s, int *w, int *h, int utf8) {
    if (!f || !s) { snprintf(g_error, sizeof g_error, "no font"); return -1; }
    if (w) *w = width_of(f, s, utf8);
    if (h) *h = f->height;
    return 0;
}
int TTF_SizeText(TTF_Font *f, const char *s, int *w, int *h) { return size_of(f, s, w, h, 0); }
int TTF_SizeUTF8(TTF_Font *f, const char *s, int *w, int *h) { return size_of(f, s, w, h, 1); }

static SDL_Surface *render(TTF_Font *f, const char *s, SDL_Color fg, int utf8, int solid) {
    if (!f || !s) { snprintf(g_error, sizeof g_error, "no font"); return NULL; }
    int w = width_of(f, s, utf8), h = f->height;
    if (w <= 0 || h <= 0) { snprintf(g_error, sizeof g_error, "Text has zero width"); return NULL; }
    SDL_Surface *out = SDL_CreateRGBSurfaceWithFormat(0, w, h, solid ? 8 : 32, solid ? SDL_PIXELFORMAT_INDEX8 : SDL_PIXELFORMAT_ARGB8888);
    if (!out) { snprintf(g_error, sizeof g_error, "%s", SDL_GetError()); return NULL; }
    if (solid && out->format->palette) {
        SDL_Color c[2] = { { 0, 0, 0, 0 }, fg };
        SDL_SetPaletteColors(out->format->palette, c, 0, 2);
        SDL_SetColorKey(out, SDL_TRUE, 0);
    }
    SDL_LockSurface(out);
    memset(out->pixels, 0, (size_t)out->pitch * (size_t)h);
    uint32_t rgb = (uint32_t)fg.r << 16 | (uint32_t)fg.g << 8 | fg.b;
    int pen = 0;
    while (*s) {
        glyph_t tmp;
        const glyph_t *g = glyph(f, next_cp(&s, utf8), &tmp);
        for (int j = 0; j < g->h; j++) {
            int y = f->asc + g->yoff + j;
            if (y < 0 || y >= h) continue;
            uint8_t *row = (uint8_t *)out->pixels + (size_t)y * (size_t)out->pitch;
            for (int i = 0; i < g->w; i++) {
                int x = pen + g->xoff + i, a = g->bmp[j * g->w + i];
                if (x < 0 || x >= w || !a) continue;
                if (solid) { if (a >= 128) row[x] = 1; continue; }
                uint32_t *p = (uint32_t *)row + x;
                if ((uint32_t)a > *p >> 24) *p = (uint32_t)a << 24 | rgb;   /* overlapping glyphs: the more ink */
            }
        }
        pen += g->adv;
        glyph_done(g, &tmp);
    }
    SDL_UnlockSurface(out);
    return out;
}
SDL_Surface *TTF_RenderText_Blended(TTF_Font *f, const char *s, SDL_Color fg) { return render(f, s, fg, 0, 0); }
SDL_Surface *TTF_RenderText_Solid(TTF_Font *f, const char *s, SDL_Color fg) { return render(f, s, fg, 0, 1); }
SDL_Surface *TTF_RenderUTF8_Blended(TTF_Font *f, const char *s, SDL_Color fg) { return render(f, s, fg, 1, 0); }
SDL_Surface *TTF_RenderUTF8_Solid(TTF_Font *f, const char *s, SDL_Color fg) { return render(f, s, fg, 1, 1); }

#else  /* no stb_truetype: no font opens */
TTF_Font *TTF_OpenFont(const char *f, int s) { (void)f; (void)s; snprintf(g_error, sizeof g_error, "built without stb_truetype"); return NULL; }
TTF_Font *TTF_OpenFontRW(SDL_RWops *r, int c, int s) { if (c && r) SDL_RWclose(r); (void)s; snprintf(g_error, sizeof g_error, "built without stb_truetype"); return NULL; }
void TTF_CloseFont(TTF_Font *f) { (void)f; }
int TTF_FontAscent(const TTF_Font *f) { (void)f; return 0; }
int TTF_FontDescent(const TTF_Font *f) { (void)f; return 0; }
int TTF_FontHeight(const TTF_Font *f) { (void)f; return 0; }
const char *TTF_FontFaceFamilyName(const TTF_Font *f) { (void)f; return ""; }
int TTF_GlyphMetrics(TTF_Font *f, Uint16 c, int *a, int *b, int *d, int *e, int *g) {
    (void)f; (void)c; if (a) *a = 0; if (b) *b = 0; if (d) *d = 0; if (e) *e = 0; if (g) *g = 0; return -1; }
void TTF_SetFontHinting(TTF_Font *f, int h) { (void)f; (void)h; }
void TTF_SetFontKerning(TTF_Font *f, int k) { (void)f; (void)k; }
void TTF_SetFontStyle(TTF_Font *f, int s) { (void)f; (void)s; }
int TTF_SizeText(TTF_Font *f, const char *t, int *w, int *h) { (void)f; (void)t; if (w) *w = 0; if (h) *h = 0; return -1; }
int TTF_SizeUTF8(TTF_Font *f, const char *t, int *w, int *h) { return TTF_SizeText(f, t, w, h); }
SDL_Surface *TTF_RenderText_Blended(TTF_Font *f, const char *t, SDL_Color c) { (void)f; (void)t; (void)c; return NULL; }
SDL_Surface *TTF_RenderText_Solid(TTF_Font *f, const char *t, SDL_Color c) { (void)f; (void)t; (void)c; return NULL; }
SDL_Surface *TTF_RenderUTF8_Blended(TTF_Font *f, const char *t, SDL_Color c) { (void)f; (void)t; (void)c; return NULL; }
SDL_Surface *TTF_RenderUTF8_Solid(TTF_Font *f, const char *t, SDL_Color c) { (void)f; (void)t; (void)c; return NULL; }
#endif
