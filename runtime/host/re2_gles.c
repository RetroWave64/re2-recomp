/*
 * re2_gles.c - starts pcrecomp's d3d_gles.c (patches/pcrecomp-0015 to 0018) in an SDL2 host (re2-recomp's re2_main.c).
 *
 * Three OpenGL ES contexts on one window. SDL's renderer keeps its own, and
 * counts on nobody else changing its state: the presenter (win32hle's
 * screen.c) draws menus, movies and everything that is in memory with it.
 * The Direct3D renderer has one that its drawing thread holds, with no
 * surface (a context and a window surface are one thread's at a time, and the
 * game draws on another thread than the one that presents). The third shares
 * the renderer's objects and is this thread's, on the window: with it the
 * frames Direct3D drew go from the GPU straight to the screen
 * (hle_screen_gpu_present_hook). SDL's renderer takes its own context back by
 * itself when it draws.
 *
 * Resident Evil 2 draws its 320x240 picture in the middle of a 640x480 primary,
 * of which only that part is shown (hle_screen_crop, re2_main.c): the GPU shows
 * the same part. A movie is laid over the primary in memory (re2_movie.c's frame
 * hook): while one is on, frames are shown from memory, the primary brought down
 * first.
 *
 * re2.env: RE2_GPU=0 keeps the software rasteriser. RE2_GPU_MEMORY=1 draws on
 * the GPU but presents from memory (each frame is read back: slower, for
 * comparing; movies are not laid over then). RE2_RESOLUTION=2, 3 or 4 (set by the
 * app from OPTIONS > RESOLUTION; re2.env overrides it) draws Direct3D at that many
 * times the picture's size. (RE2_SCALE is the presenter's SCALING.)
 * HLE_GLESSTATS=1, HLE_GLESTRACE=1: see d3d_gles.h.
 */
#include <stdio.h>
#include <stdlib.h>
#include <SDL2/SDL.h>
#include <EGL/egl.h>
#include "win32hle.h"
#include "ddraw_int.h"
#include "d3d_gles.h"
int re2_movie_showing(void);                             /* re2_movie.c */

static SDL_Window *g_w;
static SDL_GLContext g_show;                             /* the presenter's: this thread's, on the window */
static EGLDisplay g_dpy;
static EGLContext g_draw;                                /* the renderer's: its drawing thread's */
static EGLSurface g_none = EGL_NO_SURFACE;               /* ...with no surface, or this one where a context cannot go without */
static int g_crop;                                       /* the 320x240 of a 640x480 primary shown (re2_main.c) */

/* On the renderer's drawing thread. */
static int enter(void) {
    if (eglGetCurrentContext() == g_draw) return 0;
    eglBindAPI(EGL_OPENGL_ES_API);
    if (eglMakeCurrent(g_dpy, g_none, g_none, g_draw)) return 0;
    EGLint err = eglGetError();
    if (g_none == EGL_NO_SURFACE) {                      /* no EGL_KHR_surfaceless_context: a pixel of its own */
        EGLint id = 0, n = 0;
        EGLConfig cfg;
        eglQueryContext(g_dpy, g_draw, EGL_CONFIG_ID, &id);
        const EGLint ca[] = { EGL_CONFIG_ID, id, EGL_NONE }, pa[] = { EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE };
        if (eglChooseConfig(g_dpy, ca, &cfg, 1, &n) && n == 1) g_none = eglCreatePbufferSurface(g_dpy, cfg, pa);
        if (g_none != EGL_NO_SURFACE && eglMakeCurrent(g_dpy, g_none, g_none, g_draw)) return 0;
        err = eglGetError();
    }
    static unsigned fails;
    if ((fails++ & 255) == 0) fprintf(stderr, "[re2] the renderer's context did not become current (EGL 0x%X)\n", (unsigned)err);
    return -1;
}
/* On this thread, before a frame is drawn from the GPU to the window. */
static int show_enter(void) {
    if (SDL_GL_GetCurrentContext() == g_show) return 0;
    int rc = SDL_GL_MakeCurrent(g_w, g_show);
    static unsigned fails;
    if (rc && (fails++ & 255) == 0) fprintf(stderr, "[re2] the presenter's context did not become current: %s\n", SDL_GetError());
    return rc;
}
static int present(int x, int y, int w, int h, int out_w, int out_h, int smooth, int bars) {
    surf_t *p = hle_dd_primary();
    if (!p || re2_movie_showing()) return 0;             /* a movie over it: from memory (the frame hook brought it down) */
    if (g_crop && p->w == 640 && p->h == 480)            /* as screen.c crops the pixels */
        return hle_d3d_gles_present_part(p, 160, 120, 320, 240, x, y, w, h, out_w, out_h, smooth, bars);
    return hle_d3d_gles_present(p, x, y, w, h, out_w, out_h, smooth, bars);
}
static void fetch(void) {
    surf_t *p = hle_dd_primary();
    if (p && hle_dd_sync_hook) hle_dd_sync_hook(p);
}

