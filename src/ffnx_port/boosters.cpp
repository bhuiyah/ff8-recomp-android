// boosters.cpp - game boosters (docs/ROADMAP.md M8), as in the console re-releases: speed
// 1x / 2x / 3x, random battles off, battle enhancement (party HP and MP kept full, Limit gauge
// full). Set from the bottom screen's deck (companion.cpp commands 1, 4, 5), FFNx's L3 shortcut
// mode (R1/L1 speed, Circle battles, Cross battle enhancement) and the launcher's defaults
// (files/boosters.txt, read once at the first frame). The top-screen icons are an Android view
// (GameActivity) fed by the companion snapshot.
//
// Speed and random battles are FFNx's own speed hack and battle mode (gamehacks.cpp). They are not
// in the game's memory, so save states and the game's save files leave them as they are.
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <chrono>
#include <unistd.h>
#include "common.h"
#include "globals.h"
#include "gamehacks.h"
#include "renderer.h"
#include "log.h"
#include "cfg.h"
#include "ff7.h"
#include "ff8_savestate.h"
#include "patch.h"

extern "C" {
int ff7_booster_battle = 0;     // battle enhancement on
void ff7_platform_pad_autofire(int on);   // src/android: confirm held repeats (GitHub #33)
void ff7_rumble_set_level(int level);     // rumble.cpp: 0 off, 1 light, 2 strong
void ff7_rumble_frame(int mode);
void ff8_rumble_frame();                 // vibration_ff8.cpp
}

