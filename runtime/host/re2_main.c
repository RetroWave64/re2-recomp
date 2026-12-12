/* re2_main.c - the Android (and any SDL2) host for the lifted Resident Evil 2 exes.
 *
 * The game files are the user's own GOG copy, copied to the device (never in the
 * APK): on Android the app's external files folder, elsewhere argv[1]. Guest
 * drive C: is that folder, and the game runs from C:\LeonU.exe (or C:\ClaireU.exe)
 * on pcrecomp's win32hle (the Win32/DirectX layer on SDL2). The library is built
 * from one exe; the app passes that exe's name as the argument.
 */
#include <dirent.h>
#include <pthread.h>
#include <sys/stat.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <unistd.h>
#include <SDL2/SDL.h>
#include "win32hle.h"
#include "host.h"
#include "ddraw_int.h"
#ifdef __ANDROID__
#include <android/log.h>
#endif

extern const win32hle_shim re2_shims[], re2_diag_shims[], re2_early_shims[];   /* re2_shims.c */
void re2_pad_init(void);                                                       /* re2_pad.c */
void re2_movie_init(void);                                                     /* re2_movie.c */
int re2_gles_start(int crop);                                                  /* re2_gles.c */
void re2_hud_init(const char *dir, int claire);                                /* re2_hud.c */
extern volatile int g_re2_booted;                                              /* re2_hud.c */

static char g_dir[1024];
static char g_exe[64] = "LeonU.exe";   /* or ClaireU.exe: the app's argument */
static char g_reg[1100];
static int  g_rc;

/* What GOG's installer writes to HKCU\SOFTWARE\CAPCOM\RESIDENT EVIL2 (its install
 * script), with the save folder in the game folder. The game keeps its options
 * there too; re2.reg in the game folder holds them between runs. */
#define RE2_KEY "HKEY_CURRENT_USER\\SOFTWARE\\CAPCOM\\RESIDENT EVIL2\\"
static const char *const k_reg_defaults[] = {
    RE2_KEY "Save Path=sz:C:\\Saves\\",
    RE2_KEY "Key Def=hex:686264660056004100005843115a0000000000000000000000262825270d201b",
    RE2_KEY "Joy Def=hex:00100000004000000080000000200000000000000000000000000000000000008000"
            "000000080000440000000000000010000000080000000000000000000000000100000200000000000000"
            "000000000000000000000000000000000000000000000000000000000000000000000000000000000000"
            "0000000000000000000000000000",
    RE2_KEY "Install Flag=dword:0x64640380",
    RE2_KEY "SPECIAL=dword:0xF",
    RE2_KEY "Display Mode=dword:0x1",
    RE2_KEY "Display Driver=dword:0x13",
    RE2_KEY "Option=dword:0x07970797",
    RE2_KEY "OTHERS=dword:0xF",
};

static void load_registry(void) {
    snprintf(g_reg, sizeof g_reg, "%s/re2.reg", g_dir);
    if (access(g_reg, R_OK) != 0) {
        FILE *f = fopen(g_reg, "w");
        for (size_t i = 0; f && i < sizeof k_reg_defaults / sizeof k_reg_defaults[0]; i++) fprintf(f, "%s\n", k_reg_defaults[i]);
        if (f) fclose(f);
        fprintf(stderr, "[re2] registry: GOG's defaults written to re2.reg\n");
    }
    hle_reg_load(g_reg);   /* and the game's own changes are saved back to it */
}

