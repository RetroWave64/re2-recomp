/* re2_hud.c - what the bottom-screen tracker shows, read straight from the game's
 * memory, and the game's own floor maps for it.
 *
 * The lifted game keeps the GOG exe's memory layout (guest VA + the memory base), so
 * the game's variables are at their addresses in the exe. LeonU.exe and ClaireU.exe
 * are separate builds: the same code and data, at different addresses (found by
 * matching their code). The Java side (com.re2thor.hud.NativeState) asks for a
 * snapshot about 15 times a second: one JSON line.
 *
 * The map screen (status screen, MAP) draws each floor from a table in the exe: per
 * floor a MAP??.ADT file (compressed pictures) and a list of rooms, each a piece of
 * that picture put at a place on the screen, with the origin the player's arrow is
 * placed from: arrow = origin + ((x + 28000) / 450, -(z + 28000) / 450). The ADT
 * files are packed in the game's own format, so the tracker has the game unpack them:
 * once, between two frames on the game thread, each floor's file is loaded with the
 * game's loader into a buffer of ours and written to tracker/map<NN>.tim in the game
 * folder, with the room lists in tracker/maps.json.
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <jni.h>
#include "win32hle.h"
#include "recomp_types.h"

/* Each exe's addresses. The rest are at fixed distances from these (the same
 * structures in both builds): see the A_* macros. */
typedef struct {
    uint32_t stage;       /* s16 stage (0-6), then s16 room */
    uint32_t map_fn;      /* (stage, room) -> the floor's map number */
    uint32_t entry_fn;    /* (map, room) -> the room's entry in the floor's room list */
    uint32_t maps;        /* the floors: {u32 rooms, u8 count, u8 found bit, u16 file number} */
    uint32_t px, pz;      /* s32 player x, z */
    uint32_t facing;      /* s16 player facing (4096 a turn) */
    uint32_t loader;      /* the ADT loader: (name, buffer, 4) */
    uint32_t slot_a, slot_b;  /* the loader's work buffers (one-slot allocators) */
    uint32_t lglob[17];   /* everything else the loader writes */
    uint32_t altflags;    /* the bit array that turns some items' names into others' */
    /* items (re2_hud.c's actions): the status screen's work and the equip routine's calls */
    uint32_t eslot;       /* u8 the equipped slot (0x80: none), then u8 -, u8 its item, u8 the item before */
    uint32_t tasks;       /* the game's tasks, 36 bytes each: task 1's routine at +36+4 */
    uint32_t status_fn;   /* task 1's routine while the status screen is up */
    uint32_t mode;        /* -> the main loop's work: byte +8 its mode */
    uint32_t eq_fn[4];    /* the equip routine's calls (0x508670 in ClaireU.exe) */
} addrs_t;

static const addrs_t k_claire = {
    0x999194u, 0x501440u, 0x5016B0u, 0x548AC8u, 0x9945A8u, 0x9945B0u, 0x9945E6u,
    0x4C3780u, 0x69016Cu, 0x690170u,
    { 0x537D88u, 0x537D8Cu, 0x6844FCu, 0x684500u, 0x684504u, 0x684508u, 0x68450Cu, 0x684510u,
      0x69429Cu, 0x9998E4u, 0x9998E8u, 0x9998ECu, 0x9998F0u, 0x9998F4u, 0x9998F8u, 0x9998FCu,
      0x999908u },
    0x999264u,
    0x69C5E8u, 0x6948E0u, 0x5083B0u, 0x6948CCu,
    { 0x4D2D90u, 0x4D26E0u, 0x4C5340u, 0x4F01F0u },
};
static const addrs_t k_leon = {
    0x999114u, 0x501220u, 0x501490u, 0x548AC8u, 0x994528u, 0x994530u, 0x994566u,
    0x4C3500u, 0x6900FCu, 0x690100u,
    { 0x537D88u, 0x537D8Cu, 0x68448Cu, 0x684490u, 0x684494u, 0x684498u, 0x68449Cu, 0x6844A0u,
      0x69422Cu, 0x999864u, 0x999868u, 0x99986Cu, 0x999870u, 0x999874u, 0x999878u, 0x99987Cu,
      0x999888u },
    0x9991E4u,
    0x69C568u, 0x694860u, 0x508130u, 0x69485Cu,
    { 0x4D2B10u, 0x4D2460u, 0x4C50C0u, 0x4EFF80u },
};
static const addrs_t *g_a = &k_leon;

#define A_STAGE    (g_a->stage)
#define A_ROOM     (g_a->stage + 2)
#define A_VISITED  (g_a->stage + 0xF0)   /* bits (MSB first in each u32): rooms seen, by a room's byte +0xC */
#define A_STATE    (g_a->stage + 0x104)  /* bits: a room's second state, by its byte +0xD */
#define A_FOUND    (g_a->stage + 0x108)  /* bits: floor maps picked up, by a floor's byte +5 */
#define A_SLOTS    (g_a->stage + 0x220)  /* 10 x {u8 item, u8 count, u16} */
#define A_SPECIAL  (g_a->stage + 0x248)  /* the character's own slot (lighter, lockpick) */
#define A_LOCKS    (g_a->stage + 0x218)  /* bits: doors unlocked, by a door's lock byte & 0x3F (0x4ECEC0) */
#define A_EQUIP    (g_a->px + 0xD6)      /* u8: the item id of the weapon in hand (set as the status screen closes) */
#define A_HP       (g_a->px + 0x11E)     /* s16 health */
#define A_HPMAX    (g_a->px + 0x12A)     /* s16 most health */
#define A_POISON   (g_a->px + 0x1E0)     /* s16: non-zero while poisoned */
#define A_GFLAGS   (g_a->px - 0x58)      /* u32 game flags (0x40000000 picks a floor's room variants) */
#define A_PFLAGS   (g_a->px - 0x30)      /* u32 player flags (bit 0: Claire) */
#define A_SLOTN    (g_a->stage - 0x170)  /* u8 the slots there are (8, 10 with the side pack) */
#define A_PLAYER   (g_a->px - 0x38)      /* the player's work: +4 +5 its routine (1 then 0-3: standing, walking, running, stepping back; 1 5: aiming) */
#define A_PLFLAGS  (g_a->px + 0x11C)     /* u16 the player's condition flags */
#define A_SPRAYS   (g_a->stage - 0x15A)  /* u16 first aid sprays used (a saved statistic) */
#define A_ITEMREC  0x547EA8u             /* 8 bytes an item: stack max, -, -, mix count, u32 mix list (both exes) */
#define A_FLAGTAB  0x5451F0u             /* the script's flag groups (ck/set): a pointer each (both exes; 8 items picked up = stage + 0xA0, 9 rooms seen = A_VISITED) */
#define N_SLOTS    10
#define N_MAPS     20
#define MAPS_VERSION 2                   /* maps.json: 2 adds each floor's room ids */