namespace {

bool g_inited;
bool g_frameskip = true;   // sped up: draw only the frames 1x would (boosters.txt frameskip=on|off)
int g_gil_mult = 1;        // gil won in battle times this (boosters.txt gil=N, Settings > Game boosters)
bool g_autofire;           // in battles, holding confirm repeats it (boosters.txt autofire=on, Settings > Controller)
double g_skip_acc;
bool g_catchup = true;     // normal speed: skip frames to keep it (boosters.txt catchup=on|off; FF7Recomp #124)

// More gil, EXP and AP from battles (GitHub #32; boosters.txt gil=N, exp=N, ap=N). At the end
// of a won battle the game (0x4314C5-0x431663) adds up the defeated enemies' EXP, AP and gil
// (0x99E2C0, 0x99E2C4, 0x99E2C8) and applies the gil materia, then calls 0x6CC173 (clears a
// byte) and pays the EXP and AP out to the party and its materia; the results screen then
// counts the gil total into the party's gil (0x6C6DE0; confirm pays the rest at once). The
// call is hooked: the totals are multiplied just before they are paid out, so the results
// screen shows the boosted amounts and levels and materia growth happen as the game does them.
int g_exp_mult = 1, g_ap_mult = 1;
constexpr uint32_t k_spoils_call = 0x431688, k_spoils_callee = 0x6CC173;
constexpr uint32_t k_total_exp = 0x99E2C0, k_total_ap = 0x99E2C4, k_total_gil = 0x99E2C8;

uint32_t scaled(uint32_t v, int mult, uint32_t cap) {
    const uint64_t r = (uint64_t)v * (uint64_t)mult;
    return r > cap ? cap : (uint32_t)r;
}

void spoils_hook() {
    uint32_t &exp = *reinterpret_cast<uint32_t *>(static_cast<uintptr_t>(k_total_exp));
    uint32_t &ap = *reinterpret_cast<uint32_t *>(static_cast<uintptr_t>(k_total_ap));
    uint32_t &gil = *reinterpret_cast<uint32_t *>(static_cast<uintptr_t>(k_total_gil));
    const uint32_t e0 = exp, a0 = ap, g0 = gil;
    // caps: a character's EXP stops at 9,999,999 and a materia's AP at 16,777,215 anyway; the
    // results screen adds the gil without a cap, so the party's stops at the game's 999,999,999
    exp = scaled(exp, g_exp_mult, 9999999u);
    ap = scaled(ap, g_ap_mult, 16777215u);
    const uint32_t have = ff7_externals.savemap ? ff7_externals.savemap->gil : 0;
    gil = scaled(gil, g_gil_mult, have < 999999999u ? 999999999u - have : 0);
    std::fprintf(stderr, "[boosters] battle EXP %u x%d = %u, AP %u x%d = %u, gil %u x%d = %u\n",
                 e0, g_exp_mult, exp, a0, g_ap_mult, ap, g0, g_gil_mult, gil);
    const gfn<void()> callee(k_spoils_callee);
    callee();   // what the call did
}

// FF8 (GitHub #20; boosters.txt exp=N, 0 for none). When a battle is won the game (0x494D40,
// called at 0x486370 and 0x486566) adds up the EXP and puts each party member's share at
// 0x1CFF574 (3 u16) and their killing-blow bonus at 0x1CFF57A (3 u16); the GFs' shares are worked
// out there from the same total. The results screen shows the two added together and pays them out
// (0x4A4461 calls 0x496CB0). The calls are hooked: the party's EXP is multiplied after the game
// has worked it out, so the results screen shows what is paid, and the GFs' EXP stays as it was.
// The game caps each at 60,000.
constexpr uint32_t k_ff8_exp_calls[] = { 0x486370, 0x486566 };
constexpr uint32_t k_ff8_exp_callee = 0x494D40, k_ff8_exp = 0x1CFF574;

void ff8_exp_hook() {
    const gfn<void()> callee(k_ff8_exp_callee);
    callee();   // what the call did
    uint16_t *e = reinterpret_cast<uint16_t *>(static_cast<uintptr_t>(k_ff8_exp));
    std::fprintf(stderr, "[boosters] battle EXP x%d: %u+%u %u+%u %u+%u", g_exp_mult, e[0], e[3], e[1], e[4], e[2], e[5]);
    for (int i = 0; i < 6; i++) e[i] = (uint16_t)scaled(e[i], g_exp_mult, 60000u);
    std::fprintf(stderr, " -> %u+%u %u+%u %u+%u\n", e[0], e[3], e[1], e[4], e[2], e[5]);
}

// FF8 (GitHub #21; boosters.txt draw=N): Draw > Stock. 0x48D554 calls 0x48FD20 (attacker slot,
// target slot, spell id), the number drawn (0-9, the game's formula), then adds the spell one at
// a time (0x486A10, which stops at 100) and shows "received N". The call is hooked and its answer
// multiplied, capped at 100, so the message shows what is stocked. Draw > Cast (0x48D706, the
// same formula as a success check) and field draw points are not changed.
int g_draw_mult = 1;
constexpr uint32_t k_ff8_draw_call = 0x48D554, k_ff8_draw_callee = 0x48FD20;

int ff8_draw_hook(int attacker, int target, int spell) {
    const gfn<int(int, int, int)> callee(k_ff8_draw_callee);
    const int n = callee(attacker, target, spell);   // what the call did
    const int m = n <= 0 ? n : (int)scaled((uint32_t)n, g_draw_mult, 100u);
    std::fprintf(stderr, "[boosters] draw: spell %d, %d x%d = %d\n", spell, n, g_draw_mult, m);
    return m;
}

// FF8 (GitHub #18; boosters.txt speedsteps=N): what the second screen panel's Speed button does.
// 0: 2x on / off (as before); 1: 1.5x, 2x, 3x, then back to 1x;
// 2: 1.5x on / off.
int g_ff8_speed_steps = 0;

// The battle's party records (1.02 US): the 0x44-byte ones beside the ATB gauge, and the
// 0x440-byte character records (HP +0x10, Limit gauge +0x1B).
constexpr uint32_t k_atb = 0x9A8B14, k_atb_stride = 0x44;
constexpr uint32_t k_party_rec = 0xDBA498 + 0x10, k_party_rec_stride = 0x440;
// The battle's Limit values (0x34-byte records; +0 the value, +2 what the gauge rises to) and the
// party's Limit ready bits.
constexpr uint32_t k_limit = 0x9A8DC0, k_limit_stride = 0x34, k_limit_ready = 0x9A889E;

// files/boosters.txt beside the game folder (as quickboot.txt): "speed=3", "encounters=off",
// "battle=on", one per line. Written by the launcher at Play.
void read_defaults() {
    char cwd[512], path[600];
    if (!getcwd(cwd, sizeof cwd)) return;
    std::snprintf(path, sizeof path, "%s/../boosters.txt", cwd);
    FILE *f = fopen(path, "rb");   // the prelude maps fopen (a host path passes through)
    if (!f) return;
    char line[64];
    while (std::fgets(line, sizeof line, f)) {
        char key[32] = "", val[32] = "";
        if (std::sscanf(line, " %31[^= ] = %31s", key, val) != 2) continue;
        if (!std::strcmp(key, "speed")) {
            const int s = std::atoi(val);
            if (s >= 1 && s <= 3) gamehacks.companionSetSpeed((double)s);
        } else if (!std::strcmp(key, "encounters")) {
            gamehacks.companionSetBattles(std::strcmp(val, "off") != 0);
        } else if (!std::strcmp(key, "battle")) {
            ff7_booster_battle = !std::strcmp(val, "on");
        } else if (!std::strcmp(key, "frameskip")) {
            g_frameskip = std::strcmp(val, "off") != 0;
        } else if (!std::strcmp(key, "gil")) {
            const int g = std::atoi(val);
            if (g >= 1 && g <= 100) g_gil_mult = g;
        } else if (!std::strcmp(key, "exp")) {
            const int g = std::atoi(val);
            if (g >= 1 && g <= 100) g_exp_mult = g;
        } else if (!std::strcmp(key, "ap")) {
            const int g = std::atoi(val);
            if (g >= 1 && g <= 100) g_ap_mult = g;
        } else if (!std::strcmp(key, "autofire")) {
            g_autofire = !std::strcmp(val, "on");
        } else if (!std::strcmp(key, "rumble")) {
            ff7_rumble_set_level(std::atoi(val));   // Settings > Controller > Rumble
        }
    }
    std::fclose(f);
    if (g_exp_mult > 1 || g_ap_mult > 1 || g_gil_mult > 1) {
        const uint8_t *site = reinterpret_cast<const uint8_t *>(static_cast<uintptr_t>(k_spoils_call));
        int32_t rel; std::memcpy(&rel, site + 1, 4);
        if (site[0] == 0xE8 && k_spoils_call + 5 + (uint32_t)rel == k_spoils_callee) replace_call(k_spoils_call, &spoils_hook);
        else std::fprintf(stderr, "[boosters] battle spoils code changed (a mod?): gil/EXP/AP boosters off\n");
    }
    std::fprintf(stderr, "[boosters] defaults: speed %.0fx, random battles %s, battle enhancement %s, frame skipping %s\n",
                 gamehacks.getCurrentSpeedhack(), gamehacks.companionBattlesWanted() ? "on" : "off",
                 ff7_booster_battle ? "on" : "off", g_frameskip ? "on" : "off");
}

// FF8: only the EXP setting (#20) for now; once, at the first frame (companion.cpp).
void ff8_read_defaults() {
    char cwd[512], path[600];
    if (!getcwd(cwd, sizeof cwd)) return;
    std::snprintf(path, sizeof path, "%s/../boosters.txt", cwd);
    FILE *f = fopen(path, "rb");
    if (!f) return;
    char line[64];
    while (std::fgets(line, sizeof line, f)) {
        char key[32] = "", val[32] = "";
        if (std::sscanf(line, " %31[^= ] = %31s", key, val) != 2) continue;
        if (!std::strcmp(key, "exp")) {
            const int g = std::atoi(val);
            if (g >= 0 && g <= 100) g_exp_mult = g;   // 0: none
        } else if (!std::strcmp(key, "draw")) {
            const int g = std::atoi(val);
            if (g >= 1 && g <= 100) g_draw_mult = g;
        } else if (!std::strcmp(key, "speedsteps")) {
            const int g = std::atoi(val);
            if (g >= 0 && g <= 2) g_ff8_speed_steps = g;
        } else if (!std::strcmp(key, "catchup")) {
            g_catchup = std::strcmp(val, "off") != 0;   // Settings > Performance > Skip frames to keep normal speed
        } else if (!std::strcmp(key, "rumble")) {
            ff7_rumble_set_level(std::atoi(val));       // Settings > Controller > Rumble (#36, vibration_ff8.cpp)
        }
    }
    std::fclose(f);
    std::fprintf(stderr, "[boosters] FF8: EXP from battles x%d, magic from Draw x%d, Speed button %d, catch-up %s\n",
                 g_exp_mult, g_draw_mult, g_ff8_speed_steps, g_catchup ? "on" : "off");
    if (g_draw_mult != 1) {
        const uint8_t *site = reinterpret_cast<const uint8_t *>(static_cast<uintptr_t>(k_ff8_draw_call));
        int32_t rel; std::memcpy(&rel, site + 1, 4);
        if (site[0] == 0xE8 && k_ff8_draw_call + 5 + (uint32_t)rel == k_ff8_draw_callee) replace_call(k_ff8_draw_call, &ff8_draw_hook);
        else std::fprintf(stderr, "[boosters] Draw code at 0x%X changed (a mod?): Draw x%d off\n", k_ff8_draw_call, g_draw_mult);
    }
    if (g_exp_mult == 1) return;
    for (uint32_t call : k_ff8_exp_calls) {
        const uint8_t *site = reinterpret_cast<const uint8_t *>(static_cast<uintptr_t>(call));
        int32_t rel; std::memcpy(&rel, site + 1, 4);
        if (site[0] == 0xE8 && call + 5 + (uint32_t)rel == k_ff8_exp_callee) replace_call(call, &ff8_exp_hook);
        else std::fprintf(stderr, "[boosters] battle EXP code at 0x%X changed (a mod?): EXP x%d off there\n", call, g_exp_mult);
    }
}

// The rate the game asks for at 1x in the current mode (FFNx's ff7_limit_fps).
double base_rate(int mode) {
    if (ff7_fps_limiter < FPS_LIMITER_60FPS) return mode == MODE_BATTLE ? 15.0 : 30.0;
    if (mode == MODE_BATTLE) return 15.0 * battle_frame_multiplier;
    return 30.0 * common_frame_multiplier;
}

}  // namespace

