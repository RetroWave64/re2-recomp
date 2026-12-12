/* re2_movie.c - Resident Evil 2's movies (zmovie/*.bin, pl0/zmovie, pl1/zmovie).
 *
 * The game plays them through a DirectShow filter graph (LeonU.exe 0x417B00, the
 * branch with bit 8 of the player's flags clear, the one it takes): CoCreateInstance
 * (CLSID_FilterGraph), then
 *
 *   IGraphBuilder   RenderFile
 *   IVideoWindow    put_Owner (the game's window), put_WindowStyle, SetWindowPosition,
 *                   put_Visible: the picture goes in a child window
 *   IMediaControl   Run, Stop
 *   IMediaPosition  get_Duration, put_CurrentPosition, get_CurrentPosition: the game
 *                   polls the position each frame and ends the movie at the duration
 *
 * The files are AVIs: Intel Indeo Video 5 ('00iv' chunks, 320x160, 15 or 30 fps)
 * and 16-bit PCM sound ('01wb', 22,050 Hz). Here the sound is played (pushed a
 * little ahead of the clock to the runtime's mixer), and each time the game asks
 * the position the picture is decoded up to it (FFmpeg's Indeo 5 decoder, through
 * re2_indeo5.h) and shown over the game's screen, as Windows shows the video
 * window over the game's: given to the presenter through hle_dd_frame_hook, fitted
 * into the game's 320x240 picture (the middle of the 640x480 primary). (The other
 * branch, an AMMultiMediaStream drawing into a DirectDraw surface, as in RE3, is
 * not taken.)
 */
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <SDL2/SDL.h>
#include "win32hle.h"
#include "ddraw_int.h"
#include "re2_indeo5.h"

#define S_OK               0x00000000u
#define S_FALSE            0x00000001u
#define E_NOTIMPL          0x80004001u
#define E_NOINTERFACE      0x80004002u
#define E_POINTER          0x80004003u
#define E_FAIL             0x80004005u
#define VFW_E_NOT_FOUND    0x80040216u
#define STREAMSTATE_RUN    1
#define AUDIO_LEAD         0.35                          /* seconds of sound queued ahead of the clock */

static int g_trace;
#define TRACE(...) do { if (g_trace) fprintf(stderr, __VA_ARGS__); } while (0)

typedef struct { uint32_t off, size; } chunk;            /* data offset in the file, bytes */

typedef struct movie {
    uint32_t obj[5];                                     /* guest objects, one per interface (I_*) */
    FILE *f;
    int w, h, frames;                                    /* video: size, frame count */
    double fps;
    chunk *audio;                                        /* the sound chunks, in order */
    chunk *video;                                        /* the picture chunks, in order */
    int nvideo, next_video;                              /* ...how many; the next to decode */
    re2_iv5 *dec;                                        /* NULL: no decoder (no picture) */
    uint8_t *vbuf;                                       /* a chunk read from the file */
    uint32_t vbuf_cap;
    int naudio, rate, channels, block;                   /* PCM: Hz, channels, bytes per frame */
    int has_audio, want_audio;
    int state;                                           /* STREAMSTATE_STOP / RUN */
    double base, started;                                /* stream time when the clock last started; host clock then */
    int next_audio;                                      /* the next sound chunk to push */
    double audio_t;                                      /* stream time pushed up to */
    int stream;                                          /* mixer stream, -1 none */
    float gain;
} movie;

#define MAX_OBJS 32
static struct { uint32_t obj; movie *m; } g_obj[MAX_OBJS];

static void obj_add(uint32_t obj, movie *m) {
    for (int i = 0; i < MAX_OBJS; i++)
        if (!g_obj[i].obj) { g_obj[i].obj = obj, g_obj[i].m = m; return; }
}
static int obj_find(uint32_t obj) {
    for (int i = 0; i < MAX_OBJS; i++) if (g_obj[i].obj == obj) return i;
    return -1;
}
static movie *M(uint32_t obj) { int i = obj_find(obj); return i >= 0 ? g_obj[i].m : NULL; }

static double host_s(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + ts.tv_nsec / 1e9;
}
/* Time the app spends paused (Android: Home, or the Back panel) is left off the movie clock:
 * SDL pauses the sound device then, so the picture has to wait for it too, or the two come
 * back apart by as long as the pause lasted. SDL sends these events from the game's thread,
 * as it stops and as it carries on. */
