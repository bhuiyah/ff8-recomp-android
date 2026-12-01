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
//   0x1D768D0  the open list window: +0 its handler (0x4C8820 Magic, 0x4C8540 Item, 0x4C8250 GF),
//              +0x14 4 taking input (9: its choice is being targeted), +0x1C the cursor (absolute:
//              4 rows a page, Left/Right turn pages), +0x20 the last index, +0x21 pages. Magic lists
//              the record's spells in order; Item the battle's item list at 0x1D28E78 (32 x 5
//              bytes: item, count, flags 0x80 empty); GF the character's junctioned GFs in GF order.
//              Draw uses the same slot: +0 0xE choosing the spell (+8 cursor, +0xB count, +0x24 the
//              enemy's spells, 4 bytes each), then 0x17 Stock or Cast (+9 cursor, +0xC the spell).
//   0x1D76878 + 0x2C * [0x1D76A78]  the target window: +0xC u16 the targets the hand is on (bit
//              per slot: 0-2 party, 3-7 enemies), +0xE u16 the ones it can move to. It keeps its
//              values after a choice: choosing is when the game draws its hand over the battle
//              (companion_render.cpp ff8_hand_seen) or a list waits for its target.
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <string>
#include "common.h"
#include "globals.h"
#include "ff8.h"
#include "ff8/kernel.h"
#include "ff8/engine.h"
#include "ff8/save_data.h"

extern "C" void ff7_platform_pad_inject(unsigned short buttons);   // src/android

