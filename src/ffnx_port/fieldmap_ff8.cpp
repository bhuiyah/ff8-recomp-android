// fieldmap_ff8.cpp - FF8's live area map for the bottom screen (CompanionView's Map tab), as
// PSXRecomp's RE2 map: generated from the game's own field files each time the party enters a
// field, nothing per field and no game data shipped.
//
// When the field id changes (the game thread notices it in the companion snapshot), a worker
// thread reads that field out of the player's own field archive (2013: Data/lang-en/field.fs;
// Remastered: data\field.fs in main.zzz, LZ4) and turns it into shapes in world units:
//   .id   walkmesh: u32 count, then triangles of 3 x {s16 x, y, z, pad}, then 3 x s16 neighbours
//         per triangle (0xFFFF: a wall). x, y are the ground plane, z the height.
//   .inf  676 bytes: 12 gateways of 32 bytes at 100 (exit line 2 x {s16 x, y, z}, destination
//         {x, y, z}, u16 field id, 0x7FFF unused).
//   .ca   the camera: axis vectors x, y, z (s16, 4096 = 1). The map is turned so that "up" is
//         away from the camera, as the screen shows the field.
//   .jsm  the field's scripts: line entities with SAVEENABLE / MENUSAVE are save points (their
//         SETLINE midpoint), other entities with DRAWPOINT are draw points (live positions).
//         A destination's own SETPLACE names an exit ("B-Garden - Library", areames.dc1).
// Geometry is fetched by the view only when its revision changes (ff8_fieldmap_geometry, JNI);
// the player's position and the draw points come with every snapshot (ff8_fieldmap_live).
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include <lz4.h>
#include "common.h"
#include "globals.h"
#include "cfg.h"
#include "ff8.h"
#include "ff8/zzz_archive.h"
#include "ff8/save_data.h"
#include "fieldfinds_ff8.h"

extern Zzz g_FF8ZzzArchiveMain;
std::string ff8_area_name(unsigned id);   // companion_ff8.cpp: areames.dc1, as the save list names places

namespace {

// ---- the field archive (field.fl names, .fi {size, offset, compression}, .fs data) ----------

struct Entry { uint32_t size = 0, off = 0, comp = 0; };
using Index = std::map<std::string, Entry>;   // lower-case path -> entry

std::vector<uint8_t> lzs(const uint8_t *src, size_t n, size_t out_len) {
    std::vector<uint8_t> out; out.reserve(out_len);
    uint8_t win[4096] = {}; unsigned wp = 0xFEE; size_t i = 0;
    while (i < n && out.size() < out_len) {
        const unsigned flags = src[i++];
        for (int b = 0; b < 8 && i < n && out.size() < out_len; b++) {
            if (flags & (1u << b)) { const uint8_t c = src[i++]; out.push_back(c); win[wp] = c; wp = (wp + 1) & 0xFFF; }
            else {
                if (i + 1 >= n) return out;
                const unsigned off = src[i] | ((src[i + 1] & 0xF0) << 4), len = (src[i + 1] & 0x0F) + 3;
                i += 2;
                for (unsigned k = 0; k < len && out.size() < out_len; k++) {
                    const uint8_t c = win[(off + k) & 0xFFF]; out.push_back(c); win[wp] = c; wp = (wp + 1) & 0xFFF;
                }
            }
        }
    }
    return out;
}

Index parse_index(const std::vector<uint8_t> &fl, const std::vector<uint8_t> &fi) {
    Index ix;
    size_t line = 0, at = 0;
    while (at < fl.size()) {
        size_t e = at;
        while (e < fl.size() && fl[e] != '\n') e++;
        std::string l(fl.begin() + at, fl.begin() + e);
        while (!l.empty() && (l.back() == '\r' || l.back() == ' ' || l.back() == 0)) l.pop_back();
        for (char &c : l) c = (char)std::tolower((unsigned char)c);
        if (!l.empty() && 12 * line + 12 <= fi.size()) {
            Entry en;
            memcpy(&en.size, &fi[12 * line], 4); memcpy(&en.off, &fi[12 * line + 4], 4); memcpy(&en.comp, &fi[12 * line + 8], 4);
            ix[l] = en;
            line++;
        }
        at = e + 1;
    }
    return ix;
}

// The entry whose path ends in suffix ("\bghall_1.id").
const Entry *find(const Index &ix, const std::string &suffix) {
    for (const auto &kv : ix)
        if (kv.first.size() >= suffix.size() && kv.first.compare(kv.first.size() - suffix.size(), suffix.size(), suffix) == 0)
            return &kv.second;
    return nullptr;
}

// An entry's data (its first `need` bytes at least, all of it when need is 0). raw(off, n) reads
// the archive's .fs.
template <class Raw>
std::vector<uint8_t> unpack(const Entry &e, Raw raw, size_t need = 0) {
    const size_t want = need && need < e.size ? need : e.size;
    if (e.comp == 0) return raw(e.off, want);
    std::vector<uint8_t> hdr = raw(e.off, 4);
    if (hdr.size() < 4) return {};
    uint32_t clen; memcpy(&clen, hdr.data(), 4);
    if (clen > (64u << 20)) return {};
    std::vector<uint8_t> c = raw((uint64_t)e.off + 4, clen);
    if (c.size() < clen) return {};
    if (e.comp == 1) return lzs(c.data(), c.size(), want);
    if (e.comp == 2 && clen > 8) {   // the Remastered's LZ4: 8 more header bytes, then a raw block
        std::vector<uint8_t> out(want + 16);
        const int got = LZ4_decompress_safe_partial((const char *)c.data() + 8, (char *)out.data(), (int)clen - 8, (int)want, (int)out.size());
        if (got < (int)want) return {};
        out.resize(want);
        return out;
    }
    return {};
}

struct Archive {
    std::FILE *f = nullptr;
    uint64_t base = 0;   // where field.fs starts in that file (main.zzz)
    Index top;
    std::vector<std::string> maplist;
    bool tried = false;