/* On the thread that presents, after hle_screen_open and re2_movie_init. crop: the
 * presenter shows the middle 320x240 of a 640x480 primary. 0: Direct3D is on the GPU. */
int re2_gles_start(int crop) {
    const char *e = getenv("RE2_GPU");
    if (e && !atoi(e)) { fprintf(stderr, "[re2] RE2_GPU=0: software rendering\n"); return -1; }
    g_crop = crop;
    g_w = hle_screen_sdl_window();
    if (!g_w) return -1;
    SDL_GLContext before = SDL_GL_GetCurrentContext();   /* SDL's renderer's, if it is an OpenGL one */
    int maj = 0, min = 0, prof = 0, share = 0;
    SDL_GL_GetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, &maj), SDL_GL_GetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, &min);
    SDL_GL_GetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, &prof), SDL_GL_GetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT, &share);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3), SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    SDL_GL_SetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 0);
    g_show = SDL_GL_CreateContext(g_w);                  /* current from here */
    SDL_GLContext draw = NULL;
    if (g_show) {
        SDL_GL_SetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT, 1);
        draw = SDL_GL_CreateContext(g_w);                /* shares the presenter's objects; current now */
    }
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, prof);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, maj), SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, min);
    SDL_GL_SetAttribute(SDL_GL_SHARE_WITH_CURRENT_CONTEXT, share);
    if (!draw) {
        fprintf(stderr, "[re2] no OpenGL ES 3 contexts (%s): software rendering\n", SDL_GetError());
        if (g_show) SDL_GL_DeleteContext(g_show), g_show = NULL;
        if (before) SDL_GL_MakeCurrent(g_w, before);
        return -1;
    }
    g_dpy = eglGetCurrentDisplay(), g_draw = eglGetCurrentContext();
    SDL_GL_MakeCurrent(g_w, g_show);                     /* this thread keeps the presenter's: the renderer's is free for its own */
    SDL_GL_SetSwapInterval(1);
    hle_d3d_gles_enter = enter;
    hle_d3d_gles_present_enter = show_enter;
    e = getenv("RE2_RESOLUTION");                        /* RESOLUTION: 3D drawn 1 to 4 times the picture's size */
    if (e && atoi(e) > 1) hle_d3d_gles_scale = atoi(e);
    const uint8_t *(*movie_hook)(surf_t *) = hle_dd_frame_hook;   /* re2_movie.c's: enable sets its own */
    if (g_draw == EGL_NO_CONTEXT || hle_d3d_gles_enable()) {
        hle_d3d_gles_enter = NULL, hle_d3d_gles_present_enter = NULL;
        if (before) SDL_GL_MakeCurrent(g_w, before);
        return -1;
    }
    e = getenv("RE2_GPU_MEMORY");
    if (!(e && atoi(e))) {
        hle_d3d_gles_direct = 1;
        hle_dd_frame_hook = movie_hook;                  /* the renderer's frame hook is for presenting from memory only */
        hle_screen_gpu_present_hook = present;
        hle_screen_gpu_fetch_hook = fetch;
    }
    fprintf(stderr, "[re2] Direct3D on the GPU%s\n", hle_d3d_gles_direct ? ", shown from there" : ", shown from memory");
    return 0;
}