static volatile double g_paused_total, g_paused_at = -1;
static int pause_watch(void *user, SDL_Event *e) {
    (void)user;
    if (e->type == SDL_APP_DIDENTERBACKGROUND) {
        if (g_paused_at < 0) g_paused_at = host_s();
    } else if (e->type == SDL_APP_WILLENTERFOREGROUND) {
        if (g_paused_at >= 0) g_paused_total += host_s() - g_paused_at;
        g_paused_at = -1;
    }
    return 1;
}
static double now_s(void) {
    static int watching;
    if (!watching) { watching = 1; SDL_AddEventWatch(pause_watch, NULL); }
    double t = host_s(), at = g_paused_at;
    return t - g_paused_total - (at >= 0 ? t - at : 0);
}
static double stream_time(const movie *m) {
    return m->state == STREAMSTATE_RUN ? m->base + (now_s() - m->started) : m->base;
}
static double duration(const movie *m) { return m->fps > 0 ? m->frames / m->fps : 0; }
static double position(movie *m);

/* ---- the AVI: headers, then the chunks of the movi list ---- */
static uint32_t rd32(const uint8_t *p) { return p[0] | p[1] << 8 | p[2] << 16 | (uint32_t)p[3] << 24; }

static void avi_close(movie *m) {
    if (m->f) fclose(m->f);
    m->f = NULL;
    free(m->audio), m->audio = NULL, m->naudio = 0, m->frames = 0;
    free(m->video), m->video = NULL, m->nvideo = 0, m->next_video = 0;
    re2_iv5_close(m->dec), m->dec = NULL;
    free(m->vbuf), m->vbuf = NULL, m->vbuf_cap = 0;
}

/* Walks the RIFF tree from off to end. Returns 0 on a file it cannot read. */
static int avi_walk(movie *m, long off, long end, int *cap, int *vcap, int *kind) {
    uint8_t h[12];
    while (off + 8 <= end) {
        if (fseek(m->f, off, SEEK_SET) || fread(h, 1, 12, m->f) < 8) return 0;
        uint32_t sz = rd32(h + 4);
        if (!memcmp(h, "LIST", 4) || !memcmp(h, "RIFF", 4)) {
            if (!avi_walk(m, off + 12, off + 8 + (long)sz, cap, vcap, kind)) return 0;
        } else if (!memcmp(h, "strh", 4)) {                /* a stream: 1 video, 2 sound */
            uint8_t s[56] = { 0 };
            fseek(m->f, off + 8, SEEK_SET);
            if (fread(s, 1, sz < 56 ? sz : 56, m->f) < 36) return 0;
            *kind = !memcmp(s, "vids", 4) ? 1 : !memcmp(s, "auds", 4) ? 2 : 0;
            if (*kind == 1 && rd32(s + 20)) m->fps = (double)rd32(s + 24) / rd32(s + 20);   /* rate / scale */
        } else if (!memcmp(h, "strf", 4)) {
            uint8_t s[40] = { 0 };
            fseek(m->f, off + 8, SEEK_SET);
            if (fread(s, 1, sz < 40 ? sz : 40, m->f) < 16) return 0;
            if (*kind == 1) m->w = (int)rd32(s + 4), m->h = abs((int)rd32(s + 8));
            if (*kind == 2 && (s[0] | s[1] << 8) == 1 && (s[14] | s[15] << 8) == 16)      /* WAVE_FORMAT_PCM, 16-bit */
                m->has_audio = 1, m->channels = s[2] | s[3] << 8, m->rate = (int)rd32(s + 4),
                m->block = s[12] | s[13] << 8;
        } else if ((h[2] == 'i' && h[3] == 'v') || (h[2] == 'd' && (h[3] == 'c' || h[3] == 'b'))) {
            m->frames++;                                 /* a video frame ('00iv', '00dc', '00db') */
            if (m->nvideo == *vcap) {
                int ncap = *vcap ? *vcap * 2 : 256;
                chunk *v = realloc(m->video, (size_t)ncap * sizeof *v);
                if (!v) return 0;
                m->video = v, *vcap = ncap;
            }
            m->video[m->nvideo].off = (uint32_t)off + 8, m->video[m->nvideo].size = sz;
            m->nvideo++;
        } else if (h[2] == 'w' && h[3] == 'b') {
            if (m->naudio == *cap) {
                int ncap = *cap ? *cap * 2 : 256;
                chunk *a = realloc(m->audio, (size_t)ncap * sizeof *a);
                if (!a) return 0;
                m->audio = a, *cap = ncap;
            }
            m->audio[m->naudio].off = (uint32_t)off + 8, m->audio[m->naudio].size = sz;
            m->naudio++;
        }
        off += 8 + (long)sz + (sz & 1);
    }
    return 1;
}