    std::vector<uint8_t> raw(uint64_t off, size_t n) {
        std::vector<uint8_t> out(n);
        if (!f || fseeko(f, (off_t)(base + off), SEEK_SET) != 0) return {};
        out.resize(std::fread(out.data(), 1, n, f));
        return out;
    }

    static bool zzz_file(const char *name, std::vector<uint8_t> &out, uint64_t *pos = nullptr) {
        Zzz::File *zf = g_FF8ZzzArchiveMain.openFile(name);
        if (!zf) return false;
        if (pos) *pos = zf->absolutePos();
        else { out.resize(zf->size()); if (!out.empty() && zf->read(out.data(), (unsigned)out.size()) != (int)out.size()) out.clear(); }
        Zzz::closeFile(zf);
        return true;
    }

    static bool lang_file(const char *name, std::vector<uint8_t> &out) {
        char path[1024]; snprintf(path, sizeof path, "%s/Data/lang-en/%s", basedir, name);
        std::FILE *g = (std::fopen)(path, "rb");
        if (!g) return false;
        std::fseek(g, 0, SEEK_END); long n = std::ftell(g); std::fseek(g, 0, SEEK_SET);
        out.resize(n > 0 ? (size_t)n : 0);
        if (std::fread(out.data(), 1, out.size(), g) != out.size()) out.clear();
        std::fclose(g);
        return !out.empty();
    }

    bool open() {
        if (tried) return f != nullptr;
        tried = true;
        std::vector<uint8_t> fl, fi;
        if (ff8_remastered_edition) {
            std::vector<uint8_t> none;
            if (!zzz_file("data\\field.fl", fl) || !zzz_file("data\\field.fi", fi) || !zzz_file("data\\field.fs", none, &base)) return false;
            f = (std::fopen)(g_FF8ZzzArchiveMain.fileName(), "rb");
        } else {
            if (!lang_file("field.fl", fl) || !lang_file("field.fi", fi)) return false;
            char path[1024]; snprintf(path, sizeof path, "%s/Data/lang-en/field.fs", basedir);
            f = (std::fopen)(path, "rb");
        }
        if (!f) return false;
        top = parse_index(fl, fi);
        // the field names by id: mapdata.fs's maplist
        Index sub;
        std::vector<uint8_t> sfs;
        if (sub_archive("\\field\\mapdata", sub, sfs)) {
            const Entry *ml = find(sub, "\\maplist");
            if (ml) {
                std::vector<uint8_t> t = unpack(*ml, [&](uint64_t o, size_t n) { return slice(sfs, o, n); });
                std::string cur;
                for (uint8_t c : t) {
                    if (c == '\n') { maplist.push_back(cur); cur.clear(); }
                    else if (c != '\r') cur += (char)std::tolower(c);
                }
                if (!cur.empty()) maplist.push_back(cur);
            }
        }
        std::fprintf(stderr, "[fieldmap] field archive: %zu entries, %zu fields\n", top.size(), maplist.size());
        return true;
    }

    static std::vector<uint8_t> slice(const std::vector<uint8_t> &v, uint64_t o, size_t n) {
        if (o >= v.size()) return {};
        return std::vector<uint8_t>(v.begin() + o, v.begin() + std::min<uint64_t>(v.size(), o + n));
    }

