/* re2_pad.c - the Thor's built-in controller (any SDL game controller) as the
 * keyboard the game reads.
 *
 * win32hle's DirectInput has a keyboard and mouse but no joystick, so the pad is
 * turned into key presses. RE2 keeps its key bindings in the registry ("Key Def",
 * 32 virtual keys: GOG's defaults are seeded by re2_main.c). The game's own KEYCONFIG
 * screen names them: numpad 8/2/4/6 (and the arrows) move, X draws the weapon, C is
 * action/select, V dash/cancel, Z the status screen, Ctrl the options, A the map; Enter
 * also picks in menus, Esc skips a movie. Laid out as on the PlayStation:
 *
 *   d-pad / left stick  arrows      move
 *   A                   C           action, fire, pick
 *   B, X                V           dash, cancel
 *   Y, LB               A           map
 *   RB, R2, L2          X           draw (aim) the weapon
 *   Start               Z           status screen
 *   Back (Select)       Esc         skip a movie
 *   right stick click   Ctrl        options
 *
 * Quick turn, as RE3 has it: back and dash together (the d-pad or stick down, then B or X)
 * turn the player round in a quarter of a second. RE2 has no such move, so the pad does it:
 * while the player is free (re2_hud.c), its facing is turned 180 degrees over QT_MS, with the
 * turn key held for the game's turning step, and back and dash kept from the game until back
 * is let go (so the player doesn't walk off backwards). RE2_QUICKTURN=0 in re2.env turns it off.
 *
 * RE2_PADMAP in re2.env overrides it: a comma list of up to 16 virtual-key codes
 * (hex, 0 for none) for A B X Y LB RB Back Start LS RS L2 R2 Up Down Left Right.
 * Buttons that press the same key are OR-ed together. RE2_PADTRACE=1 logs them.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <SDL2/SDL.h>
#include "win32hle.h"
#include "recomp_types.h"

enum { B_A, B_B, B_X, B_Y, B_LB, B_RB, B_BACK, B_START, B_LS, B_RS, B_L2, B_R2, B_UP, B_DOWN, B_LEFT, B_RIGHT, B_N };

/* virtual key and set-1 scan code of each key the game may be bound to */
static const struct { uint8_t vk, scan; } k_keys[] = {
    { 0x26, 0x48 }, { 0x28, 0x50 }, { 0x25, 0x4B }, { 0x27, 0x4D },   /* arrows */
    { 0x68, 0x48 }, { 0x62, 0x50 }, { 0x64, 0x4B }, { 0x66, 0x4D },   /* numpad 8 2 4 6 */
    { 0x11, 0x1D }, { 0x58, 0x2D }, { 0x43, 0x2E }, { 0x5A, 0x2C },   /* Ctrl X C Z */
    { 0x56, 0x2F }, { 0x41, 0x1E }, { 0x20, 0x39 },                   /* V A Space */
    { 0x0D, 0x1C }, { 0x1B, 0x01 },                                   /* Enter Esc */
};
static uint8_t g_map[B_N] = {
    [B_A] = 0x43, [B_B] = 0x56, [B_X] = 0x56, [B_Y] = 0x41, [B_LB] = 0x41, [B_RB] = 0x58,
    [B_BACK] = 0x1B, [B_START] = 0x5A, [B_LS] = 0, [B_RS] = 0x11, [B_L2] = 0x58, [B_R2] = 0x58,
    [B_UP] = 0x26, [B_DOWN] = 0x28, [B_LEFT] = 0x25, [B_RIGHT] = 0x27,
};

static uint8_t scan_of_vk(uint8_t vk) {
    for (size_t i = 0; i < sizeof k_keys / sizeof k_keys[0]; i++)
        if (k_keys[i].vk == vk) return k_keys[i].scan;
    return 0;
}

#define MAX_PADS 4
static SDL_GameController *g_pads[MAX_PADS];
static uint8_t g_down[256];                 /* the keys the pad holds now */
static unsigned g_polls;
static int g_trace;