static int avi_open(movie *m, const char *path) {
    uint8_t h[12];
    avi_close(m);
    m->f = fopen(path, "rb");
    if (!m->f || fread(h, 1, 12, m->f) < 12 || memcmp(h, "RIFF", 4) || memcmp(h + 8, "AVI ", 4)) return 0;
    fseek(m->f, 0, SEEK_END);
    long end = ftell(m->f);
    int cap = 0, vcap = 0, kind = 0;
    m->w = m->h = 0, m->fps = 0, m->has_audio = 0, m->block = 0;
    if (!avi_walk(m, 12, end, &cap, &vcap, &kind)) return 0;
    if (m->fps <= 0) m->fps = 15;
    if (!m->block || !m->rate || !m->channels) m->has_audio = 0;
    return m->w > 0 && m->h > 0;
}

/* ---- sound: pushed ahead of the clock, to the mixer ---- */
static void audio_fill(movie *m) {
    if (!m->has_audio || !m->want_audio || m->state != STREAMSTATE_RUN || !m->f) return;
    if (m->stream < 0) {
        m->stream = hle_audio_stream_open(m->rate, m->channels);
        if (m->stream < 0) { m->has_audio = 0; return; }
        hle_audio_stream_gain(m->stream, m->gain);
    }
    double until = stream_time(m) + AUDIO_LEAD;
    static int16_t *buf;
    static uint32_t cap;
    while (m->audio_t < until && m->next_audio < m->naudio) {
        chunk c = m->audio[m->next_audio++];
        if (c.size > cap) { free(buf); buf = malloc(c.size); cap = buf ? c.size : 0; if (!buf) return; }
        fseek(m->f, (long)c.off, SEEK_SET);
        uint32_t got = (uint32_t)fread(buf, 1, c.size, m->f);
        int n = (int)(got / (uint32_t)m->block);
        if (n > 0) hle_audio_stream_push(m->stream, buf, n);
        m->audio_t += (double)(c.size / (uint32_t)m->block) / m->rate;
    }
}
static void audio_flush(movie *m) {
    if (m->stream >= 0) hle_audio_stream_close(m->stream);
    m->stream = -1;
}
/* The sound from stream time t: the chunk that holds it (chunks are pushed whole). */
static void audio_seek(movie *m, double t) {
    double at = 0;
    int i = 0;
    for (; i < m->naudio && m->block && m->rate; i++) {
        double len = (double)(m->audio[i].size / (uint32_t)m->block) / m->rate;
        if (at + len > t) break;
        at += len;
    }
    m->next_audio = i, m->audio_t = at;
}

/* ---- the picture: decoded up to the clock, shown over the game's screen ---- */
static pthread_mutex_t g_pic_lock = PTHREAD_MUTEX_INITIALIZER;
static uint16_t *g_pic;                                  /* the latest picture, RGB565 */
static int g_pic_w, g_pic_h, g_pic_on;
static int g_win[4];                                     /* the video window the game set: x, y, w, h (0 w: none) */
static movie *g_pic_owner;                               /* the movie showing it */
static surf_t *g_primary;                                /* seen by the frame hook */
static uint8_t *g_comp;                                  /* the primary with the picture over it */
static size_t g_comp_size;

static inline uint16_t rgb565(int y, int u, int v) {     /* BT.601, full range */
    int r = y + ((359 * v) >> 8), g = y - ((88 * u + 183 * v) >> 8), b = y + ((454 * u) >> 8);
    r = r < 0 ? 0 : r > 255 ? 255 : r, g = g < 0 ? 0 : g > 255 ? 255 : g, b = b < 0 ? 0 : b > 255 ? 255 : b;
    return (uint16_t)((r >> 3) << 11 | (g >> 2) << 5 | b >> 3);
}
static void picture_set(movie *m, const uint8_t *pl[3], const int st[3], int w, int h) {
    pthread_mutex_lock(&g_pic_lock);
    if (w != g_pic_w || h != g_pic_h || !g_pic) {
        free(g_pic);
        g_pic = malloc((size_t)w * (size_t)h * 2);
        g_pic_w = g_pic ? w : 0, g_pic_h = g_pic ? h : 0;
    }
    if (g_pic) {
        for (int y = 0; y < h; y++) {
            const uint8_t *py = pl[0] + (size_t)y * st[0], *pu = pl[1] + (size_t)(y >> 2) * st[1], *pv = pl[2] + (size_t)(y >> 2) * st[2];
            uint16_t *o = g_pic + (size_t)y * w;
            for (int x = 0; x < w; x++) o[x] = rgb565(py[x], pu[x >> 2] - 128, pv[x >> 2] - 128);
        }
        g_pic_on = 1, g_pic_owner = m;
    }
    pthread_mutex_unlock(&g_pic_lock);
    if (g_primary) hle_dd_mark(g_primary);               /* show it, even if the game draws nothing meanwhile */
}
static void picture_off(movie *m) {
    pthread_mutex_lock(&g_pic_lock);
    int was = g_pic_on && g_pic_owner == m;
    if (g_pic_owner == m) g_pic_on = 0, g_pic_owner = NULL;
    pthread_mutex_unlock(&g_pic_lock);
    if (was && g_primary) hle_dd_mark(g_primary);
}
/* 1 while a movie's picture is laid over the primary: the presenter shows it from memory (re2_gles.c). */
int re2_movie_showing(void) { return g_pic_on; }
/* The presenter's frame: the primary, and over it the picture. Where: the video window the
 * game set, in its 640x480 window, which shows the game's 320x240 picture scaled up (GOG's
 * ddraw.dll): so half that rectangle, in the 320x240 picture in the middle of the primary.
 * With no window set, the picture fitted into that 320x240. */