    // A field's own archive (mapdata\bg\bghall_1.fs/.fi/.fl): its index, and its .fs unpacked
    // far enough to hold every entry wanted (the small ones come first; .mim and chara.one last).
    bool sub_archive(const std::string &path_end, Index &ix, std::vector<uint8_t> &fs, const char *const *wanted = nullptr) {
        const Entry *efs = find(top, path_end + ".fs"), *efi = find(top, path_end + ".fi"), *efl = find(top, path_end + ".fl");
        if (!efs || !efi || !efl) return false;
        auto rd = [&](uint64_t o, size_t n) { return raw(o, n); };
        ix = parse_index(unpack(*efl, rd), unpack(*efi, rd));
        size_t need = 0;
        if (wanted) {
            for (const char *const *w = wanted; *w; w++) {
                const Entry *e = find(ix, *w);
                if (e) need = std::max<size_t>(need, (size_t)e->off + e->size + (e->comp ? 4 : 0));
            }
            if (!need) return false;
        }
        fs = unpack(*efs, rd, need);
        return !fs.empty();
    }
};

// ---- jsm ----------------------------------------------------------------------------------

struct Jsm {
    unsigned doors = 0, lines = 0, bgs = 0, others = 0;
    std::vector<std::vector<uint32_t>> ent;   // each entity's script words, in order (lines, doors, backgrounds, others)
    bool parse(const std::vector<uint8_t> &j) {
        if (j.size() < 8) return false;
        doors = j[0]; lines = j[1]; bgs = j[2]; others = j[3];
        uint16_t s1, sd; memcpy(&s1, &j[4], 2); memcpy(&sd, &j[6], 2);
        if (s1 < 8 || sd < s1 || sd > j.size()) return false;
        const unsigned ne = (s1 - 8) / 2, ns = (sd - s1) / 2;
        auto script = [&](unsigned k) -> size_t {
            if (k >= ns) return j.size();
            uint16_t v; memcpy(&v, &j[s1 + 2 * k], 2);
            return std::min<size_t>(j.size(), sd + (size_t)(v & 0x7FFF) * 4);
        };
        for (unsigned i = 0; i < ne; i++) {
            uint16_t e; memcpy(&e, &j[8 + 2 * i], 2);
            const unsigned cnt = e & 0x7F, lab = e >> 7;
            const size_t a = script(lab), b = script(lab + cnt + 1);
            std::vector<uint32_t> w;
            for (size_t o = a; o + 4 <= b; o += 4) { uint32_t v; memcpy(&v, &j[o], 4); w.push_back(v); }
            ent.push_back(std::move(w));
        }
        return true;
    }
    // opcode of a script word: short opcodes carry a 24-bit parameter in the low bits
    static unsigned op(uint32_t w) { return (w >> 24) ? (w >> 24) : (w & 0xFFFF); }
    static int param(uint32_t w) { int32_t p = (int32_t)(w << 8) >> 8; return p; }   // signed 24-bit
    static bool has(const std::vector<uint32_t> &s, unsigned o) {
        for (uint32_t w : s) if (op(w) == o) return true;
        return false;
    }
    // The top n values on the script stack when the first `o` runs: PSHN_L pushes, CAL does the
    // arithmetic (0 add, 1 sub, 2 mul, 3 div, 4 mod, 5 negate; "-3671" is PSHN_L 3671, CAL 5).
    // Anything else, or a value read from memory, ends what is known.
    static bool pushed_before(const std::vector<uint32_t> &s, unsigned o, int n, int *out) {
        std::vector<int> st;
        for (uint32_t w : s) {
            const unsigned k = op(w);
            if (k == o) {
                if ((int)st.size() < n) return false;
                for (int i = 0; i < n; i++) out[i] = st[st.size() - n + i];
                return true;
            }
            if (k == 0x07) { st.push_back(param(w)); continue; }   // PSHN_L
            if (k == 0x01) {                                       // CAL
                const int c = param(w);
                if (c == 5 && !st.empty()) { st.back() = -st.back(); continue; }
                if (c >= 0 && c <= 4 && st.size() >= 2) {
                    const int b = st.back(); st.pop_back();
                    int &a = st.back();
                    a = c == 0 ? a + b : c == 1 ? a - b : c == 2 ? a * b : c == 3 ? (b ? a / b : 0) : (b ? a % b : 0);
                    continue;
                }
            }
            st.clear();
        }
        return false;
    }
};
// LADDERUP / LADDERDOWN (x, y, z, triangle: where the climb ends) and LADDERUP2 / LADDERDOWN2
// (x, y, z three times: the start, a point on the way, the end); up is +z (FF7 too).
constexpr unsigned OP_LADDERUP = 0x25, OP_LADDERDOWN = 0x26, OP_LADDERUP2 = 0x27, OP_LADDERDOWN2 = 0x28;
constexpr unsigned OP_SET3 = 0x1E, OP_SETLINE = 0x39, OP_MENUSAVE = 0x12E, OP_SAVEENABLE = 0x12F, OP_SETPLACE = 0x133, OP_DRAWPOINT = 0x137;

// ---- the map ------------------------------------------------------------------------------

struct FieldMap {
    int field = -1;
    float rx = 1, ry = 0, fx = 0, fy = 1;   // world (x, y) -> map: right and "up" unit vectors
    struct Draw { int x, z, id, lv; };
    std::vector<Draw> draw;                  // draw points, map units; DRAWPOINT's number (0 not known)
    std::vector<std::pair<int, int>> saves;  // save points, map units
    std::vector<int> save_lv;                // their levels
    // levels (FF7Recomp 2.0.62): the walkmesh's pieces, triangles joined by their edges, each with its
    // height range (up is +z). Pieces meet only by a ladder, a jump or a script.
    std::vector<int> tri_lv;                 // each triangle's level
    std::vector<std::array<int, 4>> tri;     // each triangle's centre x, y, z (field units) and level
    std::vector<std::pair<int, int>> levels; // lowest and highest z
    int level_at(int x, int y, int z) const { // the level under a point: plan distance, the height 4 x
        int best = -1; long long d = 1LL << 62;
        for (const auto &t : tri) {
            const long long k = (long long)(t[0] - x) * (t[0] - x) + (long long)(t[1] - y) * (t[1] - y) + 16LL * (t[2] - z) * (t[2] - z);
            if (k < d) { d = k; best = t[3]; }
        }
        return best;
    }
    int level_of_tri(int t) const { return t >= 0 && t < (int)tri_lv.size() ? tri_lv[t] : -1; }
    std::string geo;                         // the shapes, JSON
};

std::mutex g_mx;
std::condition_variable g_cv;
int g_want = -1;                // the field the game is in
FieldMap g_map;                 // the last one built
std::atomic<unsigned> g_rev{0};
std::map<int, std::string> g_places;   // field id -> its place name ("" none), as the exits name them

Archive g_ar;

std::string json_esc(const std::string &s) {
    std::string o;
    for (char c : s) { if (c == '"' || c == '\\') o += '\\'; if ((unsigned char)c >= 0x20) o += c; }
    return o;
}

const char *jsm_suffix() {
    if (!ff8_remastered_edition) return ".jsm";
    static const char *const lang[] = { "_en.jsm", "_en.jsm", "_fr.jsm", "_de.jsm", "_es.jsm", "_it.jsm" };
    return lang[game_language >= 1 && game_language <= 5 ? game_language : 1];
}

std::string dir_of(const std::string &name) { return "\\mapdata\\" + name.substr(0, 2) + "\\" + name; }

// A field's place name, from its own SETPLACE (cached; worker thread).
std::string place_of(int fid) {
    auto it = g_places.find(fid);
    if (it != g_places.end()) return it->second;
    std::string out;
    if (fid >= 0 && fid < (int)g_ar.maplist.size()) {
        const std::string name = g_ar.maplist[fid];
        const std::string js = "\\" + name + jsm_suffix();
        const char *const wanted[] = { js.c_str(), nullptr };
        Index ix; std::vector<uint8_t> fs;
        if (name.size() > 2 && g_ar.sub_archive(dir_of(name), ix, fs, wanted)) {
            const Entry *e = find(ix, js);
            Jsm j;
            if (e && j.parse(unpack(*e, [&](uint64_t o, size_t n) { return Archive::slice(fs, o, n); }))) {
                int id = -1;
                for (const auto &s : j.ent) { int v; if (Jsm::pushed_before(s, OP_SETPLACE, 1, &v)) id = v; }   // the last one
                if (id >= 0) out = ff8_area_name((unsigned)id);
            }
        }
    }
    g_places[fid] = out;
    return out;
}

bool build(int fid, FieldMap &m) {
    if (!g_ar.open() || fid < 0 || fid >= (int)g_ar.maplist.size()) return false;
    const std::string name = g_ar.maplist[fid];
    if (name.size() < 3 || name.compare(0, 2, "wm") == 0) return false;
    const std::string sid = "\\" + name + ".id", sinf = "\\" + name + ".inf", sca = "\\" + name + ".ca", sjs = "\\" + name + jsm_suffix();
    const char *const wanted[] = { sid.c_str(), sinf.c_str(), sca.c_str(), sjs.c_str(), nullptr };
    Index ix; std::vector<uint8_t> fs;
    if (!g_ar.sub_archive(dir_of(name), ix, fs, wanted)) return false;
    auto get = [&](const std::string &s) -> std::vector<uint8_t> {
        const Entry *e = find(ix, s);
        return e ? unpack(*e, [&](uint64_t o, size_t n) { return Archive::slice(fs, o, n); }) : std::vector<uint8_t>{};
    };
    const std::vector<uint8_t> id = get(sid), inf = get(sinf), ca = get(sca), js = get(sjs);
    if (id.size() < 4) return false;
    uint32_t ntri; memcpy(&ntri, id.data(), 4);
    if (ntri == 0 || 4 + 30ull * ntri > id.size()) return false;

    m = FieldMap{};
    m.field = fid;
    {   // levels: flood-fill through the neighbours (0xFFFF: none)
        const size_t acc0 = 4 + 24ull * ntri;
        auto s16 = [&](size_t o) { int16_t v; memcpy(&v, &id[o], 2); return (int)v; };
        m.tri_lv.assign(ntri, -1);
        for (unsigned t0 = 0; t0 < ntri; t0++) {
            if (m.tri_lv[t0] >= 0) continue;
            const int L = (int)m.levels.size();
            std::vector<unsigned> st{t0};
            m.tri_lv[t0] = L;
            int lo = 1 << 30, hi = -(1 << 30);
            while (!st.empty()) {
                const unsigned t = st.back(); st.pop_back();
                for (unsigned k = 0; k < 3; k++) {
                    const int z = s16(4 + 24 * t + 8 * k + 4);
                    lo = std::min(lo, z); hi = std::max(hi, z);
                    uint16_t a; memcpy(&a, &id[acc0 + 6 * t + 2 * k], 2);
                    if (a < ntri && m.tri_lv[a] < 0) { m.tri_lv[a] = L; st.push_back(a); }
                }
            }
            m.levels.push_back({lo, hi});
        }
        for (unsigned t = 0; t < ntri; t++) {
            const size_t v = 4 + 24 * t;
            m.tri.push_back({ (s16(v) + s16(v + 8) + s16(v + 16)) / 3, (s16(v + 2) + s16(v + 10) + s16(v + 18)) / 3,
                              (s16(v + 4) + s16(v + 12) + s16(v + 20)) / 3, m.tri_lv[t] });
        }
    }
    std::vector<int> slv;   // each shape's level, in the order of "s"
    // the camera: map "right" is its x axis on the ground, "up" the way it looks
    if (ca.size() >= 18) {
        int16_t v[9]; memcpy(v, ca.data(), 18);
        float ax = v[0], ay = v[1];
        const float n = std::sqrt(ax * ax + ay * ay);
        if (n > 400) {
            m.rx = ax / n; m.ry = ay / n;
            const float ux = v[6] - v[3], uy = v[7] - v[4];   // vz - vy on the ground: away from the camera
            m.fx = -m.ry; m.fy = m.rx;
            if (m.fx * ux + m.fy * uy < 0) { m.fx = -m.fx; m.fy = -m.fy; }
        }
    }
    auto X = [&](int x, int y) { return (int)std::lround(x * m.rx + y * m.ry); };
    auto Z = [&](int x, int y) { return (int)std::lround(x * m.fx + y * m.fy); };

    std::string g;
    g.reserve(32768);
    char b[256];
    const std::string place = place_of(fid);
    snprintf(b, sizeof b, "{\"rev\":%u,\"id\":\"%s\",\"name\":\"%s\",\"s\":[", g_rev.load() + 1, json_esc(name).c_str(), json_esc(place).c_str());
    g += b;
    bool first = true;
    auto vert = [&](unsigned t, unsigned k, int &x, int &y) {
        int16_t v[2]; memcpy(v, &id[4 + 24 * t + 8 * k], 4); x = v[0]; y = v[1];
    };
    // floor: kind 0, one triangle each
    for (unsigned t = 0; t < ntri; t++) {
        int x0, y0, x1, y1, x2, y2;
        vert(t, 0, x0, y0); vert(t, 1, x1, y1); vert(t, 2, x2, y2);
        snprintf(b, sizeof b, "%s[0,0,%d,%d,%d,%d,%d,%d]", first ? "" : ",", X(x0, y0), Z(x0, y0), X(x1, y1), Z(x1, y1), X(x2, y2), Z(x2, y2));
        g += b; first = false;
        slv.push_back(m.tri_lv[t]);
    }
    // walls: kind 9, the walkmesh's outer edges (no neighbour across them)
    const size_t acc = 4 + 24ull * ntri;
    for (unsigned t = 0; t < ntri; t++)
        for (unsigned k = 0; k < 3; k++) {
            uint16_t nb; memcpy(&nb, &id[acc + 6 * t + 2 * k], 2);
            if (nb != 0xFFFF) continue;
            int xa, ya, xb, yb;
            vert(t, k, xa, ya); vert(t, (k + 1) % 3, xb, yb);
            snprintf(b, sizeof b, ",[9,0,%d,%d,%d,%d]", X(xa, ya), Z(xa, ya), X(xb, yb), Z(xb, yb));
            g += b;
            slv.push_back(m.tri_lv[t]);
        }
    // exits: kind 8, the gateway's line, labelled with where it leads
    int exits = 0;
    std::vector<std::string> labels;
    if (inf.size() >= 100 + 32 * 12) {
        for (int k = 0; k < 12; k++) {
            const uint8_t *p = &inf[100 + 32 * k];
            int16_t v[9]; uint16_t dest;
            memcpy(v, p, 18); memcpy(&dest, p + 18, 2);
            if (dest == 0x7FFF || dest >= g_ar.maplist.size()) continue;
            // labelled only when it leads somewhere named differently (Balamb Garden's fields are
            // all "B-Garden- Hall"), and each name once
            std::string lab = place_of(dest);
            if (lab == place || std::find(labels.begin(), labels.end(), lab) != labels.end()) lab.clear();
            else labels.push_back(lab);
            snprintf(b, sizeof b, ",[8,0,%d,%d,%d,%d,\"%s\"]", X(v[0], v[1]), Z(v[0], v[1]), X(v[3], v[4]), Z(v[3], v[4]), json_esc(lab).c_str());
            g += b; exits++;
            slv.push_back(m.level_at((v[0] + v[3]) / 2, (v[1] + v[4]) / 2, (v[2] + v[5]) / 2));
        }
    }
    // save points (lines with SAVEENABLE / MENUSAVE: their midpoint) and draw points (others)
    Jsm j;
    if (j.parse(js)) {
        for (unsigned i = 0; i < j.ent.size(); i++) {
            const auto &s = j.ent[i];
            if (i < j.lines) {
                int l[6];
                if ((Jsm::has(s, OP_SAVEENABLE) || Jsm::has(s, OP_MENUSAVE)) && Jsm::pushed_before(s, OP_SETLINE, 6, l)) {
                    const int mx = (l[0] + l[3]) / 2, my = (l[1] + l[4]) / 2;
                    m.saves.push_back({ X(mx, my), Z(mx, my) });
                    m.save_lv.push_back(m.level_at(mx, my, (l[2] + l[5]) / 2));
                }
            } else if (i >= j.lines + j.doors + j.bgs) {   // an other entity: placed by SET3 x, y, z
                int p[3];
                if (Jsm::has(s, OP_DRAWPOINT) && Jsm::pushed_before(s, OP_SET3, 3, p)) {
                    int no;
                    if (!Jsm::pushed_before(s, OP_DRAWPOINT, 1, &no)) no = 0;
                    m.draw.push_back({ X(p[0], p[1]), Z(p[0], p[1]), no, m.level_at(p[0], p[1], p[2]) });
                }
            }
        }
    }
    for (size_t i = 0; i < m.saves.size(); i++) {   // kind 7 too, as FF7 and FF9 send them (the shared table)
        snprintf(b, sizeof b, ",[7,0,%d,%d,0,0]", m.saves[i].first, m.saves[i].second);
        g += b;
        slv.push_back(m.save_lv[i]);
    }
    // ladders: kind 12 at each end on its level, the second value the way it goes from there (1 up,
    // 2 down). LADDERUP2 / LADDERDOWN2 give both ends; LADDERUP / LADDERDOWN only where it ends.
    int ladder_ends = 0;
    if (!j.ent.empty()) {
        std::vector<std::array<int, 4>> ends;   // map x, map z, level, way
        auto add = [&](int x, int y, int lv, int way) {
            const int mx = X(x, y), mz = Z(x, y);
            for (const auto &e : ends) if (e[2] == lv && std::abs(e[0] - mx) < 80 && std::abs(e[1] - mz) < 80) return;
            ends.push_back({ mx, mz, lv, way });
        };
        for (const auto &s : j.ent) {
            std::vector<int> st;
            for (uint32_t w : s) {
                const unsigned k = Jsm::op(w);
                if (k == 0x07) { st.push_back(Jsm::param(w)); continue; }
                if (k == 0x01 && Jsm::param(w) == 5 && !st.empty()) { st.back() = -st.back(); continue; }
                if ((k == OP_LADDERUP2 || k == OP_LADDERDOWN2) && st.size() >= 9) {
                    const int *q = &st[st.size() - 9];
                    const int a = m.level_at(q[0], q[1], q[2]), e = m.level_at(q[6], q[7], q[8]);
                    if (a != e && a >= 0 && e >= 0) {
                        add(q[0], q[1], a, q[8] > q[2] ? 1 : 2);
                        add(q[6], q[7], e, q[8] > q[2] ? 2 : 1);
                    }
                } else if ((k == OP_LADDERUP || k == OP_LADDERDOWN) && st.size() >= 4) {
                    const int *q = &st[st.size() - 4];
                    const int lv = m.level_of_tri(q[3]) >= 0 ? m.level_of_tri(q[3]) : m.level_at(q[0], q[1], q[2]);
                    if (lv >= 0) add(q[0], q[1], lv, k == OP_LADDERUP ? 2 : 1);   // the top of a climb up goes down from there
                }
                st.clear();
            }
        }
        for (const auto &e : ends) {
            snprintf(b, sizeof b, ",[12,%d,%d,%d,0,0]", e[3], e[0], e[1]);
            g += b;
            slv.push_back(e[2]);
        }
        ladder_ends = (int)ends.size();
    }
    // each shape's level (-1: none), and the levels' height ranges (up is +z)
    g += "],\"lv\":[";
    for (size_t i = 0; i < slv.size(); i++) { snprintf(b, sizeof b, "%s%d", i ? "," : "", slv[i]); g += b; }
    g += "],\"levels\":[";
    for (size_t i = 0; i < m.levels.size(); i++) { snprintf(b, sizeof b, "%s[%d,%d]", i ? "," : "", m.levels[i].first, m.levels[i].second); g += b; }
    g += "]}";
    m.geo = std::move(g);
    std::fprintf(stderr, "[fieldmap] %d %s (%s): %u triangles on %zu levels, %d exits, %zu save points, %zu draw points, %d ladder ends, camera right (%.2f, %.2f) up (%.2f, %.2f)\n",
                 fid, name.c_str(), place.c_str(), ntri, m.levels.size(), exits, m.saves.size(), m.draw.size(), ladder_ends, m.rx, m.ry, m.fx, m.fy);
    return true;
}

void worker() {
    int done = -2;
    for (;;) {
        int want;
        {
            std::unique_lock<std::mutex> lk(g_mx);
            g_cv.wait(lk, [&] { return g_want != done; });
            want = g_want;
        }
        done = want;
        FieldMap m;
        const bool ok = want >= 0 && build(want, m);
        std::lock_guard<std::mutex> lk(g_mx);
        if (g_want != want) continue;   // moved on meanwhile
        if (ok) { g_map = std::move(m); g_rev++; }
        else if (g_map.field != -1) { g_map = FieldMap{}; g_rev++; }
    }
}

}  // namespace