static void open_pads(void) {
    for (int i = 0; i < SDL_NumJoysticks(); i++) {
        if (!SDL_IsGameController(i)) continue;
        SDL_JoystickID id = SDL_JoystickGetDeviceInstanceID(i);
        int have = 0, slot = -1;
        for (int j = 0; j < MAX_PADS; j++) {
            if (g_pads[j] && SDL_JoystickInstanceID(SDL_GameControllerGetJoystick(g_pads[j])) == id) have = 1;
            if (g_pads[j] && !SDL_GameControllerGetAttached(g_pads[j])) { SDL_GameControllerClose(g_pads[j]); g_pads[j] = NULL; }
            if (!g_pads[j] && slot < 0) slot = j;
        }
        if (have || slot < 0) continue;
        g_pads[slot] = SDL_GameControllerOpen(i);
        if (g_pads[slot]) fprintf(stderr, "[pad] opened %s\n", SDL_GameControllerName(g_pads[slot]));
    }
}


void re2_hud_poll(void);                               /* re2_hud.c */
uint32_t re2_hud_facing(void);
int re2_hud_player_free(void);
int re2_hud_player_held(void);
void re2_hud_why(char *out, int cap);

#define QT_MS 260
static int g_quickturn = 1;

/* The quick turn (above), on the keys the pad wants down this frame. */
static void quick_turn(uint8_t *want) {
    static int turning, held_off, was_combo;
    static uint32_t t0;
    static int16_t f0;
    uint8_t back = g_map[B_DOWN], dash = g_map[B_B], turn = g_map[B_LEFT];
    if (!g_quickturn || !back || !dash) return;
    int combo = want[back] && want[dash];
    uint32_t va = re2_hud_facing();
    if (!turning && combo && !was_combo && re2_hud_player_free()) {
        turning = 1;
        t0 = SDL_GetTicks();
        f0 = (int16_t)MEM16(va);
        if (g_trace) fprintf(stderr, "[pad] quick turn from %d\n", f0);
    }
    if (g_trace && combo && !was_combo && !turning) {
        char why[128];
        re2_hud_why(why, sizeof why);
        fprintf(stderr, "[pad] back + dash: %s\n", why);
    }
    was_combo = combo;
    if (turning) {
        uint32_t t = SDL_GetTicks() - t0;
        if (re2_hud_player_held()) {                                /* hit, grabbed, a door: stop */
            turning = 0;
            if (g_trace) fprintf(stderr, "[pad] quick turn stopped after %u ms\n", t);
        }
        else if (t >= QT_MS) {
            MEM16(va) = (uint16_t)((f0 + 0x800) & 0xFFF);
            turning = 0;
            if (g_trace) fprintf(stderr, "[pad] quick turn done, facing %d\n", MEM16(va));
        } else {
            MEM16(va) = (uint16_t)((f0 + (int)(0x800 * t / QT_MS)) & 0xFFF);
            if (turn) want[turn] = 1;
        }
        held_off = 1;
    }
    if (held_off) {
        if (!want[back]) held_off = 0;
        else want[back] = 0, want[dash] = 0;
    }
}

/* The on-screen touch controls (TouchPad.java): the pad buttons they hold, 1 << B_*. They
 * press the same keys as the real pad, through the same map (and the quick turn). */
static volatile int g_touch;

__attribute__((visibility("default")))
void Java_com_re2thor_game_TouchPad_nativeHold(void *env, void *cls, int bits) {
    (void)env, (void)cls;
    __atomic_store_n(&g_touch, bits, __ATOMIC_RELAXED);
}