static const uint8_t *frame_hook(surf_t *primary) {
    g_primary = primary;
    if (!g_pic_on || primary->bpp != 16) return NULL;
    if (hle_dd_sync_hook) hle_dd_sync_hook(primary);     /* a GPU renderer's newer picture of it: into memory first */
    pthread_mutex_lock(&g_pic_lock);
    const uint8_t *out = NULL;
    size_t size = (size_t)primary->pitch * (size_t)primary->h;
    if (g_pic_on && g_pic && size) {
        if (g_comp_size < size) { free(g_comp); g_comp = malloc(size); g_comp_size = g_comp ? size : 0; }
        if (g_comp) {
            memcpy(g_comp, primary->px, size);
            int ax = 0, ay = 0, aw = primary->w, ah = primary->h;
            if (aw == 640 && ah == 480) ax = 160, ay = 120, aw = 320, ah = 240;
            int dw = aw, dh = (int)((long)g_pic_h * aw / g_pic_w);
            if (dh > ah) dh = ah, dw = (int)((long)g_pic_w * ah / g_pic_h);
            int dx = ax + (aw - dw) / 2, dy = ay + (ah - dh) / 2;
            if (g_win[2] > 0 && g_win[3] > 0) {          /* window coordinates (640x480) to the picture's */
                dx = ax + g_win[0] * aw / 640, dy = ay + g_win[1] * ah / 480;
                dw = g_win[2] * aw / 640, dh = g_win[3] * ah / 480;
                if (dx < ax) dw -= ax - dx, dx = ax;
                if (dy < ay) dh -= ay - dy, dy = ay;
                if (dx + dw > ax + aw) dw = ax + aw - dx;
                if (dy + dh > ay + ah) dh = ay + ah - dy;
                if (dw <= 0 || dh <= 0) dw = dh = 0;
            }
            for (int y = 0; y < dh; y++) {
                const uint16_t *src = g_pic + (size_t)(y * g_pic_h / dh) * g_pic_w;
                uint16_t *d = (uint16_t *)(g_comp + (size_t)(dy + y) * primary->pitch) + dx;
                if (dw == g_pic_w) memcpy(d, src, (size_t)dw * 2);
                else for (int x = 0; x < dw; x++) d[x] = src[x * g_pic_w / dw];
            }
            out = g_comp;
        }
    }
    pthread_mutex_unlock(&g_pic_lock);
    return out;
}
/* Decode up to the frame due at the clock (each one: they build on each other). */
static void video_fill(movie *m) {
    if (!m->f || !m->nvideo || m->w <= 0) return;
    if (!m->dec) {
        static int none;
        m->dec = re2_iv5_open(m->w, m->h);
        if (!m->dec) { if (!none++) fprintf(stderr, "[movie] no Indeo 5 decoder: no picture\n"); return; }
        m->next_video = 0;
    }
    int due = (int)(position(m) * m->fps);
    if (due >= m->nvideo) due = m->nvideo - 1;
    const uint8_t *pl[3] = { 0 };
    int st[3], w = 0, h = 0, got = 0, steps = 0;
    while (m->next_video <= due && steps++ < 600) {
        chunk c = m->video[m->next_video++];
        if (c.size > m->vbuf_cap) {
            free(m->vbuf);
            m->vbuf = malloc(c.size);
            m->vbuf_cap = m->vbuf ? c.size : 0;
            if (!m->vbuf) return;
        }
        fseek(m->f, (long)c.off, SEEK_SET);
        int n = (int)fread(m->vbuf, 1, c.size, m->f);
        int r = re2_iv5_decode(m->dec, m->vbuf, n, pl, st, &w, &h);
        if (r > 0) got = 1;
        else if (r < 0) { static int errs; if (errs++ < 5) fprintf(stderr, "[movie] frame %d: not decoded\n", m->next_video - 1); }
    }
    if (got) picture_set(m, pl, st, w, h);
}
/* A jump back: the frames are decoded again from the first (they are small and quick). */
static void video_seek(movie *m, double t) {
    int due = (int)(t * m->fps);
    if (due < m->next_video) { re2_iv5_close(m->dec), m->dec = NULL, m->next_video = 0; }
}