// ---- the world map's towns and other places (FF7Recomp 2.0.66 parity) ----------------------------
// Where the world map is entered from a field: world\dat\wmsetXX.obj section 9, 64 entries of 12 bytes
// after a u32 ({s32 z, s16 height, s16 facing, s32 x}: z south first, then x east, in the world's
// -131072..131072 x -98304..98304; checked against the map: Balamb and its Garden on their island,
// Esthar on its continent), by the index field scripts give WORLDMAPJUMP (0x10D: index, ?, ?). The fields that
// leave by each index (an offline scan of the field scripts) give the name: that field's own place,
// up to its "- " ("Deling City- Gateway": Deling City), in the player's language.
namespace {
struct WorldPlace { int index; const char *field; int kind; };   // kind 0 town, 1 place, 2 off the road
const WorldPlace k_world_places[] = {
    { 0, "bggate_1", 0 }, { 1, "bcgate_1", 0 }, { 3, "dogate_2", 0 }, { 5, "titown3", 0 }, { 6, "ggview2", 0 },
    { 8, "glrent1", 0 }, { 26, "ecenter2", 0 }, { 17, "sefront1", 0 }, { 28, "edview1b", 0 },
    { 2, "bdview1", 1 }, { 4, "ggsta1", 1 }, { 9, "gnview1", 1 }, { 10, "gdsta1", 1 }, { 11, "gmout1", 1 },
    { 16, "crview1", 1 }, { 19, "tgcourt2", 1 }, { 21, "sdisle1", 1 }, { 24, "etsta1", 1 }, { 27, "ecpview2", 1 },
    { 29, "esview1", 1 }, { 30, "efview1", 1 }, { 31, "eeview1", 1 }, { 32, "eaplane1", 1 }, { 61, "gdtrain1", 1 },
    { 33, "cwwood1", 2 }, { 34, "cwwood2", 2 }, { 35, "cwwood3", 2 }, { 36, "cwwood4", 2 }, { 37, "cwwood5", 2 },
    { 38, "cwwood7", 2 }, { 39, "cwwood6", 2 },
};
std::string g_world_places;          // JSON once built
std::atomic<int> g_world_state{0};   // 0 not asked, 1 building, 2 done

bool world_file(const char *suffix_start, std::vector<uint8_t> &out) {
    std::vector<uint8_t> fl, fi;
    std::FILE *f = nullptr;
    uint64_t base = 0;
    if (ff8_remastered_edition) {
        std::vector<uint8_t> none;
        if (!Archive::zzz_file("data\\world.fl", fl) || !Archive::zzz_file("data\\world.fi", fi) || !Archive::zzz_file("data\\world.fs", none, &base)) return false;
        f = (std::fopen)(g_FF8ZzzArchiveMain.fileName(), "rb");
    } else {
        if (!Archive::lang_file("world.fl", fl) || !Archive::lang_file("world.fi", fi)) return false;
        char path[1024]; snprintf(path, sizeof path, "%s/Data/lang-en/world.fs", basedir);
        f = (std::fopen)(path, "rb");
    }
    if (!f) return false;
    const Index ix = parse_index(fl, fi);
    const Entry *e = nullptr;
    for (const auto &kv : ix) {                     // wmsetus.obj, wmsetfr.obj ... (not wmset.obj)
        const std::string &k = kv.first;
        const size_t at = k.rfind(suffix_start);
        if (at != std::string::npos && k.size() == at + strlen(suffix_start) + 6 && k.compare(k.size() - 4, 4, ".obj") == 0) { e = &kv.second; break; }
    }
    if (e) out = unpack(*e, [&](uint64_t o, size_t n) {
        std::vector<uint8_t> v(n);
        if (fseeko(f, (off_t)(base + o), SEEK_SET) != 0) return std::vector<uint8_t>{};
        v.resize(std::fread(v.data(), 1, n, f));
        return v;
    });
    std::fclose(f);
    return !out.empty();
}

void build_world_places() {
    std::vector<uint8_t> w;
    std::string j = "[";
    int marks = 0;
    if (world_file("\\wmset", w) && w.size() > 48 * 4 && g_ar.open()) {
        uint32_t s9, s10; memcpy(&s9, &w[8 * 4], 4); memcpy(&s10, &w[9 * 4], 4);
        std::vector<std::pair<std::string, std::pair<int, int>>> seen;
        for (const auto &p : k_world_places) {
            if (s10 > w.size() || s9 + 4 + 12 * (p.index + 1) > s10) continue;
            int32_t x, z; memcpy(&z, &w[s9 + 4 + 12 * p.index], 4); memcpy(&x, &w[s9 + 4 + 12 * p.index + 8], 4);
            if (x == 0 && z == 0) continue;
            int fid = -1;
            for (size_t i = 0; i < g_ar.maplist.size(); i++) if (g_ar.maplist[i] == p.field) { fid = (int)i; break; }
            std::string name = fid >= 0 ? place_of(fid) : std::string();
            const size_t cut = name.find("- ");
            if (cut != std::string::npos) name = name.substr(0, cut);
            while (!name.empty() && name.back() == ' ') name.pop_back();
            const int W = 32 * 8192, H = 24 * 8192;
            const int mx = ((x + W / 2) % W + W) % W, mz = ((z + H / 2) % H + H) % H;
            bool dup = false;   // the same place again close by (Deling City's other gates): one mark
            for (const auto &s : seen) if (s.first == name && std::abs(s.second.first - mx) < 12000 && std::abs(s.second.second - mz) < 12000) dup = true;
            if (dup) continue;
            seen.push_back({ name, { mx, mz } });
            char b[256];
            snprintf(b, sizeof b, "%s[%d,%d,%d,\"%s\",\"%s\"]", marks ? "," : "", mx, mz, p.kind, json_esc(name).c_str(), p.field);
            j += b; marks++;
        }
    }
    j += "]";
    std::fprintf(stderr, "[worldmap] %d places marked\n", marks);
    std::lock_guard<std::mutex> lk(g_mx);
    g_world_places = j;
}
}  // namespace

