/* re2_shims.c - the Windows calls Resident Evil 2 makes that pcrecomp's win32hle does not answer.
 *
 * MSACM: like RE3 (on the same engine), RE2 decodes its MS-ADPCM sounds (the .sap
 * files) through the Audio Compression Manager: it enumerates drivers, keeps the one
 * whose short name is "MS-ADPCM", asks for a 16-bit PCM format, opens a stream and
 * converts each sound. Only that path is implemented: one driver, MS-ADPCM to
 * 16-bit PCM, and PCM to PCM (some rooms' streamed sounds are plain PCM: the game
 * still sends them through a stream), as a copy that widens 8-bit samples.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "win32hle.h"

#define ACM_DRIVER_ID   0xACD00001u
#define ACM_DRIVER      0xACD00002u
#define MAX_STREAMS     64

typedef struct {
    int      used, pcm;                             /* pcm: a PCM-to-PCM copy */
    uint16_t in_bits, out_bits;
    uint16_t channels, block_align, samples_per_block, ncoef;
    int16_t  coef[32][2];
} acm_stream;

static acm_stream g_streams[MAX_STREAMS];

static uint16_t rd16(const uint8_t *p) { return (uint16_t)(p[0] | p[1] << 8); }
static void wr16(uint8_t *p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
static void wr32(uint8_t *p, uint32_t v) { wr16(p, (uint16_t)v); wr16(p + 2, (uint16_t)(v >> 16)); }

/* acmDriverEnum(fnCallback, dwInstance, fdwEnum): one driver, MS-ADPCM. */
static void a_acmDriverEnum(void) {
    uint32_t cb = A32(0), inst = A32(1);
    uint32_t args[3] = { ACM_DRIVER_ID, inst, 1 /* ACMDRIVERDETAILS_SUPPORTF_CODEC */ };
    if (cb) hle_call_guest(cb, 3, args);
    RET(0, 3);
}

/* acmDriverDetailsA(hadid, padd, fdwDetails) */
static void a_acmDriverDetailsA(void) {
    uint8_t *d = APTR(1);
    if (!d) RET(11 /* MMSYSERR_INVALPARAM */, 3);
    uint32_t size = MEM32(A32(1));
    memset(d + 4, 0, size > 4 ? size - 4 : 0);
    memcpy(d + 4, "audc", 4);                       /* fccType */
    wr32(d + 0x18, 1);                              /* fdwSupport: codec */
    wr32(d + 0x1C, 1);                              /* cFormatTags */
    if (size >= 0x28 + 32) strcpy((char *)d + 0x28, "MS-ADPCM");
    if (size >= 0x48 + 128) strcpy((char *)d + 0x48, "Microsoft ADPCM CODEC");
    RET(0, 3);
}

/* acmDriverOpen(phad, hadid, fdwOpen) */
static void a_acmDriverOpen(void) {
    if (A32(0)) MEM32(A32(0)) = ACM_DRIVER;
    RET(0, 3);
}
static void a_acmDriverClose(void) { RET(0, 2); }

/* acmMetrics(hao, uMetric, pMetric) */
static void a_acmMetrics(void) {
    uint32_t metric = A32(1), out = A32(2);
    uint32_t v = 0;
    switch (metric) {
    case 0x32: v = 50; break;                       /* ACM_METRIC_MAX_SIZE_FORMAT: ADPCMWAVEFORMAT, 7 coefs */
    case 0x33: v = 0; break;
    default: fprintf(stderr, "[acm] acmMetrics %u\n", metric); v = 50; break;
    }
    if (out) MEM32(out) = v;
    RET(0, 3);
}

/* acmFormatSuggest(had, pwfxSrc, pwfxDst, cbwfxDst, fdwSuggest): 16-bit PCM of the source. */
static void a_acmFormatSuggest(void) {
    const uint8_t *s = APTR(1);
    uint8_t *d = APTR(2);
    if (!s || !d) RET(11, 5);
    uint16_t ch = rd16(s + 2);
    uint32_t rate = MEM32(A32(1) + 4);
    wr16(d, 1);                                     /* WAVE_FORMAT_PCM */
    wr16(d + 2, ch);
    wr32(d + 4, rate);
    wr32(d + 8, rate * ch * 2u);
    wr16(d + 12, (uint16_t)(ch * 2));
    wr16(d + 14, 16);
    if (A32(3) >= 18) wr16(d + 16, 0);
    RET(0, 5);
}

/* acmStreamOpen(phas, had, pwfxSrc, pwfxDst, pwfltr, dwCallback, dwInstance, fdwOpen) */
static void a_acmStreamOpen(void) {
    const uint8_t *s = APTR(2), *d = APTR(3);
    uint16_t tag = s ? rd16(s) : 0;
    if (tag != 2 && !(tag == 1 && d && rd16(d) == 1)) {
        fprintf(stderr, "[acm] acmStreamOpen: source format %u, destination %u: not handled\n",
                tag, d ? rd16(d) : 0);
        RET(512 /* ACMERR_NOTPOSSIBLE */, 8);
    }
    int i;
    for (i = 0; i < MAX_STREAMS && g_streams[i].used; i++) {}
    if (i == MAX_STREAMS) RET(4 /* MMSYSERR_ALLOCATED */, 8);
    acm_stream *st = &g_streams[i];
    memset(st, 0, sizeof *st);
    st->used = 1;
    if (tag == 1) {                                 /* PCM to PCM */
        st->pcm = 1;
        st->channels = rd16(s + 2);
        st->in_bits = rd16(s + 14);
        st->out_bits = rd16(d + 14);
        uint32_t in_rate = MEM32(A32(2) + 4), out_rate = MEM32(A32(3) + 4);
        if (rd16(d + 2) != st->channels || in_rate != out_rate ||
            (st->in_bits != 8 && st->in_bits != 16) || (st->out_bits != 8 && st->out_bits != 16))
            fprintf(stderr, "[acm] PCM stream: %u ch %u Hz %u-bit to %u ch %u Hz %u-bit (only the "
                    "sample width is converted)\n", st->channels, in_rate, st->in_bits,
                    rd16(d + 2), out_rate, st->out_bits);
        if (!st->channels || (st->in_bits != 8 && st->in_bits != 16) ||
            (st->out_bits != 8 && st->out_bits != 16)) { st->used = 0; RET(512, 8); }
        if (A32(0)) MEM32(A32(0)) = 0xAC500000u + (uint32_t)i;
        RET(0, 8);
    }
    st->channels = rd16(s + 2);
    st->block_align = rd16(s + 12);
    st->samples_per_block = rd16(s + 18);
    st->ncoef = rd16(s + 20);
    if (st->ncoef > 32) st->ncoef = 32;
    for (int k = 0; k < st->ncoef; k++) {
        st->coef[k][0] = (int16_t)rd16(s + 22 + 4 * k);
        st->coef[k][1] = (int16_t)rd16(s + 24 + 4 * k);
    }
    if (st->channels < 1 || st->channels > 2 || !st->block_align || !st->samples_per_block) {
        fprintf(stderr, "[acm] acmStreamOpen: odd ADPCM format ch %u align %u spb %u\n",
                st->channels, st->block_align, st->samples_per_block);
        st->used = 0;
        RET(512, 8);
    }
    if (A32(0)) MEM32(A32(0)) = 0xAC500000u + (uint32_t)i;
    RET(0, 8);
}

static acm_stream *stream_of(uint32_t has) {
    uint32_t i = has - 0xAC500000u;
    return i < MAX_STREAMS && g_streams[i].used ? &g_streams[i] : NULL;
}

static void a_acmStreamClose(void) {
    acm_stream *st = stream_of(A32(0));
    if (st) st->used = 0;
    RET(0, 2);
}

/* acmStreamSize(has, cbInput, pdwOutputBytes, fdwSize) */
static void a_acmStreamSize(void) {
    acm_stream *st = stream_of(A32(0));
    uint32_t in = A32(1), out = A32(2), flags = A32(3);
    if (!st || !out) RET(5 /* MMSYSERR_INVALHANDLE */, 4);
    if (st->pcm) {
        uint32_t fi = st->in_bits / 8u * st->channels, fo = st->out_bits / 8u * st->channels;
        MEM32(out) = (flags & 0xF) == 0 ? in / fi * fo : in / fo * fi;
        RET(0, 4);
    }
    uint32_t frame = 2u * st->channels;
    if ((flags & 0xF) == 0)                         /* ACM_STREAMSIZEF_SOURCE */
        MEM32(out) = (in / st->block_align) * st->samples_per_block * frame;
    else                                            /* ACM_STREAMSIZEF_DESTINATION */
        MEM32(out) = (in / (st->samples_per_block * frame)) * st->block_align;
    RET(0, 4);
}

/* ACMSTREAMHEADER: cbStruct, fdwStatus, dwUser, pbSrc, cbSrcLength, cbSrcLengthUsed,
 * dwSrcUser, pbDst, cbDstLength, cbDstLengthUsed, dwDstUser, reserved[10] */
#define H_STATUS  4
#define H_SRC     12
#define H_SRCLEN  16
#define H_SRCUSED 20
#define H_DST     28
#define H_DSTLEN  32
#define H_DSTUSED 36

static void a_acmStreamPrepareHeader(void) {
    uint32_t h = A32(1);
    if (h) MEM32(h + H_STATUS) |= 0x20000u;         /* ACMSTREAMHEADER_STATUSF_PREPARED */
    RET(0, 3);
}
static void a_acmStreamUnprepareHeader(void) {
    uint32_t h = A32(1);
    if (h) MEM32(h + H_STATUS) &= ~0x20000u;
    RET(0, 3);
}

static const int adapt[16] = { 230, 230, 230, 230, 307, 409, 512, 614, 768, 614, 512, 409, 307, 230, 230, 230 };

static int16_t clamp16(int v) { return (int16_t)(v < -32768 ? -32768 : v > 32767 ? 32767 : v); }

/* One MS-ADPCM block to PCM; returns samples per channel written. */
static int decode_block(const acm_stream *st, const uint8_t *in, int16_t *out) {
    int ch = st->channels, n = st->samples_per_block;
    int c1[2], c2[2], delta[2], s1[2], s2[2];
    const uint8_t *p = in;
    for (int c = 0; c < ch; c++) { int k = *p++; if (k >= st->ncoef) k = 0; c1[c] = st->coef[k][0]; c2[c] = st->coef[k][1]; }
    for (int c = 0; c < ch; c++) { delta[c] = (int16_t)rd16(p); p += 2; }
    for (int c = 0; c < ch; c++) { s1[c] = (int16_t)rd16(p); p += 2; }
    for (int c = 0; c < ch; c++) { s2[c] = (int16_t)rd16(p); p += 2; }
    for (int c = 0; c < ch; c++) out[c] = (int16_t)s2[c];
    for (int c = 0; c < ch; c++) out[ch + c] = (int16_t)s1[c];
    int written = 2 * ch, total = n * ch, c = 0;
    const uint8_t *end = in + st->block_align;
    while (written < total && p < end) {
        int b = *p++;
        for (int half = 0; half < 2 && written < total; half++) {
            int nib = half == 0 ? b >> 4 : b & 15;
            int snib = nib >= 8 ? nib - 16 : nib;
            int pred = ((s1[c] * c1[c]) + (s2[c] * c2[c])) >> 8;
            int16_t v = clamp16(pred + snib * delta[c]);
            s2[c] = s1[c];
            s1[c] = v;
            delta[c] = (delta[c] * adapt[nib]) >> 8;
            if (delta[c] < 16) delta[c] = 16;
            out[written++] = v;
            c = (c + 1) % ch;
        }
    }
    return written / ch;
}

/* acmStreamConvert(has, pash, fdwConvert) */
static void a_acmStreamConvert(void) {
    acm_stream *st = stream_of(A32(0));
    uint32_t h = A32(1);
    if (!st || !h) RET(5, 3);
    uint32_t src = MEM32(h + H_SRC), srclen = MEM32(h + H_SRCLEN);
    uint32_t dst = MEM32(h + H_DST), dstlen = MEM32(h + H_DSTLEN);
    if (st->pcm) {
        uint32_t bi = st->in_bits / 8u, bo = st->out_bits / 8u;
        uint32_t n = srclen / bi;                   /* samples */
        if (n > dstlen / bo) n = dstlen / bo;
        n -= n % st->channels;
        const uint8_t *in = (const uint8_t *)hle_ptr(src);
        uint8_t *o = (uint8_t *)hle_ptr(dst);
        if (bi == bo) memmove(o, in, (size_t)n * bi);
        else for (uint32_t k = 0; k < n; k++) {
            if (bo == 2) wr16(o + 2 * k, (uint16_t)((in[k] - 128) << 8));      /* 8 to 16 */
            else o[k] = (uint8_t)((rd16(in + 2 * k) >> 8) ^ 0x80);           /* 16 to 8 */
        }
        MEM32(h + H_SRCUSED) = n * bi;
        MEM32(h + H_DSTUSED) = n * bo;
        MEM32(h + H_STATUS) |= 0x10000u;
        RET(0, 3);
    }
    uint32_t frame = 2u * st->channels, block_out = st->samples_per_block * frame;
    uint32_t used_in = 0, used_out = 0;
    int16_t *tmp = malloc(block_out);
    while (tmp && used_in + st->block_align <= srclen && used_out + block_out <= dstlen) {
        int n = decode_block(st, (const uint8_t *)hle_ptr(src + used_in), tmp);
        memcpy(hle_ptr(dst + used_out), tmp, (size_t)n * frame);
        used_in += st->block_align;
        used_out += (uint32_t)n * frame;
    }
    free(tmp);
    MEM32(h + H_SRCUSED) = used_in;
    MEM32(h + H_DSTUSED) = used_out;
    MEM32(h + H_STATUS) |= 0x10000u;                /* ACMSTREAMHEADER_STATUSF_DONE */
    RET(0, 3);
}

/* SystemParametersInfoA(action, param, pv, winini): the game asks at start-up (and
 * turns the screen saver off). The work area is the whole 640x480 desktop; every
 * other request is answered "done" with nothing written. */
static void s_SystemParametersInfoA(void) {
    uint32_t action = A32(0), pv = A32(2);
    if (action == 0x30 && pv) {                     /* SPI_GETWORKAREA */
        MEM32(pv) = 0, MEM32(pv + 4) = 0, MEM32(pv + 8) = 640, MEM32(pv + 12) = 480;
    } else if (pv && (action == 0x10 || action == 0x72 || action == 0x26)) {
        MEM32(pv) = 0;                              /* SCREENSAVEACTIVE, SCREENSAVERRUNNING, ... off */
    }
    fprintf(stderr, "[re2] SystemParametersInfoA(%#x, %u, %08X)\n", action, A32(1), pv);
    RET(1, 4);
}

const win32hle_shim re2_shims[] = {
    { "SystemParametersInfoA", s_SystemParametersInfoA },
    { "acmDriverEnum", a_acmDriverEnum },
    { "acmDriverDetailsA", a_acmDriverDetailsA },
    { "acmDriverOpen", a_acmDriverOpen },
    { "acmDriverClose", a_acmDriverClose },
    { "acmMetrics", a_acmMetrics },
    { "acmFormatSuggest", a_acmFormatSuggest },
    { "acmStreamOpen", a_acmStreamOpen },
    { "acmStreamClose", a_acmStreamClose },
    { "acmStreamSize", a_acmStreamSize },
    { "acmStreamPrepareHeader", a_acmStreamPrepareHeader },
    { "acmStreamUnprepareHeader", a_acmStreamUnprepareHeader },
    { "acmStreamConvert", a_acmStreamConvert },
    { NULL, NULL },
};

/* Diagnostics (RE2_SLEEPTRACE=1 in re2.env), registered ahead of win32hle's own. */
const win32hle_shim re2_diag_shims[] = {
    { NULL, NULL },
};

/* Registered ahead of win32hle's own (the first registered name wins). */
const win32hle_shim re2_early_shims[] = {
    { NULL, NULL },
};