void GameHacks::companionSetSpeed(double speed) {
    speedhack_current_speed = speed;
    speedhack_enabled = speed > 1.0;
    show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "Speed: %gx", speed);
}

// FF8's Speed button (companion.cpp command 1), as Settings > Battles > Speed button says (#18).
extern "C" void ff8_boosters_speed_button() {
    const double now = gamehacks.companionSpeedhackEnabled() ? gamehacks.getCurrentSpeedhack() : 1.0;
    double next;
    if (g_ff8_speed_steps == 1) next = now < 1.25 ? 1.5 : now < 1.75 ? 2.0 : now < 2.5 ? 3.0 : 1.0;
    else next = now > 1.01 ? 1.0 : g_ff8_speed_steps == 2 ? 1.5 : 2.0;
    gamehacks.companionSetSpeed(next);
    std::fprintf(stderr, "[boosters] FF8 speed button (%d): %.2fx -> %.2fx\n", g_ff8_speed_steps, now, next);
}

// FF8 (GitHub #25): Original speed (battles at 15) <-> Fast battles (30) during play. FFNx's FF8
// limiter (ff8_limit_fps) reads ff8_fps_limiter every frame, and these two modes differ only in
// the battle rate. As shipped (0) installs no limiter and 60 FPS (3) is set up at start: those
// stay launcher-only. For this run only; the launcher's setting is what the next start uses.
// From L3 then A (gamehacks.cpp, tools/ffnx_edit_ff8.py) and the bottom screen (companion.cpp 6).
void ff8_boosters_frame_rate_toggle() {
    if (ff8_fps_limiter != FPS_LIMITER_DEFAULT && ff8_fps_limiter != FPS_LIMITER_30FPS) {
        show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "Frame rate: change it in the launcher");
        return;
    }
    ff8_fps_limiter = ff8_fps_limiter == FPS_LIMITER_DEFAULT ? FPS_LIMITER_30FPS : FPS_LIMITER_DEFAULT;
    show_popup_msg(TEXTCOLOR_LIGHT_BLUE, ff8_fps_limiter == FPS_LIMITER_30FPS ? "Frame rate: Fast battles (30 FPS)"
                                                                              : "Frame rate: Original speed (battles at 15)");
    std::fprintf(stderr, "[boosters] FF8 frame rate -> %ld\n", ff8_fps_limiter);
}
extern "C" void ff8_boosters_frame_rate_command() { ff8_boosters_frame_rate_toggle(); }