static void movie_close(movie *m) {
    if (!m) return;
    picture_off(m);
    audio_flush(m);
    avi_close(m);
}


/* ===================== the filter graph ===================== */
/* One movie, several guest objects: one per interface the game asks for, each
 * with its own vtable and count; the movie goes when the last of them does. */
enum { I_GRAPH, I_CONTROL, I_POSITION, I_WINDOW, I_AUDIO, I_N };
static const uint32_t k_iid_d1[I_N] = { 0x56A868A9, 0x56A868B1, 0x56A868B2, 0x56A868B4, 0x56A868B3 };
static const uint8_t k_iid_tail[12] = { 0xD4, 0x0A, 0xCE, 0x11, 0xB0, 0x3A, 0x00, 0x20, 0xAF, 0x0B, 0xA7, 0x70 };
static uint32_t g_vt[I_N];

static int iface_of(const uint8_t *iid) {
    if (!iid) return -1;
    uint32_t d1 = rd32(iid);
    static const uint8_t unk_tail[12] = { 0, 0, 0, 0, 0xC0, 0, 0, 0, 0, 0, 0, 0x46 };
    if (d1 == 0 && !memcmp(iid + 4, unk_tail, 12)) return I_GRAPH;                  /* IUnknown */
    if (d1 == 0x56A8689F && !memcmp(iid + 4, k_iid_tail, 12)) return I_GRAPH;       /* IFilterGraph */
    for (int i = 0; i < I_N; i++)
        if (d1 == k_iid_d1[i] && !memcmp(iid + 4, k_iid_tail, 12)) return i;
    return -1;
}

static void g_QueryInterface(void) {                     /* (this, iid, &out) */
    movie *m = M(A32(0));
    const uint8_t *iid = (const uint8_t *)APTR(1);
    if (!A32(2)) { RET(E_POINTER, 3); return; }
    MEM32(A32(2)) = 0;
    int k = iface_of(iid);
    if (!m || k < 0) {
        char s[40];
        if (iid) hle_guid_string(iid, s);
        fprintf(stderr, "[movie] QueryInterface(%s): not answered\n", iid ? s : "(null)");
        RET(E_NOINTERFACE, 3);
        return;
    }
    if (!m->obj[k]) m->obj[k] = hle_com_new(g_vt[k], 8), obj_add(m->obj[k], m), MEM32(m->obj[k] + 4) = 0;
    MEM32(m->obj[k] + 4)++;
    MEM32(A32(2)) = m->obj[k];
    RET(S_OK, 3);
}
static void g_AddRef(void) { RET(++MEM32(A32(0) + 4), 1); }
static void g_Release(void) {
    uint32_t self = A32(0), n = --MEM32(self + 4);
    if (n) { RET(n, 1); return; }
    int i = obj_find(self);
    movie *m = i >= 0 ? g_obj[i].m : NULL;
    if (i >= 0) memset(&g_obj[i], 0, sizeof g_obj[i]);
    hle_com_free(self);
    if (m) {
        int live = 0;
        for (int k = 0; k < I_N; k++) {
            if (m->obj[k] == self) m->obj[k] = 0;
            live |= m->obj[k] != 0;
        }
        if (!live) {
            TRACE("[movie] graph released\n");
            movie_close(m);
            free(m);
        }
    }
    RET(0, 1);
}
static void ok0(void) { RET(S_OK, 1); }
static void ok1(void) { RET(S_OK, 2); }
static void ok2(void) { RET(S_OK, 3); }
static void ok3(void) { RET(S_OK, 4); }
static void ok4(void) { RET(S_OK, 5); }
static void notimpl0(void) { RET(E_NOTIMPL, 1); }
static void notimpl1(void) { RET(E_NOTIMPL, 2); }
static void notimpl2(void) { RET(E_NOTIMPL, 3); }
static void notimpl3(void) { RET(E_NOTIMPL, 4); }
static void get0(void) { if (A32(1)) MEM32(A32(1)) = 0; RET(S_OK, 2); }   /* get_X(&value): 0 */
static void disp_Invoke(void) { RET(E_NOTIMPL, 9); }
static void disp_GetIDsOfNames(void) { RET(E_NOTIMPL, 6); }
#define UNKNOWN_METHODS(p) { p "QueryInterface", g_QueryInterface }, { p "AddRef", g_AddRef }, { p "Release", g_Release }
#define DISPATCH_METHODS(p) UNKNOWN_METHODS(p), { p "GetTypeInfoCount", get0 }, { p "GetTypeInfo", notimpl3 }, \
    { p "GetIDsOfNames", disp_GetIDsOfNames }, { p "Invoke", disp_Invoke }

