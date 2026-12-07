/* re2_indeo5.h - Intel Indeo Video 5 frames to pixels, for the movies (re2_movie.c).
 * The decoder is FFmpeg's (built from dev-tools/ffmpeg-indeo5-n7.1 through runtime/indeo5);
 * without those files the build uses a stand-in that decodes nothing. */
#ifndef RE2_INDEO5_H
#define RE2_INDEO5_H
#include <stdint.h>

typedef struct re2_iv5 re2_iv5;

/* NULL when there is no decoder. */
re2_iv5 *re2_iv5_open(int w, int h);
/* One '00iv' chunk. 1 with a picture: Y at full size, U and V a quarter as wide and high;
 * 0 for none (a dropped or empty frame); -1 on an error. */
int re2_iv5_decode(re2_iv5 *d, const uint8_t *data, int size, const uint8_t *planes[3], int strides[3],
                   int *w, int *h);
void re2_iv5_close(re2_iv5 *d);

#endif
