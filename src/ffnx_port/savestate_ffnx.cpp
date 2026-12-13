// savestate_ffnx.cpp - what the save states (src/host/ff8_savestate.c) need from FFNx: the
// game's mode, whether this moment can be saved, an on-screen note, and FFNx's texture sets.
//
// Texture sets live in guest memory (the game holds them) but carry host state: GPU texture
// handles, and gl_texture_set's std::maps whose nodes are host memory. A loaded state brings
// back the guest bytes of the sets alive when it was saved, with handles and map pointers
// from that moment (or another process). So: every set FFNx creates is registered here; the
// list is part of the state; before a load the current sets' GPU textures are deleted, and
// after it every saved set gets fresh maps and has each palette it had uploaded again from
// the image data in (restored) guest memory -- FFNx's own common_load_texture.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <new>
#include <set>
#include <vector>
#include "common.h"
#include "globals.h"
#include "gl.h"
#include "log.h"
#include "renderer.h"
#include "ff7/defs.h"
#include "macro.h"   // VOBJ / VREF: FF7's or FF8's struct layouts
#include "ff8.h"
#include "ff7/field/enter.h"
#include "ff7/widescreen.h"
#include "audio.h"
#include "music.h"
#include "ff8_savestate.h"
#include "ff8/texture_packer.h"

extern TexturePacker texturePacker;   // ff8/vram.cpp
#include <unordered_map>
extern std::unordered_map<uint32_t, double> field_model_divisor_map;   // ff8/remaster.cpp

void stop_music_for_channel(int channel);   // music.cpp
uint32_t ff8_play_midi(uint32_t music_id, int32_t volume, uint32_t unused1, uint32_t unused2);   // music.cpp
extern bool next_music_channel;      // music.cpp: the channel ff8_play_midi plays on
extern double next_music_fade_time;  // music.cpp
// gl/deferred.cpp: queues allocated once from the game heap, kept across frames
extern struct deferred_draw *deferred_draws;
extern uint32_t num_deferred;
extern struct deferred_sorted_draw *deferred_sorted_draws;
extern uint32_t num_sorted_deferred;
extern "C" uint32_t universal_buttons_ss_count();          // ff7/universal_buttons.cpp
extern "C" void universal_buttons_ss_get(uint32_t *out);
extern "C" void universal_buttons_ss_set(const uint32_t *in);
void ff8_battle_effect_camera_ss_get(uint32_t *out);        // ff8/battle/effect_camera.cpp
void ff8_battle_effect_camera_ss_set(const uint32_t *in);
void uv_patch_ss_get(uint32_t *out);                         // ff8/uv_patch.cpp
void uv_patch_ss_set(const uint32_t *in);

namespace {
std::set<uint32_t> g_sets;                 // live texture sets (guest addresses)
std::vector<uint32_t> g_restored;          // the sets of a state being loaded
}

extern "C" void ffnx_ss_texture_set_created(uint32_t ts) { g_sets.insert(ts); }
extern "C" void ffnx_ss_texture_set_destroyed(uint32_t ts) { g_sets.erase(ts); }