static void pad_poll(void) {
    re2_hud_poll();                                   /* the tracker's work on the game thread */
    if ((g_polls++ % 60) == 0) open_pads();
    static const SDL_GameControllerButton k_btn[B_N] = {
        SDL_CONTROLLER_BUTTON_A, SDL_CONTROLLER_BUTTON_B, SDL_CONTROLLER_BUTTON_X, SDL_CONTROLLER_BUTTON_Y,
        SDL_CONTROLLER_BUTTON_LEFTSHOULDER, SDL_CONTROLLER_BUTTON_RIGHTSHOULDER, SDL_CONTROLLER_BUTTON_BACK,
        SDL_CONTROLLER_BUTTON_START, SDL_CONTROLLER_BUTTON_LEFTSTICK, SDL_CONTROLLER_BUTTON_RIGHTSTICK,
        SDL_CONTROLLER_BUTTON_INVALID, SDL_CONTROLLER_BUTTON_INVALID,
        SDL_CONTROLLER_BUTTON_DPAD_UP, SDL_CONTROLLER_BUTTON_DPAD_DOWN, SDL_CONTROLLER_BUTTON_DPAD_LEFT,
        SDL_CONTROLLER_BUTTON_DPAD_RIGHT,
    };
    uint8_t want[256] = { 0 };
    for (int j = 0; j < MAX_PADS; j++) {
        SDL_GameController *c = g_pads[j];
        if (!c) continue;
        int held[B_N] = { 0 };
        for (int b = 0; b < B_N; b++)
            if (k_btn[b] != SDL_CONTROLLER_BUTTON_INVALID) held[b] = SDL_GameControllerGetButton(c, k_btn[b]);
        held[B_L2] = SDL_GameControllerGetAxis(c, SDL_CONTROLLER_AXIS_TRIGGERLEFT) > 12000;
        held[B_R2] = SDL_GameControllerGetAxis(c, SDL_CONTROLLER_AXIS_TRIGGERRIGHT) > 12000;
        int x = SDL_GameControllerGetAxis(c, SDL_CONTROLLER_AXIS_LEFTX);
        int y = SDL_GameControllerGetAxis(c, SDL_CONTROLLER_AXIS_LEFTY);
        held[B_LEFT] |= x < -16000, held[B_RIGHT] |= x > 16000;
        held[B_UP] |= y < -16000, held[B_DOWN] |= y > 16000;
        for (int b = 0; b < B_N; b++)
            if (held[b] && g_map[b]) want[g_map[b]] = 1;
    }
    int touch = __atomic_load_n(&g_touch, __ATOMIC_RELAXED);
    for (int b = 0; b < B_N; b++)
        if ((touch >> b & 1) && g_map[b]) want[g_map[b]] = 1;
    quick_turn(want);
    for (int vk = 1; vk < 256; vk++) {
        if (want[vk] == g_down[vk]) continue;
        g_down[vk] = want[vk];
        hle_input_key(want[vk], (uint32_t)vk, scan_of_vk((uint8_t)vk));
        if (g_trace) fprintf(stderr, "[pad] vk %02X %s\n", vk, want[vk] ? "down" : "up");
    }
}

void re2_pad_init(void) {
    const char *m = getenv("RE2_PADMAP");
    if (m && *m) {
        char buf[256];
        snprintf(buf, sizeof buf, "%s", m);
        int b = 0;
        for (char *t = strtok(buf, ","); t && b < B_N; t = strtok(NULL, ","), b++) g_map[b] = (uint8_t)strtoul(t, NULL, 16);
    }
    g_trace = getenv("RE2_PADTRACE") != NULL;
    const char *qt = getenv("RE2_QUICKTURN");
    if (qt && *qt == '0') g_quickturn = 0;
    fprintf(stderr, "[pad] quick turn %s\n", g_quickturn ? "on" : "off");
    if (SDL_InitSubSystem(SDL_INIT_GAMECONTROLLER) != 0) { fprintf(stderr, "[pad] SDL: %s\n", SDL_GetError()); return; }
    open_pads();
    hle_screen_poll_hook = pad_poll;
    fprintf(stderr, "[pad] %d joystick(s)\n", SDL_NumJoysticks());
}