// The world map's places (JNI, UI thread): [[x, z, kind, name, field], ...] in WorldMap8's units (x east, z
// south, 0..262144 x 0..196608), "" while they are being read.
std::string ff8_world_places() {
    int expect = 0;
    if (g_world_state.compare_exchange_strong(expect, 1))
        std::thread([] { build_world_places(); g_world_state = 2; }).detach();
    if (g_world_state != 2) return "";
    std::lock_guard<std::mutex> lk(g_mx);
    return g_world_places;
}

// The view's geometry fetch (JNI, UI thread): the current field's shapes.
std::string ff8_fieldmap_geometry() {
    std::lock_guard<std::mutex> lk(g_mx);
    return g_map.geo.empty() ? std::string("{}") : g_map.geo;
}

// The snapshot's live part (game thread, ten times a second): "map":{rev, p:[x,z,deg], pts:[[kind,x,z,state?]...]},
// with a trailing comma, or "" off the field.
std::string ff8_fieldmap_live(bool on_field) {
    static std::once_flag started;
    if (!on_field) return "";
    const int fid = common_externals.current_field_id ? (int)*common_externals.current_field_id : -1;
    {
        std::lock_guard<std::mutex> lk(g_mx);
        if (fid != g_want) { g_want = fid; g_cv.notify_one(); }
    }
    std::call_once(started, [] { std::thread(worker).detach(); });

    std::lock_guard<std::mutex> lk(g_mx);
    if (g_map.field != fid || g_map.geo.empty()) return "";
    std::string j;
    char b[160];
    snprintf(b, sizeof b, "\"map\":{\"rev\":%u,\"id\":%d", g_rev.load(), fid);
    j += b;
    const unsigned count = ff8_externals.field_state_other_count ? *ff8_externals.field_state_other_count : 0;
    ff8_field_state_other *o = ff8_externals.field_state_others ? (*ff8_externals.field_state_others).get() : nullptr;
    auto X = [&](int x, int y) { return (int)std::lround(x * g_map.rx + y * g_map.ry); };
    auto Z = [&](int x, int y) { return (int)std::lround(x * g_map.fx + y * g_map.fy); };
    if (o && count && count < 64) {
        // the party leader: SETPC gives each party member's entity its character id (254: none);
        // the followers stand where the leader does
        const unsigned lead = ff8_externals.savemap ? ff8_externals.savemap->party[0] : 0;
        int pc = -1;
        for (unsigned i = 0; i < count; i++) if (o[i].setpc == lead) { pc = (int)i; break; }
        for (unsigned i = 0; pc < 0 && i < count; i++) if (o[i].setpc < 254) pc = (int)i;
        if (pc >= 0) {
            const int x = o[pc].position_x >> 12, y = o[pc].position_y >> 12;
            // direction 0..255 (measured on the Thor: 0 faces -y, 64 +x, 128 +y); to map degrees
            // (0 = up, clockwise)
            const float a = o[pc].direction * (6.2831853f / 256.f);
            const float dx = std::sin(a), dy = -std::cos(a);
            const float mx = dx * g_map.rx + dy * g_map.ry, mz = dx * g_map.fx + dy * g_map.fy;
            int deg = (int)std::lround(std::atan2(mx, mz) * 57.29578f);
            if (deg < 0) deg += 360;
            snprintf(b, sizeof b, ",\"p\":[%d,%d,%d]", X(x, y), Z(x, y), deg);
            j += b;
            const int lv = g_map.level_of_tri(o[pc].current_triangle_id);   // the level the player is on
            if (lv >= 0) { snprintf(b, sizeof b, ",\"lv\":%d", lv); j += b; }
            static int logged = -1;
            if (logged != fid) {
                logged = fid;
                std::fprintf(stderr, "[fieldmap] player: entity %d of %u, at (%d, %d), direction %u\n", pc, count, x, y, o[pc].direction);
            }
        }
    }
    j += ",\"pts\":[";
    bool first = true;
    std::string plv;   // each point's level, parallel to pts
    auto lvof = [&](int lv) { snprintf(b, sizeof b, "%s%d", plv.empty() ? "" : ",", lv); plv += b; };
    for (size_t i = 0; i < g_map.saves.size(); i++) {
        snprintf(b, sizeof b, "%s[7,%d,%d]", first ? "" : ",", g_map.saves[i].first, g_map.saves[i].second);
        j += b; first = false;
        lvof(g_map.save_lv[i]);
    }
    for (const auto &d : g_map.draw) {
        snprintf(b, sizeof b, "%s[6,%d,%d,%d]", first ? "" : ",", d.x, d.z, ff8_draw_point_empty(d.id) ? 1 : 0);
        j += b; first = false;
        lvof(d.lv);
    }
    // what the field's scripts say can be found, played or talked to now (fieldfinds_ff8.cpp):
    // 10 gives something, 11 a card player, 12 answers; a draw or save point's own entity answers
    // too, so what stands on one is left out
    static std::vector<FieldFind> finds;
    ff8_field_finds(fid, finds);
    for (const auto &f : finds) {
        const int x = X(f.x, f.y), z = Z(f.x, f.y);
        auto by = [&](int px, int pz) { const double dx = px - x, dz = pz - z; return dx * dx + dz * dz < 60.0 * 60.0; };
        bool on = false;
        if (f.kind != FIND_GIVES && f.kind != FIND_STORY) {   // a story scene stays, wherever it is
            for (const auto &s : g_map.saves) on = on || by(s.first, s.second);
            for (const auto &d : g_map.draw) on = on || by(d.x, d.z);
        }
        if (on) continue;
        snprintf(b, sizeof b, "%s[%d,%d,%d]", first ? "" : ",", 9 + f.kind, x, z);
        j += b; first = false;
        lvof(f.tri >= 0 ? g_map.level_of_tri(f.tri) : g_map.level_at(f.x, f.y, f.z));
    }
    j += "],\"plv\":[" + plv + "]},";
    return j;
}