namespace {

int ss_save(void *, ff7_ss_writer put, void *buf) {
    uint32_t n = (uint32_t)g_sets.size();
    if (put(buf, &n, 4)) return -1;
    for (uint32_t ts : g_sets) if (put(buf, &ts, 4)) return -1;
    return 0;
}

// The running game's sets are about to be replaced: free their GPU textures (their guest
// bytes are about to be overwritten, so read the handles now). Each texture once: with a
// texture mod, the palettes that have no image of their own share one (gl_set's
// default_texture_id, saveload.cpp), and destroying a bgfx handle twice frees whatever got it
// next.
void ss_before_load(void *) {
    ffnx_ss_loads++;                    // ffnx_guest.h: FFNx's scratch blocks in the game heap are gone
    std::set<uint32_t> gone;
    for (uint32_t a : g_sets) {
        VOBJ(texture_set, ts, (uintptr_t)a);   // FF7's or FF8's layout
        struct gl_texture_set *gl = VREF(ts, ogl.gl_set);
        uint32_t *handles = VREF(ts, texturehandle);
        if (!gl || !handles) continue;
        for (uint32_t i = 0; i < gl->textures; i++) gone.insert(handles[i]);
        gone.insert(gl->default_texture_id);
        for (auto &kv : gl->additional_textures) gone.insert(kv.second);
        for (auto &kv : gl->animated_textures) gone.insert(kv.second);
    }
    gone.erase(0);
    for (uint32_t t : gone) newRenderer.deleteTexture(t);
    g_sets.clear();
}

void ss_restore(void *, const void *data, size_t n) {
    g_restored.clear();
    if (n < 4) return;
    uint32_t count;
    std::memcpy(&count, data, 4);
    if (n < 4 + 4ull * count) return;
    g_restored.resize(count);
    std::memcpy(g_restored.data(), (const uint8_t *)data + 4, 4ull * count);
}

void ss_after_load(void *) {
    int sets = 0, uploads = 0;
    for (uint32_t a : g_restored) {
        VOBJ(texture_set, ts, (uintptr_t)a);   // FF7's or FF8's layout
        struct gl_texture_set *gl = VREF(ts, ogl.gl_set);
        g_sets.insert(a);
        if (!gl) continue;
        // the maps' bytes are another moment's host pointers: start them afresh (leaking
        // whatever they pointed at, which belongs to that moment)
        new (&gl->animated_textures) std::map<std::string, uint32_t>();
        new (&gl->additional_textures) std::map<uint16_t, uint32_t>();
        for (short slot = RendererTextureSlot::TEX_NML; slot < RendererTextureSlot::COUNT; slot++) gl->additional_textures[slot] = 0;
        // the shared stand-in for palettes a texture mod has no image for: freed above (or
        // another process's), so the uploads below must make a new one, not hand this back
        gl->default_texture_id = 0;
        uint32_t *handles = VREF(ts, texturehandle);
        struct tex_header *generic = (struct tex_header *)VREF(ts, tex_header);
        if (!handles || !generic) continue;
        VOBJ(tex_header, th, generic);
        const uint32_t keep = VREF(th, palette_index);
        std::vector<uint32_t> had;
        for (uint32_t i = 0; i < gl->textures; i++) if (handles[i]) { had.push_back(i); handles[i] = 0; }
        for (uint32_t i : had) {
            VRASS(th, palette_index, i);
            common_load_texture((struct texture_set *)VPTR(ts), generic, VREF(ts, texture_format));
            uploads++;
        }
        VRASS(th, palette_index, keep);
        sets++;
    }
    g_restored.clear();
    ffnx_info("savestate: %d texture sets rebuilt (%d uploads)\n", sets, uploads);
}

const ff7_savestate_hook g_hook = { "ffnx-textures", nullptr, ss_save, ss_before_load, ss_restore, ss_after_load };

// ---- FF8's texture map (ff8/texture_packer.h, GitHub #20): which image data is which VRAM
// rectangle and which textures (HD images) sit where. It is this launch's host state; a state
// from another moment brought back guest memory that this map did not describe, and textures
// came out flat or from somewhere else until the next field or battle. Saved with the state and
// made again on load, before the texture sets above are uploaded again (registered first).
std::vector<uint8_t> g_packer;
bool g_packer_have;
int packer_save(void *, ff7_ss_writer put, void *buf) {
    std::vector<uint8_t> v;
    if (ff8) texturePacker.ssSave(v);
    return v.empty() ? 0 : put(buf, v.data(), v.size());
}
void packer_restore(void *, const void *data, size_t n) {
    g_packer.assign((const uint8_t *)data, (const uint8_t *)data + n);
    g_packer_have = n > 0;
}
void packer_after_load(void *) {
    if (ff8 && g_packer_have && !texturePacker.ssLoad(g_packer.data(), g_packer.size()))
        ffnx_warning("savestate: the state's texture map could not be read\n");
    g_packer.clear();
    g_packer.shrink_to_fit();
    g_packer_have = false;
}
const ff7_savestate_hook g_packer_hook = { "ffnx-texpacker", nullptr, packer_save, nullptr, packer_restore, packer_after_load };

// ---- FF8 Remastered's field model scaling (ff8/remaster.cpp): the HD field models are drawn
// scaled down by a divisor per model, a table FFNx fills when a field loads (keyed by the game's
// model addresses). A field state loaded from another scene (the world map, the title, another
// field) kept that scene's table, and the field's models came out unscaled: huge.
std::vector<std::pair<uint32_t, double>> g_divisors;
bool g_divisors_have;
int divisors_save(void *, ff7_ss_writer put, void *buf) {
    if (!ff8) return 0;
    std::vector<std::pair<uint32_t, double>> v(field_model_divisor_map.begin(), field_model_divisor_map.end());
    uint32_t n = (uint32_t)v.size();
    if (put(buf, &n, 4)) return -1;
    for (auto &kv : v) if (put(buf, &kv.first, 4) || put(buf, &kv.second, 8)) return -1;
    return 0;
}
void divisors_restore(void *, const void *data, size_t n) {
    g_divisors.clear();
    g_divisors_have = false;
    if (n < 4) return;
    uint32_t count;
    std::memcpy(&count, data, 4);
    if (n != 4 + 12ull * count) return;
    const uint8_t *p = (const uint8_t *)data + 4;
    for (uint32_t i = 0; i < count; i++, p += 12) {
        uint32_t k; double d;
        std::memcpy(&k, p, 4);
        std::memcpy(&d, p + 4, 8);
        g_divisors.emplace_back(k, d);
    }
    g_divisors_have = true;
}
void divisors_after_load(void *) {
    if (ff8 && g_divisors_have) field_model_divisor_map = std::unordered_map<uint32_t, double>(g_divisors.begin(), g_divisors.end());
    g_divisors.clear();
    g_divisors_have = false;
}
const ff7_savestate_hook g_divisors_hook = { "ffnx-field-models", nullptr, divisors_save, nullptr, divisors_restore, divisors_after_load };

// ---- the renderer's viewport (common_setviewport): the game sets it when a scene starts, so a
// state loaded from another scene kept that scene's (a field drawn in the world map's wide view).
uint32_t g_viewport[4];
bool g_viewport_have;
int viewport_save(void *, ff7_ss_writer put, void *buf) { return put(buf, current_state.viewport, sizeof current_state.viewport); }
void viewport_restore(void *, const void *data, size_t n) {
    g_viewport_have = n == sizeof g_viewport;
    if (g_viewport_have) std::memcpy(g_viewport, data, n);
}
void viewport_after_load(void *) {
    if (g_viewport_have && g_viewport[2] && g_viewport[3])
        common_setviewport(g_viewport[0], g_viewport[1], g_viewport[2], g_viewport[3], common_externals.get_game_object());
    g_viewport_have = false;
}
const ff7_savestate_hook g_viewport_hook = { "ffnx-viewport", nullptr, viewport_save, nullptr, viewport_restore, viewport_after_load };

// ---- the scene around the state: music, and FFNx's per-field host state ------------------
// FFNx sets these up when a scene is entered (the game's own calls), which a load skips: the
// music the state had, and the field caches and widescreen layout FFNx derives from the field.
// music_volume (the song's own volume, 0..1) came in FF8Recomp 0.4.1; older states have -1.
struct SceneState { uint32_t music_id; uint32_t music_playing; int32_t mode; float music_volume; };
constexpr size_t kSceneStateV1 = 12;   // music_id, music_playing, mode
SceneState g_scene_loaded;
bool g_scene_have;

int scene_save(void *, ff7_ss_writer put, void *buf) {
    SceneState s{ nxAudioEngine.currentMusicId(0), nxAudioEngine.isMusicPlaying(0) ? 1u : 0u, ff7_ss_driver_mode(), nxAudioEngine.getMusicVolume(0) };
    return put(buf, &s, sizeof s);
}
void scene_restore(void *, const void *data, size_t n) {
    g_scene_have = n >= kSceneStateV1;
    if (g_scene_have) {
        g_scene_loaded.music_volume = -1.0f;
        std::memcpy(&g_scene_loaded, data, std::min(n, sizeof g_scene_loaded));
    }
}
void scene_after_load(void *) {
    // the mode the state was saved in: FFNx's cached mode only catches up next frame
    const int mode = g_scene_have ? g_scene_loaded.mode : ff7_ss_driver_mode();
    // FF8: the game's own record of what plays (sd_music_play's current ids) comes back with the
    // state, so it does not start the state's song again: a battle state loaded on the world map
    // kept the world map's music (#20). Play it here through FFNx's FF8 path, on channel 0.
    if (g_scene_have) {
        const SceneState &s = g_scene_loaded;
        const uint32_t was = nxAudioEngine.currentMusicId(0);
        if (s.music_playing && (was != s.music_id || !nxAudioEngine.isMusicPlaying(0))) {
            if (ff8) {
                const bool channel = next_music_channel;
                const double fade = next_music_fade_time;
                next_music_channel = 0;
                next_music_fade_time = 0.0;
                const int32_t volume = s.music_volume >= 0.0f ? int32_t(std::lround(std::min(s.music_volume, 1.0f) * 127.0f)) : -1;
                ff8_play_midi(s.music_id, volume, 0, 0);
                next_music_channel = channel;
                next_music_fade_time = fade;
            } else
                ff7_play_midi(s.music_id);
            ffnx_info("savestate: music %u -> %u\n", was, s.music_id);
        } else if (!s.music_playing && nxAudioEngine.isMusicPlaying(0)) {
            stop_music_for_channel(0);
            ffnx_info("savestate: music %u stopped\n", was);
        }
        g_scene_have = false;
    }
    if (mode == MODE_FIELD && !ff8) {  // ff7/field/enter.h, without the game's part (FF7's field state)
        using namespace ff7::field;
        ff7_handle_KAWAI_reset();
        field_3d_world_pos = {INVALID_VALUE, INVALID_VALUE};
        bg_main_layer_pos = {INVALID_VALUE, INVALID_VALUE};
        bg_layer3_pos = {INVALID_VALUE, INVALID_VALUE};
        bg_layer4_pos = {INVALID_VALUE, INVALID_VALUE};
        field_curr_delta_world_pos = {INVALID_VALUE, INVALID_VALUE};
        cursor_position = {INVALID_VALUE, INVALID_VALUE};
        for (auto &external_data : external_model_data) {
            external_data.moveFrameIndex = 0;
            external_data.rotationMoveFrameIndex = 0;
            external_data.prevCollisionRadius = 0;
        }
        ff7_field_reset_blink_frames();
        if (widescreen_enabled || enable_uncrop) widescreen.initParamsFromConfig();
    }
}
const ff7_savestate_hook g_scene_hook = { "ffnx-scene", nullptr, scene_save, nullptr, scene_restore, scene_after_load };

// ---- button prompts: which game objects FFNx swapped the controller-button atlas into ------
// (ff7/universal_buttons.cpp). Registered after the texture sets: their rebuild comes first.
std::vector<uint32_t> g_prompts;
bool g_prompts_have;
int prompts_save(void *, ff7_ss_writer put, void *buf) {
    std::vector<uint32_t> v(3 * universal_buttons_ss_count());
    universal_buttons_ss_get(v.data());
    return put(buf, v.data(), v.size() * 4);
}
void prompts_restore(void *, const void *data, size_t n) {
    g_prompts.assign(3 * universal_buttons_ss_count(), 0);
    g_prompts_have = n == g_prompts.size() * 4;
    if (g_prompts_have) std::memcpy(g_prompts.data(), data, n);
}
void prompts_after_load(void *) {
    universal_buttons_ss_set(g_prompts_have ? g_prompts.data() : nullptr);
    g_prompts_have = false;
}
const ff7_savestate_hook g_prompts_hook = { "ffnx-prompts", nullptr, prompts_save, nullptr, prompts_restore, prompts_after_load };

// ---- FFNx's draw queues (gl/deferred.cpp): arrays allocated once from the game heap and kept
// across frames (magic effects use them). The state's heap has the arrays its own session had:
// point at those; a state without the record gets new ones (the old pointers would name memory
// the restored heap gives to something else).
uint32_t g_deferred[2];
bool g_deferred_have;
int deferred_save(void *, ff7_ss_writer put, void *buf) {
    uint32_t v[2] = { guest::to_va(deferred_draws), guest::to_va(deferred_sorted_draws) };
    return put(buf, v, sizeof v);
}
void deferred_restore(void *, const void *data, size_t n) {
    g_deferred_have = n == sizeof g_deferred;
    if (g_deferred_have) std::memcpy(g_deferred, data, n);
}
void deferred_after_load(void *) {
    deferred_draws = g_deferred_have ? guest::ptr_of<struct deferred_draw>(g_deferred[0]) : nullptr;
    deferred_sorted_draws = g_deferred_have ? guest::ptr_of<struct deferred_sorted_draw>(g_deferred[1]) : nullptr;
    num_deferred = 0;
    num_sorted_deferred = 0;
    g_deferred_have = false;
}
const ff7_savestate_hook g_deferred_hook = { "ffnx-deferred", nullptr, deferred_save, nullptr, deferred_restore, deferred_after_load };

// ---- the blocks FFNx keeps in the game heap that the game reads (ffnx_guest.h: the blend mode
// table, the key array, the movie camera data, the field model VRAM arrays, the battle swirl's
// texture; GitHub #20). The state's heap has the ones its own session had: point at those. A
// state without the record gets new ones on next use (the old pointers name memory the restored
// heap gives to something else; writing there corrupted it).
uint32_t g_kept[FFNX_KEPT_COUNT];
bool g_kept_have;
int kept_save(void *, ff7_ss_writer put, void *buf) {
    uint32_t v[FFNX_KEPT_COUNT];
    for (int i = 0; i < FFNX_KEPT_COUNT; i++) v[i] = ffnx_kept[i] ? guest::to_va(ffnx_kept[i]) : 0;
    return put(buf, v, sizeof v);
}
void kept_restore(void *, const void *data, size_t n) {
    g_kept_have = n == sizeof g_kept;
    if (g_kept_have) std::memcpy(g_kept, data, n);
}
void kept_after_load(void *) {
    for (int i = 0; i < FFNX_KEPT_COUNT; i++) ffnx_kept[i] = g_kept_have && g_kept[i] ? guest::ptr_of<void>(g_kept[i]) : nullptr;
    g_kept_have = false;
}
const ff7_savestate_hook g_kept_hook = { "ffnx-kept", nullptr, kept_save, nullptr, kept_restore, kept_after_load };

// ---- FFNx hooks that swap themselves into a game cell as the game runs and keep the game's own
// function in a host variable: the battle effect wrapper (ff8/battle/effect_camera.cpp) and the world
// map polygon test (ff8/uv_patch.cpp). The cell comes back with the state; the variable has to as
// well, or a battle state loaded after a fresh start called a null function on its first effect.
constexpr size_t kHookWords = 6;
uint32_t g_hookv[kHookWords];
bool g_hookv_have;
int hookv_save(void *, ff7_ss_writer put, void *buf) {
    if (!ff8) return 0;
    uint32_t v[kHookWords] = {};
    ff8_battle_effect_camera_ss_get(v);
    uv_patch_ss_get(v + 2);
    return put(buf, v, sizeof v);
}
void hookv_restore(void *, const void *data, size_t n) {
    g_hookv_have = n == sizeof g_hookv;
    if (g_hookv_have) std::memcpy(g_hookv, data, n);
}
void hookv_after_load(void *) {
    if (ff8 && g_hookv_have) {
        ff8_battle_effect_camera_ss_set(g_hookv);
        uv_patch_ss_set(g_hookv + 2);
    }
    g_hookv_have = false;
}
const ff7_savestate_hook g_hookv_hook = { "ffnx-hook-vars", nullptr, hookv_save, nullptr, hookv_restore, hookv_after_load };

struct Register {
    Register() { ff7_savestate_register(&g_packer_hook); ff7_savestate_register(&g_divisors_hook); ff7_savestate_register(&g_viewport_hook); ff7_savestate_register(&g_hook); ff7_savestate_register(&g_scene_hook); ff7_savestate_register(&g_prompts_hook);
                 ff7_savestate_register(&g_deferred_hook); ff7_savestate_register(&g_kept_hook); ff7_savestate_register(&g_hookv_hook); }
} g_register;

}  // namespace