volatile int g_re2_booted;                 /* re2_main.c: set once the exe is mapped */
static char g_dir[1024];
static volatile int g_map = -1, g_entry = -1;   /* the floor and room entry now (game thread) */
static int g_last_stage = -1, g_last_room = -1;
static int g_frames, g_exported;
/* tracker requests (NativeState.use / combine / sort): the last one's number and outcome */
static volatile int g_act_seq, g_act_req = -1, g_act_result = -1;

void re2_hud_init(const char *dir, int claire) {
    snprintf(g_dir, sizeof g_dir, "%s", dir);
    g_a = claire ? &k_claire : &k_leon;
}

static void rd(uint32_t va, void *out, size_t n) {
    for (size_t i = 0; i < n; i++) ((uint8_t *)out)[i] = MEM8(va + (uint32_t)i);
}

static int hex(char *out, int cap, uint32_t va, int n) {
    static const char d[] = "0123456789abcdef";
    int k = 0;
    for (int i = 0; i < n && k + 2 < cap; i++) {
        uint8_t b = MEM8(va + (uint32_t)i);
        out[k++] = d[b >> 4], out[k++] = d[b & 15];
    }
    out[k] = 0;
    return k;
}

static int slot_count(void);

/* One JSON object, or {"game":false} before the exe is mapped. Only the slots the player has
 * are sent: 8, or 10 once the side pack is used. */
static int menu_open(void);
static int snapshot(char *out, int cap) {
    if (!g_re2_booted) return snprintf(out, cap, "{\"game\":false}");
    int16_t stage, room, facing, hp, hpmax, poison;
    int32_t x, z;
    uint8_t slots[N_SLOTS * 4], special[4], equip;
    rd(A_STAGE, &stage, 2), rd(A_ROOM, &room, 2), rd(g_a->facing, &facing, 2);
    rd(A_HP, &hp, 2), rd(A_HPMAX, &hpmax, 2), rd(A_POISON, &poison, 2);
    rd(g_a->px, &x, 4), rd(g_a->pz, &z, 4), rd(A_SLOTS, slots, sizeof slots), rd(A_SPECIAL, special, 4);
    rd(A_EQUIP, &equip, 1);
    int eslot = MEM8(g_a->eslot);         /* the game's equipped slot, if it holds the weapon in hand */
    if (eslot >= N_SLOTS || !equip || slots[eslot * 4] != equip) {
        eslot = -1;
        for (int i = 0; i < N_SLOTS && equip; i++) if (slots[i * 4] == equip) { eslot = i; break; }
    }
    uint32_t gflags = MEM32(A_GFLAGS), pflags = MEM32(A_PFLAGS);
    int act = g_act_result;
    int n = snprintf(out, cap,
        "{\"game\":true,\"stage\":%d,\"room\":%d,\"map\":%d,\"entry\":%d,\"x\":%d,\"z\":%d,"
        "\"facing\":%d,\"hp\":%d,\"hpmax\":%d,\"poison\":%d,\"equip\":[%d,%d],\"act\":[%d,%d],"
        "\"gflags\":%u,\"pflags\":%u,\"menu\":%d,\"special\":[%d,%d],\"slots\":[",
        stage, room, g_map, g_entry, x, z, facing, hp, hpmax, poison, eslot, equip,
        act < 0 ? -1 : act >> 4, act < 0 ? 0 : act & 15, gflags, pflags, menu_open(), special[0], special[1]);
    for (int i = 0, ns = slot_count(); i < ns && n < cap; i++)
        n += snprintf(out + n, cap - n, "%s[%d,%d]", i ? "," : "", slots[i * 4], slots[i * 4 + 1]);
    if (n < cap) n += snprintf(out + n, cap - n, "],\"visited\":\"");
    if (n < cap) n += hex(out + n, cap - n, A_VISITED, 20);
    if (n < cap) n += snprintf(out + n, cap - n, "\",\"state\":\"");
    if (n < cap) n += hex(out + n, cap - n, A_STATE, 4);
    if (n < cap) n += snprintf(out + n, cap - n, "\",\"found\":\"");
    if (n < cap) n += hex(out + n, cap - n, A_FOUND, 4);
    if (n < cap) n += snprintf(out + n, cap - n, "\",\"locks\":\"");
    if (n < cap) n += hex(out + n, cap - n, A_LOCKS, 8);
    /* The script's flag groups the rooms test before placing an item, and group 8, the items
     * picked up (an item spot's flag): each found through the game's own table (A_FLAGTAB). */
    static const int groups[] = { 0, 1, 3, 4, 6, 7, 8, 34 };
    if (n < cap) n += snprintf(out + n, cap - n, "\",\"flags\":{");
    for (int i = 0; i < (int)(sizeof groups / sizeof groups[0]) && n < cap; i++) {
        n += snprintf(out + n, cap - n, "%s\"%d\":\"", i ? "," : "", groups[i]);
        if (n < cap) n += hex(out + n, cap - n, MEM32(A_FLAGTAB + 4u * (uint32_t)groups[i]), groups[i] == 8 ? 80 : 32);
        if (n < cap) n += snprintf(out + n, cap - n, "\"");
    }
    if (n < cap) n += snprintf(out + n, cap - n, "},\"exported\":%d}", g_exported);
    return n;
}

JNIEXPORT jstring JNICALL Java_com_re2thor_hud_NativeState_snapshot(JNIEnv *env, jclass cls) {
    (void)cls;
    char buf[4096];
    snapshot(buf, sizeof buf);
    return (*env)->NewStringUTF(env, buf);
}