void GameHacks::companionSetBattles(bool on) {
    battle_wanted = on;
    show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "Random battles: %s", on ? "ON" : "OFF");
}

void ff7_boosters_toggle_battle() {
    ff7_booster_battle = !ff7_booster_battle;
    show_popup_msg(TEXTCOLOR_LIGHT_BLUE, "Battle enhancement: %s", ff7_booster_battle ? "ON" : "OFF");
}

extern "C" void ff7_boosters_command(int cmd) {
    switch (cmd) {
    case 1: {   // speed: 1x -> 2x -> 3x -> 1x
        const double now = gamehacks.getCurrentSpeedhack();
        gamehacks.companionSetSpeed(now < 1.5 ? 2.0 : now < 2.5 ? 3.0 : 1.0);
        break;
    }
    case 4: gamehacks.companionSetBattles(!gamehacks.companionBattlesWanted()); break;
    case 5: ff7_boosters_toggle_battle(); break;
    default: break;
    }
}

// Catch-up at normal speed (FF7Recomp #123/#124, 2.0.22-2.0.27). The game advances one step per
// frame, so a device that cannot draw a heavy moment at the chosen rate plays it slowly (spells and
// summons in slow motion while their sounds keep real time). FFNx's FF8 limiter (ff8_limit_fps)
// paced each frame from when the last one ended, so lost time was never won back. While catch-up is
// on, the limiter banks lost time (ffnx_catch_up_bank, tools/ffnx_edit_ff8.py): the next deadline is
// one period after the last one, at most 3 periods owed, so an undrawn frame runs straight through
// and the game catches up. Skipping follows what the limiter still owes (ffnx_catch_up_owed): while
// it owes more than one period two frames in a row, the next frame is not drawn (at most 3 in a row).
// A device that keeps up owes nothing and never skips. Skipping only wins when drawing is what is
// slow: if over 2 s the undrawn frames themselves took 90% of a period or more (the game's own code
// is slow), or the game still ran under half its speed, nothing is skipped for 30 s. Banking needs
// the screen to show the limiter's rate (60 FPS on a 30 Hz screen is paced by vsync, so it would
// always "owe"): otherwise catch-up stays off.
static bool g_catch_up_active;   // catch-up on for the next frame (set per frame below)
static bool g_catch_up_bank_ok;  // ... and the screen can show the limiter's rate
static double g_owed;            // periods the limiter still owed after the last frame
static double g_limiter_rate;    // the FF8 limiter's frames per second (ffnx_catch_up_bank), 0 = not seen yet

