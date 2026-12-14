// worldmap_ff8.cpp - where the party is on FF8's world map, for the bottom screen's Map tab
// (CompanionView draws the map itself from the player's own wmx.obj / texl.obj: WorldMap8.java).
//
// The game keeps the party's position in its world-map module's globals. Its function at
// 0x54DAD0 (the followers' trail: a ring of 16 {x, height, z, angle} at 0x6B1C3148) reads it:
//   on foot:      x = [0x6B1BEE80], z = [0x6B1BEE84], height = [0x6B1BEE88], angle u16 [0x6B1BFE52]
//   in a vehicle ([0x6B1C5C48] != 0): entity [0xC76644] of a table at 0x6B1C26C0 (0x28 bytes
//                 each: s32 x, height, -z, ..., u16 angle at +0x16)
// x grows east, z south; the world spans x -131072..131072, z -98304..98304 (32 x 24 segments of
// 8192). The angle is 4096 to a turn, 0 north, clockwise. (Found on the Thor with the Remastered:
// memory dumps while walking, then the function above; the save's char_pos matched before the
// first step.) The addresses are read out of that function's own instructions, after checking
// its opcodes, so a different build of the game gives no map rather than a wrong one.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>

namespace {

struct Addr {
    bool ok = false;
    uint32_t veh, ent_index, table, table_angle, foot_angle, foot_x, foot_h, foot_z;
};

// imm32 of the instruction at va, whose first bytes must be `op`.
bool imm(uint32_t va, const char *op, unsigned oplen, uint32_t &out) {
    const uint8_t *p = (const uint8_t *)(uintptr_t)va;
    if (memcmp(p, op, oplen) != 0) return false;
    memcpy(&out, p + oplen, 4);
    return true;
}

const Addr &addr() {
    static Addr a;
    static bool tried = false;
    if (tried) return a;
    tried = true;
    a.ok = imm(0x54DAD6, "\x8B\x15", 2, a.veh)            // mov edx, [vehicle]
        && imm(0x54DAE3, "\xA1", 1, a.ent_index)          // mov eax, [entity index]
        && imm(0x54DAEE, "\x8B\xB0", 2, a.table)          // mov esi, [eax + table]
        && imm(0x54DB00, "\x66\x8B\x80", 3, a.table_angle) // mov ax, [eax + table + 0x16]
        && imm(0x54DB18, "\x66\xA1", 2, a.foot_angle)     // mov ax, [angle]
        && imm(0x54DB1E, "\x8B\x35", 2, a.foot_x)         // mov esi, [x]
        && imm(0x54DB24, "\x8B\x0D", 2, a.foot_h)         // mov ecx, [height]
        && imm(0x54DB2A, "\x8B\x3D", 2, a.foot_z);        // mov edi, [z]
    std::fprintf(stderr, "[worldmap] %s\n", a.ok ? "position found" : "this build of the game is not known: no position");
    return a;
}

template <class T> T rd(uint32_t va) { T v; memcpy(&v, (const void *)(uintptr_t)va, sizeof v); return v; }

}  // namespace

// The snapshot's world map part (game thread): "wmap":{"p":[x, z, deg]}, with a trailing comma,
// in WorldMap8's units (x 0..262144 east, z 0..196608 south); "" off the world map.
std::string ff8_worldmap_live(bool on_world) {
    if (!on_world) return "";
    const Addr &a = addr();
    if (!a.ok) return "";
    int32_t x, z;
    unsigned angle;
    if (rd<int32_t>(a.veh) != 0) {
        const uint32_t e = rd<uint32_t>(a.ent_index);
        if (e > 64) return "";
        const uint32_t base = a.table + e * 0x28;
        x = rd<int32_t>(base);
        z = -rd<int32_t>(base + 8);
        angle = rd<uint16_t>(a.table_angle + e * 0x28);
    } else {
        x = rd<int32_t>(a.foot_x);
        z = rd<int32_t>(a.foot_z);
        angle = rd<uint16_t>(a.foot_angle);
    }
    const int W = 32 * 8192, H = 24 * 8192;
    int mx = ((x + W / 2) % W + W) % W, mz = ((z + H / 2) % H + H) % H;   // the world wraps round
    char b[96];
    snprintf(b, sizeof b, "\"wmap\":{\"p\":[%d,%d,%u]},", mx, mz, (angle & 4095) * 360 / 4096);
    return b;
}
