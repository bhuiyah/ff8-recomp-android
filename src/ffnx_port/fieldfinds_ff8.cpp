// fieldfinds_ff8.cpp - what there is to find in the field the party is in, for the bottom screen's
// Map tab (as FF9Recomp 1.0.49's hidden finds): things that would give something if the player
// used them now, card players, and whatever else answers when it is talked to or looked at.
//
// Nothing is listed per field: the field's own scripts are asked. Each entity on the field names
// the first of its scripts (+0x178); the scripts are in memory as the game runs them, so a mod's
// fields work too. For each entity the part that runs when the player uses it (script 2: talk) is
// walked through with the save's real variables: every way it can go is followed where the answer
// is not known (a question, a random number, the field's own temporary variables), and what it
// reaches is what using it can do. "Taken" is a bit the script itself tests first, so a find goes
// from the map the moment it is taken, and one that only comes later in the story is not shown.
//
//   others (people, objects, hidden things): position +0x190, talk off +0x24b (HIDE sets it too,
//     and UNUSE takes the entity out of the list altogether)
//   lines: SETLINE's two ends at +0x188, LINEON +0x194; used by a button press inside the line
//
// The addresses are read out of the game's own code (field_scripts_init, PSHM_B), each after
// checking its opcode, so a build that differs gives no marks rather than wrong ones.
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <map>
#include <string>
#include <utility>
#include <vector>
#include "common.h"
#include "globals.h"
#include "ff8.h"
#include "fieldfinds_ff8.h"