/* The status screen's heartbeat (0x506320 in ClaireU.exe): for each condition (fine,
 * caution, caution low, danger, poison) a colour <r g b, fade r g b> at 0x549230 and a
 * 74-column waveform <u8 y, u8 height> through pointers at 0x549250; the same in both exes
 * and laid out as RE3's. Read from the running game, so the app carries none of the game's
 * data: 6 x 6 colour bytes, then 6 x 148 waveform bytes (RE3's six conditions; RE2 has no
 * sixth, so it repeats poison); null before boot. */
#define A_ECG_COLOURS 0x549230u
#define A_ECG_WAVES   0x549250u
#define ECG_COLUMNS   74
JNIEXPORT jbyteArray JNICALL Java_com_re2thor_hud_NativeState_heartbeat(JNIEnv *env, jclass cls) {
    (void)cls;
    if (!g_re2_booted) return NULL;
    jbyte b[6 * 6 + 6 * ECG_COLUMNS * 2];
    for (int s = 0; s < 6; s++) {
        int k = s < 5 ? s : 4;
        for (int i = 0; i < 6; i++) b[s * 6 + i] = (jbyte)MEM8(A_ECG_COLOURS + 6u * (uint32_t)k + (uint32_t)i);
        uint32_t w = MEM32(A_ECG_WAVES + 4u * (uint32_t)k);
        if (w < 0x400000u || w >= 0x5A0000u) return NULL;
        for (int i = 0; i < ECG_COLUMNS * 2; i++) b[36 + s * ECG_COLUMNS * 2 + i] = (jbyte)MEM8(w + (uint32_t)i);
    }
    jbyteArray a = (*env)->NewByteArray(env, (jsize)sizeof b);
    if (a) (*env)->SetByteArrayRegion(env, a, 0, (jsize)sizeof b, b);
    return a;
}

/* ---- item names ----
 * As the status screen finds one (0x4C97F0 in ClaireU.exe, 0x4C9570 in LeonU.exe): an item
 * whose record (8 bytes at 0x547EA8) names a flag that is set is named by that flag instead
 * (u16 table 0x5397E2); otherwise by its id (u16 table 0x5396E0). Each is an offset from
 * 0x539080, in the game's text code (as RE3's), ended by a byte from 0xF0. */
static int item_name(int item, char *out, int cap) {
    if (!g_re2_booted || item <= 0 || item >= 0x80) return 0;
    uint32_t off;
    uint8_t alt = item < 100 ? MEM8(0x547EA9u + 8u * (uint32_t)item) : 0;
    if (alt && (MEM32(g_a->altflags + 4u * (alt >> 5)) & (0x80000000u >> (alt & 31))))
        off = MEM16(0x5397E2u + 2u * alt);
    else
        off = MEM16(0x5396E0u + 2u * (uint32_t)item);
    uint32_t p = 0x539080u + off;
    int n = 0;
    for (int k = 0; k < 48 && n < cap - 2; k++) {
        uint8_t c = MEM8(p + (uint32_t)k);
        if (c >= 0xF0) break;
        if (c == 0xEE) { k++; out[n++] = '&'; continue; }   /* a glyph and its number: "Bomb & Det." */
        char ch = c == 0x00 ? ' ' : c == 0x01 ? '.' : c == 0x3A ? '\'' : c == 0x3B ? '-'
                : c >= 0x0C && c <= 0x15 ? (char)('0' + c - 0x0C)
                : c >= 0x1D && c <= 0x36 ? (char)('A' + c - 0x1D)
                : c >= 0x3D && c <= 0x56 ? (char)('a' + c - 0x3D) : 0;
        if (ch) out[n++] = ch;
    }
    out[n] = 0;
    return n;
}

JNIEXPORT jstring JNICALL Java_com_re2thor_hud_NativeState_itemName(JNIEnv *env, jclass cls, jint item) {
    (void)cls;
    char name[64];
    return item_name(item, name, sizeof name) ? (*env)->NewStringUTF(env, name) : NULL;
}

/* ---- actions from the tracker ----
 * The same requests as RE3's tracker (use a slot, combine two, sort), queued by the tracker's
 * thread and answered on the game thread between frames, done the way the status screen does
 * them (its item page, 0x4FE440 in ClaireU.exe) without its pictures, sounds and messages.
 *
 * Slots are 4 bytes: item, count, width (0; 1 and 2 for the left and right halves of an item
 * two slots wide, which sits on a row of its own), -. The equipped slot and its item are kept
 * by the status screen (A eslot), the weapon in hand in the player's work (A_EQUIP).
 *
 * Use (0x4FEA30): a weapon is equipped (the equip routine, 0x508670, run as the status screen
 * closes); a healing item heals as its case in the jump table at 0x4FECAC says (the amount
 * added at 0x4FEC57, poison cured, the spray counted), then leaves its slot. An item that
 * would do nothing (full health, nothing to cure) is refused ("No need"), as RE3's tracker does.
 *
 * Combine (0x4FECE0): the first item's mix list (its record at 0x547EA8: count, list of
 * {other item, op, result, picture}) is searched for the second (0x508DD0) and the op run
 * (the switch at 0x4FF644):
 *   4, 0x0B (herbs, with a "mix?" prompt) the first becomes the result, as many as the result
 *       stacks to; the second leaves
 *   5   the second's count into the first, up to what it stacks to ("Full" when it can't take
 *       any); 6 the same into the second
 *   7   a grenade launcher (first) takes the other rounds (second): the launcher becomes the
 *       one for those rounds (rounds - 0x0F), the rounds the old ones, the counts swap;
 *       8 the same the other way round
 *   9, 10 not handled: "Use menu"
 * After either, the slots close up (the item page's step 2: each item moves up into a free
 * slot before it, the equipped slot following). An item dropped where there is no recipe, or
 * on an empty slot, swaps places instead, as on RE3's tracker. */
enum { ACT_NONE, ACT_DONE, ACT_BAD, ACT_BUSY, ACT_NONEED, ACT_FULL, ACT_MENU, ACT_LOADED, ACT_NOMIX, ACT_CHOOSE, ACT_MINES };

