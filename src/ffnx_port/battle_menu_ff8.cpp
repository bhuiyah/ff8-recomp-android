// battle_menu_ff8.cpp - the touch battle menu on the bottom screen (CompanionView "bm"), FF8's
// side of FF7Recomp 2.0.1/2.0.2's (src/ffnx_port/battle_menu.cpp there).
//
// The game's battle menu, read from its own memory (2013 exe), so mods that change commands or
// spells show what they changed; the bottom screen draws it its own way. A tap is never a command
// of its own: the game thread presses the D-pad toward what was tapped, one step at a time,
// measuring the game's cursor after every step, then presses OK. The real pad keeps working
// throughout (the presses are added to it), and the bottom screen highlights wherever the game's
// cursor is, whoever moved it.
//
// The menu (the frame function around 0x4BBA00-0x4BC700, its state switch at 0x4BBBBE):
//   0x1D76840  s16  0 while no menu is open (0x199.. while one opens)
//   0x1D76844  u8   the party slot whose menu it is (FFNx battle_current_active_character_id)
//   0x1D7685B  u8   the menu's state: 7 the command menu takes input; 0x16 a window of its own
//                   (Magic, GF, Item, Draw lists, targets) has it; others: opening, closing, a turn
//                   being handed over
//   0x1D76843  u8   the command cursor (row 0-3)
//   0x1D7684A  u8   holding Right on Attack: rises by 8 a frame to 0x40; OK then takes the Limit
//   0x1CFF000 + 0x1D0 * slot  the slot's battle record: +0x1E 4 commands of 4 bytes (id, menu
//                   flags, target info, flags; flags & 4 on the first: the Limit is ready), +0x2E
//                   the Limit command, +0x82 32 spells of 5 bytes (id, count)
//   0x1D768D0  the open list window: +0 its handler (0x4C8820 Magic, 0x4C8540 Item), +0x14 4 taking input (9 not:
//              targeting), +0x1C the cursor (absolute: 4 rows a page, Left/Right turn pages),
//              +0x20 the last index, +0x21 pages
//   0x1D76878 + 0x2C * [0x1D76A78]  the target window: +0xC u16 the targets the hand is on (bit
//              per slot: 0-2 party, 3-7 enemies), +0xE u16 the ones it can move to
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <string>
#include <unistd.h>
#include "common.h"
#include "globals.h"
#include "ff8.h"
#include "ff8/kernel.h"
#include "ff8/engine.h"

extern "C" void ff7_platform_pad_inject(unsigned short buttons);   // src/android