/* ---- IGraphBuilder ---- */
static void gb_RenderFile(void) {                        /* (this, wide name, playlist) */
    movie *m = M(A32(0));
    char guest[520], host[1100];
    size_t n = 0;
    for (uint32_t va = A32(1); va && n + 1 < sizeof guest; va += 2) {
        uint16_t c = MEM16(va);
        if (!c) break;
        guest[n++] = c < 128 ? (char)c : '?';
    }
    guest[n] = 0;
    if (!m) { RET(E_FAIL, 3); return; }
    if (!hle_host_path(guest, host, sizeof host)) {
        fprintf(stderr, "[movie] %s: not found\n", guest);
        RET(VFW_E_NOT_FOUND, 3);
        return;
    }
    movie_close(m);
    if (!avi_open(m, host)) {
        fprintf(stderr, "[movie] %s: not an AVI this reads\n", guest);
        movie_close(m);
        RET(E_FAIL, 3);
        return;
    }
    m->state = 0, m->base = 0;
    audio_seek(m, 0);
    fprintf(stderr, "[movie] %s: %dx%d, %.2f fps, %d frames (%.1f s), %s\n",
            guest, m->w, m->h, m->fps, m->frames, duration(m), m->has_audio ? "sound" : "no sound");
    RET(S_OK, 3);
}
static const win32hle_shim k_gb[] = {
    UNKNOWN_METHODS("re2graph::"),
    { "re2graph::AddFilter", notimpl2 }, { "re2graph::RemoveFilter", notimpl1 },
    { "re2graph::EnumFilters", notimpl1 }, { "re2graph::FindFilterByName", notimpl2 },
    { "re2graph::ConnectDirect", notimpl3 }, { "re2graph::Reconnect", notimpl1 },
    { "re2graph::Disconnect", notimpl1 }, { "re2graph::SetDefaultSyncSource", ok0 },
    { "re2graph::Connect", notimpl2 }, { "re2graph::Render", notimpl1 },
    { "re2graph::RenderFile", gb_RenderFile }, { "re2graph::AddSourceFilter", notimpl3 },
    { "re2graph::SetLogFile", ok1 }, { "re2graph::Abort", ok0 },
    { "re2graph::ShouldOperationContinue", ok0 }, { NULL, NULL },
};

/* ---- IMediaControl: the clock ---- */
static void clock_run(movie *m) {
    if (m->state == STREAMSTATE_RUN) return;
    m->started = now_s(), m->state = STREAMSTATE_RUN;
    audio_fill(m);
}
static void clock_halt(movie *m, int state) {
    if (m->state == STREAMSTATE_RUN) {
        m->base = stream_time(m);
        audio_flush(m);                                  /* queued sound would run on: drop it, push again from here */
        audio_seek(m, m->base);
    }
    m->state = state;
}
static void mc_Run(void) { movie *m = M(A32(0)); if (m) { clock_run(m); TRACE("[movie] run at %.2f s\n", m->base); } RET(S_OK, 1); }
static void mc_Pause(void) { movie *m = M(A32(0)); if (m) clock_halt(m, 2); RET(S_OK, 1); }
static void mc_Stop(void) {
    movie *m = M(A32(0));
    if (m) { clock_halt(m, 0); picture_off(m); TRACE("[movie] stop at %.2f s\n", m->base); }
    RET(S_OK, 1);
}
static void mc_GetState(void) {                          /* (this, timeout, &state): 0 stopped, 1 paused, 2 running */
    movie *m = M(A32(0));
    if (A32(2)) MEM32(A32(2)) = !m ? 0 : m->state == STREAMSTATE_RUN ? 2 : m->state ? 1 : 0;
    RET(S_OK, 3);
}
static const win32hle_shim k_mc[] = {
    DISPATCH_METHODS("re2control::"),
    { "re2control::Run", mc_Run }, { "re2control::Pause", mc_Pause }, { "re2control::Stop", mc_Stop },
    { "re2control::GetState", mc_GetState }, { "re2control::RenderFile", notimpl1 },
    { "re2control::AddSourceFilter", notimpl2 }, { "re2control::get_FilterCollection", notimpl1 },
    { "re2control::get_RegFilterCollection", notimpl1 }, { "re2control::StopWhenReady", mc_Stop },
    { NULL, NULL },
};

