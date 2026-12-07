/* A stand-in for SDL2_ttf, for the Android build (which has no FreeType): the calls
 * win32hle makes for GDI text and its menu, answered by runtime/compat/ttf_stb.c on
 * stb_truetype. Built without stb_truetype.h, opening a font fails and callers fall
 * back (no text). Fonts are drawn as SDL_ttf draws them: the em `ptsize` pixels high,
 * the baseline at the ascent; there is no hinting (stb_truetype has none). */
#ifndef RE2_SDL_TTF_STUB_H
#define RE2_SDL_TTF_STUB_H
#include <SDL2/SDL.h>
typedef struct TTF_Font TTF_Font;
#define TTF_STYLE_NORMAL    0
#define TTF_STYLE_BOLD      1
#define TTF_STYLE_ITALIC    2
#define TTF_STYLE_UNDERLINE 4
#define TTF_HINTING_NORMAL  0
#define TTF_HINTING_MONO    2
int TTF_Init(void);
int TTF_WasInit(void);
const char *TTF_GetError(void);
TTF_Font *TTF_OpenFont(const char *file, int ptsize);
TTF_Font *TTF_OpenFontRW(SDL_RWops *src, int freesrc, int ptsize);
void TTF_CloseFont(TTF_Font *font);
int TTF_FontAscent(const TTF_Font *font);
int TTF_FontDescent(const TTF_Font *font);
int TTF_FontHeight(const TTF_Font *font);
const char *TTF_FontFaceFamilyName(const TTF_Font *font);
int TTF_GlyphMetrics(TTF_Font *font, Uint16 ch, int *minx, int *maxx, int *miny, int *maxy, int *advance);
void TTF_SetFontHinting(TTF_Font *font, int hinting);
void TTF_SetFontKerning(TTF_Font *font, int allowed);
void TTF_SetFontStyle(TTF_Font *font, int style);
int TTF_SizeText(TTF_Font *font, const char *text, int *w, int *h);
int TTF_SizeUTF8(TTF_Font *font, const char *text, int *w, int *h);
SDL_Surface *TTF_RenderText_Blended(TTF_Font *font, const char *text, SDL_Color fg);
SDL_Surface *TTF_RenderText_Solid(TTF_Font *font, const char *text, SDL_Color fg);
SDL_Surface *TTF_RenderUTF8_Blended(TTF_Font *font, const char *text, SDL_Color fg);
SDL_Surface *TTF_RenderUTF8_Solid(TTF_Font *font, const char *text, SDL_Color fg);
#endif