static uint32_t slot_at(int i) { return A_SLOTS + 4u * (uint32_t)i; }
static int slot_count(void) {
    int n = MEM8(A_SLOTN);
    return n < 8 || n > N_SLOTS ? 8 : n;
}
static uint8_t stack_max(uint8_t item) { return MEM8(A_ITEMREC + 8u * item); }

/* The main loop's mode (its work's byte +8) when it was last seen with the player in control. */
static int g_play_mode = -1;

/* The player is under control and not aiming, and no status screen, map, door or event is up. */
static int free_now(void) {
    if (!g_re2_booted || g_play_mode < 0) return 0;
    uint32_t work = MEM32(g_a->mode);
    return MEM8(A_PLAYER + 4) == 1 && MEM8(A_PLAYER + 5) <= 3 && work && MEM8(work + 8) == g_play_mode
        && MEM32(g_a->tasks + 36 + 4) != g_a->status_fn;
}

/* A screen over play: the status screen, or the main loop out of its play mode (the map, a
 * door, an event). Not aiming: the player's own routine isn't looked at. For the mini-map,
 * which steps aside then. */
static int menu_open(void) {
    if (!g_re2_booted || g_play_mode < 0) return 0;
    uint32_t work = MEM32(g_a->mode);
    return !work || MEM8(work + 8) != g_play_mode || MEM32(g_a->tasks + 36 + 4) == g_a->status_fn;
}

/* For re2_pad.c's quick turn: the player's facing (s16, 4096 a turn), and whether it may turn. */
uint32_t re2_hud_facing(void) { return g_a->facing; }
int re2_hud_player_free(void) { return free_now(); }
/* Whether a quick turn under way must stop: the player hit, aiming, or a menu or event over it
 * (the turning step the pad's turn key starts is a state of its own, so not free_now). */
int re2_hud_player_held(void) {
    if (!g_re2_booted) return 1;
    uint8_t r0 = MEM8(A_PLAYER + 4), r1 = MEM8(A_PLAYER + 5);
    return r0 != 1 || r1 == 5 || MEM32(g_a->tasks + 36 + 4) == g_a->status_fn;
}
/* For the pad's trace: the player's routine bytes (+4..+7), the mode and task 1's routine. */
void re2_hud_why(char *out, int cap) {
    uint32_t work = MEM32(g_a->mode);
    snprintf(out, cap, "routine %02X %02X %02X %02X, mode %d (play %d), task %08X",
             MEM8(A_PLAYER + 4), MEM8(A_PLAYER + 5), MEM8(A_PLAYER + 6), MEM8(A_PLAYER + 7),
             work ? MEM8(work + 8) : -1, g_play_mode, MEM32(g_a->tasks + 36 + 4));
}

/* free_now, else the action is refused ("Not now") with why in the log. */
static int player_free(const char *what) {
    uint8_t r0 = MEM8(A_PLAYER + 4), r1 = MEM8(A_PLAYER + 5);
    uint32_t work = MEM32(g_a->mode);
    int mode = work ? MEM8(work + 8) : -1;
    uint32_t task1 = MEM32(g_a->tasks + 36 + 4);
    int ok = free_now();
    if (!ok)
        fprintf(stderr, "[act] %s refused: routine %02X %02X, mode %d (play %d), task %08X\n",
                what, r0, r1, mode, g_play_mode, task1);
    return ok;
}

/* The equip routine's part for a new weapon (0x508670 from 0x50870D). */
static void equip(int slot) {
    uint8_t item = slot >= 0 ? MEM8(slot_at(slot)) : 0;
    MEM8(g_a->eslot) = (uint8_t)(slot >= 0 ? slot : 0x80);
    MEM8(g_a->eslot + 2) = item;
    MEM8(g_a->eslot + 3) = item;
    MEM16(A_EQUIP) = (uint16_t)((MEM16(A_EQUIP) & 0xF000u) | item);
    uint32_t pl = A_PLAYER;
    hle_call_guest(g_a->eq_fn[0], 1, &pl);
    hle_call_guest(g_a->eq_fn[1], 1, &pl);
    if (MEM32(A_GFLAGS) & 0x10000u) hle_call_guest(g_a->eq_fn[2], 1, &pl);
    uint32_t id = MEM8(A_EQUIP);
    hle_call_guest(g_a->eq_fn[3], 1, &id);
    if (slot >= 0 && MEM8(slot_at(slot) + 1)) MEM16(A_PLFLAGS) |= 1;
    fprintf(stderr, "[act] equip slot %d item %02X\n", slot, item);
}

/* 0x508D30: a count, written to both halves of a wide item. */
static void set_count(int i, uint8_t n) {
    uint8_t w = MEM8(slot_at(i) + 2);
    if (w == 1) MEM8(slot_at(i + 1) + 1) = n;
    if (w == 2) MEM8(slot_at(i - 1) + 1) = n;
    MEM8(slot_at(i) + 1) = n;
}
static void clear_slot(int i) { MEM8(slot_at(i)) = 0, MEM8(slot_at(i) + 1) = 0, MEM8(slot_at(i) + 2) = 0; }

/* The item page's step 2 (0x4FEFBA): items move up into the free slots before them. */
static void close_up(void) {
    int n = slot_count(), to = 0, eq = MEM8(g_a->eslot), eq_to = eq;
    for (int i = 0; i < n; i++) {
        if (!MEM8(slot_at(i))) continue;
        if (i != to) {
            for (int k = 0; k < 3; k++) MEM8(slot_at(to) + k) = MEM8(slot_at(i) + k);
            clear_slot(i);
        }
        if (eq == i) eq_to = to;
        to++;
    }
    MEM8(g_a->eslot) = (uint8_t)eq_to;
}

