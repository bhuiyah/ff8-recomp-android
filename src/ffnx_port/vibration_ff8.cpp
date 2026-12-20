// vibration_ff8.cpp - FF8's own rumble on Android (GitHub #36; Settings > Controller > Rumble).
//
// FF8 vibrates like the PlayStation game: a script or battle effect starts a pattern
// (set_vibration: a pattern table and the set in it), and every frame the game works out the
// two motors and hands them to vibration_apply. The PC release has the code but no device for
// it; FFNx gives it one (src/ff8/vibration.cpp). That file is not built here (it also reworks
// the in-game Config and pause menus, which keep their pointers in FFNx's memory), so this is
// its core, the same hooks:
//
//   get_vibration_capability  -> on while the app's Rumble setting is Light or Strong
//   vibration_apply           -> the two motors, as FFNx's apply_vibrate_calc, to the vibrator
//   vibration_clear_intensity -> nothing (as FFNx)
//   set_vibration             -> FFNx's own patterns where it has them (FFNx.vibrate.ff8.
//                                battle / field / world.toml, which the launcher installs in the
//                                game folder and FFNx reads from vibrate/ff8), copied into guest
//                                memory; the world map's other
//                                patterns off, as FFNx
//
// The in-game switch (the gamepad state's vibrate_option_enabled, 255 = on) follows the app's
// setting, so the game's menus are unchanged. The motors are played by GameActivity's rumble
// thread through ff7_platform_rumble, as FF7's rumble (rumble.cpp).
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <sys/stat.h>
#include <unistd.h>
#include <string>
#include <unordered_map>

#include "ff8.h"
#include "globals.h"
#include "patch.h"
#include "vibration.h"
#include "ffnx_guest.h"

extern "C" void ff7_platform_rumble(int amplitude, int ms);   // src/android: 0 stops it
extern "C" int ff7_rumble_level();                             // rumble.cpp: 0 off, 1 light, 2 strong
extern "C" void ff8_rumble_frame();

namespace {
using clk = std::chrono::steady_clock;

int g_strength;            // 0..255, what the game asks for now
int g_sent;                // the amplitude last sent (0: stopped)
clk::time_point g_sent_at;
uint32_t g_set_vibration_id;

// A motor value to the vibrator's 1..255. The PlayStation's small motor is on / off, the large
// one 0..128 or so; the Thor's motor hardly shows anything under about 0.4, so the scale starts
// there. Light is 70% of Strong.
int amplitude(int strength) {
    if (strength <= 0) return 0;
    int a = 100 + strength * 155 / 255;
    if (ff7_rumble_level() == 1) a = a * 70 / 100;
    return a < 1 ? 1 : a > 255 ? 255 : a;
}

void send(clk::time_point now) {
    const int a = amplitude(g_strength);
    if (a == 0) {
        if (g_sent) ff7_platform_rumble(0, 0);
        g_sent = 0;
        return;
    }
    ff7_platform_rumble(a, 120);   // refreshed below while it lasts, so it ends within a moment
    g_sent = a;
    g_sent_at = now;
}

int capability(int port) {
    static bool said;
    if (!said) { said = true; std::fprintf(stderr, "[rumble] the game asks whether port %d can vibrate: %s\n", port, ff7_rumble_level() > 0 ? "yes" : "no"); }
    return ff7_rumble_level() > 0;
}

void apply(char port, int left, int right) {
    static int said;
    if (said < 4 && (said == 0 || left > 0 || right > 0)) { said++; std::fprintf(stderr, "[rumble] motors %d / %d (port %d)\n", left, right, (int)port); }
    ff8_gamepad_vibration_state *st = ff8_externals.gamepad_states->state_by_port;
    if (left < 0) left = 0;
    if (right < 0) right = 0;
    st[port & 1].vibration_active = 1;          // the game's own bookkeeping, kept
    st[port & 1].left_motor_speed = left;
    st[port & 1].right_motor_speed = right;
    if ((port & 1) != 0 || st[0].vibrate_option_enabled != 255 || !ff7_rumble_level()) return;
    int l = left * 255 / LEFT_MOTOR_MAX_VALUE, r = right * 255 / RIGHT_MOTOR_MAX_VALUE;
    const int s = l > r ? l : r;
    const int was = g_strength;
    g_strength = s > 255 ? 255 : s;
    if (amplitude(g_strength) != amplitude(was)) send(clk::now());
}

// FFNx's patterns by name, in guest memory (the game reads them itself); "" when there is none.
const uint8_t *pattern(const char *name) {
    static std::unordered_map<std::string, const uint8_t *> cache;
    auto it = cache.find(name);
    if (it != cache.end()) return it->second;
    const uint8_t *host = nxVibrationEngine.vibrateDataOverride(name);   // <game>/vibrate/ff8/<name>.toml (FFNx keeps it)
    uint8_t *guest = nullptr;
    if (host) {
        // 64 offsets, then each set: left size, right size (bytes), the left steps, the right steps
        const uint32_t *hdr = (const uint32_t *)host;
        uint32_t size = 256;
        for (int s = 0; s < 64; s++) {
            if (!hdr[s]) continue;
            const uint16_t *d = (const uint16_t *)(host + hdr[s]);
            const uint32_t end = hdr[s] + 4 + d[0] + d[1];
            if (end > size) size = end;
        }
        guest = (uint8_t *)guest_malloc(size);
        if (guest) std::memcpy(guest, host, size);
        std::fprintf(stderr, "[rumble] FFNx's %s patterns, %u bytes\n", name, size);
    }
    cache[name] = guest;
    return guest;
}

int set_vibration(const uint8_t *data, int set, int intensity) {
    const int mode = getmode_cached() ? (int)getmode_cached()->driver_mode : -1;
    const char *name = data == *ff8_externals.vibrate_data_battle ? "battle"
                     : data == *ff8_externals.vibrate_data_main ? nullptr
                     : mode == MODE_WORLDMAP ? "world"
                     : data == ff8_externals.vibrate_data_field ? "field" : nullptr;
    if (name) {
        const uint8_t *over = pattern(name);
        if (over) data = over;
        else if (mode == MODE_WORLDMAP) return 0;   // as FFNx: the world map's own ones are off
    }
    std::fprintf(stderr, "[rumble] pattern %s set %d intensity %d\n", name ? name : "game", set, intensity);
    unreplace_function(g_set_vibration_id);
    const int ret = (guest::gfn<int(const uint8_t *, int, int)>::from_va((uint32_t)ff8_externals.set_vibration))(data, set, intensity);
    rereplace_function(g_set_vibration_id);
    return ret;
}
}  // namespace

