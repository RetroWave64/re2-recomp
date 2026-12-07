/* The few libavutil / libavcodec functions FFmpeg's Indeo 5 decoder calls (see ffcompat.h).
 * This project's own code (MIT). */
#include "ffcompat.h"

void av_log(void *avcl, int level, const char *fmt, ...) {
    (void)avcl;
    if (level > AV_LOG_ERROR) return;
    static int n;
    if (n++ > 50) return;                                 /* a broken movie should not flood the log */
    va_list ap;
    va_start(ap, fmt);
    fputs("[indeo5] ", stderr);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
}

void *av_malloc(size_t size) {
    return malloc(size ? size : 1);                       /* plain C here: no SIMD wants more alignment */
}
void *av_mallocz(size_t size) { void *p = av_malloc(size); if (p) memset(p, 0, size); return p; }
void *av_calloc(size_t n, size_t size) { return size && n > SIZE_MAX / size ? NULL : av_mallocz(n * size); }
void *av_malloc_array(size_t n, size_t size) { return size && n > SIZE_MAX / size ? NULL : av_malloc(n * size); }
void *av_realloc_f(void *ptr, size_t n, size_t size) {
    if (size && n > SIZE_MAX / size) { free(ptr); return NULL; }
    void *r = realloc(ptr, n * size ? n * size : 1);
    if (!r) free(ptr);
    return r;
}
void av_free(void *ptr) { free(ptr); }
void av_freep(void *ptr) { void **p = (void **)ptr; free(*p); *p = NULL; }

/* Bit reversal of a byte. */
#define R2(n) n, n + 2 * 64, n + 1 * 64, n + 3 * 64
#define R4(n) R2(n), R2(n + 2 * 16), R2(n + 1 * 16), R2(n + 3 * 16)
#define R6(n) R4(n), R4(n + 2 * 4), R4(n + 1 * 4), R4(n + 3 * 4)
const uint8_t ff_reverse[256] = { R6(0), R6(2), R6(1), R6(3) };

const uint8_t ff_zigzag_direct[64] = {
    0,  1,  8,  16, 9,  2,  3,  10, 17, 24, 32, 25, 18, 11, 4,  5,
    12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6,  7,  14, 21, 28,
    35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
    58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
};

int ff_set_dimensions(AVCodecContext *avctx, int width, int height) {
    if (width <= 0 || height <= 0 || width > 4096 || height > 4096) return AVERROR(EINVAL);
    avctx->width = width, avctx->height = height;
    return 0;
}
int av_image_check_size2(unsigned w, unsigned h, int64_t max_pixels, enum AVPixelFormat pix_fmt, int log_offset, void *log_ctx) {
    (void)max_pixels, (void)pix_fmt, (void)log_offset, (void)log_ctx;
    return w && h && w <= 4096 && h <= 4096 ? 0 : AVERROR(EINVAL);
}

/* YUV 4:1:0: a full-size Y plane, U and V a quarter as wide and high. The frame keeps its
 * block from one call to the next (one frame is decoded into again and again). */
int ff_get_buffer(AVCodecContext *avctx, AVFrame *f, int flags) {
    (void)flags;
    int w = avctx->width, h = avctx->height;
    int yw = FFALIGN(w, 16), yh = FFALIGN(h, 16), cw = FFALIGN((w + 3) / 4, 16), ch = (h + 3) / 4 + 1;
    size_t need = (size_t)yw * yh + 2 * (size_t)cw * ch + AV_INPUT_BUFFER_PADDING_SIZE;
    if (f->buf_size < need) {
        free(f->buf);
        f->buf = av_mallocz(need);
        f->buf_size = f->buf ? need : 0;
        if (!f->buf) return AVERROR(ENOMEM);
    }
    f->width = w, f->height = h;
    f->data[0] = f->buf, f->linesize[0] = yw;
    f->data[1] = f->buf + (size_t)yw * yh, f->linesize[1] = cw;
    f->data[2] = f->data[1] + (size_t)cw * ch, f->linesize[2] = cw;
    return 0;
}
void av_frame_unref(AVFrame *f) { (void)f; }
void av_frame_move_ref(AVFrame *dst, AVFrame *src) { *dst = *src; memset(src, 0, sizeof *src); }
void av_frame_free(AVFrame **f) { if (*f) { free((*f)->buf); free(*f); *f = NULL; } }