static void *game_thread(void *arg) {
    (void)arg;
    char exe[1100], cmd[200];
    snprintf(exe, sizeof exe, "%s/%s", g_dir, g_exe);
    /* RE2_ARGS: the exe's own switches, e.g. -mode3 (display mode 1-6) */
    const char *args = getenv("RE2_ARGS");
    snprintf(cmd, sizeof cmd, "C:\\%s%s%s", g_exe, args ? " " : "", args ? args : "");
    if (getenv("RE2_SLEEPTRACE")) win32hle_register(re2_diag_shims);   /* first registered wins */
    win32hle_register(re2_early_shims);
    recomp_host_init();
    win32hle_register(re2_shims);
    re2_movie_init();
    hle_set_drive('c', g_dir);
    hle_set_command_line(cmd);
    load_registry();
    /* The SDL window the DirectDraw/Direct3D picture is shown in (full screen),
     * made on this thread: the game's message pump presents from here. */
    if (hle_screen_open("Resident Evil 2", 1, 0) != 0) fprintf(stderr, "[re2] no screen\n");
    /* The game draws 4:3; the Thor's top screen is 16:9. RE2_ASPECT (the start screen's
     * PICTURE, or re2.env): stretch (default), zoom (fill the screen at 4:3, top and
     * bottom cut off), 4:3 (bars at the sides). RE2_SCALE (its SCALING): sharp (the
     * default), smooth, crt. */
    {
        const char *a = getenv("RE2_ASPECT");
        hle_screen_fit(a && !strcmp(a, "4:3") ? 0 : a && !strcmp(a, "zoom") ? 2 : 1);
        const char *sc = getenv("RE2_SCALE");
        if (sc && *sc && !hle_screen_scale(sc)) fprintf(stderr, "[re2] RE2_SCALE=%s: no such scaling\n", sc);
    }
    /* GOG's exe fixes Display Mode at 1: a 640x480 screen with the game's 320x240
     * picture blitted 1:1 in the middle (GOG's own ddraw.dll scales it up). Show
     * just that picture. RE2_CROP=0 in re2.env shows the whole screen. */
    int crop;
    {
        const char *c = getenv("RE2_CROP");
        crop = !c || strcmp(c, "0");
        if (crop) hle_screen_crop(640, 480, 160, 120, 320, 240);
    }
    re2_gles_start(crop);                              /* Direct3D on the GPU (OpenGL ES 3), unless RE2_GPU=0 */
    /* The game shows each frame by a Blt of its 320x240 picture to the primary, never
     * a Flip, and runs as fast as it can: its timer then sees no time pass between
     * frames and fades and the title stall. Taken as a flip, the frame is paced (60
     * a second; HLE_MAX_FPS). */
    hle_dd_blt_flips = 1;
    re2_pad_init();                                    /* the Thor's buttons as the game's keys */
    re2_hud_init(g_dir, strcasecmp(g_exe, "ClaireU.exe") == 0);
    if (recomp_host_boot_permissive(exe)) { fprintf(stderr, "[re2] boot failed: %s\n", exe); g_rc = 2; return NULL; }
    g_re2_booted = 1;                                  /* the tracker may read guest memory now */
    g_rc = (int)recomp_host_run();
    fprintf(stderr, "[re2] game returned %d\n", g_rc);
    return NULL;
}

/* re2.env in the game folder: KEY=VALUE lines (the runtime's HLE_*TRACE switches),
 * so tracing can be switched on without a rebuild. */
static void load_env(void) {
    char path[1100], line[512];
    snprintf(path, sizeof path, "%s/re2.env", g_dir);
    FILE *f = fopen(path, "r");
    if (!f) return;
    while (fgets(line, sizeof line, f)) {
        line[strcspn(line, "\r\n")] = 0;
        char *eq = strchr(line, '=');
        if (line[0] == '#' || !eq) continue;
        *eq = 0;
        setenv(line, eq + 1, 1);
        fprintf(stderr, "[re2] env %s=%s\n", line, eq + 1);
    }
    fclose(f);
}

/* RE2_DUMP=<obj va>,<obj va>...: after RE2_DUMP_SEC (10) s, write those DirectDraw
 * surfaces (object VAs from HLE_DDTRACE's CreateSurface lines) to surf_<va>.bin in
 * the game folder: w, h, bpp, pitch, r, g, b, a masks (8 x u32), then the rows.
 * RE2_DUMP_SEC=every: every 2 s, to surf_<va>_<seconds>.bin. */
