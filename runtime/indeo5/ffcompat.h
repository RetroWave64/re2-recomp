/* Just enough of FFmpeg's libavutil / libavcodec internals to build its Indeo 5 decoder
 * (indeo5.c, ivi.c, ivi_dsp.c, vlc.c, get_bits.h of FFmpeg n7.1, LGPL-2.1, read from
 * dev-tools/ffmpeg-indeo5-n7.1, not kept in this repository) on its own. The stub headers
 * next to this one (avcodec.h, libavutil/mem.h, ...) all include this file.
 * This file itself is this project's own (MIT). */
#ifndef RE2_FFCOMPAT_H
#define RE2_FFCOMPAT_H

#include <errno.h>
#include <inttypes.h>
#include <limits.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/* ---- attributes, macros ---- */
#define av_always_inline inline __attribute__((always_inline))
#define av_cold __attribute__((cold))
#define av_unused __attribute__((unused))
#define av_builtin_constant_p __builtin_constant_p
#define FFMAX(a, b) ((a) > (b) ? (a) : (b))
#define FFMIN(a, b) ((a) > (b) ? (b) : (a))
#define FFSWAP(type, a, b) do { type SWAP_tmp = b; b = a; a = SWAP_tmp; } while (0)
#define FFSIGN(a) ((a) > 0 ? 1 : -1)
#define FFALIGN(x, a) (((x) + (a) - 1) & ~((a) - 1))
#define FF_ARRAY_ELEMS(a) (sizeof(a) / sizeof((a)[0]))
#define FALLTHROUGH __attribute__((fallthrough))
#define HAVE_FAST_64BIT 1
#define CONFIG_SAFE_BITSTREAM_READER 1
#define AV_INPUT_BUFFER_PADDING_SIZE 64

/* ---- errors, logging, asserts ---- */
#define AVERROR(e) (-(e))
#define FFERRTAG(a, b, c, d) (-(int)((a) | ((b) << 8) | ((c) << 16) | ((unsigned)(d) << 24)))
#define AVERROR_INVALIDDATA FFERRTAG('I', 'N', 'D', 'A')
#define AVERROR_PATCHWELCOME FFERRTAG('P', 'A', 'W', 'E')
#define AV_LOG_ERROR 16
#define AV_LOG_WARNING 24
#define AV_LOG_DEBUG 48
void av_log(void *avcl, int level, const char *fmt, ...);
#define ff_dlog(ctx, ...) do { } while (0)
#define avpriv_report_missing_feature(ctx, ...) av_log((ctx), AV_LOG_ERROR, "not supported: " __VA_ARGS__), av_log((ctx), AV_LOG_ERROR, "\n")
#define avpriv_request_sample(ctx, ...) av_log((ctx), AV_LOG_ERROR, "unexpected: " __VA_ARGS__), av_log((ctx), AV_LOG_ERROR, "\n")
#define av_assert0(cond) do { if (!(cond)) { fprintf(stderr, "[indeo5] assertion %s failed at %s:%d\n", #cond, __FILE__, __LINE__); abort(); } } while (0)
#define av_assert1(cond) ((void)0)
#define av_assert2(cond) ((void)0)

/* ---- memory ---- */
void *av_malloc(size_t size);
void *av_mallocz(size_t size);
void *av_calloc(size_t n, size_t size);
void *av_malloc_array(size_t n, size_t size);
void *av_realloc_f(void *ptr, size_t n, size_t size);
void av_free(void *ptr);
void av_freep(void *ptr);

/* ---- integer helpers ---- */
static inline int av_clip(int a, int amin, int amax) { return a < amin ? amin : a > amax ? amax : a; }
static inline uint8_t av_clip_uint8(int a) { return (a & ~0xFF) ? (uint8_t)((~a) >> 31) : (uint8_t)a; }
static inline unsigned av_clip_uintp2(int a, int p) { return (a & ~((1 << p) - 1)) ? (unsigned)((~a) >> 31 & ((1 << p) - 1)) : (unsigned)a; }
static inline int sign_extend(int val, unsigned bits) { unsigned shift = 8 * sizeof(int) - bits; union { unsigned u; int s; } v = { (unsigned)val << shift }; return v.s >> shift; }
static inline int64_t sign_extend64(int64_t val, unsigned bits) { unsigned shift = 64 - bits; union { uint64_t u; int64_t s; } v = { (uint64_t)val << shift }; return v.s >> shift; }
static inline unsigned zero_extend(unsigned val, unsigned bits) { return (val << ((8 * sizeof(int) - bits) & 31)) >> ((8 * sizeof(int) - bits) & 31); }
#define NEG_SSR32(a, s) (((int32_t)(a)) >> ((32 - (s)) & 31))
#define NEG_USR32(a, s) (((uint32_t)(a)) >> ((32 - (s)) & 31))
static inline int av_log2(unsigned v) { return v ? 31 - __builtin_clz(v) : 0; }