namespace {

constexpr uint32_t k_open = 0x1D76840, k_slot = 0x1D76844, k_state = 0x1D7685B, k_cmd_cur = 0x1D76843;
constexpr uint32_t k_rec = 0x1CFF000, k_rec_stride = 0x1D0;
constexpr uint32_t k_list = 0x1D768D0, k_magic_list = 0x4C8820;
constexpr uint32_t k_tgt_windows = 0x1D76878, k_tgt_index = 0x1D76A78, k_tgt_stride = 0x2C;

template <class T> T rd(uint32_t a) { T v; std::memcpy(&v, (const void *)(uintptr_t)a, sizeof v); return v; }

// FF8 text (its own encoding) to JSON-safe text
std::string text(const char *enc, size_t max = 40) {
    if (!enc) return "";
    char buf[64];
    size_t n = 0;
    while (n < max && n + 1 < sizeof buf && enc[n]) { buf[n] = enc[n]; n++; }
    buf[n] = 0;
    std::string s = ff8_decode_text(buf), out;
    for (char c : s) {
        if (c == '"' || c == '\\') continue;
        if ((unsigned char)c >= 0x20) out += c;
    }
    return out;
}

const ff8_kernel_vanilla_data *kernel() { return ff8_externals.kernel; }
const char *ktext(ff8_kernel_section sec, uint16_t off) {
    const ff8_kernel_vanilla_data *k = kernel();
    if (!k || off == 0xFFFF) return nullptr;
    return (const char *)k + k->header.section_offsets[(uint32_t)sec] + off;
}
std::string command_name(unsigned id) {
    if (!kernel() || id == 0 || id >= 39) return "";
    return text(ktext(ff8_kernel_section::battle_command_text, kernel()->battle_commands[id].offset_ability_name));
}
std::string magic_name(unsigned id) {
    if (!kernel() || id == 0 || id >= 57) return "";
    return text(ktext(ff8_kernel_section::magic_text, kernel()->magic[id].offset_spell_name));
}
unsigned magic_element(unsigned id) {
    if (!kernel() || id == 0 || id >= 57) return 0;
    return (unsigned)kernel()->magic[id].element;
}

void esc_append(std::string &j, const std::string &s) { j += '"'; j += s; j += '"'; }

bool menu_open(int *slot) {
    *slot = rd<uint8_t>(k_slot);
    return rd<int16_t>(k_open) != 0 && *slot < 3;
}

bool list_open() { return rd<uint32_t>(k_list) > 0x400000 && rd<uint8_t>(k_list + 0x14) == 4; }

extern "C" int ff8_hand_seen(float *x, float *y);   // companion_render.cpp

// the target window, if it is choosing: its current and possible targets. The window keeps its
// last targets after the choice, so the hand decides: drawn over the battle (above the windows)
// only while a target is being chosen.
bool targeting(uint16_t *cur, uint16_t *can) {
    float hx, hy;
    if (ff8_hand_seen(&hx, &hy) > 4 || hy > 300.0f) return false;
    const unsigned idx = rd<uint8_t>(k_tgt_index);
    if (idx > 3) return false;
    const uint32_t w = k_tgt_windows + k_tgt_stride * idx;
    *cur = rd<uint16_t>(w + 0xC);
    *can = rd<uint16_t>(w + 0xE);
    if (!*can || !rd<uint16_t>(w + 2)) return false;
    return !list_open();       // a list still taking input is not targeting yet
}

// ---- steering ---------------------------------------------------------------------------
constexpr unsigned short PAD_UP = 0x0001, PAD_DOWN = 0x0002, PAD_LEFT = 0x0004, PAD_RIGHT = 0x0008;
constexpr unsigned short PAD_OK = 0x1000, PAD_CANCEL = 0x2000;   // FF8: A confirms, B cancels
constexpr int k_hold = 4, k_gap = 7, k_max_steps = 60;           // FF7Recomp's tested steering
constexpr int k_max_oks = 12;                                     // OK retried for ~4 s of attack animation

enum Goal { G_NONE, G_CMD, G_LIMIT, G_UNUSED3, G_LIST, G_TARGET, G_BACK };
struct Steer {
    Goal goal = G_NONE;
    int a = 0;
    int phase = 0, timer = 0, steps = 0;
    bool final_press = false;
    int dir = 0, same = 0, last = -1;   // targets: the direction being tried, presses that changed nothing
    int held = 0;                       // the Limit: frames Right has been held
    int oks = 0;                        // OK presses so far (the game drops presses while an attack plays)
} g;

void press(unsigned short b, bool fin) { ff7_platform_pad_inject(b); g.phase = 1; g.timer = k_hold; g.final_press = fin; }

int g_peek_frames;
uint32_t g_list_seen = 1;

// Testing builds: files/peek_req.txt with a tag dumps 0x1CF0000-0x1D90000 to files/peek_TAG.bin.
void peek_frame() {
    if (++g_peek_frames % 10) return;
    char cwd[512], req[600], out[700];
    if (!getcwd(cwd, sizeof cwd)) return;
    std::snprintf(req, sizeof req, "%s/../peek_req.txt", cwd);
    FILE *f = fopen(req, "rb");
    if (!f) return;
    char tag[64] = "";
    if (!std::fgets(tag, sizeof tag, f)) tag[0] = 0;
    std::fclose(f);
    std::remove(req);
    for (char *p = tag; *p; p++) if (*p == '\n' || *p == '\r' || *p == ' ' || *p == '/') { *p = 0; break; }
    if (!tag[0]) std::strcpy(tag, "x");
    std::snprintf(out, sizeof out, "%s/../peek_%s.bin", cwd, tag);
    FILE *o = fopen(out, "wb");
    if (!o) return;
    std::fwrite((const void *)(uintptr_t)0x1CF0000, 1, 0xA0000, o);
    std::fclose(o);
    std::fprintf(stderr, "[bm] peek %s written\n", tag);
}

}  // namespace

// From CompanionView (any thread): kind 1 command (a: row), 2 Limit, 4 list entry (a: index),
// 5 target (a: slot, 0-2 party, 3-7 enemies), 6 Back.
extern "C" void ff8_bm_tap(int kind, int a, int) {
    Steer s;
    s.goal = (Goal)kind; s.a = a;
    g = s;
}