namespace {

template <class T> T rd(uint32_t va) { T v; memcpy(&v, (const void *)(uintptr_t)va, sizeof v); return v; }

struct Addr {
    bool ok = false;
    uint32_t vars = 0;                // variable 0 (PSHM_x n reads vars + n)
    uint32_t labels = 0, data = 0;    // pointers: u16 script positions by label, the scripts' words
    uint32_t line_count = 0, lines = 0;
};

bool imm(uint32_t va, const char *op, unsigned oplen, uint32_t &out) {
    if (memcmp((const void *)(uintptr_t)va, op, oplen) != 0) return false;
    out = rd<uint32_t>(va + oplen);
    return true;
}

const Addr &addr() {
    static Addr a;
    static bool tried = false;
    if (tried) return a;
    tried = true;
    const uint32_t init = (uint32_t)(uintptr_t)ff8_externals.field_scripts_init;
    if (init && common_externals.execute_opcode_table) {
        const uint32_t pshm_b = common_externals.execute_opcode_table[0x0A];
        a.ok = imm(pshm_b + 0x1B, "\x8A\x81", 2, a.vars)           // mov al, [ecx + vars]
            && imm(init + 0x2F9, "\x89\x0D", 2, a.labels)          // mov [labels], ecx
            && imm(init + 0x302, "\x89\x15", 2, a.data)            // mov [data], edx
            && imm(init + 0x320, "\xA0", 1, a.line_count)          // mov al, [line count]
            && imm(init + 0x3F8, "\x89\x35", 2, a.lines);          // mov [lines], esi
    }
    std::fprintf(stderr, "[finds] %s\n", a.ok ? "field scripts found" : "this build of the game is not known: no finds on the map");
    return a;
}

enum : unsigned { GIVES = 1, CARDS = 2, TALKS = 4, KEY = 8, LEAVES = 16, TOO_LONG = 32, STORY = 64 };
// FF8's story progress: field variable 256 (u16), raised as the story goes on (FF7Recomp 2.0.65 marks the
// same on FF7's map: "where the story goes on", from its Game Moment).
constexpr int k_story_var = 256;

// The field's scripts as the game has them.
struct Scripts {
    uint32_t vars, labels, data, n;
    bool open(const Addr &a) {
        vars = a.vars; labels = rd<uint32_t>(a.labels); data = rd<uint32_t>(a.data);
        if (!labels || data <= labels || data - labels > 0x8000) return false;
        n = (data - labels) / 2;
        return true;
    }
    // script `label`: its first word and how many (to the next one's start)
    bool at(uint32_t label, uint32_t &first, int &count) const {
        if (label + 1 >= n) return false;
        const uint32_t s = rd<uint16_t>(labels + 2 * label) & 0x7FFF, e = rd<uint16_t>(labels + 2 * label + 2) & 0x7FFF;
        if (e <= s) return false;
        first = data + 4 * s; count = (int)(e - s);
        return true;
    }
};

struct Val { bool known = false; int32_t v = 0; };

struct Path {
    uint32_t label = 0;
    int pc = 0;
    std::vector<Val> st;
    std::vector<std::pair<int, Val>> set;         // variables this path has written
    std::vector<std::pair<uint32_t, int>> ret;    // the scripts that asked for this one (REQ)
};

Val cal(int op, const Val &a, const Val &b) {
    if (op == 12 && ((a.known && !a.v) || (b.known && !b.v))) return { true, 0 };
    if (!a.known || !b.known) return {};
    const int64_t x = a.v, y = b.v;
    switch (op) {
        case 0: return { true, (int32_t)(x + y) };
        case 1: return { true, (int32_t)(x - y) };
        case 2: return { true, (int32_t)(x * y) };
        case 3: return { true, (int32_t)(y ? x / y : 0) };
        case 4: return { true, (int32_t)(y ? x % y : 0) };
        case 6: return { true, x == y };
        case 7: return { true, x > y };
        case 8: return { true, x >= y };
        case 9: return { true, x < y };
        case 10: return { true, x <= y };
        case 11: return { true, x != y };
        case 12: return { true, a.v & b.v };
        case 13: return { true, a.v | b.v };
        case 14: return { true, a.v ^ b.v };
        case 16: return { true, a.v >> (b.v & 31) };
        case 17: return { true, (int32_t)((uint32_t)a.v << (b.v & 31)) };
    }
    return {};
}

// What running script `label` can do now. follow: go into the scripts it asks other entities to
// run; a line does not (its requests are the story's scenes).
unsigned reach(const Scripts &sc, uint32_t label, bool follow) {
    unsigned out = 0;
    int budget = 4000;
    std::map<std::pair<uint32_t, int>, int> seen;
    std::vector<Path> todo;
    { Path p; p.label = label; todo.push_back(std::move(p)); }
    while (!todo.empty()) {
        Path p = std::move(todo.back()); todo.pop_back();
        uint32_t first = 0; int count = 0;
        if (!sc.at(p.label, first, count)) continue;
        auto leave = [&]() -> bool {   // back to the script that asked; false: the path ends
            if (p.ret.empty()) return false;
            p.label = p.ret.back().first; p.pc = p.ret.back().second; p.ret.pop_back();
            p.st.clear();
            return sc.at(p.label, first, count);
        };
        auto pop = [&]() -> Val { if (p.st.empty()) return {}; Val v = p.st.back(); p.st.pop_back(); return v; };
        for (;;) {
            if (p.pc < 0 || p.pc >= count) { if (!leave()) break; continue; }
            if (--budget < 0) return out | TOO_LONG;
            const uint32_t w = rd<uint32_t>(first + 4 * p.pc);
            const unsigned op = (w >> 24) ? (w >> 24) : (w & 0xFFFF);
            const int par = (int32_t)(w << 8) >> 8;
            switch (op) {
                case 0x06: case 0x1C: if (!leave()) goto ended; continue;      // RET, HALT
                case 0x07: p.st.push_back({ true, par }); break;               // PSHN_L
                case 0x08: case 0x13: p.st.push_back({}); break;               // PSHI_L (an answer), PSHAC
                case 0x09: pop(); break;                                       // POPI_L
                case 0x0A: case 0x0C: case 0x0E: case 0x10: case 0x11: case 0x12: {   // PSHM_B/W/L, PSHSM_B/W/L
                    Val v;
                    bool own = false;
                    for (const auto &s : p.set) if (s.first == par) { v = s.second; own = true; }
                    if (!own && par >= 0 && par < 1024) {   // 1024 on: the field's own, they change as it is played
                        const uint32_t at = sc.vars + par;
                        v.known = true;
                        v.v = op == 0x0A ? rd<uint8_t>(at) : op == 0x0C ? rd<uint16_t>(at) : op == 0x10 ? rd<int8_t>(at)
                            : op == 0x11 ? rd<int16_t>(at) : rd<int32_t>(at);
                    }
                    p.st.push_back(v);
                    break;
                }
                case 0x0B: case 0x0D: case 0x0F: {                             // POPM_B/W/L
                    const Val v = pop();
                    if (par == k_story_var && v.known && v.v != rd<uint16_t>(sc.vars + k_story_var)) out |= STORY;   // moves the story on
                    bool had = false;
                    for (auto &s : p.set) if (s.first == par) { s.second = v; had = true; }
                    if (!had) p.set.push_back({ par, v });
                    break;
                }
                case 0x01:                                                     // CAL
                    if (par == 5 || par == 15) { if (!p.st.empty()) { Val &t = p.st.back(); t.v = par == 5 ? -t.v : ~t.v; } }
                    else { const Val b = pop(), a = pop(); p.st.push_back(cal(par, a, b)); }
                    break;
                case 0x02:                                                     // JMP
                    if (par == 0 || (par < 0 && ++seen[{ p.label, p.pc }] > 3)) goto ended;
                    p.pc += par;
                    continue;
                case 0x03: {                                                   // JPF: jump when false
                    const Val v = pop();
                    if (!v.known) {
                        const int c = ++seen[{ p.label, p.pc }];
                        if (c <= 3) { Path q = p; q.pc += par; todo.push_back(std::move(q)); }
                        else if (c > 7) goto ended;
                    } else if (!v.v) { if (par == 0) goto ended; p.pc += par; continue; }
                    break;
                }
                case 0x14: case 0x15: case 0x16: {                             // REQ, REQSW, REQEW
                    const Val l = p.st.empty() ? Val{} : p.st.back();
                    p.st.clear();
                    uint32_t f2; int c2;
                    if (follow && l.known && l.v >= 0 && p.ret.size() < 3 && sc.at((uint32_t)l.v, f2, c2)) {
                        p.ret.push_back({ p.label, p.pc + 1 });
                        p.label = (uint32_t)l.v; p.pc = 0; first = f2; count = c2;
                        continue;
                    }
                    break;
                }
                case 0x69: goto ended;                                         // BATTLE: what comes after it is not a find
                default:
                    if (op == 0x125 || op == 0x136 || op == 0x161) out |= GIVES;                 // ADDITEM, GETCARD, ADDMAGIC
                    else if (op == 0x151) { if (!p.st.empty() && p.st.back().known && p.st.back().v > 0) out |= GIVES; }   // ADDGIL
                    else if (op == 0x13A) out |= CARDS;                                          // CARDGAME
                    else if (op == 0x46 || op == 0x47 || op == 0x4A || op == 0x64 || op == 0x65 || op == 0x6F || op == 0x116 || op == 0x11E)
                        out |= TALKS;                                                            // MES.., ASK.., MENUSHOP
                    else if (op == 0x6D || op == 0x6E || op == 0x14C || op == 0x14D) out |= KEY; // KEYSCAN, KEYON
                    else if (op == 0x29 || op == 0x2A || op == 0x38 || op == 0x5C || op == 0x10D) out |= LEAVES;   // MAPJUMP..
                    p.st.clear();
            }
            p.pc++;
        }
    ended:;
    }
    return out;
}

}  // namespace