// FFNx reads its patterns from <game>/vibrate/ff8/<name>.toml; the launcher installs them as
// FFNx.vibrate.ff8.<name>.toml in the game folder (assets/ffnx). A file already there (a mod's) stays.
static void place_patterns() {
    for (const char *n : { "battle", "field", "world" }) {
        char from[1024], dir[1024], to[1024];
        snprintf(from, sizeof(from), "%s/FFNx.vibrate.ff8.%s.toml", basedir, n);
        snprintf(dir, sizeof(dir), "%s/vibrate/ff8", basedir);
        snprintf(to, sizeof(to), "%s/%s.toml", dir, n);
        FILE *t = fopen(to, "rb");
        if (t) { std::fclose(t); continue; }
        FILE *f = fopen(from, "rb");
        if (!f) continue;
        char tmp[1024];
        snprintf(tmp, sizeof(tmp), "%s/vibrate", basedir);
        mkdir(tmp, 0755);
        mkdir(dir, 0755);
        t = fopen(to, "wb");
        if (t) {
            char buf[8192];
            size_t k;
            while ((k = std::fread(buf, 1, sizeof(buf), f)) > 0) std::fwrite(buf, 1, k, t);
            std::fclose(t);
        }
        std::fclose(f);
    }
}

void vibration_init() {
    place_patterns();
    if (!ff8_externals.get_vibration_capability || !ff8_externals.vibration_apply || !ff8_externals.set_vibration
        || !ff8_externals.gamepad_states) {
        std::fprintf(stderr, "[rumble] FF8's vibration code not found: no rumble\n");
        return;
    }
    replace_function(ff8_externals.get_vibration_capability, capability);
    replace_function(ff8_externals.vibration_apply, apply);
    if (ff8_externals.vibration_clear_intensity) replace_function(ff8_externals.vibration_clear_intensity, noop_a1);
    g_set_vibration_id = replace_function(ff8_externals.set_vibration, set_vibration);
    std::fprintf(stderr, "[rumble] FF8 hooks: capability 0x%X, apply 0x%X, set 0x%X, clear 0x%X, pads 0x%X\n",
                 ff8_externals.get_vibration_capability, ff8_externals.vibration_apply, ff8_externals.set_vibration,
                 ff8_externals.vibration_clear_intensity, (uint32_t)(uintptr_t)ff8_externals.gamepad_states);
}

// Once per frame on the game thread (rumble.cpp): the in-game switch follows the app's setting,
// and what is playing is refreshed, or stopped when the game has stopped asking.
extern "C" void ff8_rumble_frame() {
    if (!ff8_externals.gamepad_states) return;
    // Test (adb): files/rumble-test makes the game play its "vibration on" buzz, the main
    // pattern's set 1, through its own set_vibration, as its Config menu does; the file is removed.
    static int tick;
    if (++tick % 60 == 0 && ff8_externals.vibrate_data_main && *ff8_externals.vibrate_data_main) {
        char cwd[512], path[600];
        if (getcwd(cwd, sizeof cwd)) {
            snprintf(path, sizeof path, "%s/../rumble-test", cwd);
            if (access(path, F_OK) == 0) {
                unlink(path);
                std::fprintf(stderr, "[rumble] test: the game's own buzz\n");
                set_vibration(*ff8_externals.vibrate_data_main, 1, 1);
            }
        }
    }
    ff8_gamepad_vibration_state &st = ff8_externals.gamepad_states->state_by_port[0];
    const bool on = ff7_rumble_level() > 0;
    if (on) { st.vibrate_option_enabled = 255; st.vibration_capable = 1; }
    const clk::time_point now = clk::now();
    if (!on || !st.vibration_active) g_strength = 0;
    if (g_strength == 0) { if (g_sent) send(now); return; }
    if (now - g_sent_at > std::chrono::milliseconds(80)) send(now);
}