/* What a healing item (0x23-0x2E) does: heal = max HP >> shift (-1 nothing, -2 can't be used). */
static const struct { int8_t shift; uint8_t cure; } k_heal[12] = {
    { 0, 0 },   /* 0x23 first aid spray */
    { -2, 0 },  /* 0x24 */
    { -2, 0 },  /* 0x25 */
    { 2, 0 },   /* 0x26 green herb */
    { -2, 0 },  /* 0x27 red herb: only mixed */
    { -1, 1 },  /* 0x28 blue herb */
    { 1, 0 },   /* 0x29 green + green */
    { 0, 0 },   /* 0x2A green + red */
    { 2, 1 },   /* 0x2B green + blue */
    { 0, 0 },   /* 0x2C green x 3 */
    { 1, 1 },   /* 0x2D green x 2 + blue */
    { 0, 1 },   /* 0x2E green + red + blue */
};

static int use_now(int slot) {
    int n = slot_count();
    if (slot < 0 || slot >= n) return ACT_BAD;
    if (MEM8(slot_at(slot) + 2) == 2) slot--;
    uint8_t item = MEM8(slot_at(slot));
    int weapon = item >= 0x01 && item <= 0x13, heal = item >= 0x23 && item <= 0x2E;
    if (!weapon && !heal) return ACT_BAD;
    if (weapon && MEM8(A_EQUIP) == item && MEM8(g_a->eslot) == slot) return ACT_DONE;
    if (!player_free("use")) return ACT_BUSY;
    if (weapon) { equip(slot); return ACT_DONE; }
    int k = item - 0x23, hp = (int16_t)MEM16(A_HP), max = (int16_t)MEM16(A_HPMAX);
    if (k_heal[k].shift == -2) return ACT_BAD;
    int amount = k_heal[k].shift < 0 ? 0 : max >> k_heal[k].shift;
    int poisoned = MEM16(A_POISON) != 0;
    if (!(amount && hp < max) && !(k_heal[k].cure && poisoned)) return ACT_NONEED;
    fprintf(stderr, "[act] use slot %d item %02X: hp %d/%d +%d%s\n", slot, item, hp, max, amount,
            k_heal[k].cure && poisoned ? ", poison cured" : "");
    if (k_heal[k].cure) MEM16(A_POISON) = 0;
    if (item == 0x23) MEM16(A_SPRAYS) += 1;
    if (amount) {
        int now = hp + amount;
        MEM16(A_HP) = (uint16_t)(now > max ? max : now);
        MEM16(A_PLFLAGS) &= 0xEFFFu;
    }
    clear_slot(slot);
    close_up();
    return ACT_DONE;
}

/* The mix entry of item a for item b (0x508DD0), or 0. */
static uint32_t mix_entry(uint8_t a, uint8_t b) {
    uint32_t rec = A_ITEMREC + 8u * a, list = MEM32(rec + 4);
    int count = MEM8(rec + 3);
    if (!list || !count) return 0;
    for (int i = 0; i < count; i++)
        if (MEM8(list + 4u * (uint32_t)i) == b) return list + 4u * (uint32_t)i;
    return 0;
}

/* Two slots trade places (both one slot wide), the equipped slot following. */
static int swap_slots(int a, int b) {
    if (MEM8(slot_at(a) + 2) || MEM8(slot_at(b) + 2)) return ACT_NOMIX;
    if (!player_free("move")) return ACT_BUSY;
    uint32_t t = MEM32(slot_at(a));
    MEM32(slot_at(a)) = MEM32(slot_at(b));
    MEM32(slot_at(b)) = t;
    int eq = MEM8(g_a->eslot);
    if (eq == a) MEM8(g_a->eslot) = (uint8_t)b;
    else if (eq == b) MEM8(g_a->eslot) = (uint8_t)a;
    fprintf(stderr, "[act] move slot %d <-> %d\n", a, b);
    return ACT_DONE;
}

static int combine_now(int src, int dst) {
    int n = slot_count();
    if (src < 0 || src >= n || dst < 0 || dst >= n) return ACT_BAD;
    if (MEM8(slot_at(src) + 2) == 2) src--;
    if (MEM8(slot_at(dst) + 2) == 2) dst--;
    if (src == dst) return ACT_BAD;
    uint32_t S = slot_at(src), D = slot_at(dst);
    uint8_t is = MEM8(S), id = MEM8(D);
    if (!is) return ACT_BAD;
    uint32_t e = id ? mix_entry(is, id) : 0;
    if (!e) return swap_slots(src, dst);
    uint8_t op = MEM8(e + 1), res = MEM8(e + 2);
    if (op != 4 && op != 5 && op != 6 && op != 7 && op != 8 && op != 0x0B) return ACT_MENU;
    if (op != 5 && op != 6 && (MEM8(S + 2) || MEM8(D + 2))) return ACT_MENU;
    if (!player_free("combine")) return ACT_BUSY;
    int eq = MEM8(g_a->eslot);
    uint8_t was_s = is, was_d = id, cs = MEM8(S + 1), cd = MEM8(D + 1);
    uint8_t total = (uint8_t)(cs + cd);
    switch (op) {
    case 4: case 0x0B:
        MEM8(S) = res;
        MEM8(S + 1) = stack_max(res);
        clear_slot(dst);
        if (eq == dst) MEM8(g_a->eslot) = (uint8_t)src;
        break;
    case 5: case 6: {
        int to = op == 5 ? src : dst, from = op == 5 ? dst : src;
        uint8_t item = MEM8(slot_at(to)), have = MEM8(slot_at(to) + 1), max = stack_max(item);
        if ((op == 5 ? have == max : have >= max) && item < 0x14) return ACT_FULL;
        if (item == 0x0F && have == 0xFF) return ACT_FULL;
        if (max >= total) { set_count(to, total); clear_slot(from); }
        else { set_count(to, max); MEM8(slot_at(from) + 1) = (uint8_t)(total - max); }
        break;
    }
    case 7: case 8: {
        int gun = op == 7 ? src : dst, ammo = op == 7 ? dst : src;
        uint8_t g = MEM8(slot_at(gun)), a = MEM8(slot_at(ammo)), cg = MEM8(slot_at(gun) + 1), ca = MEM8(slot_at(ammo) + 1);
        MEM8(slot_at(gun)) = (uint8_t)(a - 0x0F);
        MEM8(slot_at(ammo)) = (uint8_t)(g + 0x0F);
        MEM8(slot_at(gun) + 1) = ca;
        MEM8(slot_at(ammo) + 1) = cg;
        if (!cg) clear_slot(ammo);
        break;
    }
    }
    fprintf(stderr, "[act] combine slots %d+%d (op %d): %02X x%d + %02X x%d -> %02X x%d, %02X x%d\n",
            src, dst, op, was_s, cs, was_d, cd, MEM8(S), MEM8(S + 1), MEM8(D), MEM8(D + 1));
    close_up();
    eq = MEM8(g_a->eslot);
    if (eq < n && MEM8(slot_at(eq)) && MEM8(slot_at(eq)) != MEM8(A_EQUIP)
            && MEM8(slot_at(eq)) <= 0x13 && MEM8(A_EQUIP)) equip(eq);   /* a new kind in hand */
    return ACT_DONE;
}