/* ---- IMediaPosition: REFTIME, seconds as a double ---- */
static void put_double(uint32_t va, double v) { if (va) memcpy(hle_ptr(va), &v, 8); }
static double arg_double(int i) { uint64_t b = (uint64_t)A32(i) | (uint64_t)A32(i + 1) << 32; double v; memcpy(&v, &b, 8); return v; }
static double position(movie *m) {
    double t = stream_time(m), d = duration(m);
    return t > d ? d : t;
}
static void mp_get_Duration(void) { movie *m = M(A32(0)); put_double(A32(1), m ? duration(m) : 0); RET(S_OK, 2); }
static void mp_put_CurrentPosition(void) {               /* (this, double) */
    movie *m = M(A32(0));
    double t = arg_double(1);
    if (m) {
        if (t < 0) t = 0;
        int run = m->state == STREAMSTATE_RUN;
        audio_flush(m);
        audio_seek(m, t);
        video_seek(m, t);
        m->base = t, m->started = now_s();
        if (run) audio_fill(m);
        TRACE("[movie] position %.2f s\n", t);
    }
    RET(S_OK, 3);
}
static void mp_get_CurrentPosition(void) {
    movie *m = M(A32(0));
    if (m) audio_fill(m), video_fill(m);
    put_double(A32(1), m ? position(m) : 0);
    RET(S_OK, 2);
}
static void mp_get_StopTime(void) { mp_get_Duration(); }
static void mp_get_zero(void) { put_double(A32(1), 0); RET(S_OK, 2); }
static void mp_get_Rate(void) { put_double(A32(1), 1.0); RET(S_OK, 2); }
static void mp_Can(void) { if (A32(1)) MEM32(A32(1)) = 0xFFFFFFFF; RET(S_OK, 2); }   /* OATRUE */
static const win32hle_shim k_mp[] = {
    DISPATCH_METHODS("re2position::"),
    { "re2position::get_Duration", mp_get_Duration }, { "re2position::put_CurrentPosition", mp_put_CurrentPosition },
    { "re2position::get_CurrentPosition", mp_get_CurrentPosition }, { "re2position::get_StopTime", mp_get_StopTime },
    { "re2position::put_StopTime", ok2 }, { "re2position::get_PrerollTime", mp_get_zero },
    { "re2position::put_PrerollTime", ok2 }, { "re2position::put_Rate", ok2 },
    { "re2position::get_Rate", mp_get_Rate }, { "re2position::CanSeekForward", mp_Can },
    { "re2position::CanSeekBackward", mp_Can }, { NULL, NULL },
};

/* ---- IVideoWindow: the picture would go in a child of the game's window; there is
 * none to show, so every setting is taken and none matters. Methods 7-36 each take
 * one argument (a value, or where to put one). ---- */