/* ---- unaligned reads ---- */
static inline uint32_t AV_RB32(const void *p) { const uint8_t *b = p; return (uint32_t)b[0] << 24 | (uint32_t)b[1] << 16 | (uint32_t)b[2] << 8 | b[3]; }
static inline uint32_t AV_RL32(const void *p) { const uint8_t *b = p; return (uint32_t)b[3] << 24 | (uint32_t)b[2] << 16 | (uint32_t)b[1] << 8 | b[0]; }
static inline uint64_t AV_RB64(const void *p) { const uint8_t *b = p; return (uint64_t)AV_RB32(b) << 32 | AV_RB32(b + 4); }
static inline uint64_t AV_RL64(const void *p) { const uint8_t *b = p; return (uint64_t)AV_RL32(b + 4) << 32 | AV_RL32(b); }
static inline unsigned AV_RL16(const void *p) { const uint8_t *b = p; return (unsigned)b[1] << 8 | b[0]; }
static inline unsigned AV_RB16(const void *p) { const uint8_t *b = p; return (unsigned)b[0] << 8 | b[1]; }
#define AV_RL8(p) (*(const uint8_t *)(p))
#define AV_RB8(p) (*(const uint8_t *)(p))
#define AV_COPY64(d, s) memcpy((d), (s), 8)

/* ---- tables ---- */
extern const uint8_t ff_reverse[256];
extern const uint8_t ff_zigzag_direct[64];

/* ---- sorting, threads ---- */
#define AV_QSORT(p, num, type, cmp) qsort((p), (num), sizeof(type), (cmp))
typedef int AVOnce;
#define AV_ONCE_INIT 0
static inline int ff_thread_once(AVOnce *once, void (*fn)(void)) { if (!*once) { *once = 1; fn(); } return 0; }

/* ---- the codec context, frames, packets ---- */
enum AVPixelFormat { AV_PIX_FMT_NONE = -1, AV_PIX_FMT_YUV410P = 6 };
enum AVCodecID { AV_CODEC_ID_NONE, AV_CODEC_ID_INDEO4, AV_CODEC_ID_INDEO5 };
enum AVMediaType { AVMEDIA_TYPE_VIDEO = 0 };
#define AV_CODEC_CAP_DR1 (1 << 1)
#define FF_CODEC_CAP_INIT_CLEANUP (1 << 1)

typedef struct AVCodecContext {
    void *priv_data;
    int width, height;
    enum AVPixelFormat pix_fmt;
    int64_t max_pixels;
    enum AVCodecID codec_id;
} AVCodecContext;

typedef struct AVFrame {
    uint8_t *data[4];
    int linesize[4];
    int width, height;
    uint8_t *buf;                                         /* one block for all three planes */
    size_t buf_size;
} AVFrame;

typedef struct AVPacket {
    const uint8_t *data;
    int size;
} AVPacket;

typedef struct FFCodec {
    struct { const char *name, *long_name; enum AVMediaType type; enum AVCodecID id; int capabilities; } p;
    int priv_data_size;
    int (*init)(AVCodecContext *);
    int (*close)(AVCodecContext *);
    int (*decode)(AVCodecContext *, AVFrame *, int *, AVPacket *);
    int caps_internal;
} FFCodec;
#define CODEC_LONG_NAME(s) .p.long_name = (s)
#define FF_CODEC_DECODE_CB(f) .decode = (f)

int ff_get_buffer(AVCodecContext *avctx, AVFrame *frame, int flags);
int ff_set_dimensions(AVCodecContext *avctx, int width, int height);
int av_image_check_size2(unsigned w, unsigned h, int64_t max_pixels, enum AVPixelFormat pix_fmt, int log_offset, void *log_ctx);
void av_frame_unref(AVFrame *frame);
void av_frame_move_ref(AVFrame *dst, AVFrame *src);
void av_frame_free(AVFrame **frame);

#endif