static bool catch_up_skip() {
    using clk = std::chrono::steady_clock;
    static clk::time_point last;
    static int over = 0, consec = 0, skipped = 0, window_frames = 0;
    static clk::time_point window, eval_start, backoff_until;
    static double eval_ideal = 0;   // game time the frames in the 2 s window should have taken
    static int eval_skipped = 0, eval_undrawn_n = 0;
    static double eval_undrawn_dt = 0;   // time the undrawn frames in the window took
    static double window_ideal = 0;      // the same as eval_ideal, for the 10 s log line
    const clk::time_point now = clk::now();
    double hz = 60.0;
    {
        extern float ff7r_display_hz;   // src/android/ff8_android_main.cpp: the measured refresh, 0 = unknown
        if (ff7r_display_hz > 20.0f) hz = ff7r_display_hz;
    }
    const double rate = g_limiter_rate > 1.0 ? g_limiter_rate : 30.0;
    g_catch_up_bank_ok = g_limiter_rate > 1.0 && rate <= hz + 0.5;
    const double period = 1.0 / rate;
    if (last.time_since_epoch().count() == 0) { last = window = eval_start = now; return false; }
    const double dt = std::chrono::duration<double>(now - last).count();
    last = now;
    if (dt > 0.25 || !g_catch_up_bank_ok) {   // a stall (loading), or no banking: start over
        over = consec = 0;
        g_owed = 0;
        eval_start = now; eval_ideal = 0; eval_skipped = 0; eval_undrawn_n = 0; eval_undrawn_dt = 0;
        return false;
    }
    eval_ideal += period;
    if (consec > 0) { eval_undrawn_n++; eval_undrawn_dt += dt; }   // the frame that just ended was not drawn
    const double eval_len = std::chrono::duration<double>(now - eval_start).count();
    if (eval_len >= 2.0) {
        const bool undrawn_slow = eval_undrawn_n >= 4 && eval_undrawn_dt / eval_undrawn_n >= 0.9 * period;
        if (eval_skipped > 0 && (undrawn_slow || eval_ideal / eval_len < 0.5) && now >= backoff_until) {
            backoff_until = now + std::chrono::seconds(30);
            std::fprintf(stderr, "[boosters] keeping speed: skipping did not win (%.0f%% speed, undrawn frames %.1f ms, period %.1f ms), paused 30 s\n",
                         100.0 * eval_ideal / eval_len, eval_undrawn_n ? 1000.0 * eval_undrawn_dt / eval_undrawn_n : 0.0, 1000.0 * period);
        }
        eval_start = now; eval_ideal = 0; eval_skipped = 0; eval_undrawn_n = 0; eval_undrawn_dt = 0;
    }
    const double owed = g_owed;
    g_owed = 0;   // read once: a frame the limiter did not pace owes nothing
    over = owed > 1.0 ? over + 1 : 0;
    const bool skip = over >= 2 && consec < 3 && now >= backoff_until;
    consec = skip ? consec + 1 : 0;
    if (skip) eval_skipped++;
    window_frames++;
    window_ideal += period;
    if (skip) skipped++;
    const double window_len = std::chrono::duration<double>(now - window).count();
    if (window_len >= 10.0) {
        if (skipped) std::fprintf(stderr, "[boosters] keeping speed: %d of %d frames not drawn in the last 10 s, game at %.0f%% speed\n",
                                  skipped, window_frames, 100.0 * window_ideal / window_len);
        skipped = window_frames = 0;
        window_ideal = 0;
        window = now;
    }
    return skip;
}