/* ---- for re2_pad.c: CONTROLS MODERN and the tactical reload ----
 * The camera on screen, as RE3 keeps it: the room's camera list (its RID, [[stage - 0x64F8]
 * + 0x24]: 0x999194 - 0x64F8 = 0x992C9C in ClaireU.exe, 0x992C1C in LeonU.exe, read by 0x438427),
 * 0x20 bytes a camera (eye x y z s32 at +4, target at +0x10), by the camera number (stage + 4).
 * Gives the room (stage, room) and camera number, and when it can, the eye-to-target line on
 * the floor (not normalised). */
int re2_hud_camera(int *room, int *cam, double *dx, double *dz) {
    if (!g_re2_booted) return 0;
    *room = MEM16(A_STAGE) << 8 | (MEM16(A_ROOM) & 0xFF);
    *cam = (int16_t)MEM16(g_a->stage + 4);
    uint32_t rdt = MEM32(g_a->stage - 0x64F8u);
    uint32_t rid = rdt ? MEM32(rdt + 0x24u) : 0;
    if (!rid || *cam < 0 || *cam > 63) return 0;
    uint32_t c = rid + 0x20u * (uint32_t)*cam;
    *dx = (double)(int32_t)MEM32(c + 0x10u) - (double)(int32_t)MEM32(c + 0x04u);
    *dz = (double)(int32_t)MEM32(c + 0x18u) - (double)(int32_t)MEM32(c + 0x0Cu);
    return 1;
}

/* The player aims (routine 1 5) with no status screen, map, door or event over play. */
int re2_hud_aiming(void) {
    return g_re2_booted && !menu_open() && MEM8(A_PLAYER + 4) == 1 && MEM8(A_PLAYER + 5) == 5;
}

/* The game's own reload, started early (addresses in ClaireU.exe). While aiming, firing an empty
 * gun in aim step 1 or 2 (0x4D8158, 0x4D855F) asks 0x5092F0 whether its ammo is in a slot and,
 * if so, goes to step 4 (the word +6 = 4): the reload animation, during which 0x509330 loads
 * the gun. That load expects an empty gun: it takes a full load (the gun's stack max) off the
 * first slot of its ammo (the first item in the gun's mix list, found by 0x508EB0), or the
 * whole stack if it has less, and adds it to what the gun holds. So the rounds still in the gun
 * go back onto that stack first, then step 4 begins: the game loads it as from empty, which
 * comes to the same rounds as topping it up. Not when that would overfill the stack, not for an
 * unlimited gun (0xFF) or one with no ammo (the rocket launcher, the gatling gun).
 * Returns 1 when the reload has started, 0 when there is none to do, -1 when not now (raising
 * the gun or firing). */
int re2_hud_tactical_reload(void) {
    if (!re2_hud_aiming()) return 0;
    uint8_t step = MEM8(A_PLAYER + 6);
    if (step != 1 && step != 2) return step == 0 || step == 3 ? -1 : 0;
    int n = slot_count(), eq = MEM8(g_a->eslot);
    if (eq >= n) return 0;
    if (MEM8(slot_at(eq) + 2) == 2) eq--;
    uint8_t gun = MEM8(slot_at(eq)), had = MEM8(slot_at(eq) + 1);
    if (!gun || gun > 0x13 || gun == 0x11 || gun != MEM8(A_EQUIP) || had == 0xFF) return 0;
    if (had >= stack_max(gun)) return 0;
    uint32_t rec = A_ITEMREC + 8u * gun, list = MEM32(rec + 4);
    if (!list || !MEM8(rec + 3)) return 0;
    uint8_t ammo = MEM8(list);
    int j = -1;
    for (int k = 0; k < n && j < 0; k++) if (MEM8(slot_at(k)) == ammo) j = k;
    if (j < 0) return 0;
    unsigned stack = MEM8(slot_at(j) + 1);
    if (stack + had > stack_max(ammo)) return 0;
    set_count(j, (uint8_t)(stack + had));
    set_count(eq, 0);
    MEM16(A_PLAYER + 6) = 4;
    fprintf(stderr, "[act] tactical reload: %02X holding %u put back on slot %d (%u), the game's reload (aim step 4)\n",
            gun, had, j, stack + had);
    return 1;
}

/* Sort order: weapons, their ammo, healing items, then everything else (keys, files...); by
 * item number inside each group; empty slots last. An item two slots wide keeps to a row of
 * its own (an even slot): the next one-slot item fills the place before it, if any. */
static int sort_group(uint8_t item) {
    if (item >= 0x01 && item <= 0x13) return 0;
    if (item >= 0x14 && item <= 0x1D) return 1;
    if (item >= 0x23 && item <= 0x2E) return 2;
    return 3;
}