extern "C" int ff7_ss_driver_mode(void) {
    struct game_mode *m = getmode_cached();
    return m ? (int)m->driver_mode : -1;
}

extern "C" int ff7_ss_can_save(const char **why) {
    if (ff8) {
        if (ff8_externals.movie_object && ff8_externals.movie_object->movie_is_playing) { *why = "a movie is playing"; return 0; }
    } else if (ff7_externals.movie_object && ff7_externals.movie_object->is_playing) { *why = "a movie is playing"; return 0; }
    const int mode = ff7_ss_driver_mode();
    switch (mode) {
    case MODE_FIELD: case MODE_WORLDMAP: case MODE_BATTLE: case MODE_MENU: case MODE_MAIN_MENU:
        return 1;
    default: {
        static char msg[64];
        std::snprintf(msg, sizeof msg, "the game is between scenes (mode %d)", mode);
        *why = msg;
        return 0;
    }
    }
}

// The title screen and the opening credits run before the game has set up what a game in
// progress has (the game object's field and battle parts): a state saved in a game, loaded
// there, crashed straight away (#21, a fault in 0x00676578's callers). It is refused there;
// quickboot's "resume" first starts the game (Continue or New Game), then loads it.
extern "C" int ff7_ss_can_load(int saved_mode, const char **why) {
    const int now = ff7_ss_driver_mode();
    // FF8: the title screen is fine (tools/quickboot resumes there); FF7 crashed there (#21)
    if (!ff8 && (now == MODE_MAIN_MENU || now == MODE_CREDITS) && saved_mode != now) {
        *why = "the title screen is up: start or continue a game first, then load the state";
        return 0;
    }
    return 1;
}

