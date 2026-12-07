/* re2_indeo5.h on top of FFmpeg's Indeo 5 decoder (ff_indeo5_decoder). This project's own (MIT). */
#include "ffcompat.h"
#include "../host/re2_indeo5.h"

extern const FFCodec ff_indeo5_decoder;

struct re2_iv5 {
    AVCodecContext ctx;
    AVFrame frame;
    uint8_t *pad;                                         /* a padded copy of the chunk (the bit reader reads ahead) */
    int pad_cap;
};

re2_iv5 *re2_iv5_open(int w, int h) {
    re2_iv5 *d = calloc(1, sizeof *d);
    if (!d) return NULL;
    d->ctx.width = w, d->ctx.height = h, d->ctx.codec_id = AV_CODEC_ID_INDEO5;
    d->ctx.max_pixels = INT32_MAX;
    d->ctx.priv_data = av_mallocz((size_t)ff_indeo5_decoder.priv_data_size);
    if (!d->ctx.priv_data || ff_indeo5_decoder.init(&d->ctx) < 0) {
        if (d->ctx.priv_data) ff_indeo5_decoder.close(&d->ctx);
        av_free(d->ctx.priv_data);
        free(d);
        return NULL;
    }
    return d;
}

int re2_iv5_decode(re2_iv5 *d, const uint8_t *data, int size, const uint8_t *planes[3], int strides[3],
                   int *w, int *h) {
    if (!d || size <= 0) return 0;
    if (size + AV_INPUT_BUFFER_PADDING_SIZE > d->pad_cap) {
        free(d->pad);
        d->pad_cap = size + AV_INPUT_BUFFER_PADDING_SIZE;
        d->pad = malloc((size_t)d->pad_cap);
        if (!d->pad) { d->pad_cap = 0; return -1; }
    }
    memcpy(d->pad, data, (size_t)size);
    memset(d->pad + size, 0, AV_INPUT_BUFFER_PADDING_SIZE);
    AVPacket pkt = { d->pad, size };
    int got = 0;
    int r = ff_indeo5_decoder.decode(&d->ctx, &d->frame, &got, &pkt);
    if (r < 0) return -1;
    if (!got) return 0;
    for (int i = 0; i < 3; i++) planes[i] = d->frame.data[i], strides[i] = d->frame.linesize[i];
    *w = d->frame.width, *h = d->frame.height;
    return 1;
}

void re2_iv5_close(re2_iv5 *d) {
    if (!d) return;
    ff_indeo5_decoder.close(&d->ctx);
    av_free(d->ctx.priv_data);
    free(d->frame.buf);
    free(d->pad);
    free(d);
}