static void vw_SetWindowPosition(void) {                 /* (this, left, top, width, height) */
    TRACE("[movie] window at %d,%d %dx%d\n", (int)A32(1), (int)A32(2), (int)A32(3), (int)A32(4));
    pthread_mutex_lock(&g_pic_lock);
    for (int i = 0; i < 4; i++) g_win[i] = (int)A32(i + 1);
    pthread_mutex_unlock(&g_pic_lock);
    RET(S_OK, 5);
}
static void vw_GetWindowPosition(void) {
    for (int i = 1; i <= 4; i++) if (A32(i)) MEM32(A32(i)) = 0;
    RET(S_OK, 5);
}
static const win32hle_shim k_vw[] = {
    DISPATCH_METHODS("re2window::"),
    { "re2window::put_Caption", ok1 }, { "re2window::get_Caption", get0 },
    { "re2window::put_WindowStyle", ok1 }, { "re2window::get_WindowStyle", get0 },
    { "re2window::put_WindowStyleEx", ok1 }, { "re2window::get_WindowStyleEx", get0 },
    { "re2window::put_AutoShow", ok1 }, { "re2window::get_AutoShow", get0 },
    { "re2window::put_WindowState", ok1 }, { "re2window::get_WindowState", get0 },
    { "re2window::put_BackgroundPalette", ok1 }, { "re2window::get_BackgroundPalette", get0 },
    { "re2window::put_Visible", ok1 }, { "re2window::get_Visible", get0 },
    { "re2window::put_Left", ok1 }, { "re2window::get_Left", get0 },
    { "re2window::put_Width", ok1 }, { "re2window::get_Width", get0 },
    { "re2window::put_Top", ok1 }, { "re2window::get_Top", get0 },
    { "re2window::put_Height", ok1 }, { "re2window::get_Height", get0 },
    { "re2window::put_Owner", ok1 }, { "re2window::get_Owner", get0 },
    { "re2window::put_MessageDrain", ok1 }, { "re2window::get_MessageDrain", get0 },
    { "re2window::get_BorderColor", get0 }, { "re2window::put_BorderColor", ok1 },
    { "re2window::get_FullScreenMode", get0 }, { "re2window::put_FullScreenMode", ok1 },
    { "re2window::SetWindowForeground", ok1 }, { "re2window::NotifyOwnerMessage", ok4 },
    { "re2window::SetWindowPosition", vw_SetWindowPosition }, { "re2window::GetWindowPosition", vw_GetWindowPosition },
    { "re2window::GetMinIdealImageSize", ok2 }, { "re2window::GetMaxIdealImageSize", ok2 },
    { "re2window::GetRestorePosition", vw_GetWindowPosition }, { "re2window::HideCursor", ok1 },
    { "re2window::IsCursorHidden", get0 }, { NULL, NULL },
};

/* ---- IBasicAudio ---- */
static void ba_put_Volume(void) {                        /* (this, hundredths of a dB, -10000..0) */
    movie *m = M(A32(0));
    int32_t v = (int32_t)A32(1);
    if (m) {
        m->gain = v <= -10000 ? 0.0f : v >= 0 ? 1.0f : powf(10.0f, (float)v / 2000.0f);
        if (m->stream >= 0) hle_audio_stream_gain(m->stream, m->gain);
    }
    RET(S_OK, 2);
}
static void ba_get_Volume(void) {
    movie *m = M(A32(0));
    if (A32(1)) MEM32(A32(1)) = (uint32_t)(int32_t)(m && m->gain > 0 ? 2000.0f * log10f(m->gain) : -10000);
    RET(S_OK, 2);
}
static const win32hle_shim k_ba[] = {
    DISPATCH_METHODS("re2audio::"),
    { "re2audio::put_Volume", ba_put_Volume }, { "re2audio::get_Volume", ba_get_Volume },
    { "re2audio::put_Balance", ok1 }, { "re2audio::get_Balance", get0 }, { NULL, NULL },
};

/* CoCreateInstance(CLSID_FilterGraph): a graph, empty until RenderFile. */
static uint32_t create_graph(const uint8_t *iid, uint32_t *out) {
    int k = iface_of(iid);
    if (k < 0) k = I_GRAPH;
    movie *m = calloc(1, sizeof *m);
    if (!m) return E_FAIL;
    m->stream = -1, m->gain = 1.0f, m->want_audio = 1;
    m->obj[k] = hle_com_new(g_vt[k], 8);
    MEM32(m->obj[k] + 4) = 1;
    obj_add(m->obj[k], m);
    *out = m->obj[k];
    TRACE("[movie] graph %08X\n", *out);
    return S_OK;
}

void re2_movie_init(void) {
    static const uint8_t CLSID_FilterGraph[16] = { 0xB3, 0xEB, 0x36, 0xE4, 0x4F, 0x52, 0xCE, 0x11,
                                                   0x9F, 0x53, 0x00, 0x20, 0xAF, 0x0B, 0xA7, 0x70 };
    g_trace = getenv("RE2_MOVIETRACE") != NULL;
    hle_dd_frame_hook = frame_hook;
    g_vt[I_GRAPH] = hle_com_vtable(k_gb);
    g_vt[I_CONTROL] = hle_com_vtable(k_mc);
    g_vt[I_POSITION] = hle_com_vtable(k_mp);
    g_vt[I_WINDOW] = hle_com_vtable(k_vw);
    g_vt[I_AUDIO] = hle_com_vtable(k_ba);
    hle_com_register_class(CLSID_FilterGraph, create_graph);
}