// Where the game is, for slot lists: the place name the main menu shows. The field script sets
// it (opcode MPNAM, 0x633691 in 1.02 US) in the savemap at +0xF0C: up to 24 characters of FF7
// text (ASCII shifted down by 0x20, 0xFF ends it; MPNAM has already expanded names and
// control codes). Outside fields the mode is named; with no place name yet, the field's own
// name. And the game's play-time counter.
extern "C" void ff7_ss_location(char *out, unsigned n, uint32_t *play_seconds) {
    if (ff8) {   // FF8: the field's name and the mode (FF8's savemap text is its own encoding)
        *play_seconds = 0;
        if (!n) return;
        const char *f = get_current_field_name();
        switch (ff7_ss_driver_mode()) {
        case MODE_BATTLE: std::snprintf(out, n, "Battle"); return;
        case MODE_WORLDMAP: std::snprintf(out, n, "World map"); return;
        case MODE_MENU: case MODE_MAIN_MENU: std::snprintf(out, n, "Menu"); return;
        default: std::snprintf(out, n, "%s", f ? f : "Field"); return;
        }
    }
    struct savemap *sm = ff7_externals.savemap;
    *play_seconds = sm ? sm->seconds : 0;
    if (!n) return;
    out[0] = 0;
    char loc[32] = "";
    if (sm) {
        const uint8_t *place = (const uint8_t *)sm + 0xF0C;
        unsigned k = 0;
        for (unsigned i = 0; i < 24 && k + 1 < sizeof loc; i++) {
            uint8_t c = place[i];
            if (c == 0xFF) break;
            if (c <= 0x5E) loc[k++] = (char)(c + 0x20);   // printable ASCII; accented letters etc. are left out
        }
        while (k && loc[k - 1] == ' ') k--;
        loc[k] = 0;
    }
    switch (ff7_ss_driver_mode()) {
    case MODE_BATTLE: std::snprintf(out, n, "Battle%s%s", loc[0] ? " - " : "", loc); return;
    case MODE_WORLDMAP: std::snprintf(out, n, "World map"); return;
    case MODE_MENU: case MODE_MAIN_MENU: std::snprintf(out, n, "Menu%s%s", loc[0] ? " - " : "", loc); return;
    default: break;
    }
    if (loc[0]) std::snprintf(out, n, "%s", loc);
    else if (const char *f = get_current_field_name()) std::snprintf(out, n, "%s", f);
}