// A frame that is not drawn also skips FFNx's CPU side of drawing (vertex copies, uniforms,
// textures: renderer.cpp / gl.cpp via tools/ffnx_edit_ff8.py). FF7_UNDRAWN_FULL=1 in
// files/env.txt turns that off again (A/B timing).
extern "C" bool ffnx_undrawn_lite() {
    static const bool lite = [] { const char *v = std::getenv("FF7_UNDRAWN_FULL"); return !(v && v[0] == '1'); }();
    return lite;
}

// How long frames take without the limiter's wait: from the end of the wait (ffnx_catch_up_owed)
// to the next show, drawn and undrawn apart. Logged every 10 s when frames were skipped, so a
// report shows whether undrawn frames are cheap enough for skipping to win time back.
static std::chrono::steady_clock::time_point g_wait_end;
static bool g_this_skipped;   // the frame now being shown was not drawn
static void frame_work_sample() {
    using clk = std::chrono::steady_clock;
    static double sum[2];
    static int n[2];
    static clk::time_point window;
    const clk::time_point now = clk::now();
    if (window.time_since_epoch().count() == 0) window = now;
    if (g_wait_end.time_since_epoch().count() != 0) {
        const double w = std::chrono::duration<double>(now - g_wait_end).count();
        if (w >= 0 && w < 0.25) { sum[g_this_skipped] += w; n[g_this_skipped]++; }
        g_wait_end = {};
    }
    if (std::chrono::duration<double>(now - window).count() >= 10.0) {
        if (n[1]) std::fprintf(stderr, "[boosters] frame work (no waits): drawn %.1f ms x%d, not drawn %.1f ms x%d%s\n",
                               n[0] ? 1000.0 * sum[0] / n[0] : 0.0, n[0], 1000.0 * sum[1] / n[1], n[1],
                               ffnx_undrawn_lite() ? "" : " (FF7_UNDRAWN_FULL)");
        sum[0] = sum[1] = 0; n[0] = n[1] = 0;
        window = now;
    }
}