namespace {

constexpr uint32_t k_open = 0x1D76840, k_slot = 0x1D76844, k_state = 0x1D7685B, k_cmd_cur = 0x1D76843;
constexpr uint32_t k_rec = 0x1CFF000, k_rec_stride = 0x1D0;
constexpr uint32_t k_list = 0x1D768D0, k_magic_list = 0x4C8820, k_item_list = 0x4C8540, k_gf_list = 0x4C8250;
// Draw: the same slot holds a small number while its windows are up (0xE choosing the spell, 0x17 Stock or Cast)
constexpr uint32_t k_draw_choose = 0x0E, k_draw_stock = 0x17;
// the battle's item list (5 bytes each: item, count, flags 0x80 empty, ...)
constexpr uint32_t k_items = 0x1D28E78;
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
std::string item_name(unsigned id) {
    const ff8_kernel_vanilla_data *k = kernel();
    if (!k || id == 0 || id > 32) return "";
    return text(ktext(ff8_kernel_section::battle_item_text, k->battle_items[id].offset_item_name));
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
// `steering`: a target is being chosen already (the picker started on one), so the window decides: the
// hand the game draws over the party side is not the one recognised here (seen 2026-12-01: Attack ->
// a party member, the hand moved to the party and was no longer found).
bool targeting(uint16_t *cur, uint16_t *can, bool steering = false) {
    float hx, hy;
    // (a list waiting for its target says so itself: +0x14 is 9; a KO'd target's hand sits low, near the windows)
    const bool list_waits = rd<uint32_t>(k_list) > 0x400000 && rd<uint8_t>(k_list + 0x14) == 9;
    if (!steering && !list_waits && (ff8_hand_seen(&hx, &hy) > 4 || hy > 316.0f)) return false;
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

enum Goal { G_NONE, G_CMD, G_LIMIT, G_UNUSED3, G_LIST, G_TARGET, G_BACK, G_DRAW, G_STOCK };
struct Steer {
    Goal goal = G_NONE;
    int a = 0;
    int phase = 0, timer = 0, steps = 0;
    bool final_press = false;
    int dir = 0, same = 0, last = -1;   // targets: the direction being tried, presses that changed nothing
    int fails = 0;                      // targets: directions given up since the hand last reached a new place
    uint16_t seen[16] = {};             // targets: where the hand has been
    int nseen = 0;
    int held = 0;                       // the Limit: frames Right has been held
    int oks = 0;                        // OK presses so far (the game drops presses while an attack plays)
} g;

void press(unsigned short b, bool fin) { ff7_platform_pad_inject(b); g.phase = 1; g.timer = k_hold; g.final_press = fin; }

}  // namespace

// From CompanionView (any thread): kind 1 command (a: row), 2 Limit, 4 list entry (a: index),
// 5 target (a: slot, 0-2 party, 3-7 enemies), 6 Back, 7 Draw's spell (a: row), 8 Stock (0) or Cast (1).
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
    if (!open) return j + "},";
    const uint32_t rec = k_rec + k_rec_stride * (uint32_t)slot;
    uint16_t tcur = 0, tcan = 0;
    const char *view = "wait";
    if (st == 7) view = "cmd";
    else if (st == 0x16 && targeting(&tcur, &tcan)) view = "tgt";
    else if (st == 0x16 && list_open())
        view = handler == k_magic_list ? "magic" : handler == k_item_list ? "item" : handler == k_gf_list ? "gf" : "list";
    else if (st == 0x16 && handler == k_draw_choose) view = "draw";
    else if (st == 0x16 && handler == k_draw_stock) view = "stock";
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
    auto entry = [&](bool sep, const std::string &name, unsigned count, unsigned elem, bool grey) {
        snprintf(b, sizeof b, "%s{\"n\":", sep ? "," : "");
        j += b;
        esc_append(j, name);
        snprintf(b, sizeof b, ",\"c\":%u,\"e\":%u,\"g\":%d}", count, elem, grey ? 1 : 0);
        j += b;
    };
    const std::string v = view;
    if (v == "magic" || v == "item" || v == "gf") {
        snprintf(b, sizeof b, ",\"list\":{\"cur\":%u,\"last\":%u,\"items\":[", rd<uint8_t>(k_list + 0x1C), rd<uint8_t>(k_list + 0x20));
        j += b;
        if (v == "magic") {                     // the spells the character holds, in their places
            bool first = true;
            for (int i = 0; i < 32; i++) {
                const uint8_t id = rd<uint8_t>(rec + 0x82 + 5 * i), n = rd<uint8_t>(rec + 0x82 + 5 * i + 1);
                if (!id) continue;
                entry(!first, magic_name(id), n, magic_element(id), false);
                first = false;
            }
        } else if (v == "item") {               // the battle's item list: 32 places, empty ones blank
            for (int i = 0; i < 32; i++) {
                const uint32_t e = k_items + 5 * i;
                const uint8_t id = rd<uint8_t>(e), n = rd<uint8_t>(e + 1);
                const bool empty = !id || !n || (rd<uint8_t>(e + 2) & 0x80);
                entry(i > 0, empty ? "" : item_name(id), empty ? 0 : n, 0, empty);
            }
        } else if (const savemap_ff8 *sm = ff8_externals.savemap) {   // the GFs junctioned to the character
            const unsigned id = sm->party[slot];
            bool first = true;
            if (id < CHAR_NUM)
                for (int g8 = 0; g8 < G_FORCE_NUM; g8++) {
                    if (!(sm->chars[id].gfs & (1u << g8)) || !sm->gfs[g8].exists) continue;
                    entry(!first, text((const char *)sm->gfs[g8].name, 12), sm->gfs[g8].HPs, 0, sm->gfs[g8].HPs == 0);
                    first = false;
                }
        }
        j += "]}";
    } else if (v == "draw") {                   // what the enemy has to draw (4 bytes each, the spell first)
        const uint32_t list = rd<uint32_t>(k_list + 0x24);
        const unsigned n = rd<uint8_t>(k_list + 0xB);
        snprintf(b, sizeof b, ",\"list\":{\"cur\":%u,\"last\":%u,\"items\":[", rd<uint8_t>(k_list + 8), n ? n - 1 : 0);
        j += b;
        for (unsigned i = 0; i < n && i < 8 && list > 0x400000 && list < 0x3000000; i++) {
            const uint8_t id = rd<uint8_t>(list + 4 * i);
            entry(i > 0, magic_name(id), 0, magic_element(id), false);
        }
        j += "]}";
    } else if (v == "stock") {
        snprintf(b, sizeof b, ",\"list\":{\"cur\":%u,\"last\":1,\"items\":[]}", rd<uint8_t>(k_list + 9));
        j += b;
        const uint8_t spell = rd<uint8_t>(k_list + 0xC);
        j += ",\"spell\":";
        esc_append(j, magic_name(spell));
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
    case G_DRAW: case G_STOCK: {               // Draw's spell (cursor +8), then Stock or Cast (+9)
        const uint32_t want_state = s.goal == G_DRAW ? k_draw_choose : k_draw_stock;
        if (st != 0x16 || rd<uint32_t>(k_list) != want_state) { s.goal = G_NONE; return; }
        const int cur = rd<uint8_t>(k_list + (s.goal == G_DRAW ? 8 : 9));
        if (cur < s.a) { press(PAD_DOWN, false); return; }
        if (cur > s.a) { press(PAD_UP, false); return; }
        if (++s.oks > k_max_oks) { s.goal = G_NONE; return; }
        press(PAD_OK, false);     // again while the window stays (a dropped press)
        return;
    }
    case G_TARGET: {
        // The hand moves by where the actors stand (a back attack turns the sides around), and the
        // game ignores presses while an attack plays. So nothing is assumed and every step is
        // measured: a direction is kept while it takes the hand somewhere new, and given up for the
        // next one (Down, Up, Right, Left, round again) when it changes nothing twice or brings the
        // hand back where it has been (a list that wraps, or Right/Left bouncing between the sides).
        uint16_t cur, can;
        if (st != 0x16 || !targeting(&cur, &can, true)) {
            if (s.oks == 0) {
                float hx, hy;
                const int age = ff8_hand_seen(&hx, &hy);
                const uint32_t w = k_tgt_windows + k_tgt_stride * rd<uint8_t>(k_tgt_index);
                std::fprintf(stderr, "[bm] target %d: the target window closed after %d steps (state 0x%X, hand %d frames ago at %.0f,%.0f, window %u: %X %X %X, list %d)\n",
                             s.a, s.steps, st, age, hx, hy, rd<uint8_t>(k_tgt_index), rd<uint16_t>(w + 2), rd<uint16_t>(w + 0xC), rd<uint16_t>(w + 0xE), (int)list_open());
            }
            s.goal = G_NONE;
            return;
        }
        if (cur & (1u << s.a)) {  // again while still choosing (a dropped press)
            if (s.oks == 0) std::fprintf(stderr, "[bm] target %d reached after %d steps\n", s.a, s.steps);
            if (++s.oks > k_max_oks) { s.goal = G_NONE; return; }
            press(PAD_OK, false);
            return;
        }
        static const unsigned short dirs[] = { PAD_DOWN, PAD_UP, PAD_RIGHT, PAD_LEFT };
        bool been = false;
        for (int i = 0; i < s.nseen; i++) been |= s.seen[i] == cur;
        bool give_up = false;
        if (s.last < 0) ;                                    // the first press
        else if (cur == s.last) give_up = ++s.same > 1;      // nothing changed (twice: a press may be dropped)
        else if (been) give_up = true;                       // back where it has been
        else s.same = 0, s.fails = 0;                        // somewhere new: keep going
        if (!been && s.nseen < 16) s.seen[s.nseen++] = cur;
        if (give_up) {
            s.same = 0;
            s.dir = (s.dir + 1) & 3;
            if (++s.fails > 7) {                             // every direction, twice, found nothing new
                std::fprintf(stderr, "[bm] target %d not reached (the hand is on 0x%X)\n", s.a, cur);
                s.goal = G_NONE;
                return;
            }
        }
        s.last = cur;
        press(dirs[s.dir], false);
        return;
    }
    default:
        s.goal = G_NONE;
    }
}