static void dump_surfaces(const char *list, int sec) {
    char buf[512];
    snprintf(buf, sizeof buf, "%s", list);
    for (char *tok = strtok(buf, ","); tok; tok = strtok(NULL, ",")) {
        uint32_t va = (uint32_t)strtoul(tok, NULL, 16);
        surf_t *s = hle_dd_surf(va);
        if (!s) { fprintf(stderr, "[dump] %08X is not a surface\n", va); continue; }
        char path[1200];
        if (sec >= 0) snprintf(path, sizeof path, "%s/surf_%08X_%03d.bin", g_dir, va, sec);
        else snprintf(path, sizeof path, "%s/surf_%08X.bin", g_dir, va);
        FILE *f = fopen(path, "wb");
        if (!f) continue;
        uint32_t hdr[8] = { (uint32_t)s->w, (uint32_t)s->h, (uint32_t)s->bpp, (uint32_t)s->pitch,
                            s->rmask, s->gmask, s->bmask, s->amask };
        fwrite(hdr, 4, 8, f);
        fwrite(s->px, (size_t)s->pitch, (size_t)s->h, f);
        fclose(f);
        fprintf(stderr, "[dump] %08X %dx%d %d bpp masks %X %X %X %X flags %X\n", va, s->w, s->h, s->bpp,
                s->rmask, s->gmask, s->bmask, s->amask, s->pf_flags);
    }
}

/* Saves (Saves/ in the game folder, the GOG layout) copied in over adb belong to
 * the shell user and are read-only to the app: replace each such file with the
 * app's own copy (same bytes; written beside it, then renamed over it). A Saves
 * folder the app can't make files in is replaced the same way: the old one is
 * renamed to Saves.old and its files copied into a new one. */
static void own_saves(void) {
    char dir[1100], old[1110];
    snprintf(dir, sizeof dir, "%s/Saves", g_dir);
    snprintf(old, sizeof old, "%s/Saves.old", g_dir);
    if (access(dir, F_OK) != 0) mkdir(dir, 0775);
    else if (access(dir, W_OK) != 0 && access(old, F_OK) != 0 && rename(dir, old) == 0) {
        mkdir(dir, 0775);
        DIR *o = opendir(old);
        struct dirent *e;
        while (o && (e = readdir(o)) != NULL) {
            char from[1400], to[1400], buf[16384];
            snprintf(from, sizeof from, "%s/%s", old, e->d_name);
            snprintf(to, sizeof to, "%s/%s", dir, e->d_name);
            struct stat st;
            if (stat(from, &st) != 0 || !S_ISREG(st.st_mode)) continue;
            FILE *in = fopen(from, "rb"), *out = in ? fopen(to, "wb") : NULL;
            size_t n;
            while (in && out && (n = fread(buf, 1, sizeof buf, in)) > 0) fwrite(buf, 1, n, out);
            if (in) fclose(in);
            if (out) fclose(out);
        }
        if (o) closedir(o);
        fprintf(stderr, "[re2] Saves was read-only: made again (the old one is Saves.old)\n");
    }
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *e;
    while ((e = readdir(d)) != NULL) {
        char path[1400], tmp[1410];
        snprintf(path, sizeof path, "%s/%s", dir, e->d_name);
        struct stat st;
        if (stat(path, &st) != 0 || !S_ISREG(st.st_mode) || access(path, W_OK) == 0) continue;
        snprintf(tmp, sizeof tmp, "%s.own", path);
        FILE *in = fopen(path, "rb"), *out = in ? fopen(tmp, "wb") : NULL;
        char buf[16384];
        size_t n;
        int ok = in && out;
        while (ok && (n = fread(buf, 1, sizeof buf, in)) > 0) ok = fwrite(buf, 1, n, out) == n;
        if (in) { ok = ok && !ferror(in); fclose(in); }
        if (out) ok = (fclose(out) == 0) && ok;
        if (ok && rename(tmp, path) == 0) fprintf(stderr, "[re2] save file %s made writable\n", e->d_name);
        else { unlink(tmp); fprintf(stderr, "[re2] save file %s is read-only and could not be fixed\n", e->d_name); }
    }
    closedir(d);
}

/* RE2_MEMDUMP=<va>,<bytes>: with RE2_WATCH, every 2 s, that guest memory to mem_<va>_<seconds>.bin. */
static void dump_mem(const char *spec, int sec, const char *label) {
    uint32_t va = (uint32_t)strtoul(spec, NULL, 16), n = 0;
    const char *c = strchr(spec, ',');
    if (c) n = (uint32_t)strtoul(c + 1, NULL, 0);
    if (!va || !n) return;
    char path[1200];
    if (label) snprintf(path, sizeof path, "%s/mem_%08X_%s.bin", g_dir, va, label);
    else snprintf(path, sizeof path, "%s/mem_%08X_%03d.bin", g_dir, va, sec);
    FILE *f = fopen(path, "wb");
    if (!f) return;
    fwrite(hle_ptr(va), 1, n, f);
    fclose(f);
}