// After each frame (FFNx Renderer::show, ffnx_edit_android.py): is the next one skipped? Sped
// up, only the share 1 / speed of the frames is drawn and presented -- 2x shows every 2nd, 3x
// every 3rd -- so the GPU draws as many frames as at 1x. Never during a movie.
namespace ffnx_recomp { void step_code(); }   // patch_recomp.cpp

static bool frame_skip_next(bool movie);
extern "C" bool ffnx_frame_skip_next(bool movie) {
    frame_work_sample();
    g_this_skipped = frame_skip_next(movie);
    return g_this_skipped;
}

static bool frame_skip_next(bool movie) {
    // Frame rate "Original": FFNx installs none of its frame-limiter hooks (ff7_limit_fps), so the
    // per-frame work hung there -- quickboot (the Start setting), the bottom screen's buttons and
    // boosters, achievements -- never ran. It runs here instead, once per presented frame. And
    // the speed hack cannot work there (it scales FFNx's clock, which Original does not use):
    // skipping frames for it only made the game look slower (GitHub issue #11).
    // FF8: common.cpp steps the per-frame work itself, every frame, and sped up nothing is
    // skipped. Only catch-up at 1x, with FFNx's own limiter ("As shipped" installs none).
    if (ff8) {
        g_skip_acc = 0;
        const double speed = gamehacks.getCurrentSpeedhack();
        g_catch_up_active = g_catchup && !movie && ff8_fps_limiter >= FPS_LIMITER_DEFAULT && speed > 0.99 && speed <= 1.01;
        if (!g_catch_up_active) { g_owed = 0; return false; }
        return catch_up_skip();
    }
    if (ff7_fps_limiter < FPS_LIMITER_DEFAULT) { ffnx_recomp::step_code(); g_skip_acc = 0; return false; }
    const double speed = gamehacks.getCurrentSpeedhack();
    if (!g_frameskip || movie || speed <= 1.01) { g_skip_acc = 0; return false; }
    g_skip_acc += 1.0 / speed;
    if (g_skip_acc >= 0.999) { g_skip_acc -= 1.0; return false; }
    return true;
}

// FFNx ff8_limit_fps (tools/ffnx_edit_ff8.py), before its wait: its rate this frame, and how many
// frame periods of lost time it may keep owing, so the next frames run without waiting until the
// game is back on time (deadline pacing). 0 = pace from now, as FFNx does (catch-up off, sped up,
// movies). Capped, so a long slow stretch never turns into a burst of fast frames.
extern "C" int ffnx_catch_up_bank(double rate) {
    g_limiter_rate = rate;
    return g_catch_up_active && g_catch_up_bank_ok ? 3 : 0;
}
// ... and, right after the wait, how many periods it still owes (0 when not banking).
extern "C" void ffnx_catch_up_owed(double periods) { g_owed = periods; g_wait_end = std::chrono::steady_clock::now(); }

extern "C" int ff7_booster_speed() { return (int)(gamehacks.getCurrentSpeedhack() + 0.5); }
extern "C" int ff7_booster_no_encounters() { return gamehacks.companionBattlesWanted() ? 0 : 1; }

// FF8, once per frame on the game thread (companion.cpp).
extern "C" void ff8_boosters_frame() {
    if (!g_inited) { g_inited = true; ff8_read_defaults(); }
    ff8_rumble_frame();   // the game's own vibration (#36, vibration_ff8.cpp)
}

