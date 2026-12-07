/* re2_indeo5.h without a decoder (the build found no FFmpeg Indeo 5 files): movies keep their
 * sound, with no picture. This project's own (MIT). */
#include <stddef.h>
#include "../host/re2_indeo5.h"

re2_iv5 *re2_iv5_open(int w, int h) { (void)w, (void)h; return NULL; }
int re2_iv5_decode(re2_iv5 *d, const uint8_t *data, int size, const uint8_t *planes[3], int strides[3],
                   int *w, int *h) {
    (void)d, (void)data, (void)size, (void)planes, (void)strides, (void)w, (void)h;
    return -1;
}
void re2_iv5_close(re2_iv5 *d) { (void)d; }