static int sort_now(void) {
    int n = slot_count(), units[N_SLOTS], nu = 0, eq = MEM8(g_a->eslot), eq_to = eq;
    uint32_t was[N_SLOTS];
    for (int i = 0; i < n; i++) was[i] = MEM32(slot_at(i));
    for (int i = 0; i < n; i++) {
        uint8_t item = (uint8_t)was[i], w = (uint8_t)(was[i] >> 16);
        if (item && w != 2) units[nu++] = i;
    }
    for (int i = 1; i < nu; i++)                       /* insertion sort: stable */
        for (int j = i; j > 0; j--) {
            uint8_t x = (uint8_t)was[units[j - 1]], y = (uint8_t)was[units[j]];
            if ((sort_group(x) << 8 | x) <= (sort_group(y) << 8 | y)) break;
            int t = units[j]; units[j] = units[j - 1]; units[j - 1] = t;
        }
    int place[N_SLOTS], used[N_SLOTS] = { 0 }, pos = 0;
    for (int i = 0; i < N_SLOTS; i++) place[i] = -1;
    uint32_t out[N_SLOTS] = { 0 };
    for (int k = 0; k < nu; k++) {
        if (used[k]) continue;
        int i = units[k], wide = ((was[i] >> 16) & 0xFF) == 1;
        if (wide && (pos & 1)) {                       /* fill the place before it */
            int f = -1;
            for (int m = k + 1; m < nu; m++)
                if (!used[m] && ((was[units[m]] >> 16) & 0xFF) == 0) { f = m; break; }
            if (f >= 0) { used[f] = 1; place[units[f]] = pos; out[pos] = was[units[f]]; }
            pos++;
        }
        if (pos + (wide ? 2 : 1) > n) return ACT_NONEED;
        place[i] = pos;
        out[pos++] = was[i];
        if (wide) { out[pos++] = was[i + 1]; }
    }
    int moved = 0;
    for (int i = 0; i < n; i++) moved |= out[i] != was[i];
    if (!moved) return ACT_NONEED;
    if (!player_free("sort")) return ACT_BUSY;
    for (int i = 0; i < n; i++) MEM32(slot_at(i)) = out[i];
    if (eq < n && place[eq] >= 0) eq_to = place[eq];
    MEM8(g_a->eslot) = (uint8_t)eq_to;
    fprintf(stderr, "[act] sort\n");
    return ACT_DONE;
}

static void actions_poll(void) {
    /* the main loop's mode in play: the one seen most often (after 3 s of frames) with the
     * player under control and no status screen over it; events and doors are rarer */
    static uint32_t seen[256];
    uint32_t work = MEM32(g_a->mode);
    if (work && MEM8(A_PLAYER + 4) == 1 && MEM8(A_PLAYER + 5) == 0
            && MEM32(g_a->tasks + 36 + 4) != g_a->status_fn) {
        int m = MEM8(work + 8);
        if (++seen[m] >= 90 && m != g_play_mode && (g_play_mode < 0 || seen[m] > seen[g_play_mode])) {
            g_play_mode = m;
            fprintf(stderr, "[act] play mode %d\n", g_play_mode);
        }
    }
    int req = g_act_req;
    if (req < 0) return;
    g_act_req = -1;
    int a = req & 0x0F, b = (req >> 8) & 0xFF;
    int r = b == 0xFF ? use_now(a) : b == 0xFE ? sort_now() : combine_now(a, b);
    g_act_result = (req >> 16) << 4 | r;
}

static jint queue(int low16) {
    int seq = (g_act_seq + 1) & 0x7FFF;
    g_act_seq = seq;
    g_act_req = seq << 16 | (low16 & 0xFFFF);
    return seq;
}
JNIEXPORT jint JNICALL Java_com_re2thor_hud_NativeState_use(JNIEnv *env, jclass cls, jint slot) {
    (void)env, (void)cls;
    return queue(0xFF00 | (slot & 0xFF));
}
JNIEXPORT jint JNICALL Java_com_re2thor_hud_NativeState_sort(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    return queue(0xFE00);
}
JNIEXPORT jint JNICALL Java_com_re2thor_hud_NativeState_combine(JNIEnv *env, jclass cls, jint src, jint dst, jint choice) {
    (void)env, (void)cls;
    return queue((dst & 0xFF) << 8 | (choice & 0x0F) << 4 | (src & 0x0F));
}

/* ---- the floor maps, unpacked by the game ---- */

/* The length of the TIM pictures one after another at va (the unpacked ADT), 0 if none. */
static uint32_t tims_length(uint32_t va, uint32_t max) {
    uint32_t o = 0;
    while (o + 8 <= max && MEM32(va + o) == 0x10u) {
        uint32_t flag = MEM32(va + o + 4), p = o + 8;
        if (flag & 8) p += MEM32(va + p);              /* the CLUT block */
        if (p + 12 > max) break;
        uint32_t len = MEM32(va + p);
        if (len < 12 || p + len > max) break;
        o = p + len;
    }
    return o;
}