// The menu for the panels' snapshot (companion_ff8.cpp): "bm":{...}, in battle only.
std::string ff8_bm_json() {
    struct game_mode *m = getmode_cached();
    if (!m || m->driver_mode != MODE_BATTLE) return "";
    int slot;
    const bool open = menu_open(&slot);
    const int st = rd<uint8_t>(k_state);
    std::string j = "\"bm\":{";
    char b[256];
    unsigned ready = 0;   // the Limit is ready (holding Right on Attack shows it)
    for (int i = 0; i < 3; i++) if (rd<uint8_t>(k_rec + k_rec_stride * i + 0x1E + 3) & 4) ready |= 1u << i;
    snprintf(b, sizeof b, "\"who\":%d,\"ready\":%u", open ? slot : -1, ready);
    j += b;
    const uint32_t handler = rd<uint32_t>(k_list);
    if (handler != g_list_seen) {   // which list is which (for the lists the menu does not draw yet)
        std::fprintf(stderr, "[bm] list window 0x%X (state %d, command row %u)\n", handler, st, rd<uint8_t>(k_cmd_cur));
        g_list_seen = handler;
    }
    if (!open) return j + "},";
    const uint32_t rec = k_rec + k_rec_stride * (uint32_t)slot;
    uint16_t tcur = 0, tcan = 0;
    const char *view = "wait";
    if (st == 7) view = "cmd";
    else if (st == 0x16 && targeting(&tcur, &tcan)) view = "tgt";
    else if (st == 0x16 && list_open()) view = handler == k_magic_list ? "magic" : "list";
    snprintf(b, sizeof b, ",\"st\":%d,\"view\":\"%s\",\"cc\":%u,\"cmds\":[", st, view, rd<uint8_t>(k_cmd_cur));
    j += b;
    for (int i = 0; i < 4; i++) {
        const uint8_t id = rd<uint8_t>(rec + 0x1E + 4 * i);
        snprintf(b, sizeof b, "%s{\"id\":%u,\"n\":", i ? "," : "", id);
        j += b;
        esc_append(j, command_name(id));
        j += "}";
    }
    j += "]";
    const uint8_t lim = rd<uint8_t>(rec + 0x2E);
    snprintf(b, sizeof b, ",\"limit\":{\"id\":%u,\"n\":", lim);
    j += b;
    esc_append(j, command_name(lim));
    j += "}";
    if (handler > 0x400000) {   // (between lists the slot holds small numbers)
        snprintf(b, sizeof b, ",\"list\":{\"cur\":%u,\"last\":%u,\"items\":[", rd<uint8_t>(k_list + 0x1C), rd<uint8_t>(k_list + 0x20));
        j += b;
        if (handler == k_magic_list) {          // the spells the character holds, in their places
            bool first = true;
            for (int i = 0; i < 32; i++) {
                const uint8_t id = rd<uint8_t>(rec + 0x82 + 5 * i), n = rd<uint8_t>(rec + 0x82 + 5 * i + 1);
                if (!id) continue;
                snprintf(b, sizeof b, "%s{\"n\":", first ? "" : ",");
                j += b;
                esc_append(j, magic_name(id));
                snprintf(b, sizeof b, ",\"c\":%u,\"e\":%u}", n, magic_element(id));
                j += b;
                first = false;
            }
        }
        j += "]}";
    }
    if (view[0] == 't') {
        snprintf(b, sizeof b, ",\"tgt\":{\"cur\":%u,\"can\":%u}", tcur, tcan);
        j += b;
    }
    if (g.goal != G_NONE) j += ",\"busy\":1";
    return j + "},";
}