/* RE2_WATCH=1: every 2 s, the import and game function running now (stall hunting). */
static void *watchdog(void *arg) {
    (void)arg;
    int n = 0;
    for (;;) {
        sleep(2);
        n++;
        if (getenv("RE2_MEMDUMP")) {
            /* RE2_MEMSNAP=1: only when a file "memsnap" appears in the game folder, to
             * mem_<va>_<its text>.bin, then the file is removed (comparing states) */
            char trig[1200], label[64] = "";
            snprintf(trig, sizeof trig, "%s/memsnap", g_dir);
            if (!getenv("RE2_MEMSNAP")) dump_mem(getenv("RE2_MEMDUMP"), n * 2, NULL);
            else {
                FILE *t = fopen(trig, "r");
                if (t) {
                    if (!fgets(label, sizeof label, t)) label[0] = 0;
                    fclose(t);
                    label[strcspn(label, "\r\n /")] = 0;
                    dump_mem(getenv("RE2_MEMDUMP"), n * 2, label[0] ? label : "snap");
                    remove(trig);
                }
            }
        }
        const char *ds = getenv("RE2_DUMP_SEC");
        if (getenv("RE2_DUMP") && ds && !strcmp(ds, "every")) dump_surfaces(getenv("RE2_DUMP"), n * 2);
        else if (getenv("RE2_DUMP") && n * 2 == (ds ? atoi(ds) : 10)) dump_surfaces(getenv("RE2_DUMP"), -1);
        fprintf(stderr, "[watch] import %s, func %06X, esp %08X\n",
                g_cur_import ? g_cur_import : "-", g_cur_func, g_esp);
    }
    return NULL;
}

int main(int argc, char **argv) {
#ifdef __ANDROID__
    /* landscape only: the runtime makes a resizable window, which SDL otherwise lets turn to
       portrait on a phone held upright (the Thor is landscape anyway) */
    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");
    /* the app's folder, or the game's own folder in it when the app holds several games */
    const char *ext = getenv("RE2_DIR");
    if (!ext || !*ext) ext = SDL_AndroidGetExternalStoragePath();
    snprintf(g_dir, sizeof g_dir, "%s", ext ? ext : ".");
    const char *which = argc > 1 ? argv[1] : NULL;         /* the app's argument: the exe */
    /* then the start screen's settings, KEY=VALUE (re2.env, read next, can override them) */
    for (int i = 2; i < argc; i++) {
        char kv[256], *eq;
        snprintf(kv, sizeof kv, "%s", argv[i]);
        if ((eq = strchr(kv, '=')) && eq != kv && !strncmp(kv, "RE2_", 4)) { *eq = 0; setenv(kv, eq + 1, 1); }
    }
#else
    snprintf(g_dir, sizeof g_dir, "%s", argc > 1 ? argv[1] : ".");
    const char *which = argc > 2 ? argv[2] : NULL;
#endif
    if (which && *which && !strchr(which, '/') && !strchr(which, '\\')) snprintf(g_exe, sizeof g_exe, "%s", which);
    char log[1100];
    snprintf(log, sizeof log, "%s/%s", g_dir, strcasecmp(g_exe, "ClaireU.exe") == 0 ? "claire.log" : "re2.log");
    freopen(log, "w", stderr);
    setvbuf(stderr, NULL, _IOLBF, 0);
    load_env();
    if (chdir(g_dir) != 0) fprintf(stderr, "[re2] cannot enter %s\n", g_dir);
    fprintf(stderr, "[re2] game folder %s, %s\n", g_dir, g_exe);
    own_saves();
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "re2", "game folder %s, log in %s", g_dir, log);
#endif
    /* Lifted code nests deeply on the host stack: give it a big one. */
    pthread_attr_t a;
    pthread_attr_init(&a);
    pthread_attr_setstacksize(&a, 256u << 20);
    pthread_t t;
    if (pthread_create(&t, &a, game_thread, NULL) != 0) { fprintf(stderr, "[re2] no game thread\n"); return 1; }
    if (getenv("RE2_WATCH")) { pthread_t w; pthread_create(&w, NULL, watchdog, NULL); }
    if (getenv("RE2_TRACE")) win32hle_trace = 1;
    pthread_join(t, NULL);
    fflush(stderr);
    return g_rc;
}