// The settings whose FFNx patches a state depends on: "120 FPS (x8 battles), 16:9".
extern "C" void ff7_ss_config(char *out, unsigned n) {
    static const char *const fps[] = { "original", "original", "30 FPS", "60 FPS", "120 FPS" };
    const char *ar = aspect_ratio == 0 ? "4:3" : aspect_ratio == 2 ? "16:9" : aspect_ratio == 3 ? "16:10" : "other aspect";
    std::snprintf(out, n, "%s (x%d battles), %s%s", ff7_fps_limiter >= 0 && ff7_fps_limiter <= 4 ? fps[ff7_fps_limiter] : "?",
                  battle_frame_multiplier, ar, (widescreen_enabled || enable_uncrop) ? " widescreen" : "");
    // FF7Recomp 2.0.37 (#133 there): a state saved in one language crashed when loaded in another
    // (other host functions, other memory). FF8 refuses it instead; English adds nothing, so the
    // states made before this still load.
    static const char *const langs[] = { "English", "English", "French", "German", "Spanish", "Italian" };
    if (game_language >= 2 && game_language <= 5) {
        const size_t l = std::strlen(out);
        if (l < n) std::snprintf(out + l, n - l, ", %s", langs[game_language]);
    }
}

extern "C" void ff7_ss_notify(const char *msg) {
    ffnx_info("savestate: %s\n", msg);
    show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "%s", msg);
}
