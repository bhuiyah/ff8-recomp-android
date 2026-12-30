package com.ff8recomp;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * A small test API over adb: read and change the launcher's settings, start the game the way
 * Play does (optionally at a save-state slot), and stop it. Only adb can call it: the receiver
 * requires android.permission.DUMP, which the shell holds and apps cannot get. The answer is the
 * broadcast's result data (JSON), which `am broadcast` prints.
 *
 *   adb shell am broadcast -a com.ff8recomp.test.GET  -n com.ff8recomp/.TestControl
 *   adb shell am broadcast -a com.ff8recomp.test.SET  -n com.ff8recomp/.TestControl --ei fps 3 --es quickboot continue --ez crt_filter false
 *   adb shell am start -n com.ff8recomp/.LauncherActivity --ez test_play true [--es test_start "resume 98"]
 *   adb shell am broadcast -a com.ff8recomp.test.STOP -n com.ff8recomp/.TestControl
 *   adb shell am broadcast -a com.ff8recomp.test.REPORT -n com.ff8recomp/.TestControl [--ez saves true] [--ez state true]
 *     (Report a problem's zip, into files/report-test.zip; the answer names its entries)
 *   adb shell am broadcast -a com.ff8recomp.test.STEAM_DOWNLOAD -n com.ff8recomp/.TestControl --es dir ABS
 *     (the game's files from Steam into that folder, in the background; logcat FF7SteamFiles)
 *   adb shell am broadcast -a com.ff8recomp.test.STEAM_CLOUD -n com.ff8recomp/.TestControl --es op list|sync|delete
 *     [--es dir SAVES --es state FILE] --es folder TESTFOLDER   (sync refuses the real FF7Recomp folder; folder PC: the PC game's saves, for a test save folder; delete refuses both)
 *   adb shell am broadcast -a com.ff8recomp.test.SET -n com.ff8recomp/.TestControl --es storage_custom /sdcard/FF7RecompTest
 *     (use the files in that folder, moving nothing; "" goes back to the app's own folder. GitHub #61)
 *   adb shell am broadcast -a com.ff8recomp.test.SCREEN -n com.ff8recomp/.TestControl --es size 640x480@240
 *     (the launcher as on that screen from its next start; --es size "" turns it off)
 *   adb shell am broadcast -a com.ff8recomp.test.PROFILES -n com.ff8recomp/.TestControl
 *     (mod profiles, FF7Recomp 2.0: the active one, each one's mods and what it waits to download,
 *     the ready-made setups' ids and the community server's address)
 *   adb shell am start -n com.ff8recomp/.LauncherActivity --es test_profile "NAME"
 *     (switch to that profile, as Switch... does; a new name starts with every mod off)
 *   adb shell am start -n com.ff8recomp/.LauncherActivity --es test_setup ID
 *     (use that ready-made setup, as its Use it does: a new profile, the missing mods queued)
 *
 * SET takes typed extras (--ei / --ez / --es); a string is converted to the setting's type
 * (fps 0 Original, 1 Original fixed, 2 30 FPS battles, 3 60 FPS, 4 120 FPS,
 * 5 60 FPS with battles at 30; renderer 0 Vulkan,
 * 1 OpenGL ES; quickboot "" / newgame / continue / resume; ...). Unknown names are refused.
 * Play is an activity start (Android does not let a broadcast receiver start one in the
 * background): the launcher presses Play once it is ready; test_start overrides the Start setting
 * for that launch only ("resume N": save-state slot N, "normal", "continue", "newgame").
 */
public class TestControl extends BroadcastReceiver {
    static final String PREFIX = "com.ff8recomp.test.";
    static final String EXTRA_PLAY = "test_play", EXTRA_START = "test_start";
    /** am start ... --ez test_steam_qr true: open the Steam sign-in (QR) dialog, to check its layout. */
    static final String EXTRA_STEAM_QR = "test_steam_qr";
    /** SCREEN --es size 640x480@240 (empty: off): the launcher laid out as on that screen, in a
     *  corner of this one, from its next start (a small-screen layout check, GitHub #47). */
    static final String TEST_SCREEN = "test_screen";
    /** am start ... --es test_profile NAME / --es test_setup ID: switch profile, use a ready-made
     *  setup (the launcher does it once it is ready: LauncherActivity.testProfiles). */
    static final String EXTRA_PROFILE = "test_profile", EXTRA_SETUP = "test_setup";

    // The launcher's settings and their types (LauncherActivity)
    private static final Map<String, Class<?>> TYPES = new HashMap<>();
    static {
        for (String k : new String[] { "fps", "renderer", "aspect", "perf", "speed", "touch_controls", "touch_dpad", "game_language", "gil", "resolution", "exp", "ap", "rumble", "panel_key", "touch_haptic", "touch_autohide", "touch_grid", "touch_float_l", "touch_float_r", "draw", "speed_steps", "miss_test_sc", "crt_style", "sharpen", "modcache_limit_mb" })
            TYPES.put(k, Integer.class);
        for (String k : new String[] { "crt_filter", "framegen", "show_fps", "no_encounters", "battle_plus", "bottom_screen", "portrait", "split", "side", "side_left",
                                       "menu_sounds", "quiet_build", "turbo", "analog_controls", "save_anywhere", "bottom_buttons", "autofire", "swap_screens",
                                       "touch_extra", "touch_lstick", "touch_float", "touch_single", "panel_button", "missables", "panel_dim", "guide_button", "hp_over_game", "ds_view", "ds_view_below", "battle_menu", "battle_menu_hide", "battle_menu_full", "cache_refresh", "modcache_clear_on_close", "pip", "catch_up", "quick_launch", "launcher_rotate" })
            TYPES.put(k, Boolean.class);
        TYPES.put("quickboot", String.class);
        TYPES.put("guide_app", String.class);          // "", gametwin, pixelguide (GuideApp, FF7Recomp #168)
        TYPES.put("touch_hidden", String.class);          // Buttons shown: "L2,R2,DPAD" hides these (FF7Recomp #88)
        TYPES.put("touch_layout", String.class);
        TYPES.put("touch_layout_square", String.class);   // a foldable's inner screen (#66)
        // Settings > Storage > Custom folder's path ("" = the app's own folder), switched without moving anything
        TYPES.put("slang_preset", String.class);       // RetroArch preset, relative to files/shaders ("" = off)
        TYPES.put("storage_custom", String.class);
        TYPES.put("storage_mods", String.class);        // Settings > Storage > Mods folder
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if (a == null || !a.startsWith(PREFIX)) return;
        SharedPreferences prefs = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        JSONObject out = new JSONObject();
        try {
            switch (a.substring(PREFIX.length())) {
            case "GET":
                break;
            case "SET": {
                Bundle b = intent.getExtras();
                SharedPreferences.Editor e = prefs.edit();
                JSONObject changed = new JSONObject();
                for (String k : b == null ? new java.util.HashSet<String>() : b.keySet()) {
                    Class<?> t = TYPES.get(k);
                    Object v = b.get(k);
                    if (k.startsWith(FfnxOptions.PREFIX) && FfnxOptions.known(k.substring(FfnxOptions.PREFIX.length()))) {
                        String s = v == null ? "" : String.valueOf(v).trim();   // "" puts it back to the default
                        if (s.isEmpty()) e.remove(k); else e.putString(k, s);
                        changed.put(k, s);
                        continue;
                    }
                    if (t == null) { out.put("error", "unknown setting " + k); continue; }
                    if (t == Integer.class) { int i = v instanceof Number ? ((Number) v).intValue() : Integer.parseInt(String.valueOf(v).trim()); e.putInt(k, i); changed.put(k, i); }
                    else if (t == Boolean.class) { boolean z = v instanceof Boolean ? (Boolean) v : Boolean.parseBoolean(String.valueOf(v).trim()); e.putBoolean(k, z); changed.put(k, z); }
                    else { String s = v == null ? "" : String.valueOf(v); if (s.equals("normal")) s = ""; e.putString(k, s); changed.put(k, s); }
                    if (k.equals("speed")) e.putBoolean("turbo", changed.optInt("speed", 1) > 1);
                }
                e.commit();
                out.put("set", changed);
                break;
            }
            case "STOP": {
                int pid = gamePid(ctx);
                if (pid > 0) android.os.Process.killProcess(pid);
                out.put("stopped", pid > 0);
                break;
            }
            case "EDITION": {
                // --es edition 2013|remastered: play that edition from now on; without it, which is here
                GameInstall gi = new GameInstall(ctx);
                String ed = intent.getStringExtra("edition");
                if (ed != null) {
                    if (!ed.equals(GameInstall.ED_2013) && !ed.equals(GameInstall.ED_REMASTERED)) throw new IllegalArgumentException("edition 2013 or remastered");
                    if (gamePid(ctx) > 0) throw new IllegalStateException("the game is running");
                    if (GameBuild.running || JobService.running != null) throw new IllegalStateException("building or downloading");
                    if (!gi.has(ed)) throw new IllegalStateException(ed + " is not on this device: " + gi.missingFiles(ed));
                    gi.activate(ed);
                }
                out.put("edition", gi.edition());
                for (String e : new String[] { GameInstall.ED_2013, GameInstall.ED_REMASTERED })
                    out.put(e, gi.has(e) ? new GameBuild(ctx, e).built() ? "built" : "here" : "no");
                break;
            }
            case "REPORT": {
                java.io.File zip = Reports.build(ctx, intent.getBooleanExtra("saves", false), intent.getBooleanExtra("state", false));
                java.io.File to = new java.io.File(Storage.root(ctx), "report-test.zip");
                try (java.io.InputStream in = new java.io.FileInputStream(zip); java.io.OutputStream o = new java.io.FileOutputStream(to)) {
                    byte[] buf = new byte[1 << 16];
                    for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n);
                }
                org.json.JSONArray names = new org.json.JSONArray();
                try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(to)) {
                    for (java.util.Enumeration<? extends java.util.zip.ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
                        java.util.zip.ZipEntry ze = en.nextElement();
                        names.put(ze.getName() + " " + ze.getSize());
                    }
                }
                out.put("report", to.getAbsolutePath());
                out.put("entries", names);
                break;
            }
            case "PROFILES": {
                // read only: the files the launcher writes (ModLibrary's profiles, Setups' list)
                java.io.File files = new GameInstall(ctx).files;
                ModLibrary lib = new ModLibrary(Storage.modsRoot(ctx));
                String active = lib.activeProfile();
                out.put("active", active);
                org.json.JSONArray ps = new org.json.JSONArray();
                for (String n : lib.profileNames()) {
                    JSONObject p = new JSONObject();
                    p.put("name", n);
                    p.put("written", lib.profileFile(n).isFile());
                    org.json.JSONArray ms = new org.json.JSONArray();
                    for (ModLibrary.Entry e : ModLibrary.readProfile(lib.profileFile(n)))
                        ms.put((e.enabled ? "on " : "off ") + (e.waiting() ? "waiting " + e.id + " " + e.name : e.path));
                    p.put("mods", ms);
                    ps.put(p);
                }
                out.put("profiles", ps);
                Setups st = new Setups(ctx, files);
                org.json.JSONArray ids = new org.json.JSONArray();
                for (Setups.Setup x : st.list) ids.put(x.id + " " + x.mods.size());
                out.put("setups", ids);
                out.put("community", st.communityUrl);
                break;
            }
            case "SCREEN": {
                String size = intent.getStringExtra("size");
                if (size == null || !(size.isEmpty() || size.matches("[0-9]+x[0-9]+@[0-9]+"))) throw new IllegalArgumentException("size WxH@DPI or empty");
                prefs.edit().putString(TEST_SCREEN, size).commit();
                out.put("screen", size);
                break;
            }
            case "STEAM_DOWNLOAD": {
                // --es dir ABS [--es edition 2013|remastered|lossless [--es branches public,lsfg-vk]] (lossless: into dir/framegen, as FrameGen.fromSteam): the game's (or Lossless Scaling's) files from Steam into that folder (not the game's own), in the background
                String dir = intent.getStringExtra("dir");
                if (dir == null || dir.isEmpty()) throw new IllegalArgumentException("dir is required");
                SteamLink link = new SteamLink(ctx);
                new Thread(() -> {
                    long t0 = System.currentTimeMillis();
                    try {
                        String edition = intent.getStringExtra("edition"), br = intent.getStringExtra("branches");
                        String r = FrameGen.STEAM.equals(edition)
                                ? FrameGen.fromSteam(link, new java.io.File(dir), w -> android.util.Log.i("FF7SteamFiles", "progress: " + w),
                                        br != null ? br.split(",") : FrameGen.BRANCHES)
                                : new SteamFiles(link).downloadGame(new java.io.File(dir),
                                w -> android.util.Log.i("FF7SteamFiles", "progress: " + w), new java.util.concurrent.atomic.AtomicBoolean(), edition);
                        android.util.Log.i("FF7SteamFiles", "test download done in " + (System.currentTimeMillis() - t0) / 1000 + " s: " + (r == null ? "ok" : r));
                    } catch (Throwable e) { android.util.Log.e("FF7SteamFiles", "test download failed", e); }
                }, "steam-test-download").start();
                out.put("download", dir);
                break;
            }
            case "STEAM_CLOUD": {
                // --es op list | sync | delete; sync: --es dir SAVES --es folder CLOUDFOLDER --es state FILE; delete: --es folder
                String op = intent.getStringExtra("op"), dir = intent.getStringExtra("dir"), folder = intent.getStringExtra("folder"),
                        st = intent.getStringExtra("state");
                if ("sync".equals(op) && (dir == null || folder == null || st == null || folder.equals(SteamFiles.CLOUD_FOLDER) || folder.isEmpty()))
                    throw new IllegalArgumentException("sync takes dir, state and a test folder");
                SteamLink link = new SteamLink(ctx);
                new Thread(() -> {
                    try {
                        SteamFiles sf = new SteamFiles(link);
                        String r = "sync".equals(op) ? sf.syncSaves(new java.io.File(dir), new java.io.File(st), "PC".equals(folder) ? SteamFiles.PC_FOLDER : folder).toString()
                                : "delete".equals(op) ? "deleted " + sf.deleteCloudFolder(folder) : sf.cloudListing();
                        for (String line : r.split("\n")) android.util.Log.i("FF7SteamFiles", "cloud " + op + ": " + line);
                        android.util.Log.i("FF7SteamFiles", "cloud " + op + " done");
                    } catch (Throwable e) { android.util.Log.e("FF7SteamFiles", "cloud " + op + " failed", e); }
                }, "steam-test-cloud").start();
                out.put("cloud", op);
                break;
            }
            default:
                out.put("error", "unknown action " + a);
            }
            JSONObject all = new JSONObject();
            for (Map.Entry<String, ?> en : prefs.getAll().entrySet())
                if (TYPES.containsKey(en.getKey()) || en.getKey().startsWith(FfnxOptions.PREFIX)) all.put(en.getKey(), en.getValue());
            out.put("settings", all);
            out.put("game_running", gamePid(ctx) > 0);
        } catch (Exception ex) {
            try { out.put("error", ex.toString()); } catch (Exception ignored) { }
        }
        setResultCode(out.has("error") ? 1 : 0);
        setResultData(out.toString());
    }

    /** A launcher setting (not the Steam sign-in or other private state): Report a problem lists these. */
    static boolean isSetting(String key) { return TYPES.containsKey(key); }

    /** The game's process (":game"), or 0 (also the launcher's Quit). */
    static int gamePid(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        if (am.getRunningAppProcesses() == null) return 0;
        for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses())
            if (p.processName.endsWith(":game")) return p.pid;
        return 0;
    }
}