// Once per frame on the game thread (companion.cpp): one step toward the tapped goal.
extern "C" void ff8_bm_tick() {
    peek_frame();
    {   // testing: the menu's state as it changes
        static uint64_t last = ~0ull;
        static unsigned frame;
        frame++;
        struct game_mode *gm = getmode_cached();
        if (gm && gm->driver_mode == MODE_BATTLE) {
            const uint64_t now = (uint64_t)rd<uint16_t>(k_open) | (uint64_t)rd<uint16_t>(0x1D76848) << 16 |
                                 (uint64_t)rd<uint8_t>(k_slot) << 32 | (uint64_t)rd<uint8_t>(0x1D76845) << 40 |
                                 (uint64_t)rd<uint8_t>(k_state) << 48 | (uint64_t)rd<uint8_t>(0x1D76853) << 56;
            if (now != last) {
                std::fprintf(stderr, "[bm] f%u open %04x list %04x who %u last %02x st %u next %u\n", frame, (unsigned)(now & 0xFFFF),
                             (unsigned)(now >> 16 & 0xFFFF), (unsigned)(now >> 32 & 0xFF), (unsigned)(now >> 40 & 0xFF),
                             (unsigned)(now >> 48 & 0xFF), (unsigned)(now >> 56));
                last = now;
            }
        }
    }
    Steer &s = g;
    if (s.goal == G_NONE) return;
    if (s.phase == 1) {                       // holding a button
        if (--s.timer > 0) return;
        ff7_platform_pad_inject(0);
        if (s.final_press) { s.goal = G_NONE; return; }
        s.phase = 2; s.timer = k_gap;
        return;
    }
    if (s.phase == 2 && --s.timer > 0) return;
    s.phase = 0;
    struct game_mode *m = getmode_cached();
    if (!m || m->driver_mode != MODE_BATTLE || ++s.steps > k_max_steps + 20) { ff7_platform_pad_inject(0); s.goal = G_NONE; return; }
    if (s.goal == G_BACK) { press(PAD_CANCEL, true); return; }
    int slot;
    if (!menu_open(&slot)) { ff7_platform_pad_inject(0); s.goal = G_NONE; return; }
    const int st = rd<uint8_t>(k_state);
    switch (s.goal) {
    case G_CMD: case G_LIMIT: {
        if (st != 7) { ff7_platform_pad_inject(0); s.goal = G_NONE; return; }
        const int want = s.goal == G_LIMIT ? 0 : s.a;
        const int row = rd<uint8_t>(k_cmd_cur);
        if (s.held == 0) {
            if (row < want) { press(PAD_DOWN, false); return; }
            if (row > want) { press(PAD_UP, false); return; }
        }
        if (s.goal == G_LIMIT && s.held < 10) {   // Right held on Attack until the game shows the Limit ...
            ff7_platform_pad_inject(PAD_RIGHT);
            s.held++;
            return;
        }
        // ... then OK, Right still held. Not the last press: while the menu is still there with the cursor
        // here, the OK was dropped (an attack playing) and goes again.
        if (++s.oks > k_max_oks) { s.goal = G_NONE; return; }
        press(s.goal == G_LIMIT ? (unsigned short)(PAD_RIGHT | PAD_OK) : PAD_OK, false);
        s.held = 0;
        return;
    }
    case G_LIST: {
        if (st != 0x16 || !list_open()) { s.goal = G_NONE; return; }
        const int cur = rd<uint8_t>(k_list + 0x1C), last = rd<uint8_t>(k_list + 0x20);
        if (s.a > last) { s.goal = G_NONE; return; }
        if (cur / 4 < s.a / 4) { press(PAD_RIGHT, false); return; }
        if (cur / 4 > s.a / 4) { press(PAD_LEFT, false); return; }
        if (cur < s.a) { press(PAD_DOWN, false); return; }
        if (cur > s.a) { press(PAD_UP, false); return; }
        if (++s.oks > k_max_oks) { s.goal = G_NONE; return; }
        press(PAD_OK, false);     // again while the list stays (a dropped press)
        return;
    }
    case G_TARGET: {
        // The hand moves by where the actors stand, and the game ignores presses while an attack
        // plays. So every step is measured: a direction that changes nothing twice is given up for
        // the next one (Down, Up, Right, Left).
        uint16_t cur, can;
        if (st != 0x16 || !targeting(&cur, &can)) { s.goal = G_NONE; return; }
        if (cur & (1u << s.a)) {  // again while still choosing (a dropped press)
            if (++s.oks > k_max_oks) { s.goal = G_NONE; return; }
            press(PAD_OK, false);
            return;
        }
        static const unsigned short dirs[] = { PAD_DOWN, PAD_UP, PAD_RIGHT, PAD_LEFT };
        if (cur == s.last) {
            if (++s.same > 1) { s.same = 0; if (++s.dir > 3) { s.goal = G_NONE; return; } }
        } else s.same = 0;
        s.last = cur;
        press(dirs[s.dir], false);
        return;
    }
    default:
        s.goal = G_NONE;
    }
}