// The marks now, at field positions (game thread). What the scripts can do is worked out twice a
// second, where things stand every time.
void ff8_field_finds(int field, std::vector<FieldFind> &out) {
    out.clear();
    const Addr &a = addr();
    if (!a.ok) return;
    Scripts sc;
    if (!sc.open(a)) return;

    static std::map<uint32_t, unsigned> can;   // script label -> what it can do
    static std::map<uint32_t, bool> scn;       // script label -> it moves the story on (following its requests)
    static int can_field = -1, logged = -1;
    static std::chrono::steady_clock::time_point can_at;
    const auto now = std::chrono::steady_clock::now();
    // The field's number changes before its scripts are in: until they are, what is in memory is
    // the last field's. Nothing is marked until the scripts differ (or a while has passed: the
    // same field entered again, or two with the same ones).
    static uint32_t settled = 0;
    static int settled_field = -1;
    static std::chrono::steady_clock::time_point entered;
    static int entering = -1;
    if (field != settled_field) {
        if (field != entering) { entering = field; entered = now; }
        uint32_t h = 2166136261u ^ sc.n;
        for (uint32_t i = 0; i < sc.n; i++) h = (h ^ rd<uint16_t>(sc.labels + 2 * i)) * 16777619u;
        if (h == settled && now - entered < std::chrono::seconds(3)) return;
        settled = h; settled_field = field; entering = -1;
        can_field = -1;
    }
    const bool fresh = field != can_field || now - can_at > std::chrono::milliseconds(500);
    if (fresh) { can.clear(); scn.clear(); can_field = field; can_at = now; }
    auto what = [&](uint32_t label, bool follow) {
        auto it = can.find(label);
        if (it != can.end()) return it->second;
        return can[label] = reach(sc, label, follow);
    };
    // the story: also through the scripts a line asks others to run (its scene), only that flag
    auto story = [&](uint32_t label) {
        auto it = scn.find(label);
        if (it != scn.end()) return it->second;
        return scn[label] = (reach(sc, label, true) & STORY) != 0;
    };

    const unsigned n = ff8_externals.field_state_other_count ? *ff8_externals.field_state_other_count : 0;
    const uint32_t others = ff8_externals.field_state_others ? (uint32_t)(uintptr_t)(*ff8_externals.field_state_others).get() : 0;
    for (unsigned i = 0; others && i < n && n < 64; i++) {
        const uint32_t e = others + i * (uint32_t)sizeof(ff8_field_state_other);
        if (rd<uint8_t>(e + 0x255) < 254 || rd<uint8_t>(e + 0x24b) != 0) continue;   // one of the party, or not to be talked to
        const int x = rd<int32_t>(e + 0x190) >> 12, y = rd<int32_t>(e + 0x194) >> 12;
        if (x == 0 && y == 0) continue;                                             // not placed
        const unsigned c = what(rd<uint16_t>(e + 0x178) + 2u, true);
        const int kind = (c & GIVES) ? FIND_GIVES : (c & CARDS) ? FIND_CARDS : (c & TALKS) ? FIND_TALKS : 0;
        if (kind) out.push_back({ kind, x, y, rd<int32_t>(e + 0x198) >> 12, (int)rd<uint16_t>(e + (uint32_t)offsetof(ff8_field_state_other, current_triangle_id)) });
    }
    const unsigned nl = rd<uint8_t>(a.line_count);
    const uint32_t lines = rd<uint32_t>(a.lines);
    for (unsigned i = 0; lines && i < nl && nl < 64; i++) {
        const uint32_t e = lines + i * 0x1A0;
        if (!rd<uint8_t>(e + 0x194)) continue;
        const uint32_t first = rd<uint16_t>(e + 0x178), end = rd<uint16_t>(e + 0x17A);
        int kind = 0;
        for (uint32_t s = first + 2; s < first + 8 && s < end; s++) {   // talk, push, across, touch...
            const unsigned c = what(s, false) | (story(s) ? STORY : 0);
            if (c & STORY) { kind = FIND_STORY; break; }   // walked over, the story goes on (also when it then leaves)
            if (c & LEAVES) continue;
            if (c & GIVES) { kind = FIND_GIVES; break; }
            if ((c & TALKS) && (s == first + 2 || (c & KEY))) kind = FIND_TALKS;   // the rest are scenes walked into
        }
        if (kind) out.push_back({ kind, (rd<int16_t>(e + 0x188) + rd<int16_t>(e + 0x18E)) / 2, (rd<int16_t>(e + 0x18A) + rd<int16_t>(e + 0x190)) / 2,
                                  (rd<int16_t>(e + 0x18C) + rd<int16_t>(e + 0x192)) / 2 });
    }
    if (fresh && logged != field) {
        logged = field;
        int c[5] = {};
        for (const auto &f : out) c[f.kind <= 4 ? f.kind : 0]++;
        const auto us = std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - now).count();
        std::fprintf(stderr, "[finds] field %d: %u others, %u lines: %d finds, %d card players, %d others that answer, %d story scenes (%lld us)\n",
                     field, n, nl, c[FIND_GIVES], c[FIND_CARDS], c[FIND_TALKS], c[FIND_STORY], (long long)us);
        for (const auto &f : out) std::fprintf(stderr, "[finds]   kind %d at (%d, %d)\n", f.kind, f.x, f.y);
    }
}

// A draw point with nothing left in it: two bits each in the save's field part (+0x74), 2 and 3 empty.
bool ff8_draw_point_empty(int id) {
    const Addr &a = addr();
    if (!a.ok || id < 1 || id > 256) return false;
    id--;
    return ((rd<uint8_t>(a.vars + 0x74 + id / 4) >> (2 * (id & 3))) & 3) >= 2;
}