// Once per frame on the game thread (companion.cpp).
extern "C" void ff7_boosters_frame() {
    if (!g_inited) { g_inited = true; read_defaults(); }
    struct game_mode *m = getmode_cached();
    const int mode = m ? (int)m->driver_mode : -1;

    // above the display's 120 Hz the speed hack needs vsync off to get there (unless the extra
    // frames are skipped: then only the 1x rate is presented)
    const bool fast = !g_frameskip && base_rate(mode) * gamehacks.getCurrentSpeedhack() > 121.0;
    static int vsync_state = -1;
    const int want = (fast || !enable_vsync) ? 0 : 1;
    if (want != vsync_state) {
        newRenderer.setVsync(want != 0);
        vsync_state = want;
    }

    ff7_rumble_frame(mode);

    const bool battle = mode == MODE_BATTLE && ff7_externals.battle_context;
    static int fire_state = -1;
    const int fire = g_autofire && battle ? 1 : 0;
    if (fire != fire_state) {
        ff7_platform_pad_autofire(fire);
        if (g_autofire) std::fprintf(stderr, "[boosters] hold-confirm repeat %s\n", fire ? "on (battle)" : "off");
        fire_state = fire;
    }

    // battle enhancement: the party's HP and MP full in battle, the Limit gauge full
    if (!ff7_booster_battle || !ff7_externals.savemap) return;
    savemap *sm = ff7_externals.savemap;
    for (int slot = 0; slot < 3; slot++) {
        const unsigned id = (unsigned char)sm->party_members[slot];
        if (id >= 9) continue;
        sm->chars[id].current_limit_bar = 0xFF;   // battles start with it full
    }
    if (!battle) return;
    for (int slot = 0; slot < 3; slot++) {
        battle_actor_vars &a = ff7_externals.battle_context->actor_vars[slot];
        if (a.maxHP <= 0) continue;
        a.currentHP = a.maxHP;
        a.currentMP = a.maxMP;
        // the battle's two other copies (1.02 US): the 0x44-byte party records beside the ATB
        // gauge (HP +0x38, MP +0x3A) and the 0x440-byte character records at 0xDBA498 (HP +0x10,
        // max +0x12, MP +0x14, max +0x16), which the HP/MP numbers are drawn from
        uint16_t *rec = (uint16_t *)(uintptr_t)(k_party_rec + k_party_rec_stride * slot);
        if (rec[1] > 0) { rec[0] = rec[1]; rec[2] = rec[3]; }
        uint16_t *atb_rec = (uint16_t *)(uintptr_t)(k_atb + k_atb_stride * slot + 0x38);
        if (rec[1] > 0) { atb_rec[0] = rec[1]; atb_rec[1] = rec[3]; }
        // the Limit gauge in battle. +0x1B of the character record is only the gauge as drawn: the
        // game raises it towards the value at 0x9A8DC2 + 0x34 * slot (copied from 0x9A8DC0) and,
        // when it reaches 255 on the way up, makes the Limit ready (0x432426: calls 0x4375CE and
        // 0x435139). Writing the drawn byte showed a full gauge that never became ready again
        // after the first Limit (#44). Set the value itself, as Cait Sith's Fury Brand does
        // (0x5DD148), and let the game fill the gauge and make the Limit ready.
        if (rec[1] > 0) {
            uint16_t *limit = (uint16_t *)(uintptr_t)(k_limit + k_limit_stride * slot);
            limit[0] = 0xFF;   // 0x9A8DC0: the value
            limit[1] = 0xFF;   // 0x9A8DC2: what the gauge rises to
        }
    }
    // the party's "Limit ready" bits (0x4375CE sets 1 << slot), logged when they change
    static uint16_t ready_seen = 0xFFFF;
    const uint16_t ready = *(const uint16_t *)(uintptr_t)k_limit_ready;
    if (ready != ready_seen) {
        std::fprintf(stderr, "[boosters] Limit ready bits %#x\n", ready);
        ready_seen = ready;
    }
}