/* Has the game unpack each floor's map file and writes it out, with the room lists. */
static void export_maps(void) {
    char path[1200];
    snprintf(path, sizeof path, "%s/tracker", g_dir);
    mkdir(path, 0775);
    const uint32_t cap = 0x40000;
    uint32_t buf = 0, name = 0;
    void *b = hle_alloc(cap), *nm = hle_alloc(64);
    if (!b || !nm) { fprintf(stderr, "[hud] no guest memory for the maps\n"); return; }
    buf = hle_va(b), name = hle_va(nm);
    snprintf(path, sizeof path, "%s/tracker/maps.json", g_dir);
    FILE *js = fopen(path, "w");
    if (!js) { fprintf(stderr, "[hud] cannot write %s\n", path); return; }
    fprintf(js, "{\"version\":%d,\"maps\":[", MAPS_VERSION);
    int written = 0;
    for (int m = 0; m < N_MAPS; m++) {
        uint32_t e = g_a->maps + (uint32_t)m * 8, rooms = MEM32(e);
        int count = MEM8(e + 4), found = MEM8(e + 5), file = MEM16(e + 6);
        fprintf(js, "%s{\"file\":%d,\"found\":%d,\"rooms\":[", m ? "," : "", file, found);
        for (int r = 0; r < count; r++) {
            uint32_t q = rooms + (uint32_t)r * 16;
            fprintf(js, "%s[%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d]", r ? "," : "",
                    MEM8(q), MEM8(q + 1), MEM8(q + 2), MEM8(q + 3),          /* u, v, w, h */
                    (int16_t)MEM16(q + 4), (int16_t)MEM16(q + 6),          /* x, y on the screen */
                    (int16_t)MEM16(q + 8), (int16_t)MEM16(q + 10),         /* the arrow's origin */
                    MEM8(q + 12), MEM8(q + 13), MEM16(q + 14));            /* seen bit, state bit, flags */
        }
        /* the game's rooms on this floor: [stage, room, entry], by the game's own lookups */
        fprintf(js, "],\"ids\":[");
        int k = 0;
        for (int st = 0; st < 7; st++)
            for (int rm = 0; rm < 0x30; rm++) {
                uint32_t a[2] = { (uint32_t)st, (uint32_t)rm };
                if ((int)hle_call_guest(g_a->map_fn, 2, a) != m) continue;
                uint32_t b2[2] = { (uint32_t)m, (uint32_t)rm };
                int en = (int)hle_call_guest(g_a->entry_fn, 2, b2);
                if (en < 0 || en >= count) continue;
                fprintf(js, "%s[%d,%d,%d]", k++ ? "," : "", st, rm, en);
            }
        fprintf(js, "]}");
        /* the game's loader, into our buffer; its globals and work slots kept as they were */
        snprintf(path, sizeof path, "%s/tracker/map%02d.tim", g_dir, file);
        struct stat st;
        if (stat(path, &st) == 0 && st.st_size > 0) continue;   /* done before */
        char fname[40];
        snprintf(fname, sizeof fname, "common\\file\\map%02d.adt", file);
        memcpy(nm, fname, strlen(fname) + 1);
        uint32_t saved[17], sa = MEM32(g_a->slot_a), sb = MEM32(g_a->slot_b);
        for (int i = 0; i < 17; i++) saved[i] = MEM32(g_a->lglob[i]);
        MEM32(g_a->slot_a) = 0, MEM32(g_a->slot_b) = 0;
        memset(b, 0, cap);
        uint32_t args[3] = { name, buf, 4 };
        uint32_t ok = hle_call_guest(g_a->loader, 3, args);
        for (int i = 0; i < 17; i++) MEM32(g_a->lglob[i]) = saved[i];
        MEM32(g_a->slot_a) = sa, MEM32(g_a->slot_b) = sb;
        uint32_t len = tims_length(buf, cap);
        if (!ok || !len) { fprintf(stderr, "[hud] %s: not unpacked (%u, %u)\n", fname, ok, len); continue; }
        FILE *f = fopen(path, "wb");
        if (f) { fwrite(b, 1, len, f); fclose(f); written++; }
    }
    fprintf(js, "]}\n");
    fclose(js);
    fprintf(stderr, "[hud] floor maps: %d unpacked to %s/tracker\n", written, g_dir);
    hle_free(nm), hle_free(b);
}

/* Whether maps.json is this version's (older ones are written again). */
static int maps_current(const char *path) {
    char head[64] = {0};
    FILE *f = fopen(path, "r");
    if (!f) return 0;
    size_t n = fread(head, 1, sizeof head - 1, f);
    fclose(f);
    head[n] = 0;
    int v = 0;
    const char *p = strstr(head, "\"version\":");
    return p && sscanf(p + 10, "%d", &v) == 1 && v == MAPS_VERSION;
}

/* For tests: RE2_GIVE_LEON / RE2_GIVE_CLAIRE in re2.env (RE2_GIVE for either), a comma list of
 * item:count (hex item, decimal count; e.g. 02:5,14:60 is Leon's Hand Gun holding 5 and 60 H. Gun
 * Bullets), put into empty one-slot places once a run, the first time the player stands under
 * control. Only one-slot items: a wide one would need both halves. */
static void give_test_items(void) {
    static int done;
    if (done || !free_now() || MEM8(A_PLAYER + 5) != 0) return;
    done = 1;
    const char *s = getenv((MEM32(A_PFLAGS) & 1) ? "RE2_GIVE_CLAIRE" : "RE2_GIVE_LEON");
    if (!s || !*s) s = getenv("RE2_GIVE");
    if (!s || !*s) return;
    int n = slot_count(), j = 0;
    for (const char *p = s; *p && j < n; ) {
        char *end;
        unsigned item = (unsigned)strtoul(p, &end, 16), count = 1;
        if (*end == ':') count = (unsigned)strtoul(end + 1, &end, 10);
        while (j < n && (MEM8(slot_at(j)) || MEM8(slot_at(j) + 2))) j++;
        if (item > 0 && item < 0x80 && j < n) {
            MEM32(slot_at(j)) = 0;
            MEM8(slot_at(j)) = (uint8_t)item;
            MEM8(slot_at(j) + 1) = (uint8_t)(count > 255 ? 255 : count);
            fprintf(stderr, "[act] give slot %d: %02X x%u\n", j, item, count);
        }
        p = *end == ',' ? end + 1 : end;
        if (end == p && *p) break;
    }
}

/* Called once a frame on the game thread (re2_pad.c's poll). */
void re2_hud_poll(void) {
    if (!g_re2_booted) return;
    g_frames++;
    give_test_items();
    actions_poll();
    /* the maps once, a few seconds in (the title), when no file of the game's is being read */
    if (!g_exported && g_frames > 120) {
        char path[1200];
        struct stat st;
        snprintf(path, sizeof path, "%s/tracker/maps.json", g_dir);
        if (stat(path, &st) != 0 || !maps_current(path) || getenv("RE2_HUD_EXPORT")) export_maps();
        g_exported = 1;
    }
    int16_t stage = (int16_t)MEM16(A_STAGE), room = (int16_t)MEM16(A_ROOM);
    if (stage != g_last_stage || room != g_last_room) {
        g_last_stage = stage, g_last_room = room;
        if (stage < 0 || stage > 6 || room < 0 || room > 0x30) { g_map = -1, g_entry = -1; return; }
        uint32_t a[2] = { (uint32_t)stage, (uint32_t)room };
        int map = (int)hle_call_guest(g_a->map_fn, 2, a);
        int entry = -1;
        if (map >= 0 && map < N_MAPS) {
            uint32_t b2[2] = { (uint32_t)map, (uint32_t)room };
            entry = (int)hle_call_guest(g_a->entry_fn, 2, b2);
            if (entry < 0 || entry >= MEM8(g_a->maps + (uint32_t)map * 8 + 4)) entry = -1;
        } else map = -1;
        g_map = map, g_entry = entry;
    }
}
