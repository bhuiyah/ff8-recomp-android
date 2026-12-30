package com.ff8recomp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;

/**
 * The app's entry point: game files, mods (order, on/off, options; FF8: hidden for now),
 * settings, Play. Driven by the Thor's pad (D-pad moves focus, A confirms, B goes back,
 * Start plays) or by touch. The game runs in its own process (GameActivity, ":game"), so
 * quitting it lands back here and Play can start a fresh one.
 */
public class LauncherActivity extends Activity {
    // ---- features carried over from FF7Recomp that do not fit FF8 yet: off, so the player never
    // sees them (the code stays for when they are ported)
    /** FF8: not yet. Achievements page (FF7's achievement list; FFNx's achievement code is FF7's).
     *  Steam sign-in itself stays: Download from Steam uses it. */
    static final boolean ACHIEVEMENTS = false;
    /** RetroAchievements' own FF8 set (FF7Recomp 2.0.33-2.0.39), Casual mode: the Achievements page
     *  shows it (without FF7's local set while ACHIEVEMENTS is off). */
    static final boolean RETRO_ACHIEVEMENTS = true;
    /** Steam achievements: FFNx's FF8 achievement code, unlocks sent to the Steam account
     *  (SteamLink.java), for the edition installed. Settings > Steam shows them. */
    static final boolean STEAM_ACHIEVEMENTS = true;
    /** FF8: not yet. Steam Cloud save sync (FF7's save files and cloud folder). */
    static final boolean CLOUD_SAVES = false;
    /** FF8: not yet. Game boosters: speed, random battles, battle enhancement, save anywhere,
     *  gil / EXP / AP (src/ffnx_port/boosters.cpp pokes FF7's memory). boosters.txt gets neutral values. */
    static final boolean BOOSTERS = false;
    /** Mods, Get mods, Downloads and the mod catalog: Junction VIII's (ModCatalog), applied by the same
     *  overlay as 7th Heaven's (src/mods); both editions (the Remastered through FFNx's main.zzz overrides). */
    static final boolean MODS = true;
    /** FF8: not yet. Import / Export saves (PsxSaves: FF7 PC saves and PlayStation FF7 memory cards). */
    static final boolean SAVE_IMPORT = false;
    /** The launcher's menu sounds (Sfx: FF8's own menu sounds from the 2013 release's Data/Sound or the
     *  Remastered's other.zzz; GitHub #30). Settings has a switch for them. */
    static final boolean MENU_SOUNDS = true;
    /** FF8: not yet. The second screen's panels (CompanionView: FF7's party, materia, limit, map)
     *  and the layouts built on them (portrait, split, side by side, swap screens). */
    static final boolean SECOND_SCREEN = true;     // FF8: companion_ff8.cpp + CompanionView (Junction, Magic, GF, Items, Cards)
    /** FF8: not yet. Controller extras that follow FF7's state: FFNx's analogue controls, hold
     *  confirm to repeat in battles, rumble (src/ffnx_port/rumble.cpp). */
    static final boolean FF7_CONTROLLER_EXTRAS = false;
    /** FF8's frame limiter (FFNx ff8_fps_limiter). The game counts frames, and FFNx scales nothing: at a
     *  higher rate everything happens faster (2, 30 FPS battles: battles at twice the speed; 3, 60 FPS:
     *  four times). 1 is the game's own speed; frame generation is what makes it smooth. */
    private static final int FPS_DEFAULT = 1;

    private static final int PICK_GAME = 1, PICK_IRO = 2, PICK_FOLDER = 3, PICK_PSX = 4, PICK_STORAGE = 5, PICK_LOSSLESS = 6, PICK_CHOCOBO = 7, PICK_SHORTCUT_ICON = 8, PICK_MODS_FOLDER = 9;
    /** What the All files access detour was for: PICK_STORAGE (Custom folder) or PICK_MODS_FOLDER. */
    private int accessFor = PICK_STORAGE;
    /** Settings > Storage > Custom folder sent the player to grant All files access: pick the folder when they are back. */
    private boolean wantStorageFolder;

    /** Back with All files access: a custom folder that only lacked it is usable again (restart
     *  into it), else pick the folder. */
    private void storageAccessBack() {
        wantStorageFolder = false;
        if (!Storage.allFilesAccess(this)) return;
        if (accessFor == PICK_MODS_FOLDER) {
            if (Storage.modsCustom(this) != null && Storage.modsProblem(this) == null) restartLauncher();
            else pick(PICK_MODS_FOLDER);
            return;
        }
        if (Storage.place(this) == Storage.CUSTOM && Storage.customProblem(this) == null) restartLauncher();
        else pick(PICK_STORAGE);
    }
    // FF7-style menus: blue gradient windows with a light double border, white text with a drop
    // shadow, cyan labels, a pointing-glove cursor (HandCursor.java) on the menu.
    private static final int BG = 0xFF050506, ACCENT = 0xFFF2E27C, TEXT = 0xFFFFFFFF, DIM = 0xFFCDCDCD;   // FF8's menu: grey windows (2026-12-19 redesign)
    private static final int WIN_TOP = 0xFF6C6C6C, WIN_BOTTOM = 0xFF353535;          // windows
    private static final int BTN_TOP = 0xFF585858, BTN_BOTTOM = 0xFF2C2C2C;          // buttons
    private static final int HOT_TOP = 0xFF9C9C9C, HOT_BOTTOM = 0xFF5C5C5C;          // focused / on
    private final java.util.Map<String, Button> nav = new java.util.HashMap<>();

    private GameInstall install;
    private ModLibrary library;
    private SaveStates states;
    private ModCatalog catalog;
    private ModDownloader downloader;
    private DownloadQueue queue;
    // one catalog / downloader / queue per process: downloads outlive a recreated activity
    private static ModCatalog sCatalog;
    private static boolean sQuickLaunched;   // Quick Launch already started the game in this app process (FF7Recomp #118)
    private static ModDownloader sDownloader;
    private static DownloadQueue sQueue;
    private Button downloadsButton;
    private Button settingsButton;                 // shows a dot when an FF7Recomp update is out
    /** Settings' table of contents in the left menu: one entry per heading of the page; the
     *  section in view is highlighted as the page scrolls, a tap scrolls to its heading. */
    private LinearLayout settingsToc, settingsSide, mainMenu;
    private Button settingsBack;
    // portrait launcher (Settings > Display > Launcher rotation, FF7Recomp #117): the menu across the top
    private LinearLayout launcherRoot, launcherSide, launcherRight;
    private android.widget.HorizontalScrollView sideScrollH;
    private boolean launcherPortrait;
    private ScrollView sideScroll;                 // the left side; back at the top when the windows swap
    private String pageBeforeSettings = "game";   // where Back from Settings goes
    private java.util.List<TextView> tocHeadings;  // heading() adds to it while settingsPage() runs
    private final java.util.List<Button> tocEntries = new java.util.ArrayList<>();
    private int tocCurrent = -1;
    private String queueSig = "";                            // ids+states the page was built with
    private final java.util.Map<String, LinearLayout> actionSlots = new java.util.HashMap<>();   // Get mods rows
    private final java.util.Map<DownloadQueue.Item, Object[]> progressViews = new java.util.HashMap<>(); // Downloads page
    private String catQuery = "", catCategory = null;      // the Get mods page's filters
    private boolean catInstalledOnly;
    private boolean catLatest, catUpdates;                 // Get mods > Latest / Updates (FF7Recomp #94)
    private boolean catSetups;                             // Get mods > Setups: ready-made setups (FF7Recomp 2.0)
    private Setups setups;
    private Community community;                           // Get mods > Community: setups players shared (FF7Recomp 2.0)
    private boolean catCommunity, communityNewest;
    private final java.util.Map<String, android.graphics.Bitmap> previews = new java.util.HashMap<>();
    private SharedPreferences prefs;
    private FrameLayout content;
    private TextView status;
    private Button playButton;
    private String page = "mods";
    private boolean busy;
    private GameBuild build;

    /** A small screen (under 600dp wide, such as a 640x480 handheld): the launcher is drawn a
     *  little smaller and its button rows wrap, so nothing is cut off on the right (GitHub #47). */
    private boolean smallScreen;
    private static final int SMALL_WIDTH_DP = 600, COMPACT_WIDTH_DP = 560;
    /** TestControl SCREEN: the launcher laid out as on another screen, in a corner of this one. */
    private int testW, testH;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        android.util.DisplayMetrics dm = base.getResources().getDisplayMetrics();
        int wPx = Math.max(dm.widthPixels, dm.heightPixels), dpi = dm.densityDpi;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)x(\\d+)@(\\d+)")
                .matcher(base.getSharedPreferences("launcher", MODE_PRIVATE).getString(TestControl.TEST_SCREEN, ""));
        if (m.matches()) {
            testW = Integer.parseInt(m.group(1));
            testH = Integer.parseInt(m.group(2));
            wPx = Math.max(testW, testH);
            dpi = Integer.parseInt(m.group(3));
        }
        if (wPx * 160f / dpi >= SMALL_WIDTH_DP) {
            if (testW == 0) return;
        } else smallScreen = true;
        // a little more room: the screen as about 560dp wide (text 13sp is then still 15 pixels or more)
        int want = smallScreen ? Math.max(120, Math.round(wPx * 160f / COMPACT_WIDTH_DP)) : dpi;
        if (want < dpi || testW > 0) {
            android.content.res.Configuration o = new android.content.res.Configuration();
            o.densityDpi = Math.min(want, dpi);
            applyOverrideConfiguration(o);
        }
    }

    // ---- FF7's menu sounds (Sfx.java, from the player's game files)
    private Sfx sfx;
    private long lastNavKey;
    /** On every click of a view theme() passed: the game's confirm sound. Android calls a view's
     *  accessibility delegate on each performClick, with accessibility on or off. */
    private final View.AccessibilityDelegate clickSound = new View.AccessibilityDelegate() {
        @Override public void sendAccessibilityEvent(View host, int type) {
            if (type == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED) sound(Sfx.OK);
            super.sendAccessibilityEvent(host, type);
        }
    };

    // ---- updates (Updater.java)
    private TextView updateLine;                   // Settings page: the updater's status
    private String updateShown = "";

    /** Check GitHub for a newer release: when the launcher opens (every 6 hours at most) or on
     *  "Check now". A newer one is offered once per version; Settings keeps the button. */
    private void checkUpdates(boolean asked) {
        if (Updater.busy) return;
        if (!asked && System.currentTimeMillis() - prefs.getLong("update_checked", 0) < 6 * 3600_000L) {
            if (Updater.available != null) offerUpdate(false);
            return;
        }
        Updater.busy = true;
        Updater.status = "Checking for updates";
        new Thread(() -> {
            String msg;
            try {
                Updater.Release r = Updater.check(this);
                prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply();
                msg = r != null ? "Version " + r.version + " is available" : "You have the latest version";
            } catch (Exception e) {
                msg = "Could not check for updates: " + e.getMessage();
            }
            final String m = msg;
            Updater.status = m;
            Updater.busy = false;
            runOnUiThread(() -> {
                updateStatus();
                if (updateLine != null) updateLine.setText(m);
                if (Updater.available != null) offerUpdate(asked);
                else if (asked) refresh();
            });
        }, "update-check").start();
    }

    private void offerUpdate(boolean asked) {
        Updater.Release r = Updater.available;
        if (r == null || isFinishing()) return;
        if (!asked && (r.version.equals(prefs.getString("update_skipped", "")) || r.version.equals(updateShown))) return;
        updateShown = r.version;
        String notes = r.notes.replaceAll("(?m)^#+\\s*", "").replaceAll("\\*\\*", "").trim();
        if (notes.length() > 900) notes = notes.substring(0, 900) + "…";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Update available: " + r.version)
                .setMessage("You have " + Updater.installedVersion(this) + ". Your game files, mods and saves stay.\n\n" + notes)
                .setPositiveButton("Update now", (d, w) -> installUpdate())
                .setNegativeButton("Later", null)
                .setNeutralButton("Skip this version", (d, w) -> prefs.edit().putString("update_skipped", r.version).apply())
                .show());
    }

    private void installUpdate() {
        Updater.Release r = Updater.available;
        if (r == null || Updater.busy) return;
        if (GameBuild.running || JobService.running != null) { toastDialog("Not now: the game is being built or downloaded. Update when it is done."); return; }
        Updater.busy = true;
        new Thread(() -> {
            try {
                Updater.install(this, r);           // the system then asks to confirm
            } catch (Exception e) {
                Updater.busy = false;
                Updater.percent = -1;
                Updater.status = "Update failed: " + e.getMessage();
                runOnUiThread(() -> toastDialog(Updater.status));
            }
        }, "update").start();
        show("settings");
    }

    private void sound(int id) {
        if (sfx != null) sfx.play(id);
    }

    /** The cursor sound when the D-pad moves focus (not when a page rebuild moves it). */
    private void cursorOnFocus(View decor) {
        decor.getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> {
            if (was != null && now != null && was != now && System.currentTimeMillis() - lastNavKey < 400) sound(Sfx.CURSOR);
        });
    }

    private void loadSounds() {
        if (!MENU_SOUNDS) return;   // sfx stays null: sound() plays nothing
        if (sfx != null && sfx.isReady() && sfx.profileStamp == library.profile.lastModified()) {
            sfx.enabled = prefs.getBoolean("menu_sounds", true);
            return;
        }
        if (sfx != null) sfx.release();
        sfx = new Sfx(this, install.game, library.profile);   // the mods' sounds win, as in the game
        sfx.enabled = prefs.getBoolean("menu_sounds", true);
    }
    private android.widget.ProgressBar buildBar;   // Game files page, while building
    private TextView buildLine;
    private TextView jobLine;                      // Game files page, while JobService works
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean wasBuilding, wasJob;
    private final Runnable buildTick = new Runnable() {
        @Override public void run() {
            if (updateLine != null && !updateLine.getText().toString().equals(updateText())) updateLine.setText(updateText());
            if (JobService.running != null) {
                if (jobLine != null && JobService.status != null && !jobLine.getText().toString().equals(JobService.status)
                        && !jobLine.getText().toString().equals("Pausing…")) jobLine.setText(JobService.status);
                if (!wasJob) { wasJob = true; refresh(); }
            } else if (wasJob) {
                wasJob = false;
                refresh();
                // how it ended, when it did not go on to the build and is not waiting for Continue
                String m = JobService.status;
                if (!GameBuild.running && JobService.pending(LauncherActivity.this) == null && m != null && !m.isEmpty()) {
                    toastDialog(m + ((m.contains("no FF8_EN.exe") || m.contains("was not found")) ? "\n\n" + GAMENATIVE_HINT : ""));
                    JobService.status = "";
                }
            }
            if (GameBuild.running) {
                if (buildBar != null) { buildBar.setIndeterminate(GameBuild.percent <= 0); buildBar.setProgress(GameBuild.percent); }
                if (buildLine != null) buildLine.setText(GameBuild.stage + " · " + GameBuild.percent + "%");
                updateStatus();
                wasBuilding = true;
            } else if (wasBuilding) {
                wasBuilding = false;
                refresh();
            }
            ticker.postDelayed(this, 500);
        }
    };

    private String updateText() {
        return Updater.percent >= 0 ? Updater.status + " · " + Updater.percent + "%" : Updater.status;
    }

    /** The game can start: files imported and libff8.so built for this device. */
    private boolean ready() {
        return install.hasGame() && build.built() && !GameBuild.running && JobService.running == null;
    }

    /** The process's catalog, downloader and download queue (made once; also by QueueService
     *  when its notification's Continue runs without the launcher). */
    static synchronized DownloadQueue queueFor(android.content.Context c) {
        if (sQueue == null) {
            final File files = new GameInstall(c).files, modsRoot = Storage.modsRoot(c);   // may be its own folder
            sCatalog = new ModCatalog(files, modsRoot);
            sCatalog.rebuild();
            sDownloader = new ModDownloader(modsRoot, new ModLibrary(modsRoot).dir);
            sQueue = new DownloadQueue(c, sCatalog, sDownloader, new File(modsRoot, "downloads"), (m, file, wasUpdate) -> {
                // a new mod is switched on (the library lists new files last, off); an update
                // keeps its place, state and options
                if (wasUpdate) return;
                ModLibrary l = new ModLibrary(modsRoot);
                l.load();
                // a ready-made setup waiting for it: its place, state and options in that profile (FF7Recomp 2.0)
                try { if (l.placeDownloaded(m.id, file)) return; } catch (Exception e) { android.util.Log.w("FF7Recomp", "setup placement: " + e); }
                for (ModLibrary.Mod lm : l.mods) if (lm.file.equalsIgnoreCase(file)) lm.enabled = true;
                try { l.save(); } catch (Exception ignored) { }
            });
            sQueue.restore();
        }
        return sQueue;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Reports.keepJavaCrashes(this);
        install = new GameInstall(this);
        build = new GameBuild(this);
        Storage.exportEnv(this);                       // the conflict check and trimmer read mods natively
        library = new ModLibrary(Storage.modsRoot(this));
        queueFor(this);
        catalog = sCatalog;
        setups = new Setups(this, install.files);
        community = new Community(getSharedPreferences("launcher", MODE_PRIVATE), install.files);
        downloader = sDownloader;
        queue = sQueue;
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        // 30 FPS battles was the default, and 60 FPS a choice, without saying that they speed the game up
        if (!prefs.getBoolean("fps_speed_known", false))
            prefs.edit().putBoolean("fps_speed_known", true).putInt("fps", Math.min(prefs.getInt("fps", FPS_DEFAULT), FPS_DEFAULT)).apply();
        if (Storage.sdMissing(this))
            new android.os.Handler(getMainLooper()).post(() -> toastDialog("Your game files are on the SD card, which is "
                    + "not inserted. Insert it and open FF8Recomp again (Settings > Storage moves them back to internal "
                    + "storage)."));
        String customProblem = Storage.customProblem(this);
        if (customProblem != null)
            new android.os.Handler(getMainLooper()).post(() -> toastDialog(customProblem + ". Until that is fixed the "
                    + "launcher uses the app's own folder in internal storage, so your game files, mods and saves are "
                    + "missing. Settings > Storage > Custom folder asks for the access again."));
        String modsProblem = customProblem == null ? Storage.modsProblem(this) : null;
        if (modsProblem != null)
            new android.os.Handler(getMainLooper()).post(() -> toastDialog(modsProblem + ". Until that is fixed your mods "
                    + "are missing and the game starts without them. Settings > Storage > Mods folder asks for the access "
                    + "again, or moves the mods back."));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(BG);
        int pad = smallScreen ? dp(8) : dp(24);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout side = new LinearLayout(this);
        launcherSide = side;
        side.setOrientation(LinearLayout.VERTICAL);
        side.setPadding(0, 0, smallScreen ? dp(8) : dp(14), 0);
        TextView title = text("FINAL FANTASY VIII", smallScreen ? 13 : 17, TEXT);
        title.setTypeface(Typeface.create("serif", Typeface.BOLD));
        title.setLetterSpacing(0.04f);
        title.setSingleLine(true);
        side.addView(title);
        side.addView(text("native ARM64 · FFNx · Vulkan", smallScreen ? 10 : 11, ACCENT));
        side.addView(space(smallScreen ? 4 : 10));
        // the command window, Play first (the cursor starts there)
        LinearLayout menu = column();
        menu.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        menu.setPadding(dp(smallScreen ? 4 : 8), dp(6), dp(smallScreen ? 4 : 8), dp(6));
        playButton = menuItem("Play", "home");
        playButton.setTextSize(smallScreen ? 16 : 19);
        playButton.setTypeface(Typeface.DEFAULT_BOLD);
        menu.addView(playButton);
        // 2026-12-19 redesign (the user): seven entries; what was its own entry is a tab now (L1 / R1)
        if (MODS) {
            downloadsButton = menuItem("Mods", "mods");
            menu.addView(downloadsButton);
        }
        menu.addView(menuItem("Saves", "states"));
        settingsButton = menuItem("Settings", "settings");
        menu.addView(settingsButton);
        menu.addView(menuItem("Controls", "controls"));
        menu.addView(menuItem("Game", "game"));
        menu.addView(menuItem("Help", "report"));
        for (String[] h : MENU_HELP) { Button mb = nav.get(h[0]); if (mb != null) helpOf.put(mb, h[1]); }
        side.addView(menu, new LinearLayout.LayoutParams(dp(smallScreen ? 152 : 200), ViewGroup.LayoutParams.WRAP_CONTENT));
        mainMenu = menu;
        // Settings opens as a page of its own: this window takes the menu's place, a Back entry
        // (B / Back too) and the page's sections, the table of contents
        settingsSide = column();
        settingsSide.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        settingsSide.setPadding(dp(smallScreen ? 4 : 8), dp(6), dp(smallScreen ? 4 : 8), dp(6));
        settingsBack = menuItem("‹  Back", null);
        settingsBack.setTextSize(smallScreen ? 15 : 18);
        settingsBack.setTypeface(Typeface.DEFAULT_BOLD);
        settingsBack.setOnClickListener(v -> leaveSettings());
        settingsSide.addView(settingsBack);
        TextView sTitle = text("Settings", smallScreen ? 12 : 13, ACCENT);
        sTitle.setPadding(dp(8), dp(2), 0, dp(2));
        settingsSide.addView(sTitle);
        settingsToc = column();
        settingsSide.addView(settingsToc);
        settingsSide.setVisibility(View.GONE);
        side.addView(settingsSide, new LinearLayout.LayoutParams(dp(smallScreen ? 152 : 200), ViewGroup.LayoutParams.WRAP_CONTENT));
        // the menu scrolls when it is taller than the screen
        sideScroll = new ScrollView(this);
        sideScroll.setVerticalScrollBarEnabled(false);
        sideScroll.addView(side);
        root.addView(sideScroll, new LinearLayout.LayoutParams(dp(smallScreen ? 160 : 214), ViewGroup.LayoutParams.MATCH_PARENT));
        launcherPortrait = false;                // as built: landscape (arrangeLauncher turns it for portrait)

        // right: the info bar (FF7's one-line help window) over the page's window
        LinearLayout right = column();
        launcherRight = right;
        launcherRoot = root;
        status = text("", smallScreen ? 12 : 14, TEXT);
        status.setBackground(window(WIN_TOP, WIN_BOTTOM, 8));
        status.setPadding(dp(smallScreen ? 10 : 16), dp(smallScreen ? 4 : 8), dp(smallScreen ? 10 : 16), dp(smallScreen ? 4 : 8));
        status.setMaxLines(3);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        right.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        right.addView(space(smallScreen ? 6 : 10));
        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setVisibility(View.GONE);
        right.addView(tabBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content = new FrameLayout(this);
        content.setBackground(window(WIN_TOP, WIN_BOTTOM, 10));
        if (smallScreen) content.setPadding(dp(10), dp(8), dp(10), dp(8));
        else content.setPadding(dp(22), dp(18), dp(22), dp(18));
        right.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        if (testW > 0) {   // TestControl SCREEN: that screen's size, in the top-left corner
            FrameLayout outer = new FrameLayout(this);
            outer.setBackgroundColor(0xFF303030);
            outer.addView(root, new FrameLayout.LayoutParams(Math.max(testW, testH), Math.min(testW, testH)));
            setContentView(outer);
        } else setContentView(root);
        theme(root);
        cursorOnFocus(getWindow().getDecorView());
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener((was, now) -> showHelp(now));
        hideSystemBars();
        applyLauncherRotation();
        arrangeLauncher(getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT);
        show(ready() ? "home" : "game");
        // Quick Launch (FF7Recomp #118): Play once when the app is opened from the home screen (not
        // when the launcher is rebuilt, or the game is left back to it)
        Intent li = getIntent();
        if (state == null) openProfileShortcut(li);   // a profile's home-screen shortcut (FF7Recomp #119)
        if (state == null && !sQuickLaunched && prefs.getBoolean("quick_launch", false) && li != null
                && Intent.ACTION_MAIN.equals(li.getAction()) && !li.getBooleanExtra(TestControl.EXTRA_PLAY, false)) {
            sQuickLaunched = true;
            ticker.postDelayed(() -> { if (!busy && install.hasGame() && ready() && TestControl.gamePid(this) <= 0) play(); }, 300);
        }
        // catalogs older than a day are fetched quietly in the background (as 7th Heaven does)
        if (MODS) new Thread(() -> { catalog.refresh(false); setups.refresh(); runOnUiThread(this::refresh); }).start();
        playButton.requestFocus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemBars();
        if (wantStorageFolder) storageAccessBack();   // back from Android's All files access screen
        queue.setListener(this::queueChanged);
        loadSounds();
        refresh();
        checkUpdates(false);
        ticker.removeCallbacks(buildTick);
        ticker.post(buildTick);
        testPlay(getIntent(), 0);
        testProfiles(getIntent(), 0);
        front = true;
        clearTries = 0;
        clearModCacheAfterGame();
        if (cloudAfterGame && !busy && cloudSaves() && TestControl.gamePid(this) <= 0) {
            cloudAfterGame = false;
            new Thread(() -> {
                String m = syncCloudSaves();
                runOnUiThread(() -> { refresh(); if (m != null) toastDialog(m); });
            }, "cloud-saves").start();
        }
        // Steam achievements the game earned (files/steam/pending.txt) go to Steam from here, once
        // the game has closed: not from the game's process while it plays (a Steam connection
        // there corrupted the game's memory in battles: docs/NOTES.md 2026-11-22)
        if (STEAM_ACHIEVEMENTS && !busy && steam().signedIn() && steam().waiting() > 0 && TestControl.gamePid(this) <= 0) {
            new Thread(() -> {
                try {
                    java.util.List<String> got = steam().sync();
                    if (!got.isEmpty()) android.util.Log.i("FF8Steam", "after the game, sent: " + got);
                } catch (Exception e) {
                    android.util.Log.w("FF8Steam", "after the game, waiting for the next try: " + SteamLink.message(e));
                }
                runOnUiThread(this::refresh);
            }, "steam-after-game").start();
        }
        // RetroAchievements unlocks (achievements/ra-pending.txt, Casual) the same way: from here once
        // the game has closed (FF7Recomp sends them while playing; FF8 keeps its game process off the network)
        if (RETRO_ACHIEVEMENTS && !busy && TestControl.gamePid(this) <= 0) {
            RetroAchievementsLink link = ra();
            if (link.signedIn() && !link.signInExpired() && link.waiting() > 0) new Thread(() -> {
                try {
                    java.util.List<String> got = link.sync();
                    if (!got.isEmpty()) android.util.Log.i(RetroAchievementsLink.TAG, "after the game, sent: " + got);
                } catch (Exception e) {
                    android.util.Log.w(RetroAchievementsLink.TAG, "after the game, waiting for the next try: " + e.getMessage());
                }
                runOnUiThread(this::refresh);
            }, "ra-after-game").start();
        }
        Intent ti = getIntent();
        if (ti != null && ti.getBooleanExtra(TestControl.EXTRA_STEAM_QR, false)) {
            ti.removeExtra(TestControl.EXTRA_STEAM_QR);
            steamSignIn();   // layout check; Cancel leaves the current sign-in untouched
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openProfileShortcut(intent);
    }

    /** TestControl's PLAY (adb): press Play once the launcher is ready, with its Start override. */
    private void testPlay(Intent i, int tries) {
        if (i == null || !i.getBooleanExtra(TestControl.EXTRA_PLAY, false)) return;
        if (busy || !install.hasGame() || !ready()) {
            if (tries < 40) ticker.postDelayed(() -> testPlay(i, tries + 1), 250);
            return;
        }
        i.removeExtra(TestControl.EXTRA_PLAY);
        String start = i.getStringExtra(TestControl.EXTRA_START);
        play(start == null ? null : start.equals("normal") ? "" : start);
    }

    @Override
    protected void onPause() {
        super.onPause();
        queue.setListener(null);
        ticker.removeCallbacks(buildTick);
        front = false;
    }

    // ------------------------------------------------------------------- pages
    private void show(String which) {
        boolean entering = "settings".equals(which) && !"settings".equals(page);
        if (entering && page != null) pageBeforeSettings = page;
        page = which;
        refresh();
        if (entering && settingsBack != null) settingsBack.requestFocus();
    }

    /** Back from the Settings page to the launcher's menu and the page before it. */
    private void leaveSettings() {
        show(pageBeforeSettings == null || pageBeforeSettings.equals("settings") ? "game" : pageBeforeSettings);
        if (settingsButton != null) settingsButton.requestFocus();
    }

    @Override
    public void onBackPressed() {
        if ("settings".equals(page) && settingsGroup != null) { closeSettingsGroup(); return; }
        Button entry = nav.get(menuOf(page));
        if (entry != null && !entry.hasFocus()) { entry.requestFocus(); return; }   // B: back to the menu first
        super.onBackPressed();
    }

    private void refresh() {
        // only the cached mod info here: opening every archive (a large library on an SD card)
        // took longer than Android lets the UI thread wait (GitHub #57); the rest is read in
        // the background, then the page is rebuilt
        long t0 = android.os.SystemClock.uptimeMillis();
        if (!library.load(true)) warmMods();
        long ms = android.os.SystemClock.uptimeMillis() - t0;
        if (ms > 100) android.util.Log.w("FF7Recomp", "mod list took " + ms + " ms on the UI thread");
        catalog.prune(library.dir);
        if (!build.edition.equals(install.edition())) build = new GameBuild(this);   // switched editions
        updateStatus();
        playButton.setEnabled(ready() && !busy);
        // the same page rebuilt (a mod switched on or off, moved, a setting changed): the focused
        // view goes away with it, and Android put the controller cursor back on Play (GitHub #47)
        final String keepFocus = page.equals(shownPage) ? focusKey() : null;
        // and where it was on the screen: lines above it can change height (a conflict note
        // comes or goes), which moved the list under the cursor (GitHub #47)
        final int focusOffset = keepFocus == null ? Integer.MIN_VALUE : focusOffset();
        content.removeAllViews();
        actionSlots.clear();
        progressViews.clear();
        updateLine = null;
        queueSig = queueSignature();
        // the same page again (a mod switched on or off, a setting changed): keep its scroll
        // position, not back to the top (GitHub #32)
        // a page that is switched off (FF8: not yet) shows Game files instead
        if (!MODS && (page.equals("mods") || page.equals("catalog") || page.equals("downloads"))
                || !ACHIEVEMENTS && !RETRO_ACHIEVEMENTS && page.equals("achievements")) page = "game";
        final int keepY = page.equals(shownPage) ? scrollY : 0;
        shownPage = page;
        switch (page) {
            case "downloads": content.addView(downloadsPage()); break;
            case "settings": content.addView(settingsPage()); break;
            case "home": content.addView(homePage()); break;
            case "controls": content.addView(shortcutsPage()); break;
            case "buttons": content.addView(scroll(sectionsColumn("Controller"))); break;
            case "onscreen": content.addView(scroll(sectionsColumn("On-screen controls"))); break;
            case "cloud": content.addView(scroll(sectionsColumn("Steam Cloud saves"))); break;
            case "states": content.addView(statesPage()); break;
            case "achievements": content.addView(achievementsPage()); break;
            case "game": content.addView(gamePage()); break;
            case "chocobo": content.addView(chocoboPage()); break;
            case "report": content.addView(reportPage()); break;
            case "catalog": content.addView(catalogPage()); break;
            default: content.addView(modsPage()); break;
        }
        for (java.util.Map.Entry<String, Button> e : nav.entrySet()) e.getValue().setSelected(e.getKey().equals(menuOf(page)));
        fillTabs();
        theme(content);
        final View refocused = keepFocus == null ? null : restoreFocus(keepFocus);
        scrollY = keepY;
        final boolean toc = false;   // Settings has groups now, not a table of contents (2026-12-19)
        settingsToc.removeAllViews();
        tocEntries.clear();
        final boolean wasToc = settingsSide.getVisibility() == View.VISIBLE;
        settingsSide.setVisibility(toc ? View.VISIBLE : View.GONE);
        // the contents scrolled the left side along: the menu came back scrolled down, the title cut off
        if (wasToc != toc) sideScroll.post(() -> sideScroll.scrollTo(0, 0));
        mainMenu.setVisibility(toc ? View.GONE : View.VISIBLE);
        tocHeadings = null;
        showHelp(getCurrentFocus());
        if (content.getChildCount() > 0 && content.getChildAt(0) instanceof ScrollView) {
            ScrollView sv = (ScrollView) content.getChildAt(0);
            sv.setOnScrollChangeListener((v, x, y, ox, oy) -> { scrollY = y; if (toc) markSettingsToc(sv, y); });
            // before the rebuilt page's first frame: a post() ran after it, so the list showed a
            // frame at the top and jumped back (a mod switched on or off, #32)
            if (keepY > 0 || refocused != null && focusOffset != Integer.MIN_VALUE) sv.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    sv.getViewTreeObserver().removeOnPreDrawListener(this);
                    int y = refocused != null && focusOffset != Integer.MIN_VALUE ? topIn(refocused, sv) : Integer.MIN_VALUE;
                    sv.scrollTo(0, y != Integer.MIN_VALUE ? Math.max(0, y - focusOffset) : keepY);
                    if (refocused != null && refocused.getWidth() > 0)   // a moved mod stays in view
                        refocused.requestRectangleOnScreen(new android.graphics.Rect(0, 0, refocused.getWidth(), refocused.getHeight()), true);
                    return true;
                }
            });
        }
    }

    private String shownPage;
    private int scrollY;

    /** The focused view's top, from the top of the page's visible part (refresh() keeps it). */
    private int focusOffset() {
        View f = getCurrentFocus();
        if (f == null || content.getChildCount() == 0 || !(content.getChildAt(0) instanceof ScrollView)) return Integer.MIN_VALUE;
        ScrollView sv = (ScrollView) content.getChildAt(0);
        int y = topIn(f, sv);
        return y == Integer.MIN_VALUE ? y : y - sv.getScrollY();
    }

    /** v's top inside the scroll view's content, or MIN_VALUE when v is not in it. */
    private static int topIn(View v, ScrollView sv) {
        int y = 0;
        for (View c = v; c != sv; ) {
            y += c.getTop();
            if (!(c.getParent() instanceof View)) return Integer.MIN_VALUE;
            c = (View) c.getParent();
        }
        return y;
    }

    /** Where the focus is inside the page: a view's "focus:" tag, else its child-index path. */
    private String focusKey() {
        View f = getCurrentFocus();
        if (f == null) return null;
        StringBuilder path = new StringBuilder();
        for (View v = f; v != content; ) {
            if (v.getTag() instanceof String && ((String) v.getTag()).startsWith("focus:") && path.length() == 0)
                return (String) v.getTag();
            if (!(v.getParent() instanceof ViewGroup)) return null;   // not in the page
            ViewGroup g = (ViewGroup) v.getParent();
            path.insert(0, "/" + g.indexOfChild(v));
            v = g;
        }
        return path.toString();
    }

    /** Focus the rebuilt page's view for a focusKey(); else its first focusable, not Play. */
    private View restoreFocus(String key) {
        View t = null;
        if (key.startsWith("focus:")) t = content.findViewWithTag(key);
        else {
            t = content;
            for (String part : key.substring(1).split("/")) {
                int i;
                try { i = Integer.parseInt(part); } catch (NumberFormatException e) { t = null; break; }
                if (!(t instanceof ViewGroup) || i >= ((ViewGroup) t).getChildCount()) { t = null; break; }
                t = ((ViewGroup) t).getChildAt(i);
            }
        }
        if (t != null && t.isFocusable() && t.isEnabled() && t.requestFocus()) return t;
        content.requestFocus();
        return null;
    }

    /** Mods, laid out like FF9Recomp's (the user's wish): a note, one row of buttons, then a row
     *  per mod with its on/off box, its place in the load order and small buttons. The mods that
     *  are on come first, in load order, then the ones that are off. */
    private View modsPage() {
        LinearLayout col = column();
        col.addView(heading("Mods"));
        col.addView(profileBar());
        TextView how = text("FF8Recomp loads the mods that are on, top first: when two change the same file, the higher one wins. "
                + "▲▼ change the order. Get mods finds more; Add a mod file takes a .iro, .zip or .7z from Nexus Mods or another site.", 13, DIM);
        how.setPadding(0, dp(2), 0, dp(4));
        col.addView(how);
        ViewGroup actions = buttonRow();
        actions.addView(button("Get mods…", v -> show("catalog")));
        actions.addView(button("Add a mod file", v -> pick(PICK_IRO)));
        actions.addView(button("Add folder", v -> pick(PICK_FOLDER)));
        if (!library.mods.isEmpty()) {
            // every mod on or off in one go (GitHub #47)
            actions.addView(button("All on", v -> allMods(true)));
            actions.addView(button("All off", v -> allMods(false)));
        }
        // 7th Heaven's Auto-sort: category order, then the mods' own load-order rules (requested in the comments)
        if (library.mods.size() > 1) {
            Button sort = button("Auto-sort", v -> {
                boolean changed = library.autoSort(m -> {
                    ModCatalog.Mod c = m.id == null || m.id.isEmpty() ? null : catalog.byId(m.id);
                    return c != null ? c.category : null;
                });
                if (changed) { saveProfile(); ensureConflicts(); refresh(); }
                android.widget.Toast.makeText(this, changed ? "Sorted like Junction VIII: by category, then each mod's own load order"
                        : "Already in Junction VIII's order", android.widget.Toast.LENGTH_LONG).show();
            });
            sort.setSingleLine(true);   // one line: "Auto-" / "sort" read badly
            actions.addView(sort);
        }
        java.util.List<ModCatalog.Mod> ups = catalog.updates();
        if (!ups.isEmpty()) actions.addView(button("Update all (" + ups.size() + ")", v -> installMods(ups, true)));
        col.addView(actions);
        // what the enabled mods share (computed in the background: archives are read)
        ensureConflicts();
        if (library.enabledCount() > 1) {
            LinearLayout box = column();
            box.setPadding(0, dp(6), 0, dp(4));
            ConflictChecker.Report r = conflictReport;
            // while it is checked again the last answer stays, so the list below does not move
            // up and down (GitHub #47)
            if (r == null || r.lines.isEmpty() && conflictBusy) box.addView(text("Checking which files the enabled mods share…", 14, DIM));
            if (r != null && r.lines.isEmpty() && !conflictBusy) box.addView(text("✓ No conflicts: the enabled mods replace different game files.", 14, 0xFF80D090));
            if (r != null && !r.lines.isEmpty()) {
                String head = (r.problems > 0 ? "⚠ " + r.problems + (r.problems == 1 ? " problem" : " problems") : "")
                        + (r.problems > 0 && r.overlaps > 0 ? ", " : "")
                        + (r.overlaps > 0 ? r.overlaps + (r.overlaps == 1 ? " overlap" : " overlaps") + " between mods" : "")
                        + (conflictBusy ? "  (checking…)" : "");
                box.addView(text(head, 15, r.problems > 0 ? 0xFFFFC060 : 0xFFE0C080));
                for (int i = 0; i < Math.min(2, r.lines.size()); i++) box.addView(text(r.lines.get(i).text, 13, DIM));
                ViewGroup b = buttonRow();
                b.addView(small("All details", v -> showConflicts()));
                if (r.interfaceBelow) b.addView(small("Put interface mods first", v -> {
                    if (library.interfaceFirst()) { saveProfile(); ensureConflicts(); refresh(); }
                }));
                box.addView(b);
            }
            col.addView(box);
        }
        if (library.mods.isEmpty()) col.addView(text("No mods installed yet. Get mods lists Junction VIII's catalog; Add a mod file takes one you downloaded (.iroj, .iro, .zip or .7z).", 16, DIM));
        java.util.List<ModLibrary.Mod> on = new java.util.ArrayList<>(), off = new java.util.ArrayList<>();
        for (ModLibrary.Mod m : library.mods) (m.enabled && m.error == null ? on : off).add(m);
        for (int i = 0; i < on.size(); i++) col.addView(modRow(on.get(i), i, on.size()));
        for (ModLibrary.Mod m : off) col.addView(modRow(m, -1, on.size()));
        return scroll(col);
    }

    /** A mod: its on/off box (load-order number, name, a dim note), ▲▼ while it is on, then
     *  Options, Update, Info and Remove; warnings, if any, on a line under it (which files it
     *  shares with other mods is under All details). */
    private View modRow(ModLibrary.Mod m, int pos, int onCount) {
        ModCatalog.Installed fromCat = catalog.installedByFile(m.file);
        ModCatalog.Mod catMod = fromCat == null ? null : catalog.byId(fromCat.id);
        boolean update = catMod != null && catalog.updateAvailable(catMod);
        StringBuilder note = new StringBuilder();
        String ver = fromCat != null && !fromCat.versionText.isEmpty() ? fromCat.versionText : m.version;
        if (ver != null && !ver.isEmpty()) note.append(ver.matches("(?i)v.*") ? ver : "v" + ver);
        if (update) note.append(note.length() > 0 ? ", " : "").append("update ").append(catMod.versionText);
        if (!m.options.isEmpty()) note.append(note.length() > 0 ? ", " : "").append(m.options.size()).append(m.options.size() == 1 ? " option" : " options");
        if (catMod == null) note.append(note.length() > 0 ? ", " : "").append("added from a file");
        if (m.locked != null) note.append(note.length() > 0 ? ", " : "").append("✂ trimmed");

        LinearLayout whole = column();
        whole.setPadding(0, dp(2), 0, dp(2));
        // the buttons wrap onto a second line if even their own line is too narrow
        ViewGroup r = new FlowRow(this);
        CheckBox cb = new CheckBox(this);
        cb.setTextColor(TEXT);
        cb.setTextSize(smallScreen ? 15 : 17);
        cb.setText(withNote((pos >= 0 ? (pos + 1) + ".  " : "") + m.title(), note.toString()));
        cb.setChecked(pos >= 0);
        cb.setEnabled(m.error == null);
        cb.setOnCheckedChangeListener((b, isOn) -> { m.enabled = isOn; saveProfile(); ensureConflicts(); refresh(); });
        cb.setTag("focus:mod:" + m.file);   // the cursor stays on it when the page is rebuilt (#47)
        if (pos >= 0) {
            Button up = rowButton("▲", v -> moveOn(m, -1));
            up.setTag("focus:up:" + m.file);     // follows the mod to its new place (#47)
            up.setEnabled(pos > 0);
            r.addView(up);
            Button down = rowButton("▼", v -> moveOn(m, +1));
            down.setTag("focus:down:" + m.file);
            down.setEnabled(pos < onCount - 1);
            r.addView(down);
        }
        if (!m.options.isEmpty()) r.addView(rowButton("Options", v -> options(m)));
        if (update && queue.pending(catMod) == null) r.addView(rowButton("Update", v -> installMods(java.util.Collections.singletonList(catMod), true)));
        if (catMod != null) {
            Button info = rowButton("Info", v -> modPage(catMod));
            info.setTag("focus:info:" + m.file);
            r.addView(info);
        }
        // any mod can be removed here, also one added from a file or folder (asked on Reddit)
        Button rm = rowButton("Remove", v -> removeMod(m, fromCat, catMod));
        rm.setTag("focus:remove:" + m.file);
        r.addView(rm);
        // the name, then its buttons beside it; under it when they would leave the name too
        // little width (a 1240x1080 screen gave it a few pixels, GitHub #58)
        View line = new NameAndButtons(this, cb, r, dp(200), dp(8));
        line.setTag("modrow:" + m.file);
        whole.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // only what needs attention goes under the row
        StringBuilder warn = new StringBuilder();
        if (m.error != null) warn.append("Cannot read: ").append(m.error);
        else {
            for (String u : m.unsupported) warn.append(warn.length() > 0 ? "\n" : "").append("⚠ ").append(u).append(" (Windows code, skipped)");
            String[] inside = new File(library.dir, m.file).list();
            if (inside != null && inside.length == 0) warn.append(warn.length() > 0 ? "\n" : "").append("⚠ This folder is empty, so it changes nothing. Remove it.");
            if (m.hext != null && m.hextProblem) warn.append(warn.length() > 0 ? "\n" : "").append("⚠ ").append(m.hext);
        }
        if (warn.length() > 0) {
            TextView w = text(warn.toString(), 13, m.error != null ? 0xFFFF8080 : 0xFFE0C080);
            w.setPadding(dp(smallScreen ? 32 : 40), 0, 0, dp(4));
            whole.addView(w);
        }
        whole.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return whole;
    }

    /** ▲▼ on the Mods page: m trades places with the mod that is on above or below it. */
    private void moveOn(ModLibrary.Mod m, int dir) {
        java.util.List<ModLibrary.Mod> mods = library.mods;
        int i = mods.indexOf(m);
        if (i < 0) return;
        for (int j = i + dir; j >= 0 && j < mods.size(); j += dir) {
            ModLibrary.Mod o = mods.get(j);
            if (!o.enabled || o.error != null) continue;
            mods.set(j, m);
            mods.set(i, o);
            saveProfile();
            ensureConflicts();
            refresh();
            return;
        }
    }

    /** A small button only as wide as its label (FF9Recomp's size): five of them share a mod's
     *  row with its name. */
    private Button rowButton(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextSize(14);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMarginStart(dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    /** A label with a smaller, dim note after it (as in FF9Recomp). */
    private CharSequence withNote(String label, String note) {
        if (note == null || note.isEmpty()) return label;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(label).append("   ");
        int at = b.length();
        b.append(note);
        b.setSpan(new android.text.style.ForegroundColorSpan(DIM), at, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new android.text.style.RelativeSizeSpan(0.82f), at, b.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    /** Remove a mod from the Mods page: the launcher's copy (its file or folder in the mods
     *  folder) and its cache are deleted; the file or folder it was added from is not touched. */
    private void removeMod(ModLibrary.Mod m, ModCatalog.Installed fromCat, ModCatalog.Mod catMod) {
        if (m.file == null || m.file.isEmpty() || m.file.contains("/") || m.file.equals(".") || m.file.equals("..")) return;
        if (catMod != null && queue.pending(catMod) != null) { toastDialog(m.title() + " is in Downloads; cancel it there first."); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Remove " + m.title() + "?\n\nThe launcher's copy (" + m.file + ") is deleted from the device. "
                        + "A file or folder you added it from is not touched.")
                .setPositiveButton("Remove", (x, w) -> {
                    ModDownloader.deleteTree(new File(library.dir, m.file));
                    ModDownloader.deleteTree(new File(modCache(), cacheName(m.file)));
                    ModTrimmer.forget(library.dir, m.file);
                    if (fromCat != null) catalog.forget(fromCat.id);
                    library.load();
                    saveProfile();
                    ensureConflicts();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** All on / All off (GitHub #47): every mod that can be read. */
    private void allMods(boolean on) {
        boolean changed = false;
        for (ModLibrary.Mod m : library.mods)
            if (m.error == null && m.enabled != on) { m.enabled = on; changed = true; }
        if (changed) { saveProfile(); ensureConflicts(); refresh(); }
    }

    // ---- conflicts between the enabled mods (ConflictChecker.report, src/mods) ------------------
    private ConflictChecker.Report conflictReport;
    private String conflictKey = "", conflictWanted = "";
    private boolean conflictBusy;

    /** Recompute when the profile or a mod file changed (a background thread; then refresh). */
    private void ensureConflicts() {
        StringBuilder k = new StringBuilder().append(library.profile.lastModified());
        for (ModLibrary.Mod m : library.mods) {
            if (!m.enabled) continue;
            File f = new File(library.dir, m.file);
            k.append('|').append(m.file).append(':').append(f.length()).append(':').append(f.lastModified());
        }
        final String key = k.toString();
        conflictWanted = key;
        if (key.equals(conflictKey) || conflictBusy) return;
        conflictBusy = true;
        new Thread(() -> {
            org.json.JSONObject j = library.conflicts();
            ConflictChecker.Report r = ConflictChecker.report(j, catalog);
            ConflictChecker.optionNeeds(r, library, catalog);
            ConflictChecker.interfaceOrder(r, library);
            runOnUiThread(() -> {
                int before = conflictReport == null ? -1 : conflictReport.overlaps + conflictReport.problems;
                conflictReport = r;
                conflictKey = key;
                conflictBusy = false;
                if (!conflictWanted.equals(key)) { ensureConflicts(); return; }   // changed meanwhile
                if (before >= 0 && r.overlaps + r.problems > before && !"mods".equals(page))
                    android.widget.Toast.makeText(this, "Some mods now share files: see Mods", android.widget.Toast.LENGTH_LONG).show();
                if ("mods".equals(page)) refresh();
            });
        }, "mod-conflicts").start();
    }

    private void showConflicts() {
        ConflictChecker.Report r = conflictReport;
        if (r == null) return;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Mod conflicts")
                .setView(scroll(warningList(r.lines, "Where two mods replace the same game file, the one higher in the Mods list is used "
                        + "(use ▲ ▼ to change it). Overlaps are often fine, such as a texture pack over a model pack; "
                        + "a ⚠ means a mod itself says something is wrong.")))
                .setPositiveButton("OK", null)
                .show());
    }

    private void options(ModLibrary.Mod m) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(8), dp(24), dp(8));
        final boolean locked = m.locked != null;
        if (locked) {
            col.addView(text("✂ Trimmed: the files for the other choices were deleted to save space, so these options "
                    + "can't be changed. To change them, remove the mod and install it again.", 14, 0xFFE0C080));
            col.addView(space(10));
        }
        for (ModLibrary.Option o : m.options) {
            col.addView(text(o.name, 17, TEXT));
            if (o.description != null && !o.description.isEmpty()) col.addView(text(o.description, 13, DIM));
            // FF7Recomp #94: the mod's picture for the chosen value, as the PC mod managers show it
            ImageView pic = null;
            if (o.hasPreviews()) {
                pic = new ImageView(this);
                pic.setAdjustViewBounds(true);
                pic.setScaleType(ImageView.ScaleType.FIT_START);
                pic.setMaxHeight(dp(smallScreen ? 160 : 240));
            }
            final ImageView fpic = pic;
            if (o.valueIds.isEmpty() || "Bool".equalsIgnoreCase(o.type)) {
                CheckBox cb = new CheckBox(this);
                cb.setText("On");
                cb.setTextColor(TEXT);
                cb.setChecked(m.value(o) != 0);
                cb.setEnabled(!locked);
                cb.setOnCheckedChangeListener((b, on) -> {
                    m.chosen.put(o.id.toLowerCase(java.util.Locale.ROOT), on ? 1 : 0);
                    if (fpic != null) loadOptionPreview(m, o.previewFor(on ? 1 : 0), fpic);
                });
                col.addView(cb);
            } else {
                RadioGroup g = new RadioGroup(this);
                for (int k = 0; k < o.valueIds.size(); k++) {
                    RadioButton rb = new RadioButton(this);
                    rb.setText(o.valueNames.get(k));
                    rb.setTextColor(TEXT);
                    rb.setId(View.generateViewId());
                    final int val = o.valueIds.get(k);
                    rb.setOnClickListener(v -> {
                        m.chosen.put(o.id.toLowerCase(java.util.Locale.ROOT), val);
                        if (fpic != null) loadOptionPreview(m, o.previewFor(val), fpic);
                    });
                    rb.setEnabled(!locked);
                    g.addView(rb);
                    if (val == m.value(o)) rb.setChecked(true);
                }
                col.addView(g);
            }
            if (pic != null) {
                col.addView(pic, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                loadOptionPreview(m, o.previewFor(m.value(o)), pic);
            }
            col.addView(space(12));
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(m.title())
                .setView(scroll(col))
                .setPositiveButton("Done", (d, w) -> { saveProfile(); refresh(); });
        if (!locked) b.setNeutralButton("Trim…", (d, w) -> { saveProfile(); refresh(); trimMod(m); });
        ff(b.show());
    }

    /** Mod Trimmer (FF7Recomp #106): delete, for good, the mod's files its chosen options never use.
     *  First what it would remove, then a confirmation, then the trim with a progress bar. */
    private void trimMod(ModLibrary.Mod m) {
        if (m.file == null || m.file.isEmpty() || m.file.contains("/")) return;
        ModCatalog.Installed fromCat = catalog.installedByFile(m.file);
        ModCatalog.Mod catMod = fromCat == null ? null : catalog.byId(fromCat.id);
        if (catMod != null && queue.pending(catMod) != null) { toastDialog(m.title() + " is in Downloads; wait for it to finish first."); return; }
        if (GameBuild.running) { toastDialog("Not now: the game is being built. Wait for the build to finish."); return; }
        final File modFile = new File(library.dir, m.file);
        final java.util.Map<String, Integer> values = new java.util.LinkedHashMap<>();
        for (ModLibrary.Option o : m.options) values.put(o.id.toLowerCase(java.util.Locale.ROOT), m.value(o));
        AlertDialog wait = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Checking which of " + m.title() + "'s files your options use…")
                .setCancelable(false)
                .show());
        new Thread(() -> {
            org.json.JSONObject plan = ModTrimmer.trim(modFile, values, false);
            runOnUiThread(() -> {
                wait.dismiss();
                String err = plan.optString("error", "");
                long files = plan.optLong("files"), bytes = plan.optLong("bytes");
                if (!err.isEmpty()) { toastDialog("Nothing to trim: " + err + "."); return; }
                if (files == 0) {
                    toastDialog("Nothing to trim: with these options " + m.title() + " uses all of its files"
                            + " (files that other settings or mods can switch on are always kept).");
                    return;
                }
                StringBuilder msg = new StringBuilder();
                msg.append("This deletes ").append(files).append(files == 1 ? " file" : " files").append(" (")
                        .append(ModTrimmer.size(bytes)).append(") from ").append(m.title())
                        .append(" for good: the files for the option choices you are not using.\n\n");
                org.json.JSONArray dropped = plan.optJSONArray("dropped");
                if (dropped != null && dropped.length() > 0) {
                    msg.append("Folders removed: ");
                    for (int i = 0; i < dropped.length() && i < 12; i++) msg.append(i > 0 ? ", " : "").append(dropped.optString(i));
                    if (dropped.length() > 12) msg.append(", and ").append(dropped.length() - 12).append(" more");
                    msg.append("\n\n");
                }
                msg.append("Its options are then locked to what they are now, in every profile. To change them later, "
                        + "remove the mod and install it again.");
                if ("iro".equals(plan.optString("kind")))
                    msg.append("\n\nThe kept part (").append(ModTrimmer.size(plan.optLong("keptBytes")))
                            .append(") is written as a new file and checked before the old one is replaced, so that much free space is needed for a moment.");
                ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Trim " + m.title() + "?")
                        .setMessage(msg.toString())
                        .setPositiveButton("Trim for good", (d, w) -> runTrim(m, modFile, values))
                        .setNegativeButton("Cancel", null)
                        .show());
            });
        }, "mod-trim-plan").start();
    }

    private void runTrim(ModLibrary.Mod m, File modFile, java.util.Map<String, Integer> values) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(16), dp(24), dp(8));
        TextView label = text("Trimming " + m.title() + "…", 15, TEXT);
        col.addView(label);
        android.widget.ProgressBar bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        col.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog prog = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setView(col)
                .setCancelable(false)
                .setNegativeButton("Cancel", null)
                .show());
        prog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> { ModTrimmer.nativeCancel(); label.setText("Stopping…"); });
        final boolean[] finished = { false };
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (finished[0]) return;
                long[] p = ModTrimmer.progress();
                if (p != null && p[1] > 0) bar.setProgress((int) Math.min(1000, p[0] * 1000 / p[1]));
                bar.postDelayed(this, 250);
            }
        };
        bar.post(tick);
        new Thread(() -> {
            org.json.JSONObject r = ModTrimmer.trim(modFile, values, true);
            String err = r.optString("error", "");
            boolean folder = "folder".equals(r.optString("kind"));
            long removed = r.optLong("files");      // a stopped folder trim counts the files it did remove
            String markErr = null;
            if ((err.isEmpty() || folder) && removed > 0) {
                try { ModTrimmer.mark(library.dir, m.file, values, r.optLong("bytes")); }
                catch (Exception e) { markErr = String.valueOf(e); }
                ModDownloader.deleteTree(new File(modCache(), cacheName(m.file)));
            }
            final String me = markErr;
            runOnUiThread(() -> {
                finished[0] = true;
                prog.dismiss();
                library.load();
                saveProfile();
                ensureConflicts();
                refresh();
                if (!err.isEmpty()) toastDialog("Trimming " + m.title() + " stopped: " + err + "."
                        + (folder && removed > 0 ? " " + removed + " files were already removed (" + ModTrimmer.size(r.optLong("bytes"))
                           + "), so its options are locked." : " The mod is as it was."));
                else if (me != null) toastDialog("Trimmed " + m.title() + ", but its options could not be locked: " + me);
                else toastDialog("Trimmed " + m.title() + ": " + r.optLong("files") + " files removed, "
                        + ModTrimmer.size(r.optLong("bytes")) + " freed. Its options are locked (✂ on the Mods page).");
            });
        }, "mod-trim").start();
    }

    /** An option value's picture from inside the mod (FF7Recomp #94), read off the UI thread and
     *  kept for the session; hidden when the value has none or it can't be read. */
    private void loadOptionPreview(ModLibrary.Mod m, String name, ImageView img) {
        img.setTag(name);
        if (name == null || name.isEmpty()) { img.setImageDrawable(null); img.setVisibility(View.GONE); return; }
        String key = "mod:" + m.file + ":" + name;
        android.graphics.Bitmap cached = previews.get(key);
        if (cached != null) { img.setImageBitmap(cached); img.setVisibility(View.VISIBLE); return; }
        new Thread(() -> {
            android.graphics.Bitmap bm = null;
            byte[] b = library.modFile(m, name);
            if (b != null) {
                android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
                op.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, op);
                int sample = 1;
                while (op.outWidth / (sample * 2) >= 1024 || op.outHeight / (sample * 2) >= 1024) sample *= 2;
                op = new android.graphics.BitmapFactory.Options();
                op.inSampleSize = sample;
                bm = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, op);   // png, jpg, webp, bmp
            }
            final android.graphics.Bitmap fbm = bm;
            runOnUiThread(() -> {
                if (fbm != null) previews.put(key, fbm);
                if (!name.equals(img.getTag())) return;   // another value was picked meanwhile
                if (fbm != null) { img.setImageBitmap(fbm); img.setVisibility(View.VISIBLE); }
                else { img.setImageDrawable(null); img.setVisibility(View.GONE); }
            });
        }, "option-preview").start();
    }

    // ------------------------------------------------------------------- Get mods (catalogs)
    /** Get mods, laid out like a store: header (count, refresh, update all), search, then the
     *  categories on the left and the matching mods on the right. A row opens the mod's page;
     *  its one button installs or updates it. */
    private View catalogPage() {
        LinearLayout page = column();
        int total = catalog.mods.size();

        LinearLayout head = row();
        TextView h = heading("Get mods");
        h.setPadding(0, 0, dp(12), 0);
        head.addView(h);
        head.addView(text(total + (total == 1 ? " mod" : " mods"), 15, ACCENT));
        View gap = new View(this);
        head.addView(gap, new LinearLayout.LayoutParams(0, 1, 1));
        java.util.List<ModCatalog.Mod> ups = catalog.updates();
        if (!ups.isEmpty()) head.addView(compact(small("Update all (" + ups.size() + ")", v -> installMods(ups, true))));
        head.addView(compact(small("⟳ Refresh", v -> background(() -> {
            progress("Checking the mod catalogs");
            String err = catalog.refresh(true);
            setups.refresh();
            return err == null ? null : "Some catalogs could not be checked:\n" + err;
        }))));
        page.addView(head);

        EditText q = new EditText(this);
        q.setHint("🔍  Search by name, author or tag");
        q.setText(catQuery);
        q.setSingleLine(true);
        q.setTextSize(16);
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        q.setTag("focus:search");     // a rebuilt page keeps the cursor in the box
        q.setSelection(catQuery.length());
        // the list follows what is typed: some keyboards have no Enter key (GitHub #47)
        q.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int n) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int n) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                catQuery = e.toString();
                ticker.removeCallbacks(searchNow);
                ticker.postDelayed(searchNow, 300);
            }
        });
        q.setOnEditorActionListener((v, id, ev) -> {
            catQuery = v.getText().toString();
            ticker.removeCallbacks(searchNow);
            searchNow.run();
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(v.getWindowToken(), 0);
            return true;
        });
        page.addView(q, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(space(6));

        LinearLayout split = row();
        split.setGravity(Gravity.TOP);
        // categories: All, Installed, then 7th Heaven's that have mods, each with its count
        LinearLayout cats = column();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        int installed = 0;
        for (ModCatalog.Mod m : catalog.mods) {
            counts.merge(m.category.toLowerCase(java.util.Locale.ROOT), 1, Integer::sum);
            if (catalog.installedOf(m) != null) installed++;
        }
        boolean special = catInstalledOnly || catLatest || catUpdates || catSetups || catCommunity;
        // FF7Recomp 2.0: ready-made setups and the ones players shared, above the catalog's own lists
        cats.addView(category("Setups", setups.list.size(), catSetups, v -> { catCategory = null; catInstalledOnly = catLatest = catUpdates = catCommunity = false; catSetups = true; refresh(); }));
        cats.addView(category("Community", community.loaded ? community.list.size() : 0, catCommunity, v -> {
            catCategory = null; catInstalledOnly = catLatest = catUpdates = catSetups = false; catCommunity = true; refresh(); }));
        cats.addView(category("All", total, catCategory == null && !special, v -> { catSetups = catCommunity = false; catCategory = null; catInstalledOnly = catLatest = catUpdates = false; refresh(); }));
        // FF7Recomp #94: every mod, the most recently released first
        cats.addView(category("Latest", total, catLatest, v -> { catSetups = catCommunity = false; catCategory = null; catInstalledOnly = catUpdates = false; catLatest = true; refresh(); }));
        cats.addView(category("Installed", installed, catInstalledOnly, v -> { catSetups = catCommunity = false; catCategory = null; catLatest = catUpdates = false; catInstalledOnly = true; refresh(); }));
        int upCount = catalog.updates().size();
        if (upCount > 0 || catUpdates)
            cats.addView(category("Updates", upCount, catUpdates, v -> { catSetups = catCommunity = false; catCategory = null; catInstalledOnly = catLatest = false; catUpdates = true; refresh(); }));
        View line = new View(this);
        line.setBackgroundColor(0x40FFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.setMargins(dp(8), dp(6), dp(8), dp(6));
        cats.addView(line, lp);
        for (String c : ModCatalog.CATEGORIES) {
            Integer n = counts.get(c.toLowerCase(java.util.Locale.ROOT));
            if (n == null) continue;
            cats.addView(category(c, n, c.equals(catCategory) && !special, v -> { catSetups = catCommunity = false; catCategory = c; catInstalledOnly = catLatest = catUpdates = false; refresh(); }));
        }
        ScrollView catScroll = scroll(cats);
        catScroll.setVerticalScrollBarEnabled(false);
        // picking a category rebuilds the page: keep the category list where it was, not back
        // at the top (GitHub #54)
        final int keepCatY = catScrollY;
        catScroll.setOnScrollChangeListener((v, x, y, ox, oy) -> catScrollY = y);
        if (keepCatY > 0) catScroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                catScroll.getViewTreeObserver().removeOnPreDrawListener(this);
                catScroll.scrollTo(0, keepCatY);
                return true;
            }
        });
        split.addView(catScroll, new LinearLayout.LayoutParams(dp(smallScreen ? 104 : 132), ViewGroup.LayoutParams.MATCH_PARENT));
        View vline = new View(this);
        vline.setBackgroundColor(0x40FFFFFF);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), ViewGroup.LayoutParams.MATCH_PARENT);
        vlp.setMargins(dp(smallScreen ? 4 : 8), 0, dp(smallScreen ? 6 : 12), 0);
        split.addView(vline, vlp);

        catList = column();
        fillCatalogList();
        split.addView(scroll(catList), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        page.addView(split, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return page;
    }

    /** Get mods: the list the search and the category pick out (filled again as you type). */
    private LinearLayout catList;
    private int catScrollY;   // the Get mods category list's scroll position (GitHub #54)
    private final Runnable searchNow = () -> {
        if (!"catalog".equals(page) || catList == null) return;
        fillCatalogList();
        theme(catList);
    };

    private void fillCatalogList() {
        LinearLayout list = catList;
        list.removeAllViews();
        actionSlots.clear();
        if (catSetups) { fillSetups(list); return; }
        if (catCommunity) { fillCommunity(list); return; }
        int total = catalog.mods.size();
        if (total == 0) {
            list.addView(text("No catalog loaded yet. Check the internet connection and press Refresh.", 16, DIM));
            for (ModCatalog.Subscription sc : catalog.subs) if (sc.error != null) list.addView(text(sc.name + ": " + sc.error, 13, 0xFFFF8080));
        }
        java.util.List<ModCatalog.Mod> found = catalog.search(catQuery, catCategory, catInstalledOnly || catUpdates);
        if (catUpdates) found.removeIf(m -> !catalog.updateAvailable(m));
        if (catLatest) ModCatalog.newestFirst(found);
        if (total > 0 && found.isEmpty()) list.addView(text("Nothing matches.", 16, DIM));
        for (int i = 0; i < found.size(); i++) {
            if (i > 0) {
                View d = new View(this);
                d.setBackgroundColor(0x30FFFFFF);
                list.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            }
            list.addView(catalogRow(found.get(i), catCategory == null));
        }
        if (list.getParent() instanceof ScrollView) ((ScrollView) list.getParent()).scrollTo(0, 0);
    }

    /** A category in the Get mods list: its name and count; the one shown is lit. */
    private Button category(String label, int count, boolean on, View.OnClickListener l) {
        Button b = new Button(this);
        android.text.SpannableString t = new android.text.SpannableString(label + "  " + count);
        t.setSpan(new android.text.style.ForegroundColorSpan(on ? TEXT : DIM), label.length(), t.length(), 0);
        t.setSpan(new android.text.style.RelativeSizeSpan(0.8f), label.length(), t.length(), 0);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(TEXT);
        shadow(b);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(dp(8), 0, dp(4), 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] { android.R.attr.state_pressed }, window(HOT_TOP, HOT_BOTTOM, 6));
        if (on) sl.addState(new int[] {}, window(BTN_TOP, BTN_BOTTOM, 6));
        b.setBackground(sl);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        lp.setMargins(0, dp(1), 0, dp(1));
        b.setLayoutParams(lp);
        return b;
    }

    private View catalogRow(ModCatalog.Mod m, boolean showCategory) {
        // the name and details: tap (or A) for the mod's page
        LinearLayout info = column();
        info.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView name = text(m.name, 16, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(name);
        StringBuilder b = new StringBuilder();
        // Latest: the date first, so a long author or category line never cuts it off
        if (catLatest && !ModCatalog.dateKey(m).isEmpty()) b.append(ModCatalog.dateKey(m).substring(0, 10));
        if (!m.author.isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(m.author);
        if (showCategory && !m.category.isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(m.category);
        if (!m.sizeText().isEmpty()) b.append(b.length() > 0 ? "  ·  " : "").append(m.sizeText());
        TextView meta = text(b.toString(), 13, DIM);
        meta.setSingleLine(true);
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info.addView(meta);
        info.setFocusable(true);
        info.setClickable(true);
        info.setOnClickListener(v -> modPage(m));
        GradientDrawable hot = new GradientDrawable();
        hot.setColor(0x33FFFFFF);
        hot.setCornerRadius(dp(6));
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, hot);
        sl.addState(new int[] { android.R.attr.state_pressed }, hot);
        info.setBackground(sl);
        LinearLayout slot = row();
        slot.setGravity(Gravity.CENTER_VERTICAL | (smallScreen ? Gravity.START : Gravity.END));
        if (smallScreen) slot.setPadding(dp(8), 0, 0, 0);
        fillAction(slot, m);
        actionSlots.put(m.id, slot);
        LinearLayout r = details(info, slot);
        r.setPadding(0, dp(smallScreen ? 4 : 6), 0, dp(smallScreen ? 4 : 6));
        return r;
    }

    /** A Get mods row's action: Install / Update / Installed, or its place in the queue. */
    private void fillAction(LinearLayout slot, ModCatalog.Mod m) {
        DownloadQueue.Item q = queue.pending(m);
        ModCatalog.Installed in = catalog.installedOf(m);
        String label = q != null ? queueLabel(q, false)
                : in == null ? "\u0001install" : catalog.updateAvailable(m) ? "\u0001update" : "\u0001installed";
        if (label.equals(slot.getTag())) return;                     // unchanged: keep the focus
        boolean hadFocus = slot.hasFocus();
        slot.setTag(label);
        slot.removeAllViews();
        if (q != null) {
            Button b = compact(small(label, v -> show("downloads")));
            slot.addView(b);
            if (hadFocus) b.requestFocus();
            return;
        }
        if (in == null) slot.addView(compact(small("Install", v -> installMods(java.util.Collections.singletonList(m), false))));
        else if (catalog.updateAvailable(m)) slot.addView(compact(small("Update", v -> installMods(java.util.Collections.singletonList(m), true))));
        else slot.addView(text("✓ Installed", 14, ACCENT));
    }

    /** "Queued", "Downloading 40%", "Installing"; long: with sizes. */
    private String queueLabel(DownloadQueue.Item q, boolean longForm) {
        switch (q.state) {
            case QUEUED: return "Queued";
            case RUNNING:
                if (!"Downloading".equals(q.phase)) return q.phase + "…";
                int pc = q.percent();
                if (!longForm) return pc >= 0 ? "Downloading " + pc + "%" : "Downloading…";
                return "Downloading " + ModDownloader.human(q.got)
                        + (q.total > 0 ? " of " + ModDownloader.human(q.total) : "") + (pc >= 0 ? "  (" + pc + "%)" : "");
            case DONE: return q.update ? "Updated to " + q.mod.versionText : "Installed";
            case CANCELLED: return "Cancelled";
            default: return "Failed: " + q.error;
        }
    }

    // ------------------------------------------------------------------- Downloads (the queue)
    private View downloadsPage() {
        LinearLayout col = column();
        col.addView(heading("Downloads"));
        col.addView(text("Mods download one at a time, top first. The launcher stays usable meanwhile, and Play works too: "
                + "a mod that finishes while the game runs is used from the next Play. Downloads go on with the "
                + "launcher in the background; Pause stops them and keeps what is downloaded.", 14, DIM));
        if (queue.paused() && queue.pendingCount() > 0)
            col.addView(text("Paused. Continue goes on where the downloads stopped.", 15, ACCENT));
        ViewGroup bar = buttonRow();
        bar.addView(small("Get mods…", v -> show("catalog")));
        // GitHub #53 (and FF9Recomp): stop for now, keeping the partial download
        if (queue.paused() && queue.pendingCount() > 0) bar.addView(small("Continue", v -> { askNotifications(); queue.resume(); refresh(); }));
        else if (queue.pendingCount() > 0) bar.addView(small("Pause", v -> { queue.pause(); refresh(); }));
        bar.addView(small("Clear finished", v -> { queue.clearFinished(); refresh(); }));
        col.addView(bar);
        java.util.List<DownloadQueue.Item> items = queue.snapshot();
        if (items.isEmpty()) col.addView(text("\nNothing downloading. Pick mods under Get mods.", 16, DIM));
        for (DownloadQueue.Item q : items) col.addView(downloadRow(q));
        return scroll(col);
    }

    private View downloadRow(DownloadQueue.Item q) {
        LinearLayout whole = column();
        whole.setPadding(0, dp(10), 0, dp(10));
        ViewGroup bs = buttonRow();
        LinearLayout info = column();
        TextView name = text(q.mod.name + (q.update ? "  (update to " + q.mod.versionText + ")" : ""), smallScreen ? 16 : 18, TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        info.addView(name);
        boolean bad = q.state == DownloadQueue.State.FAILED;
        TextView line = text(queueLabel(q, true) + (q.state == DownloadQueue.State.QUEUED && !q.mod.sizeText().isEmpty() ? "  ·  " + q.mod.sizeText() : ""),
                14, bad ? 0xFFFF8080 : q.state == DownloadQueue.State.DONE ? ACCENT : DIM);
        info.addView(line);
        switch (q.state) {
            case QUEUED:
                bs.addView(small("▲", v -> queue.move(q, -1)));
                bs.addView(small("▼", v -> queue.move(q, +1)));
                bs.addView(small("Cancel", v -> queue.cancel(q)));
                break;
            case RUNNING:
                bs.addView(small("Cancel", v -> queue.cancel(q)));
                break;
            case FAILED: case CANCELLED:
                bs.addView(small("Retry", v -> queue.retry(q)));
                break;
            default:
                break;
        }
        whole.addView(details(info, bs));
        android.widget.ProgressBar bar = null;
        if (q.state == DownloadQueue.State.RUNNING) {
            bar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);
            int pc = q.percent();
            bar.setIndeterminate(pc < 0 || !"Downloading".equals(q.phase));
            if (pc >= 0) bar.setProgress(pc);
            whole.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)));
        }
        progressViews.put(q, new Object[] { line, bar });
        return whole;
    }

    private String queueSignature() {
        StringBuilder b = new StringBuilder();
        for (DownloadQueue.Item q : queue.snapshot()) b.append(q.mod.id).append(':').append(q.state).append(':').append(q.phase).append(';');
        return b.toString();
    }

    /** The queue moved: the status line always; the page in place when only progress changed. */
    private void queueChanged() {
        String sig = queueSignature();
        boolean structural = !sig.equals(queueSig);
        boolean installedOne = structural && countDone(sig) > countDone(queueSig);
        queueSig = sig;
        if (installedOne) { library.load(); catalog.prune(library.dir); ensureConflicts(); }
        updateStatus();
        switch (page) {
            case "downloads":
                if (structural) { refresh(); return; }
                for (java.util.Map.Entry<DownloadQueue.Item, Object[]> e : progressViews.entrySet()) {
                    DownloadQueue.Item q = e.getKey();
                    ((TextView) e.getValue()[0]).setText(queueLabel(q, true));
                    android.widget.ProgressBar bar = (android.widget.ProgressBar) e.getValue()[1];
                    if (bar != null && q.percent() >= 0 && "Downloading".equals(q.phase)) { bar.setIndeterminate(false); bar.setProgress(q.percent()); }
                }
                break;
            case "catalog":
                if (installedOne) { refresh(); return; }   // the Installed count beside the categories too
                for (ModCatalog.Mod m : catalog.mods) { LinearLayout s = actionSlots.get(m.id); if (s != null) fillAction(s, m); }
                break;
            case "mods":
                if (installedOne) refresh();
                break;
            default:
                break;
        }
    }

    private static int countDone(String sig) {
        int n = 0, i = 0;
        while ((i = sig.indexOf(":DONE:", i)) >= 0) { n++; i++; }
        return n;
    }

    private void updateStatus() {
        StringBuilder s = new StringBuilder();
        s.append(!install.hasGame() ? "Game: not imported yet"
                : GameBuild.running ? "Game: building for this device, " + GameBuild.percent + "%"
                : build.built() ? "Game: ready" : "Game: not built for this device yet");
        if (install.hasGame()) s.append("\nEdition: ").append(GameInstall.editionName(install.edition()))
                .append(install.has(GameInstall.other(install.edition())) ? " (both installed)" : "");
        if (MODS) {
            s.append("\nMods: ").append(library.enabledCount()).append(" of ").append(library.mods.size()).append(" enabled");
            if (!catalog.updates().isEmpty()) s.append("\nMod updates: ").append(catalog.updates().size());
        }
        if (Updater.available != null) s.append("\nFF8Recomp ").append(Updater.available.version).append(" available (Settings > Start and updates)");
        if (MODS) {
            DownloadQueue.Item run = queue.running();
            int waiting = queue.pendingCount() - (run != null ? 1 : 0);
            if (run != null) s.append("\n").append(run.mod.name).append(": ").append(queueLabel(run, false));
            if (waiting > 0) s.append("\n").append(waiting).append(" more queued");
        }
        s.append("\nFrame rate: ").append(fpsName(fpsMode())).append(boosterSpeed() > 1 ? ", " + boosterSpeed() + "× speed" : "");
        if (BOOSTERS && (prefs.getBoolean("no_encounters", false) || prefs.getBoolean("battle_plus", false)))
            s.append("\nBoosters: ").append(prefs.getBoolean("no_encounters", false) ? "no random battles" : "")
                    .append(prefs.getBoolean("no_encounters", false) && prefs.getBoolean("battle_plus", false) ? ", " : "")
                    .append(prefs.getBoolean("battle_plus", false) ? "battle enhancement" : "");
        statusText = s.toString().replace("\n", "   ·   ");
        showHelp(getCurrentFocus());
        if (downloadsButton != null) {
            int n = queue.pendingCount();
            downloadsButton.setText(n > 0 ? "Mods (" + n + ")" : "Mods");   // downloads waiting
        }
        // mod updates are out (FF7Recomp #94): the same gold dot beside Mods and Get mods
        int modUps = MODS ? catalog.updates().size() : 0;
        for (String which : new String[] { "mods", "catalog" }) {
            Button nb = nav.get(which);
            if (nb == null) continue;
            String label = which.equals("mods") ? "Mods" : "Get mods";
            if (modUps > 0) {
                android.text.SpannableString t = new android.text.SpannableString(label + "  ●");
                t.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFD24A), t.length() - 1, t.length(), 0);
                nb.setText(t);
                nb.setContentDescription(label + ", " + modUps + (modUps == 1 ? " mod update" : " mod updates"));
            } else {
                nb.setText(label);
                nb.setContentDescription(null);
            }
        }
        // an FF8Recomp update is out: a gold dot beside Settings, where the update button is
        if (Updater.available != null) {
            android.text.SpannableString t = new android.text.SpannableString("Settings  ●");
            t.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFD24A), t.length() - 1, t.length(), 0);
            settingsButton.setText(t);
            settingsButton.setContentDescription("Settings, FF8Recomp " + Updater.available.version + " available");
        } else {
            settingsButton.setText("Settings");
            settingsButton.setContentDescription("Settings");
        }
    }


    /** One mod's page: preview, description, notes, links, install / update / remove. */
    private void modPage(ModCatalog.Mod m) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(8), dp(24), dp(8));
        ImageView img = new ImageView(this);
        img.setAdjustViewBounds(true);
        img.setMaxHeight(dp(260));
        col.addView(img);
        loadPreview(m, img);
        StringBuilder head = new StringBuilder();
        if (!m.author.isEmpty()) head.append("by ").append(m.author).append('\n');
        head.append(m.category.isEmpty() ? "" : m.category + "  ·  ").append("version ").append(m.versionText.isEmpty() ? "?" : m.versionText);
        if (!m.releaseDate.isEmpty()) head.append("  ·  ").append(m.releaseDate.length() > 10 ? m.releaseDate.substring(0, 10) : m.releaseDate);
        if (!m.sizeText().isEmpty()) head.append("  ·  ").append(m.sizeText());
        head.append("\nfrom ").append(m.catalog);
        col.addView(text(head.toString(), 14, DIM));
        ModCatalog.Installed in = catalog.installedOf(m);
        if (in != null) col.addView(text("Installed: version " + in.versionText + " (" + in.file + ")", 14, ACCENT));
        col.addView(space(8));
        if (!m.description.isEmpty()) col.addView(text(m.description, 15, TEXT));
        if (!m.releaseNotes.isEmpty()) { col.addView(space(8)); col.addView(text("Release notes", 16, TEXT)); col.addView(text(m.releaseNotes, 14, DIM)); }
        if (!m.tags.isEmpty()) col.addView(text("\nTags: " + String.join(", ", m.tags), 13, DIM));
        for (String[] req : m.requirements) {
            ModCatalog.Mod rm = catalog.byId(req[0]);
            String what = rm != null ? rm.name : (req[1].isEmpty() ? req[0] : req[1]);
            boolean have = rm != null && catalog.installedOf(rm) != null;
            col.addView(text("Needs: " + what + (have ? " (installed)" : rm != null ? " (installed with it)" : " (not in your catalogs)"), 14, have ? DIM : 0xFFFFC060));
        }
        if (in == null) {
            java.util.List<ModCatalog.Mod> batch = new java.util.ArrayList<>();
            addWithRequirements(m, batch, 0);
            for (ConflictChecker.Warning w : ConflictChecker.beforeInstall(catalog, library, batch))
                col.addView(text((w.serious ? "⚠ " : "Possible conflict: ") + w.text, 14, w.serious ? 0xFFFFC060 : 0xFFE0C080));
        } else {
            java.util.List<String> notes = conflictReport == null ? null : conflictReport.perMod.get(in.file.toLowerCase(java.util.Locale.ROOT));
            if (notes != null) for (String s : notes) col.addView(text("↕ " + s, 14, 0xFFE0C080));
        }
        boolean browserOnly = !m.links.isEmpty();
        for (String l : m.links) if (ModDownloader.resolve(l) != null) browserOnly = false;
        if (browserOnly) col.addView(text("\nThis mod is downloaded from a web page: open it, download, then add the file under Mods.", 14, 0xFFFFC060));
        AlertDialog.Builder d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(m.name)
                .setView(scroll(col))
                .setNegativeButton("Close", null);
        DownloadQueue.Item q = queue.pending(m);
        if (q != null) d.setPositiveButton(queueLabel(q, false) + " (Downloads)", (x, w) -> show("downloads"));
        else if (in == null && !browserOnly) d.setPositiveButton("Install", (x, w) -> installMods(java.util.Collections.singletonList(m), false));
        else if (in != null && catalog.updateAvailable(m)) d.setPositiveButton("Update to " + m.versionText, (x, w) -> installMods(java.util.Collections.singletonList(m), true));
        else if (in != null) d.setPositiveButton("Remove", (x, w) -> uninstall(m));
        String web = !m.infoLink.isEmpty() ? m.infoLink : null;
        if (browserOnly) for (String l : m.links) { String u = ModDownloader.browserUrl(l); if (u != null) web = u; }
        if (web != null) {
            final String url = web;
            d.setNeutralButton(browserOnly ? "Open download page" : "Mod's web page", (x, w) -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception e) { toastDialog("No browser to open " + url); }
            });
        }
        ff(d.show());
    }

    private void loadPreview(ModCatalog.Mod m, ImageView img) {
        if (m.preview.isEmpty()) { img.setVisibility(View.GONE); return; }
        android.graphics.Bitmap cached = previews.get(m.preview);
        if (cached != null) { img.setImageBitmap(cached); return; }
        new Thread(() -> {
            try {
                File dir = new File(catalog.dir, "previews");
                dir.mkdirs();
                File f = new File(dir, Integer.toHexString(m.preview.hashCode()) + ".img");
                if (!f.isFile()) {
                    byte[] b = ModDownloader.get(ModDownloader.resolve(m.preview) != null ? ModDownloader.resolve(m.preview) : m.preview);
                    try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(b); }
                }
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = 1;
                android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(f.getPath(), bounds);
                while (bounds.outWidth / o.inSampleSize > 1600) o.inSampleSize *= 2;
                android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
                if (bm == null) return;
                runOnUiThread(() -> { previews.put(m.preview, bm); img.setImageBitmap(bm); });
            } catch (Exception e) {
                runOnUiThread(() -> img.setVisibility(View.GONE));
            }
        }).start();
    }

    /** Install (or update) mods from the catalog, with the catalog mods they need first. */
    /** Queue mods (installs or updates) from the catalog, with the catalog mods they need first. */
    private void installMods(java.util.List<ModCatalog.Mod> wanted, boolean update) {
        java.util.List<ModCatalog.Mod> order = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : wanted) addWithRequirements(m, order, 0);
        java.util.List<ModCatalog.Mod> todo = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : order) {
            ModCatalog.Installed in = catalog.installedOf(m);
            if (in != null && !catalog.updateAvailable(m)) continue;
            if (queue.pending(m) == null) todo.add(m);
        }
        if (todo.isEmpty()) return;
        // conflicts with the mods already enabled (and within this batch): ask first
        java.util.List<ConflictChecker.Warning> warn = ConflictChecker.beforeInstall(catalog, library, todo);
        if (warn.isEmpty()) { enqueue(todo); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Possible conflicts")
                .setView(scroll(warningList(warn, "Catalogs do not list the files inside a mod, so this is a guess from what the mods are. "
                        + "After the download, the Mods page shows the exact files they share.")))
                .setPositiveButton(todo.size() == 1 ? "Install anyway" : "Install all anyway", (d, w) -> enqueue(todo))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private LinearLayout warningList(java.util.List<ConflictChecker.Warning> warn, String footer) {
        LinearLayout col = column();
        col.setPadding(dp(24), dp(8), dp(24), dp(8));
        for (ConflictChecker.Warning w : warn) {
            col.addView(text((w.serious ? "⚠ " : "• ") + w.text, 15, w.serious ? 0xFFFFC060 : TEXT));
            col.addView(space(8));
        }
        if (footer != null) col.addView(text(footer, 13, DIM));
        return col;
    }

    private void enqueue(java.util.List<ModCatalog.Mod> todo) {
        int added = 0;
        for (ModCatalog.Mod m : todo) if (queue.add(m, catalog.installedOf(m) != null)) added++;
        if (added > 0) {
            android.widget.Toast.makeText(this, added == 1 ? "Added to Downloads" : added + " mods added to Downloads",
                    android.widget.Toast.LENGTH_SHORT).show();
        }
        queueChanged();
    }

    private void addWithRequirements(ModCatalog.Mod m, java.util.List<ModCatalog.Mod> order, int depth) {
        if (order.contains(m) || depth > 8) return;
        for (String[] req : m.requirements) {
            ModCatalog.Mod rm = catalog.byId(req[0]);
            if (rm != null && catalog.installedOf(rm) == null) addWithRequirements(rm, order, depth + 1);
        }
        order.add(m);
    }

    /** A newly installed mod is switched on (the library lists new files last, off). */
    private void enableNew(String file) {
        library.load();
        for (ModLibrary.Mod lm : library.mods) if (lm.file.equalsIgnoreCase(file)) lm.enabled = true;
        try { library.save(); } catch (Exception ignored) { }
    }

    private void uninstall(ModCatalog.Mod m) {
        ModCatalog.Installed in = catalog.installedOf(m);
        if (in == null) return;
        if (queue.pending(m) != null) { toastDialog(m.name + " is in Downloads; cancel it there first."); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Remove " + m.name + "? Its file is deleted from the device.")
                .setPositiveButton("Remove", (x, w) -> {
                    ModDownloader.deleteTree(new File(library.dir, in.file));
                    ModDownloader.deleteTree(new File(modCache(), cacheName(in.file)));
                    catalog.forget(m.id);
                    library.load();
                    saveProfile();
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Settings: the catalogs subscribed to. */
    private View catalogSettings() {
        LinearLayout col = column();
        col.addView(heading("Mod catalogs"));
        col.addView(text("Catalogs list mods to install and update, as in Junction VIII. Checked once a day when the launcher opens.", 14, DIM));
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT);
        for (ModCatalog.Subscription sc : catalog.subs) {
            ViewGroup bs = buttonRow();
            LinearLayout info = column();
            info.addView(text(sc.name, 16, TEXT));
            String st = sc.count + " mods" + (sc.lastCheck > 0 ? ", checked " + df.format(new java.util.Date(sc.lastCheck)) : ", not checked yet");
            info.addView(text(st + (sc.error != null ? "\n⚠ " + sc.error : ""), 13, sc.error != null ? 0xFFFFC060 : DIM));
            if (!catalog.isDefault(sc)) bs.addView(small("Remove", v -> { catalog.removeSubscription(sc); catalog.rebuild(); refresh(); }));
            col.addView(details(info, bs));
        }
        col.addView(button("Add a catalog…", v -> {
            LinearLayout f = column();
            f.setPadding(dp(24), dp(8), dp(24), dp(8));
            EditText name = new EditText(this);
            name.setHint("Name (optional)");
            EditText url = new EditText(this);
            url.setHint("iros://Url/https$... or https://...catalog.xml");
            f.addView(name);
            f.addView(url);
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Add a mod catalog")
                    .setView(f)
                    .setPositiveButton("Add", (x, w) -> {
                        String err = catalog.addSubscription(name.getText().toString(), url.getText().toString());
                        if (err != null) { toastDialog(err); return; }
                        background(() -> { progress("Checking the new catalog"); String e = catalog.refresh(false); return e; });
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
        }));
        return col;
    }

    // ------------------------------------------------------------- the 2026-12-19 redesign (the user)
    // Seven entries (Play, Mods, Saves, Settings, Controls, Game, Help); pages that used to be entries
    // of their own are tabs (L1 / R1). The window at the top is the HELP line, as in FF8's menu: it
    // explains whatever the cursor is on, so the pages show names and values only. Settings is seven
    // groups of rows, a name and its value each; A opens the choices. The rows are made from the
    // sections the one long Settings page had (classicSettings), so every setting keeps what it does.

    private final java.util.WeakHashMap<View, String> helpOf = new java.util.WeakHashMap<>();
    private String statusText = "";
    private LinearLayout tabBar;
    private String settingsGroup;              // a group's title, or null: the list of groups
    private String settingsQuery = "";

    private static final String[][] MENU_HELP = {
        { "home", "Start the game. Your settings at a glance are below." },
        { "mods", "Your mods, more mods to get, and downloads. L1 / R1 switch between them." },
        { "states", "Save states, and your saves on Steam Cloud." },
        { "settings", "Seven groups; each shows what it is set to. Or find a setting by name." },
        { "controls", "Every button and button combination in one place." },
        { "game", "Your copy of FINAL FANTASY VIII: its files, editions and extras." },
        { "report", "Report a problem, or leave FF8Recomp." } };

    /** The groups: title, what the HELP line says, then the sections of classicSettings() in it. */
    private static final String[][] GROUPS = {
        { "Picture", "How the game looks: shape, resolution, filters and shaders.", "Display", "RetroArch shaders" },
        { "Speed and frame rate", "How fast and how smoothly the game runs.", "Frame rate", "Performance", "Frame generation" },
        { "Game rules", "Easier or harder: EXP from battles, magic from Draw, the Speed button.", "Game boosters", "Battles" },
        { "Second screen", "The lower screen of a dual-screen device, or the space below the game on one screen.", "Screen" },
        { "Sound and text", "Language, the game's volumes and its options.", "Language", "Sound", "Game options" },
        { "Start and updates", "What happens when you open FF8Recomp, its updates, and Steam.", "Start", "Updates", "Steam" },
        { "Storage", "Where your game files, mods and saves are kept, the mod catalogs and the mod cache.", "Storage", "Mod catalogs", "Mod cache" } };

    /** The tabs of each menu entry: page, name, ... (the first is the entry's own page). */
    private String[] tabsOf(String p) {
        java.util.List<String[]> sets = new java.util.ArrayList<>();
        if (MODS) sets.add(new String[] { "mods", "Installed", "catalog", "Get mods", "downloads", "Downloads" });
        sets.add(STEAM_ACHIEVEMENTS ? new String[] { "states", "Save states", "cloud", "Steam Cloud" } : new String[] { "states", "Save states" });
        sets.add(new String[] { "controls", "Shortcuts", "buttons", "Buttons", "onscreen", "On-screen pad" });
        java.util.List<String> g = new java.util.ArrayList<>(java.util.Arrays.asList("game", "Files"));
        if (install.has(GameInstall.ED_2013) || ChocoboWorld.exe(install.game) != null) { g.add("chocobo"); g.add("Chocobo World"); }
        if (ACHIEVEMENTS || RETRO_ACHIEVEMENTS) { g.add("achievements"); g.add("Achievements"); }
        sets.add(g.toArray(new String[0]));
        for (String[] s : sets) for (int i = 0; i < s.length; i += 2) if (s[i].equals(p)) return s;
        return null;
    }

    /** The menu entry a page belongs to. */
    private String menuOf(String p) {
        String[] t = tabsOf(p);
        return t != null ? t[0] : p;
    }

    private void fillTabs() {
        tabBar.removeAllViews();
        String[] t = tabsOf(page);
        if (t == null || t.length < 4) { tabBar.setVisibility(View.GONE); return; }
        tabBar.setVisibility(View.VISIBLE);
        tabBar.addView(shoulder("L1"));                   // the shoulder buttons on either side, as FF8's menus show them
        for (int i = 0; i < t.length; i += 2) {
            final String to = t[i];
            Button b = compact(small(t[i + 1], v -> show(to)));
            boolean on = to.equals(page);
            b.setTextColor(on ? ACCENT : DIM);
            b.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (!on) b.setBackground(null);
            helpOf.put(b, t[i + 1] + (on ? "" : ": L1 / R1 switch the tabs"));
            tabBar.addView(b);
        }
        tabBar.addView(shoulder("R1"));
        theme(tabBar);
    }

    /** "L1" / "R1" beside the tabs, centred on them. */
    private TextView shoulder(String key) {
        TextView k = text(key, smallScreen ? 13 : 15, DIM);
        k.setTypeface(Typeface.DEFAULT_BOLD);
        k.setPadding(dp(key.equals("L1") ? 2 : 10), 0, dp(key.equals("L1") ? 10 : 2), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = android.view.Gravity.CENTER_VERTICAL;
        k.setLayoutParams(lp);
        return k;
    }

    private void switchTab(int dir) {
        String[] t = tabsOf(page);
        if (t == null || t.length < 4) return;
        for (int i = 0; i < t.length; i += 2) if (t[i].equals(page)) {
            int n = t.length / 2, k = ((i / 2 + dir) % n + n) % n;
            sound(Sfx.CURSOR);
            show(t[2 * k]);
            View first = content.getChildAt(0);
            if (first != null) first.post(() -> { View f = first.focusSearch(View.FOCUS_DOWN); if (f != null && f != playButton) f.requestFocus(); else first.requestFocus(); });
            return;
        }
    }

    /** The HELP line: what the focused view (or what holds it) is for, else the launcher's state. */
    private void showHelp(View focused) {
        if (status == null) return;
        String h = null;
        for (View v = focused; v != null && h == null; v = v.getParent() instanceof View ? (View) v.getParent() : null) h = helpOf.get(v);
        status.setText(h != null ? h : statusText);
    }

    // ---- rows: a name and its value; the cursor's window when focused ----

    private LinearLayout settingRow(String label, String value, String help, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setMinimumHeight(dp(smallScreen ? 34 : 44));
        r.setPadding(dp(10), dp(6), dp(12), dp(6));
        TextView a = text(label, smallScreen ? 15 : 17, TEXT);
        r.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView v = text(value == null ? "" : value, smallScreen ? 14 : 16, ACCENT);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(smallScreen ? 180 : 330));
        v.setPadding(dp(12), 0, 0, 0);
        r.addView(v);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] { android.R.attr.state_pressed }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] {}, new android.graphics.drawable.ColorDrawable(0));
        r.setBackground(sl);
        r.setOnClickListener(x -> { if (x.isEnabled()) { showHelp(x); l.onClick(x); } });
        r.setTag("focus:row:" + label);
        if (help != null && !help.isEmpty()) helpOf.put(r, help);
        return r;
    }

    private static void setRowValue(View row, String value) {
        if (row instanceof LinearLayout && ((LinearLayout) row).getChildCount() > 1) ((TextView) ((LinearLayout) row).getChildAt(1)).setText(value);
    }

    /** A choice's own name: its text up to the note after it. */
    private static String choiceName(CharSequence t) {
        String s = t.toString();
        int k = s.indexOf("   ");
        if (k < 0) k = s.indexOf('\n');
        int c = s.indexOf(": ");                         // "Balanced: the screen's resolution" -> Balanced
        if (c > 0 && c < 28 && (k < 0 || c < k)) k = c;
        s = (k < 0 ? s : s.substring(0, k)).trim();
        return s.replace(" (recommended)", "").replace(", recommended", "").trim();
    }

    private static String checkedName(RadioGroup g) {
        for (int i = 0; i < g.getChildCount(); i++)
            if (g.getChildAt(i) instanceof RadioButton && ((RadioButton) g.getChildAt(i)).isChecked()) return choiceName(((RadioButton) g.getChildAt(i)).getText());
        return "";
    }

    /** A row for a group of choices: A opens them in a window; choosing presses the choice itself. */
    private View radioRow(String label, RadioGroup g, String help, LinearLayout out) {
        final LinearLayout[] row = new LinearLayout[1];
        row[0] = settingRow(label, checkedName(g), help, v -> {
            java.util.List<RadioButton> rbs = new java.util.ArrayList<>();
            for (int i = 0; i < g.getChildCount(); i++)
                if (g.getChildAt(i) instanceof RadioButton && g.getChildAt(i).isEnabled()) rbs.add((RadioButton) g.getChildAt(i));
            CharSequence[] items = new CharSequence[rbs.size()];
            int cur = -1;
            for (int i = 0; i < items.length; i++) { items[i] = rbs.get(i).getText(); if (rbs.get(i).isChecked()) cur = i; }
            ff(new AlertDialog.Builder(this).setTitle(label).setSingleChoiceItems(items, cur, (d, w) -> {
                d.dismiss();
                RadioButton rb = rbs.get(w);
                if (!rb.isChecked()) { sound(Sfx.OK); rb.performClick(); }
                setRowValue(row[0], checkedName(g));
                updateStatus();
            }).setNegativeButton("Cancel", null).show());
        });
        g.setVisibility(View.GONE);          // kept: its choices and their listeners are what the row presses
        out.addView(row[0]);
        out.addView(g);
        return row[0];
    }

    private View checkRow(CheckBox c, String extraHelp, LinearLayout out) {
        String s = c.getText().toString();
        int k = s.indexOf('\n');
        String label = (k < 0 ? s : s.substring(0, k)).trim();
        String help = join(k < 0 ? null : s.substring(k + 1).trim(), extraHelp);
        final LinearLayout row = settingRow(label, c.isChecked() ? "On" : "Off", help, v -> {
            c.performClick();
            setRowValue(v, c.isChecked() ? "On" : "Off");
            updateStatus();
        });
        if (!c.isEnabled()) { row.setEnabled(false); row.setAlpha(0.5f); }
        c.setVisibility(View.GONE);
        out.addView(row);
        out.addView(c);
        return row;
    }

    private static String join(String a, String b) {
        if (a == null || a.isEmpty()) return b;
        if (b == null || b.isEmpty()) return a;
        return a + " " + b;
    }

    private boolean isExplanation(View v) {
        return v instanceof TextView && !(v instanceof Button) && !(v instanceof android.widget.CompoundButton) && !(v instanceof EditText)
                && ((TextView) v).getCurrentTextColor() == DIM;
    }

    private boolean isLabel(View v) {
        return v instanceof TextView && !(v instanceof Button) && !(v instanceof android.widget.CompoundButton) && !(v instanceof EditText)
                && ((TextView) v).getCurrentTextColor() == TEXT;
    }

    private static void detach(View v) { if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v); }

    /** The views of classic sections as rows: choices and switches become one line each, the
     *  explanations go to the HELP line of the row they belong to; anything else stays as it was. */
    private void compactInto(java.util.List<View> views, LinearLayout out, String section, java.util.Set<View> heads) {
        String pending = null;
        View last = null;
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            detach(v);
            if (heads.contains(v)) {          // a section's name, small, over its rows
                TextView t = text(((TextView) v).getText().toString(), smallScreen ? 12 : 13, ACCENT);
                t.setTypeface(Typeface.DEFAULT_BOLD);
                t.setLetterSpacing(0.06f);
                t.setPadding(dp(10), out.getChildCount() == 0 ? 0 : dp(14), 0, dp(2));
                t.setText(t.getText().toString().toUpperCase(java.util.Locale.ROOT));
                out.addView(t);
                last = null;
                continue;
            }
            if (isExplanation(v)) {
                String t = ((TextView) v).getText().toString().trim();
                if (t.startsWith("In the game: press L3") || t.startsWith("In game: press Start during a movie")) continue;   // Controls > Shortcuts lists them
                if (last != null && helpOf.get(last) == null) helpOf.put(last, t);
                else pending = join(pending, t);
                continue;
            }
            int at = i + 1;                   // a label, perhaps an explanation, then its choices
            String between = null;
            while (at < views.size() && isExplanation(views.get(at))) between = join(between, ((TextView) views.get(at++)).getText().toString().trim());
            if (isLabel(v) && at < views.size() && views.get(at) instanceof RadioGroup) {
                String s = ((TextView) v).getText().toString();
                int k = s.indexOf('\n');
                for (int x = i + 1; x < at; x++) detach(views.get(x));
                i = at;
                RadioGroup g = (RadioGroup) views.get(i);
                detach(g);
                last = radioRow((k < 0 ? s : s.substring(0, k)).trim(), g, join(join(k < 0 ? null : s.substring(k + 1).trim(), between), pending), out);
                pending = null;
                continue;
            }
            if (v instanceof RadioGroup) {            // choices without a label of their own: after a switch, that switch's kind
                String name = section;
                if (last != null && last.getTag() instanceof String && ((String) last.getTag()).startsWith("focus:row:")) name = ((String) last.getTag()).substring(10) + ": style";
                last = radioRow(name, (RadioGroup) v, pending, out);
                pending = null;
                continue;
            }
            if (v instanceof CheckBox) { last = checkRow((CheckBox) v, pending, out); pending = null; continue; }
            if (v instanceof LinearLayout && !(v instanceof RadioGroup) && ((LinearLayout) v).getOrientation() == LinearLayout.VERTICAL && hasChoices((ViewGroup) v)) {
                java.util.List<View> inner = new java.util.ArrayList<>();
                ViewGroup g = (ViewGroup) v;
                for (int k = 0; k < g.getChildCount(); k++) inner.add(g.getChildAt(k));
                g.removeAllViews();
                compactInto(inner, out, section, heads);
                last = out.getChildCount() > 0 ? out.getChildAt(out.getChildCount() - 1) : null;
                if (last != null && last.getVisibility() == View.GONE && out.getChildCount() > 1) last = out.getChildAt(out.getChildCount() - 2);
                continue;
            }
            if (v instanceof android.widget.Space) continue;   // the rows keep their own spacing
            if (isLabel(v) && ((TextView) v).getText().toString().contains("\n")) {   // "Sharpen: off\nwhat it does": the name stays, the rest is HELP
                String s = ((TextView) v).getText().toString();
                ((TextView) v).setText(s.substring(0, s.indexOf('\n')));
                ((TextView) v).setPadding(dp(10), dp(6), 0, 0);
                pending = join(s.substring(s.indexOf('\n') + 1).trim(), pending);
                out.addView(v);
                last = v;
                continue;
            }
            out.addView(v);
            if (pending != null) { helpOf.put(v, pending); pending = null; }
            last = v;
        }
        if (pending != null && last != null) helpOf.put(last, join(helpOf.get(last), pending));
        for (int i = out.getChildCount() - 2; i >= 0; i--) {
            View h = out.getChildAt(i), r = out.getChildAt(i + 1);
            if (!(h instanceof TextView) || h instanceof Button || !(r.getTag() instanceof String)) continue;
            String title = ((TextView) h).getText().toString(), row = ((String) r.getTag()).replace("focus:row:", "");
            if (((TextView) h).getCurrentTextColor() == ACCENT && title.equalsIgnoreCase(row)) {
                r.setPadding(r.getPaddingLeft(), r.getPaddingTop() + h.getPaddingTop() / 2, r.getPaddingRight(), r.getPaddingBottom());
                out.removeViewAt(i);
            }
        }
    }

    private static boolean hasChoices(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) if (g.getChildAt(i) instanceof RadioGroup || g.getChildAt(i) instanceof CheckBox) return true;
        return false;
    }

    /** classicSettings() cut into its sections by heading; a box that holds headings of its own (the
     *  mod catalogs, the mod cache) is opened up. A heading used twice ("Controller") is one section. */
    private java.util.LinkedHashMap<String, java.util.List<View>> classicSections(java.util.Set<View> headsOut) {
        tocHeadings = new java.util.ArrayList<>();
        View page = classicSettings();
        java.util.List<TextView> heads = tocHeadings;
        tocHeadings = null;
        headsOut.addAll(heads);
        LinearLayout col = (LinearLayout) ((ScrollView) page).getChildAt(0);
        java.util.List<View> flat = new java.util.ArrayList<>();
        flatten(col, heads, flat);
        java.util.LinkedHashMap<String, java.util.List<View>> out = new java.util.LinkedHashMap<>();
        String cur = "";
        for (View v : flat) {
            if (heads.contains(v)) cur = ((TextView) v).getText().toString();
            out.computeIfAbsent(cur, k -> new java.util.ArrayList<>()).add(v);
        }
        return out;
    }

    private static void flatten(ViewGroup g, java.util.List<TextView> heads, java.util.List<View> out) {
        java.util.List<View> kids = new java.util.ArrayList<>();
        for (int i = 0; i < g.getChildCount(); i++) kids.add(g.getChildAt(i));
        g.removeAllViews();
        for (View v : kids) {
            boolean opens = false;
            if (v instanceof LinearLayout && !(v instanceof RadioGroup))
                for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) if (heads.contains(((ViewGroup) v).getChildAt(i))) opens = true;
            if (opens) flatten((ViewGroup) v, heads, out); else out.add(v);
        }
    }

    /** The named sections as rows, in one column. */
    private LinearLayout sectionsColumn(String... names) {
        java.util.Set<View> heads = new java.util.HashSet<>();
        java.util.Map<String, java.util.List<View>> secs = classicSections(heads);
        LinearLayout out = column();
        for (String n : names) {
            java.util.List<View> v = secs.get(n);
            if (v != null) compactInto(v, out, n, heads);
        }
        if (out.getChildCount() == 0) out.addView(text("Nothing here on this device.", 15, DIM));
        return out;
    }

    // ---- Settings: the groups, a group, search ----

    private View settingsPage() {
        LinearLayout col = column();
        if (settingsGroup != null) {
            String[] g = group(settingsGroup);
            if (g == null) { settingsGroup = null; return settingsPage(); }
            LinearLayout back = settingRow("‹  " + g[0], "", "Back to the seven groups (B).", v -> closeSettingsGroup());
            ((TextView) back.getChildAt(0)).setTextColor(DIM);
            col.addView(back);
            col.addView(sectionsColumn(java.util.Arrays.copyOfRange(g, 2, g.length)));
            return scroll(col);
        }
        EditText q = new EditText(this);
        q.setSingleLine(true);
        q.setHint("Find a setting: speed, CRT, second screen…");
        q.setText(settingsQuery);
        q.setTextSize(smallScreen ? 15 : 17);
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        helpOf.put(q, "Type part of a setting's name or what it does; the matching settings show below.");
        col.addView(q, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout list = column();
        col.addView(list);
        fillSettingsList(list);
        q.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int c, int d) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (s.toString().equals(settingsQuery)) return;
                settingsQuery = s.toString();
                fillSettingsList(list);
                theme(list);
            }
        });
        return scroll(col);
    }

    private String[] group(String title) {
        for (String[] g : GROUPS) if (g[0].equals(title)) return g;
        return null;
    }

    private void openSettingsGroup(String title) {
        settingsGroup = title;
        settingsQuery = "";
        scrollY = 0;
        shownPage = null;            // a new page: from its top
        refresh();
        View f = content.findViewWithTag("focus:row:‹  " + title);
        if (f != null) f.post(() -> { View n = f.focusSearch(View.FOCUS_DOWN); (n != null && n != playButton ? n : f).requestFocus(); });
    }

    private void closeSettingsGroup() {
        String was = settingsGroup;
        settingsGroup = null;
        shownPage = null;
        refresh();
        View f = content.findViewWithTag("focus:row:" + was);
        if (f != null) f.post(f::requestFocus);
    }

    private void fillSettingsList(LinearLayout list) {
        list.removeAllViews();
        String q = settingsQuery.trim().toLowerCase(java.util.Locale.ROOT);
        if (q.isEmpty()) {
            for (String[] g : GROUPS) list.addView(settingRow(g[0], groupSummary(g[0]) + "  ›", g[1], v -> openSettingsGroup(g[0])));
            return;
        }
        // search: every group's rows, and the Controls pages', those whose name or HELP has the words
        java.util.Set<View> heads = new java.util.HashSet<>();
        java.util.Map<String, java.util.List<View>> secs = classicSections(heads);
        int found = 0;
        for (java.util.Map.Entry<String, java.util.List<View>> e : secs.entrySet()) {
            String where = groupOf(e.getKey());
            LinearLayout tmp = column();
            compactInto(e.getValue(), tmp, e.getKey(), heads);
            java.util.List<View> kids = new java.util.ArrayList<>();
            for (int i = 0; i < tmp.getChildCount(); i++) kids.add(tmp.getChildAt(i));
            tmp.removeAllViews();
            for (int i = 0; i < kids.size(); i++) {
                View v = kids.get(i);
                if (v.getVisibility() == View.GONE || v.getParent() != null) continue;   // a row's own choices go with the row
                String name = v instanceof LinearLayout && v.getTag() instanceof String && ((String) v.getTag()).startsWith("focus:row:")
                        ? ((String) v.getTag()).substring(10) : v instanceof Button ? ((Button) v).getText().toString() : null;
                if (name == null) continue;
                String hay = (name + " " + (helpOf.get(v) == null ? "" : helpOf.get(v)) + " " + e.getKey() + " " + where).toLowerCase(java.util.Locale.ROOT);
                if (!hay.contains(q)) continue;
                list.addView(v);
                if (i + 1 < kids.size() && kids.get(i + 1).getVisibility() == View.GONE) list.addView(kids.get(i + 1));   // its choices
                if (v instanceof LinearLayout && where != null) helpOf.put(v, join("(" + where + ")", helpOf.get(v)));
                found++;
            }
        }
        if (found == 0) list.addView(text("Nothing matches. Try another word.", 15, DIM));
    }

    /** Which page a classic section is on now. */
    private String groupOf(String section) {
        for (String[] g : GROUPS) for (int i = 2; i < g.length; i++) if (g[i].equals(section)) return "Settings > " + g[0];
        if (section.equals("Controller")) return "Controls > Buttons";
        if (section.equals("On-screen controls")) return "Controls > On-screen pad";
        if (section.equals("Steam Cloud saves")) return "Saves > Steam Cloud";
        return null;
    }

    /** What a group is set to now, in a few words. */
    private String groupSummary(String g) {
        String[] aspects = { "4:3", "Everything stretched", "16:9", "16:9 stretched", "4:3, battles full height" };
        String[] renderers = { "Vulkan", "OpenGL ES" };
        switch (g) {
        case "Picture": return aspects[Math.max(0, Math.min(4, prefs.getInt("aspect", 2)))] + " · " + renderers[Math.max(0, Math.min(1, prefs.getInt("renderer", 0)))];
        case "Speed and frame rate": return fpsName(fpsMode());
        case "Game rules": return "EXP " + prefs.getInt("exp", 1) + "× · Draw " + prefs.getInt("draw", 1) + "×";
        case "Second screen": return !prefs.getBoolean("bottom_screen", true) ? "Off" : prefs.getBoolean("ds_view", false) ? "DS view" : "Panels";
        case "Sound and text": return prefs.getBoolean("menu_sounds", true) ? "Launcher sounds on" : "Launcher sounds off";
        case "Start and updates": return prefs.getBoolean("quick_launch", false) ? "Quick Launch" : "Launcher first";
        case "Storage": { int p = Storage.place(this); return p == Storage.CUSTOM ? "Custom folder" : p == 1 ? "SD card" : "Internal storage"; }
        default: return "";
        }
    }

    // ---- Play: the newest save, and the settings people change most ----

    private View homePage() {
        LinearLayout col = column();
        TextView t = text("CONTINUE", smallScreen ? 12 : 13, ACCENT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.06f);
        col.addView(t);
        String newest = newestSave();
        col.addView(text(newest == null ? "No saves yet: Play starts a new game." : newest, smallScreen ? 18 : 24, TEXT));
        ViewGroup row = buttonRow();
        Button pb = button("Play", v -> play());
        pb.setTextSize(smallScreen ? 18 : 22);
        pb.setTypeface(Typeface.DEFAULT_BOLD);
        pb.setEnabled(ready() && !busy);
        pb.setTag("focus:home:play");
        helpOf.put(pb, ready() ? "Starts the game. Start on the controller does the same from anywhere." : statusText);
        row.addView(pb);
        Button saves = small("Saves…", v -> show("states"));
        helpOf.put(saves, "Your save states, and your saves on Steam Cloud.");
        row.addView(saves);
        col.addView(row);
        col.addView(space(12));
        TextView g = text("AT A GLANCE", smallScreen ? 12 : 13, ACCENT);
        g.setTypeface(Typeface.DEFAULT_BOLD);
        g.setLetterSpacing(0.06f);
        col.addView(g);
        String[][] glance = { { "Frame rate", "Speed and frame rate" }, { "Second screen", "Second screen" }, { "EXP and Draw", "Game rules" }, { "Display", "Picture" } };
        for (String[] e : glance) {
            String value = e[0].equals("Frame rate") ? fpsName(fpsMode()) : groupSummary(e[1]);
            col.addView(settingRow(e[0], value + "  ›", "Settings > " + e[1], v -> { settingsQuery = ""; show("settings"); openSettingsGroup(e[1]); }));
        }
        return scroll(col);
    }

    /** "Centra - Lenown Plains · Slot 1, save 27 · 30:35": the save written last, or null. */
    private String newestSave() {
        File dir = new File(install.files, "save");
        File best = null;
        int bs = 0, bn = 0;
        for (int s = 1; s <= SaveFiles.SLOTS; s++)
            for (int n = 1; n <= SaveFiles.SAVES; n++) {
                File f = SaveFiles.file(dir, s, n);
                if (f.isFile() && (best == null || f.lastModified() > best.lastModified())) { best = f; bs = s; bn = n; }
            }
        if (best == null) return null;
        String d = SaveFiles.describe(dir, bs, bn);
        return SaveFiles.label(bs, bn) + (d == null || d.isEmpty() ? "" : "\n" + d);
    }

    // ---- Controls > Shortcuts: every button combination ----

    private View shortcutsPage() {
        LinearLayout col = column();
        String[][] fixed = {
            { "Faster / slower", "L3, then R1 / L1", "Steps the game's speed. Needs a Frame rate other than Original speed; limited by the screen's refresh rate." },
            { "Speed on / off", "L3, then L2 or R2", "Switches the speed you chose on and off (Settings > Game rules > Speed button)." },
            { "Random battles on / off", "L3, then Y", "While you play; the second screen's Battles button does the same." },
            { "Battles at 15 / 30 FPS", "L3, then A", "Original speed or Fast battles, until the game closes." },
            { "Skip a movie", "L3, then X  ·  or Start", "During a movie." },
            { "Change the save-state slot", "Select + Left / Right", "Slots 1 to 10." },
            { "Leave the game", "hold Select + Start", "Hold for a second. Also on the second screen: More (DS view) or Leave at the end of the panels' buttons." } };
        TextView h = text("IN THE GAME", smallScreen ? 12 : 13, ACCENT);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setLetterSpacing(0.06f);
        h.setPadding(dp(10), 0, 0, dp(2));
        col.addView(h);
        for (int i = 0; i < 2; i++) {
            final boolean load = i == 1;
            final String name = load ? "Load a state" : "Save a state";
            String combo = ButtonMap.stateCombo(prefs, load);
            col.addView(settingRow(name, combo == null ? "no button" : combo.replace("+", " + "),
                    (load ? "Loads the current slot." : "Saves everything in the current slot.") + " A: choose the button pressed with Select.", v -> ff(new AlertDialog.Builder(this)
                    .setTitle(name + ": Select and").setSingleChoiceItems(ButtonMap.STATE_NAMES, ButtonMap.stateButton(prefs, load), (d, w) -> {
                        d.dismiss();
                        ButtonMap.chooseState(prefs, load, w);
                        refresh();
                    }).setNegativeButton("Cancel", null).show())));
        }
        for (String[] f : fixed) {
            LinearLayout r = settingRow(f[0], f[1], f[2] + " (fixed)", v -> { });
            col.addView(r);
        }
        if (!FF7_CONTROLLER_EXTRAS) {
            final String[] keys = { "Off", "Start", "L3", "R3" };
            final int cur = Math.max(0, Math.min(3, prefs.getInt("panel_key", 0)));
            col.addView(settingRow("Open the panels (one screen)", keys[cur],
                    "Shows or hides the second screen's page over the game on a device with one screen. The game then doesn't get this button: Start is its pause, L3 starts the shortcuts above.",
                    v -> ff(new AlertDialog.Builder(this).setTitle("Open the panels with").setSingleChoiceItems(keys, cur, (d, w) -> {
                        d.dismiss();
                        prefs.edit().putInt("panel_key", w).apply();
                        refresh();
                    }).setNegativeButton("Cancel", null).show())));
        }
        TextView n = text("The on-screen pad has an L3 button too: Controls > On-screen pad > Size and layout.", 14, DIM);
        n.setPadding(dp(10), dp(12), 0, 0);
        col.addView(n);
        return scroll(col);
    }


    /** Every setting, built the way the one long Settings page was (until 0.4.27); the groups, the
     *  Controls page and search take their sections from it (classicSections). */
    private View classicSettings() {
        LinearLayout col = column();
        col.addView(heading("Updates"));
        Updater.Release up = Updater.available;
        if (Updater.status.isEmpty()) Updater.status = "FF8Recomp " + Updater.installedVersion(this);
        updateLine = text(updateText(), 15, up != null ? ACCENT : DIM);
        col.addView(updateLine);
        col.addView(space(8));
        LinearLayout ub = new LinearLayout(this);
        ub.addView(button("Check now", v -> checkUpdates(true)));
        if (up != null) {
            Button go = button("Update to " + up.version, v -> installUpdate());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(12);
            ub.addView(go, lp);
        }
        col.addView(ub);
        col.addView(text("Installed: " + Updater.installedVersion(this) + "   ·   from github.com/" + Updater.REPO, 13, DIM));
        col.addView(space(18));
        if (MENU_SOUNDS) {
            CheckBox ms = new CheckBox(this);
            ms.setText("Menu sounds (the game's own, from your game files)");
            ms.setTextSize(16);
            ms.setChecked(prefs.getBoolean("menu_sounds", true));
            ms.setOnCheckedChangeListener((b, on) -> { prefs.edit().putBoolean("menu_sounds", on).apply(); loadSounds(); });
            col.addView(ms);
            col.addView(space(10));
        }
        if (!ACHIEVEMENTS) {   // the Steam sign-in lives here while the Achievements page is off
            col.addView(heading("Steam"));
            if (STEAM_ACHIEVEMENTS) steamSection(col); else steamAccountSection(col);
            col.addView(space(10));
        }
        col.addView(heading("Language"));
        col.addView(text("The game's text and menus. The Remastered has English, French, German, Spanish and Italian; "
                + "the 2013 release runs in English.", 14, DIM));
        RadioGroup lg = new RadioGroup(this);
        int curLang = prefs.getInt("game_language", 1);
        for (String[] l : GameInstall.LANGUAGES) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            final int v = Integer.parseInt(l[0]);
            boolean have = !install.hasGame() || install.hasLanguage(v);
            rb.setText(have ? l[1] : l[1] + "\nWith the Remastered (Game files)");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setOnClickListener(x -> prefs.edit().putInt("game_language", v).apply());
            lg.addView(rb);
            if (v == curLang) rb.setChecked(true);
        }
        col.addView(lg);
        File sd = Storage.sdRoot(this);
        {
            col.addView(space(10));
            col.addView(heading("Storage"));
            col.addView(text("Where your game files, mods, saves and save states are kept. Moving them takes a few "
                    + "minutes; the built game itself always stays in internal storage. A custom folder (for example "
                    + "/sdcard/FF8Recomp) is easy to back up or sync, and needs Android's \"All files access\".", 14, DIM));
            RadioGroup sg = new RadioGroup(this);
            int place = Storage.place(this);
            File custom = Storage.customRoot(this);
            java.util.List<String[]> places = new java.util.ArrayList<>();
            places.add(new String[] { "0", "Internal storage", ModDownloader.human(Storage.internalRoot(this).getUsableSpace()) + " free" });
            if (sd != null || place == Storage.SD)
                places.add(new String[] { "1", "SD card", sd != null ? ModDownloader.human(sd.getUsableSpace()) + " free" : "not inserted" });
            places.add(new String[] { "2", "Custom folder", custom != null
                    ? custom.getAbsolutePath() + (custom.isDirectory() ? ", " + ModDownloader.human(custom.getUsableSpace()) + " free" : ", not there")
                    : "A folder you choose on the device or the SD card" });
            for (String[] pl : places) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                rb.setText(pl[1] + "\n" + pl[2]);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final int to = Integer.parseInt(pl[0]);
                rb.setChecked(to == place);
                rb.setEnabled(to != Storage.SD || sd != null);
                rb.setOnClickListener(x -> {
                    if (to == Storage.CUSTOM) customStorage();
                    else if (to != Storage.place(this)) moveStorage(to, null);
                    refresh();                               // the radio shows the real place until moved
                });
                sg.addView(rb);
            }
            col.addView(sg);
            if (place == Storage.CUSTOM) col.addView(small("Choose another folder", v -> customStorage()));
            // FF7Recomp #120: the mods (with their lists and downloads) in a folder of their own
            File mc = Storage.modsCustom(this);
            col.addView(space(6));
            col.addView(text("Mods folder", 16, TEXT));
            col.addView(text(mc == null
                    ? "Your mods are kept with the files above. You can keep them in a folder of their own instead, for "
                      + "example on the SD card while the game stays in internal storage. Needs Android's \"All files access\"."
                    : "Your mods, mod lists and mod downloads are in " + mc.getAbsolutePath()
                      + (mc.isDirectory() ? " (" + ModDownloader.human(mc.getUsableSpace()) + " free)." : " (not there now)."), 14, DIM));
            col.addView(small(mc == null ? "Choose a mods folder" : "Choose another mods folder", v -> modsFolder()));
            if (mc != null) col.addView(small("Move the mods back", v -> moveMods(null)));
        }
        col.addView(space(10));
        col.addView(heading("Frame rate"));
        RadioGroup g = new RadioGroup(this);
        int cur = fpsMode();
        // FF8 (FFNx ff8_fps_limiter): Original, Default, 30 FPS battles, 60 FPS. FF7's 5 (60 FPS
        // with battles at 30, #64) and 4 (120 FPS) do not exist for FF8.
        col.addView(text("FF8 counts its frames: battles are made for 15 a second and the rest for 30, and more of them "
                + "would play the game faster. For smooth motion at the right speed, use Frame generation below. In the game, L3 "
                + "then A, or the second screen's Battle FPS button, switches between Original speed and Fast battles (until "
                + "the game closes).", 14, DIM));
        for (int mode : new int[] { 1, 0, 2, 3 }) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            // one line: the name, then a short dim note
            android.text.SpannableString label = new android.text.SpannableString(fpsName(mode) + "   " + fpsDetail(mode));
            int at = fpsName(mode).length();
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), at, label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), at, label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int m = mode;
            rb.setOnClickListener(v -> { prefs.edit().putInt("fps", m).apply(); refresh(); });
            g.addView(rb);
            if (mode == cur) rb.setChecked(true);
        }
        col.addView(g);
        // Performance: render scale and frame skipping (heat and battery on smaller devices)
        col.addView(space(16));
        col.addView(heading("Performance"));
        col.addView(text(BOOSTERS ? "How hard the GPU works. Balanced renders at the screen's resolution and, when the game is "
                + "sped up, draws only the frames normal speed would." : "How hard the GPU works. Balanced renders at the screen's resolution.", 14, DIM));
        RadioGroup pg = new RadioGroup(this);
        String[] perfNames = {
            "Cooler: a lower resolution, for weaker devices or long sessions",
            "Balanced: the screen's resolution (recommended)",
            BOOSTERS ? "Best quality: the resolution mods ask for, every frame drawn when sped up" : "Best quality: no limit on the resolution",
        };
        int curPerf = prefs.getInt("perf", 1);
        for (int p = 0; p < perfNames.length; p++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(perfNames[p]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int pv = p;
            rb.setOnClickListener(v -> prefs.edit().putInt("perf", pv).apply());
            pg.addView(rb);
            if (p == curPerf) rb.setChecked(true);
        }
        col.addView(pg);
        // catch-up frame skipping at normal speed (FF7Recomp #123, #124)
        CheckBox catchUp = new CheckBox(this);
        catchUp.setText("Skip frames to keep normal speed\nWhen the device can't draw every frame, some are left undrawn so the game "
                + "keeps its speed. Off: every frame is drawn, and heavy scenes play slower.");
        catchUp.setTextColor(TEXT);
        catchUp.setTextSize(16);
        catchUp.setChecked(prefs.getBoolean("catch_up", true));
        catchUp.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("catch_up", on).apply());
        col.addView(catchUp);
        if (BOOSTERS) {
            // Game boosters (docs/ROADMAP.md M8): how each game starts; in game the bottom screen's
            // Speed / Battles / Battle+ buttons and FFNx's L3 shortcuts change them.
            col.addView(space(16));
            col.addView(heading("Game boosters"));
            col.addView(text("How the game starts. In game: the bottom screen's Speed, Battles and Battle+ buttons, or L3 then "
                    + "R1/L1 (speed), A (random battles), B (battle enhancement). Icons in the top-right corner show what is on.", 14, DIM));
            RadioGroup sg = new RadioGroup(this);
            sg.setOrientation(smallScreen ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            int curSpeed = boosterSpeed();
            for (int sp = 1; sp <= 3; sp++) {
                RadioButton rb = new RadioButton(this);
                rb.setText(sp + "× speed   ");
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                rb.setId(View.generateViewId());
                final int v = sp;
                rb.setOnClickListener(x -> { prefs.edit().putInt("speed", v).putBoolean("turbo", v > 1).apply(); refresh(); });
                sg.addView(rb);
                if (sp == curSpeed) rb.setChecked(true);
            }
            col.addView(sg);
            CheckBox noBattles = new CheckBox(this);
            noBattles.setText("No random battles\nScripted battles and bosses still happen.");
            noBattles.setTextColor(TEXT);
            noBattles.setTextSize(16);
            noBattles.setChecked(prefs.getBoolean("no_encounters", false));
            noBattles.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("no_encounters", on).apply());
            col.addView(noBattles);
            CheckBox bplus = new CheckBox(this);
            bplus.setText("Battle enhancement\nThe party's HP and MP stay full in battle, and the Limit gauge is full.");
            bplus.setTextColor(TEXT);
            bplus.setTextSize(16);
            bplus.setChecked(prefs.getBoolean("battle_plus", false));
            bplus.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("battle_plus", on).apply());
            col.addView(bplus);
            CheckBox saveAny = new CheckBox(this);
            saveAny.setText("Save anywhere" + "\n" + "Save from the menu outside save points too. Keep a second save file: a save made in the "
                    + "middle of an event can leave you stuck.");
            saveAny.setTextColor(TEXT);
            saveAny.setTextSize(16);
            saveAny.setChecked(prefs.getBoolean("save_anywhere", false));
            saveAny.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("save_anywhere", on).apply());
            col.addView(saveAny);
            multiplierRow(col, "Gil from battles", "gil");
            multiplierRow(col, "EXP from battles", "exp");    // GitHub #32
            multiplierRow(col, "AP from battles (materia growth)", "ap");
        } else {
            // FF8 (#20): the party's EXP from battles, with none for low-level play (src/ffnx_port/boosters.cpp)
            col.addView(space(16));
            col.addView(heading("Battles"));
            multiplierRow(col, "EXP from battles", "exp", new int[] { 0, 1, 2, 5, 10 });
            col.addView(text("For the party; GFs get their usual EXP. 0×: no EXP, so the party and the enemies "
                    + "(whose levels follow the party's) stay at their level. The results screen shows what is given.", 14, DIM));
            // #21: Draw > Stock times this (boosters.cpp hooks the game's draw formula)
            multiplierRow(col, "Magic from Draw", "draw", new int[] { 1, 2, 3, 5, 10 });
            col.addView(text("Draw > Stock from enemies: the spells you get, up to 100 of a kind. Draw points on the map "
                    + "and Draw > Cast are as before.", 14, DIM));
            // #18: what the Speed button (bottom screen, or the button chosen for it) steps through
            col.addView(choiceRow("Speed button\nWhat the Speed button on the second screen's game panel steps through.",
                    new String[] { "2× on / off   ", "1.5×, 2×, 3×   ", "1.5× on / off   " }, new int[] { 0, 1, 2 }, "speed_steps", 0));
        }
        col.addView(space(16));
        col.addView(heading("Display"));
        RadioGroup ar = new RadioGroup(this);
        String[][] aspects = {
            { "0", "4:3, original", "Black bars at the sides of a 16:9 screen" },
            // #14: FFNx's widescreen code with a 4:3 view (ff8_fill_height, tools/ffnx_edit_ff8.py)
            { "4", "4:3, battles at full height", "As 4:3, but battles and the world map use the whole height of the picture, without the bars above and below. Fields keep theirs" },
            { "2", "16:9 widescreen", "Battles, the world map and menus use the whole screen. Fields (towns, indoors: most of the game) keep side bars, as their backgrounds were drawn for 4:3" },
            { "3", "16:9, stretched to fill", "For screens wider than 16:9 (most phones): the 16:9 picture is stretched sideways to the screen's edges, no black bars" },
            { "1", "Everything stretched to fill", "The whole 4:3 picture stretched to the screen's edges, fields and movies too: no side bars, but people and things look wider" },
        };
        int curAr = prefs.getInt("aspect", 2);
        for (String[] a : aspects) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(a[1] + "\n" + a[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(a[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("aspect", v).apply());
            ar.addView(rb);
            if (v == curAr) rb.setChecked(true);
        }
        col.addView(ar);
        CheckBox fps = new CheckBox(this);
        fps.setText("Show the frame-rate counter");
        fps.setTextColor(TEXT);
        fps.setTextSize(16);
        fps.setChecked(prefs.getBoolean("show_fps", false));
        fps.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("show_fps", on).apply());
        col.addView(fps);
        // the launcher itself in portrait too (tablets held upright; FF7Recomp #117)
        TextView lrLabel = text("Launcher rotation", 16, TEXT);
        lrLabel.setPadding(0, dp(8), 0, 0);
        col.addView(lrLabel);
        col.addView(text("Follow the device: this launcher turns with the device, in portrait as well (the menu goes "
                + "across the top). It follows Android's own rotation lock. The game keeps its own layout setting.", 13, DIM));
        RadioGroup lrGroup = new RadioGroup(this);
        lrGroup.setOrientation(RadioGroup.HORIZONTAL);
        String[] lrs = { "Landscape", "Follow the device" };
        boolean lrCur = prefs.getBoolean("launcher_rotate", false);
        for (int i = 0; i < lrs.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(lrs[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final boolean v = i == 1;
            rb.setOnClickListener(x -> { prefs.edit().putBoolean("launcher_rotate", v).apply(); applyLauncherRotation(); });
            lrGroup.addView(rb);
            if (v == lrCur) rb.setChecked(true);
        }
        col.addView(lrGroup);
        col.addView(text("Resolution", 16, TEXT));
        col.addView(text("What the game is drawn at before it is fitted to the screen. Above the screen's own "
                + "resolution it is sharper (supersampling), but the GPU works harder: 4× draws about 3 times "
                + "the pixels of a 1080p screen.", 14, DIM));
        RadioGroup resg = new RadioGroup(this);
        String[][] resolutions = {
            { "0", "Automatic (recommended)", "As Performance sets it: the screen's resolution on Balanced" },
            { "1", "Original", "640×480 (854×480 in 16:9)" },
            { "2", "2×", "1280×960 (1708×960 in 16:9), about 1080p" },
            { "3", "3×", "1920×1440 (2562×1440 in 16:9), 1440p" },
            { "4", "4×", "2560×1920 (3416×1920 in 16:9), close to 4K" },
        };
        int curRes = prefs.getInt("resolution", 0);
        for (String[] r : resolutions) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(r[1] + "\n" + r[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(r[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("resolution", v).apply());
            resg.addView(rb);
            if (v == curRes) rb.setChecked(true);
        }
        col.addView(resg);
        col.addView(text("Renderer", 16, TEXT));
        RadioGroup rg = new RadioGroup(this);
        String[][] renderers = {
            { "0", "Vulkan (recommended)", "Fastest on most devices" },
            { "1", "OpenGL ES", "Try it if the game is slow, shows graphics errors or does not start with Vulkan (some Mali GPUs)" },
        };
        int curR = prefs.getInt("renderer", 0);
        for (String[] a : renderers) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(a[1] + "\n" + a[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(a[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("renderer", v).apply());
            rg.addView(rb);
            if (v == curR) rb.setChecked(true);
        }
        col.addView(rg);
        CheckBox crt = new CheckBox(this);
        crt.setText("CRT filter\nScanlines and a phosphor mask, like an old TV" + (SECOND_SCREEN ? " (on the second screen too)" : ""));
        crt.setTextColor(TEXT);
        crt.setTextSize(16);
        crt.setChecked(prefs.getBoolean("crt_filter", false));
        col.addView(crt);
        // FF7Recomp #114: the CRT filter's style (FFNx crt_style; the post shaders in tools/ffnx_edit_android.py)
        RadioGroup crtStyles = new RadioGroup(this);
        crtStyles.setPadding(dp(32), 0, 0, 0);
        String[][] crtStyleNames = {
            { "0", "Classic", "Light scanlines and a stripe mask over the sharp picture" },
            { "1", "Curved TV", "A rounded tube: soft beams on 240 lines, a shadow mask and curved edges" },
            { "2", "Sharp monitor", "A flat studio monitor: crisp, dark scanlines and an aperture grille" },
            { "3", "Soft TV", "A blurrier home TV: wide beams, a gentle mask and a slight curve" },
        };
        int curStyle = prefs.getInt("crt_style", 0);
        for (String[] a : crtStyleNames) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(a[1] + "\n" + a[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(15);
            final int v = Integer.parseInt(a[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("crt_style", v).apply());
            crtStyles.addView(rb);
            if (v == curStyle) rb.setChecked(true);
        }
        crtStyles.setVisibility(crt.isChecked() ? View.VISIBLE : View.GONE);
        crt.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean("crt_filter", on).apply();
            crtStyles.setVisibility(on ? View.VISIBLE : View.GONE);
        });
        col.addView(crtStyles);
        col.addView(space(16));
        // FF7Recomp 2.0.37 (#132 there): contrast-adaptive sharpening (FFNx's post shaders, tools/ffnx_edit_ff8.py)
        TextView sharpText = text("", 16, TEXT);
        android.widget.SeekBar sharp = new android.widget.SeekBar(this);
        sharp.setMax(10);
        sharp.setProgress(prefs.getInt("sharpen", 0));
        Runnable sharpLabel = () -> sharpText.setText("Sharpen: " + (sharp.getProgress() == 0 ? "off" : sharp.getProgress() * 10 + "%"));
        sharp.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                if (user) prefs.edit().putInt("sharpen", p).apply();
                sharpLabel.run();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        sharpLabel.run();
        col.addView(sharpText);
        col.addView(text("Makes small details crisper, with hardly any work for the device. Works with Vulkan and OpenGL ES; "
                + "the TV, Sharp monitor and Soft TV styles above don't use it", 14, DIM));
        col.addView(sharp);
        col.addView(space(16));
        slangSection(col);
        col.addView(space(16));
        frameGenSection(col);
        col.addView(space(16));
        ffnxSections(col);
        if (SECOND_SCREEN) {
            col.addView(heading("Screen"));
            CheckBox second = new CheckBox(this);
            second.setText("Use the second screen\nOn dual-screen devices such as the AYN Thor: party, enemy HP and the touch deck. Off: the second screen is free for other apps, such as a guide (tap the game screen to give the controller back to the game)");
            second.setTextColor(TEXT);
            second.setTextSize(16);
            second.setChecked(prefs.getBoolean("bottom_screen", true));
            second.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("bottom_screen", on).apply());
            col.addView(second);
            // the DS view (DsView.java), as FF7Recomp 2.0.50: an option beside the panels
            col.addView(text("Second screen style", 16, TEXT));
            RadioGroup styleGroup = new RadioGroup(this);
            final String[] styleNames = { "Panels", "DS view" };
            final String[] styleNotes = { "everything at once: tabs, the party, the touch buttons",
                                          "one big thing at a time, drawn with the game's own art: your party as Triple Triad cards, "
                                          + "the area on the card table, the world as a globe; the rest is behind More" };
            for (int k = 0; k < 2; k++) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                android.text.SpannableString label = new android.text.SpannableString(styleNames[k] + "   " + styleNotes[k]);
                label.setSpan(new android.text.style.ForegroundColorSpan(DIM), styleNames[k].length(), label.length(), 0);
                label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), styleNames[k].length(), label.length(), 0);
                rb.setText(label);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final boolean dsStyle = k == 1;
                rb.setOnClickListener(x -> prefs.edit().putBoolean("ds_view", dsStyle).apply());
                styleGroup.addView(rb);
                if (prefs.getBoolean("ds_view", false) == dsStyle) rb.setChecked(true);
            }
            col.addView(styleGroup);
            CheckBox dsBelow = new CheckBox(this);   // FF7Recomp #145
            dsBelow.setText("DS view on one screen too\nIn the Portrait and Split layouts, the area below the game shows the DS view instead of the panels. "
                    + "Side by side keeps the panels, except held upright");
            dsBelow.setTextColor(TEXT);
            dsBelow.setTextSize(16);
            dsBelow.setChecked(prefs.getBoolean("ds_view_below", false));
            dsBelow.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("ds_view_below", on).apply());
            col.addView(dsBelow);
            CheckBox deckBox = new CheckBox(this);
            deckBox.setText("Second screen buttons\nMenu, Save, Load, Speed and Battles along the bottom of the panels, "
                    + "also where they are on the only screen. "
                    + "Off: the panels fill the screen and the controller does everything");
            deckBox.setTextColor(TEXT);
            deckBox.setTextSize(16);
            deckBox.setChecked(prefs.getBoolean("bottom_buttons", true));
            deckBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("bottom_buttons", on).apply());
            col.addView(deckBox);
            // FF7Recomp 2.0.48 (#141), FF9Recomp: read by the panels when the game starts
            CheckBox dimBox = new CheckBox(this);
            dimBox.setText("Dim the panels in cutscenes\nThe panels darken while a movie or a scene plays and you have no control, "
                    + "and brighten when you have it again. Off: they stay lit");
            dimBox.setTextColor(TEXT);
            dimBox.setTextSize(16);
            dimBox.setChecked(prefs.getBoolean("panel_dim", true));
            dimBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("panel_dim", on).commit());
            col.addView(dimBox);
            CheckBox guideBox = new CheckBox(this);   // FF9Recomp #123, as FF7Recomp 2.0.69
            guideBox.setText("Guide button\nThe book on the second screen, which opens a guide app (or offers to install it). "
                    + "Off: no book, in the DS view and on the panels");
            guideBox.setTextColor(TEXT);
            guideBox.setTextSize(16);
            guideBox.setChecked(prefs.getBoolean("guide_button", true));
            guideBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("guide_button", on).commit());
            col.addView(guideBox);
            // FF7Recomp #168: which guide app the book opens (GuideApp)
            col.addView(text("Guide app", 16, TEXT));
            RadioGroup gag = new RadioGroup(this);
            final String[] gaKeys = { "", GuideApp.GAME_TWIN.key, GuideApp.PIXEL_GUIDE.key };
            final String[] gaNames = { "Automatic", GuideApp.GAME_TWIN.label, GuideApp.PIXEL_GUIDE.label };
            final String[] gaNotes = { "the one you have installed; Game Twin when you have both or neither",
                                       "free; Android 13 or newer",
                                       "the free edition holds one game at a time" };
            String gaCur = prefs.getString("guide_app", "");
            for (int k = 0; k < gaKeys.length; k++) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                android.text.SpannableString label = new android.text.SpannableString(gaNames[k] + "   " + gaNotes[k]);
                label.setSpan(new android.text.style.ForegroundColorSpan(DIM), gaNames[k].length(), label.length(), 0);
                label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), gaNames[k].length(), label.length(), 0);
                rb.setText(label);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final String choice = gaKeys[k];
                rb.setOnClickListener(v -> prefs.edit().putString("guide_app", choice).commit());
                gag.addView(rb);
                if (gaKeys[k].equals(gaCur)) rb.setChecked(true);
            }
            col.addView(gag);
            // Missable warnings (Missables.java, as FF9Recomp 1.0): read by the panels when the game starts
            CheckBox missBox = new CheckBox(this);
            missBox.setText("Missable warnings\nOn the panels' Auto tab: what can only be done in the stretch of the story "
                    + "you're in, before you move on for good. Only where you are now, so nothing ahead is spoiled");
            missBox.setTextColor(TEXT);
            missBox.setTextSize(16);
            missBox.setChecked(prefs.getBoolean("missables", true));
            missBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("missables", on).commit());
            col.addView(missBox);
            // The battle menu (FF7Recomp 2.0.1 touch menu, 2.0.2 where): the second screen only, both, or the
            // main only. Two settings underneath: battle_menu (the touch menu on the second screen) and
            // battle_menu_hide (the game's own windows left off the main screen while the touch menu shows them).
            col.addView(text("Battle menu", 16, TEXT));
            col.addView(text("Where you choose commands in battle. The touch menu shows the game's commands, magic, GFs, items, Draw and "
                    + "targets as big buttons, with the enemies' HP and weaknesses; the buttons work the same everywhere", 14, DIM));
            RadioGroup bmg = new RadioGroup(this);
            final String[] bmNames = { "Second screen only", "Both screens", "Main screen only" };
            final String[] bmNotes = { "the touch menu; the game's own battle windows are left off the main screen",
                                       "the touch menu, and the game's own windows on the main screen",
                                       "the game's own battle windows, as in the original; the second screen shows the Auto panel" };
            int bmCur = !prefs.getBoolean("battle_menu", true) ? 2 : prefs.getBoolean("battle_menu_hide", true) ? 0 : 1;
            for (int k = 0; k < 3; k++) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                android.text.SpannableString label = new android.text.SpannableString(bmNames[k] + "   " + bmNotes[k]);
                label.setSpan(new android.text.style.ForegroundColorSpan(DIM), bmNames[k].length(), label.length(), 0);
                label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), bmNames[k].length(), label.length(), 0);
                rb.setText(label);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final int choice = k;
                rb.setOnClickListener(v -> prefs.edit().putBoolean("battle_menu", choice != 2).putBoolean("battle_menu_hide", choice == 0).apply());
                bmg.addView(rb);
                if (k == bmCur) rb.setChecked(true);
            }
            col.addView(bmg);
            CheckBox fullBox = new CheckBox(this);   // FF7Recomp 2.0.30 (Reddit): stay in the view with all the buttons
            fullBox.setText("Always the full view\nBattles start with the party, tabs and touch buttons around the commands "
                    + "instead of the commands on their own");
            fullBox.setTextColor(TEXT);
            fullBox.setTextSize(16);
            fullBox.setChecked(prefs.getBoolean("battle_menu_full", false));
            fullBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("battle_menu_full", on).apply());
            col.addView(fullBox);
            CheckBox swapBox = new CheckBox(this);
            swapBox.setText("Swap screens\nThe game on the second screen and the panels on the main one. "
                    + "For devices whose main screen is the small one, such as the Ayaneo Pocket DS");
            swapBox.setTextColor(TEXT);
            swapBox.setTextSize(16);
            swapBox.setChecked(prefs.getBoolean("swap_screens", false));
            swapBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("swap_screens", on).apply());
            col.addView(swapBox);
            CheckBox pipBox = new CheckBox(this);   // FF7Recomp #106
            pipBox.setText("Picture-in-picture\nWhen you switch to another app (Home or Recents), the game keeps playing in a small "
                    + "window on top instead of going to the background, where Android may close it when memory runs low. "
                    + "Tap the window to bring the game back");
            pipBox.setTextColor(TEXT);
            pipBox.setTextSize(16);
            pipBox.setChecked(prefs.getBoolean("pip", false));
            pipBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("pip", on).apply());
            col.addView(pipBox);
            RadioGroup or = new RadioGroup(this);
            String[][] orientations = {
                { "0", "Landscape", "The game fills the screen" },
                { "1", "Portrait (phones)", "The game on top; below it the party, location and enemy HP, a touch deck "
                        + "(menu, save/load state, speed) and the on-screen controls" },
                { "2", "Split (foldables, tablets)", "Held either way: the game on top and the second screen's panels below it, "
                        + "with the on-screen controls at their sides when they show. Screens without room below the game "
                        + "(a foldable's cover screen) play in landscape" },
                { "3", "Side by side (wide screens)", "The game at the left and the second screen's panels (party, menu, save/load "
                        + "state, speed) at its right, on one screen. Best with the 4:3 picture, which leaves the most room; "
                        + "held upright it is like Split" },
            };
            int curLayout = prefs.getBoolean("side", false) ? 3 : prefs.getBoolean("split", false) ? 2 : prefs.getBoolean("portrait", false) ? 1 : 0;
            for (String[] o : orientations) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                rb.setText(o[1] + "\n" + o[2]);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final int v = Integer.parseInt(o[0]);
                rb.setOnClickListener(x -> prefs.edit().putBoolean("portrait", v == 1).putBoolean("split", v == 2).putBoolean("side", v == 3).apply());
                or.addView(rb);
                if (v == curLayout) rb.setChecked(true);
            }
            col.addView(or);
            CheckBox sideLeftBox = new CheckBox(this);
            sideLeftBox.setText("Side by side: panels on the left\nThe panels at the game's left instead of its right. "
                    + "In the game, the button at the top of the panels hides them; the tab at the screen's edge brings them back");
            sideLeftBox.setTextColor(TEXT);
            sideLeftBox.setTextSize(16);
            sideLeftBox.setChecked(prefs.getBoolean("side_left", false));
            sideLeftBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("side_left", on).apply());
            col.addView(sideLeftBox);
            CheckBox panelBox = new CheckBox(this);   // FF7Recomp #87
            panelBox.setText("Button for the panels (one screen)\nA small button over the game, in the Landscape layout, opens the second screen's "
                    + "panels (party, junctions, GFs, items, cards, save/load state, speed) and closes them again (or tap the game beside them). Drag it to move it. "
                    + "A controller button can do it too: Controller > Open the panels with");
            panelBox.setTextColor(TEXT);
            panelBox.setTextSize(16);
            panelBox.setChecked(prefs.getBoolean("panel_button", false));
            panelBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("panel_button", on).apply());
            col.addView(panelBox);
            CheckBox hpBox = new CheckBox(this);   // #40
            hpBox.setText("Enemy HP over the game\nIn battle, each enemy's name, HP and an HP bar in the game's top-left corner, "
                    + "with no panels open and no Scan needed");
            hpBox.setTextColor(TEXT);
            hpBox.setTextSize(16);
            hpBox.setChecked(prefs.getBoolean("hp_over_game", false));
            hpBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("hp_over_game", on).apply());
            col.addView(hpBox);
            col.addView(space(16));
        }
        col.addView(heading("On-screen controls"));
        RadioGroup tc = new RadioGroup(this);
        String[][] touchModes = {
            { "0", "Automatic", "Shown on devices with one screen when no controller is connected; hidden as soon as one is used" },
            { "1", "Always", "Shown over the game, also with a controller" },
            { "2", "Off", "Never shown" },
        };
        int curTc = prefs.getInt("touch_controls", 0);
        for (String[] t : touchModes) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(t[1] + "\n" + t[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = Integer.parseInt(t[0]);
            rb.setOnClickListener(x -> prefs.edit().putInt("touch_controls", v).apply());
            tc.addView(rb);
            if (v == curTc) rb.setChecked(true);
        }
        col.addView(tc);
        col.addView(button("Size and layout…", v -> startActivity(new Intent(this, TouchLayoutActivity.class))));
        col.addView(space(8));
        col.addView(button("Buttons shown…", v -> TouchLayoutActivity.buttonsShown(this, prefs, () -> { })));   // FF7Recomp #88
        col.addView(choiceRow("D-pad style\nWhat the on-screen D-pad looks like. All of them press diagonals too",
                TouchControls.PAD_STYLES, new int[] { 0, 1, 2 }, "touch_dpad", 0));   // FF7Recomp #147
        // FF7Recomp #98: vibration on presses (on-screen buttons and the panels' buttons), and hiding
        // the on-screen controls after a while without a touch
        col.addView(choiceRow("Vibrate when pressed\nThe on-screen buttons and the panels' buttons. System follows "
                        + "Android's touch vibration setting, which many phones have off",
                new String[] { "System", "Always", "Off" }, new int[] { 0, 1, 2 }, "touch_haptic", 0));
        col.addView(choiceRow("Hide them after\nWith no touch for that long the on-screen controls fade out (for "
                        + "movies or a clean screenshot); touch the screen to bring them back",
                new String[] { "Never", "3 s", "5 s", "10 s" }, new int[] { 0, 3, 5, 10 }, "touch_autohide", 0));
        if (!FF7_CONTROLLER_EXTRAS) {
            col.addView(space(16));
            col.addView(heading("Controller"));
            col.addView(text("In the game: press L3 (click the left stick), then R1 or L1 for faster or slower, L2 or R2 to switch that "
                    + "speed on and off, Y for random battles on or off, A for battles at 15 or 30 FPS, X to skip a movie. Faster needs a Frame rate other than "
                    + "Original, and is limited by the screen's refresh rate. Select+Left / Right change the save-state slot; Select+Start "
                    + "held for a second leaves the game. On-screen controls: switch on the L3 button in Size and layout.", 14, DIM));
            TextView keyLabel = new TextView(this);   // FF7Recomp #87
            keyLabel.setText("Open the panels with\nOn one screen this button opens and closes the panels over the game (Landscape layout), or hides and "
                    + "shows Side by side's. The game then does not get it: Start is the game's pause, L3 starts the shortcuts above, R3 is free");
            keyLabel.setTextColor(TEXT);
            keyLabel.setTextSize(16);
            keyLabel.setPadding(0, Math.round(8 * getResources().getDisplayMetrics().density), 0, 0);
            col.addView(keyLabel);
            RadioGroup keyGroup = new RadioGroup(this);
            keyGroup.setOrientation(RadioGroup.HORIZONTAL);
            String[] panelKeys = { "Off", "Start", "L3", "R3" };
            for (int i = 0; i < panelKeys.length; i++) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                rb.setText(panelKeys[i]);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final int v = i;
                rb.setOnClickListener(x -> prefs.edit().putInt("panel_key", v).apply());
                keyGroup.addView(rb);
                if (v == prefs.getInt("panel_key", 0)) rb.setChecked(true);
            }
            col.addView(keyGroup);
            col.addView(text("What each button of a controller or keyboard does. Choosing one that is in use swaps the two.", 14, DIM));
            final LinearLayout maps = new LinearLayout(this);
            maps.setOrientation(LinearLayout.VERTICAL);
            fillButtonMap(maps);
            col.addView(maps);
            col.addView(space(8));
            col.addView(text("Save states: the buttons pressed together with Select. They go by what a button works as (above).", 14, DIM));
            final LinearLayout stateKeys = new LinearLayout(this);
            stateKeys.setOrientation(LinearLayout.VERTICAL);
            fillStateButtons(stateKeys);
            col.addView(stateKeys);
        }
        if (FF7_CONTROLLER_EXTRAS) {
            col.addView(space(16));
            col.addView(heading("Controller"));
            CheckBox analog = new CheckBox(this);
            analog.setText("Analog stick\nTilt the left stick a little to walk, all the way to run. In battles the right stick turns "
                    + "the camera and L2/R2 zoom it (FFNx's analogue controls)");
            analog.setTextColor(TEXT);
            analog.setTextSize(16);
            analog.setChecked(prefs.getBoolean("analog_controls", false));
            analog.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("analog_controls", on).apply());
            col.addView(analog);
            CheckBox fire = new CheckBox(this);   // GitHub #33
            fire.setText("Hold confirm to repeat in battles\nHolding the confirm button keeps picking, about five times a "
                    + "second, like auto-fire. Outside battles it presses once, as in the original");
            fire.setTextColor(TEXT);
            fire.setTextSize(16);
            fire.setChecked(prefs.getBoolean("autofire", false));
            fire.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("autofire", on).apply());
            col.addView(fire);
        }
        {
            // Rumble (GitHub #36; src/ffnx_port/vibration_ff8.cpp): FF8's own vibration, the
            // PlayStation game's patterns, on the controller's motor or else the device's
            if (!FF7_CONTROLLER_EXTRAS) { col.addView(space(16)); col.addView(heading("Controller")); }
            col.addView(text("Rumble", 16, TEXT));
            col.addView(text("The game's own vibration, as on the PlayStation: summons, quakes, explosions, the Garden moving. "
                    + "On the controller if it can vibrate, else on the device", 14, DIM));
            RadioGroup rumbleGroup = new RadioGroup(this);
            String[][] rumbles = {
                { "0", "Off", "The game never vibrates" },
                { "1", "Light", "The game's vibration, softer" },
                { "2", "Strong", "The game's vibration at full strength" },
            };
            int curRumble = prefs.getInt("rumble", 0);
            for (String[] t : rumbles) {
                RadioButton rb = new RadioButton(this);
                rb.setId(View.generateViewId());
                rb.setText(t[1] + "\n" + t[2]);
                rb.setTextColor(TEXT);
                rb.setTextSize(16);
                final int v = Integer.parseInt(t[0]);
                rb.setOnClickListener(x -> prefs.edit().putInt("rumble", v).apply());
                rumbleGroup.addView(rb);
                if (v == curRumble) rb.setChecked(true);
            }
            col.addView(rumbleGroup);
        }
        col.addView(space(16));
        col.addView(heading("Start"));
        RadioGroup st = new RadioGroup(this);
        String[][] starts = {
            { "", "Normal", "Credits, title screen and opening movie, as the game plays them" },
            { "newgame", "Straight into a new game", "Skips the credits, picks New Game and skips the opening movie" },
            // FF8: not yet: "continue" (load the first save straight away; quickboot.cpp leaves
            // Continue to the player in FF8)
            { "resume", "Resume the current save-state slot", "Starts the game at the moment saved in the current slot (see Save states)" },
        };
        String curStart = quickboot();
        for (String[] s : starts) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(s[1] + "\n" + s[2]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final String v = s[0];
            rb.setOnClickListener(x -> prefs.edit().putString("quickboot", v).apply());
            st.addView(rb);
            if (v.equals(curStart)) rb.setChecked(true);
        }
        col.addView(st);
        col.addView(text("Any button stops the automatic start.", 14, DIM));
        col.addView(space(10));
        // open the game itself, not this launcher (FF7Recomp #118)
        CheckBox ql = new CheckBox(this);
        ql.setText("Quick Launch: opening FF8Recomp starts the game right away");
        ql.setTextSize(16);
        ql.setTextColor(TEXT);
        ql.setChecked(prefs.getBoolean("quick_launch", false));
        ql.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("quick_launch", on).apply());
        col.addView(ql);
        col.addView(text("From the next time you open the app. Hold Select+Start in the game and choose Leave to get "
                + "to this launcher; it doesn't start the game again until the app is opened anew.", 14, DIM));
        col.addView(space(16));
        col.addView(text("In game: press Start during a movie to skip it. Save states keep the game's whole state: "
                + ButtonMap.stateHelp(prefs) + ". Select+Left / Right change the slot. Hold Select+Start to leave the game.", 14, DIM));
        if (MODS) {
            col.addView(space(16));
            col.addView(catalogSettings());
            col.addView(space(16));
            col.addView(modCacheSettings());
        }
        return scroll(col);
    }

    /** files/modcache: the game extracts the files it uses from .iro mods there (src/mods/mods.cpp). */
    private File modCache() { return new File(install.files, "modcache"); }

    /** A mod's folder in the mod cache, as mods.cpp names it: its file name in ASCII lower case. */
    static String cacheName(String file) {
        StringBuilder b = new StringBuilder(file.length());
        for (char c : file.toCharArray()) {
            if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
            else if (c == '/' || c == '\\' || c == ':') c = '_';
            b.append(c);
        }
        String n = b.toString();
        return n.isEmpty() || n.equals(".") || n.equals("..") ? "_" : n;
    }

    /** Settings: the mod cache's size and a button that empties it (issue #51). */
    private View modCacheSettings() {
        LinearLayout col = column();
        col.addView(heading("Mod cache"));
        col.addView(text("The game unpacks the files it uses from .iro mods here, so they load fast the next time. "
                + "Folders of mods you remove are deleted when the game starts. Clearing it is safe: the files are unpacked again as the game needs them.", 14, DIM));
        TextView size = text("Size: counting…", 15, TEXT);
        col.addView(size);
        File dir = modCache();
        Runnable count = () -> new Thread(() -> {
            long n = dir.exists() ? Storage.size(dir) : 0;
            runOnUiThread(() -> size.setText("Size: " + ModDownloader.human(n)));
        }, "modcache-size").start();
        count.run();
        col.addView(space(8));
        col.addView(button("Clear the mod cache", v -> {
            if (TestControl.gamePid(this) > 0) { toastDialog("Close the game first: it is using the mod cache."); return; }
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Clear the mod cache? Your mods stay installed. The first time you play afterwards, places may load a little slower while their files are unpacked again.")
                    .setPositiveButton("Clear", (x, w) -> {
                        size.setText("Size: clearing…");
                        new Thread(() -> {
                            ModDownloader.deleteTree(dir);
                            runOnUiThread(count);
                        }, "modcache-clear").start();
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
        }));
        // #34 (FF7Recomp #75): keep it small on phones low on storage
        col.addView(space(12));
        col.addView(text("Size limit", 16, TEXT));
        col.addView(text("While you play, the files used longest ago are deleted to stay under it.", 14, DIM));
        RadioGroup limits = new RadioGroup(this);
        int curLimit = prefs.getInt("modcache_limit_mb", 0);
        for (int mb : new int[] { 0, 500, 1024, 2048, 4096 }) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(mb == 0 ? "No limit" : mb < 1024 ? mb + " MB" : (mb / 1024) + " GB");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setOnClickListener(x -> prefs.edit().putInt("modcache_limit_mb", mb).apply());
            limits.addView(rb);
            if (mb == curLimit) rb.setChecked(true);
        }
        col.addView(limits);
        CheckBox onClose = new CheckBox(this);
        onClose.setText("Clear it when the game closes\nEach time you leave the game, the mod cache is emptied. "
                + "Places load a little slower the first time in each session");
        onClose.setTextColor(TEXT);
        onClose.setTextSize(16);
        onClose.setChecked(prefs.getBoolean("modcache_clear_on_close", false));
        onClose.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("modcache_clear_on_close", on).apply());
        col.addView(onClose);
        CheckBox refresh = new CheckBox(this);   // FF7Recomp #106
        refresh.setText("Clear it after updates\nAfter an app update the mod cache and the app's cache are emptied, "
                + "and a mod's unpacked files are deleted when the mod is updated or replaced");
        refresh.setTextColor(TEXT);
        refresh.setTextSize(16);
        refresh.setChecked(prefs.getBoolean("cache_refresh", true));
        refresh.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("cache_refresh", on).apply());
        col.addView(refresh);
        return col;
    }

    /** FF7Recomp #106: caches made by an older app or from an older copy of a mod are not reused.
     *  After an app update the mod cache and the app's cache folder (unpacked mod files, menu
     *  sounds, guide and report files) are emptied; when a mod's file changes (updated from the
     *  catalog, replaced or added by hand) its own unpacked files are deleted. The pipeline cache
     *  is kept: its entries are keyed by the shaders' contents and checked by the driver, so a
     *  changed shader never reuses an old one. Runs at Play, before the game opens the cache. */
    private void refreshCaches() {
        if (!prefs.getBoolean("cache_refresh", true) || TestControl.gamePid(this) > 0 || GameBuild.running) return;
        File cache = modCache(), stampsFile = new File(install.files, "modcache.stamps");
        long ver = 0;
        try { ver = appVersionCode(); } catch (Exception ignored) { }
        if (prefs.getLong("cache_app_version", -1) != ver) {
            long n = (cache.exists() ? Storage.size(cache) : 0);
            ModDownloader.deleteTree(cache);
            File[] kids = getCacheDir().listFiles();
            if (kids != null) for (File k : kids)
                if (!k.getName().equals("update")) { n += Storage.size(k); ModDownloader.deleteTree(k); }   // update: Updater's download
            prefs.edit().putLong("cache_app_version", ver).apply();
            android.util.Log.i("FF8Launcher", "app updated: caches cleared (" + ModDownloader.human(n) + ")");
        }
        java.util.Map<String, String> old = new java.util.HashMap<>();
        if (stampsFile.isFile()) {
            try {
                for (String line : new String(java.nio.file.Files.readAllBytes(stampsFile.toPath()), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                    int t = line.indexOf('\t');
                    if (t > 0) old.put(line.substring(0, t), line.substring(t + 1));
                }
            } catch (Exception ignored) { }
        }
        StringBuilder now = new StringBuilder();
        File modFiles = new File(getCacheDir(), "modfiles");
        for (ModLibrary.Mod m : library.mods) {
            File f = new File(library.dir, m.file);
            if (!f.exists()) continue;
            String key = cacheName(m.file), st = ModLibrary.stamp(f), was = old.get(key);
            now.append(key).append('\t').append(st).append('\n');
            if (was != null && !was.equals(st)) {
                ModDownloader.deleteTree(new File(cache, key));
                ModDownloader.deleteTree(new File(modFiles, key));
                android.util.Log.i("FF8Launcher", "mod changed: " + m.file + ", its cached files cleared");
            } else if (was == null && stampsFile.isFile()) {
                ModDownloader.deleteTree(new File(cache, key));   // new here: nothing older under its name
                ModDownloader.deleteTree(new File(modFiles, key));
            }
        }
        try (java.io.OutputStream o = new java.io.FileOutputStream(stampsFile)) {
            o.write(now.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) { android.util.Log.w("FF8Launcher", "modcache.stamps: " + e); }
    }

    private long appVersionCode() throws Exception {
        return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
    }

    private static String fpsName(int mode) {
        switch (mode) {
            case 0: return "As shipped";
            case 1: return "Original speed";
            case 2: return "Fast battles";
            case 4: return "120 FPS (experimental)";
            case 5: return "60 FPS, battles at 30";
            default: return "Fast everything (experimental)";
        }
    }

    private static String fpsDetail(int mode) {
        switch (mode) {
            case 0: return "The PC release's own timing, which can stutter";
            case 1: return "Battles at 15, the rest at 30, evenly paced (recommended)";
            case 2: return "Battles at 30: twice the speed";
            case 4: return "Field at 120; world map and battles at 60";
            case 5: return "Everything at 60 but battles, for devices that slow down in battle";
            default: return "60 everywhere: battles at four times the speed";
        }
    }

    /** The Frame rate setting for FF8 (FFNx ff8_fps_limiter 0-3): FF7Recomp's 120 FPS (4) and
     *  "60 FPS, battles at 30" (5) become 60 FPS. */
    private int fpsMode() {
        int m = prefs.getInt("fps", FPS_DEFAULT);
        return m == 4 || m == 5 ? 3 : m < 0 || m > 5 ? FPS_DEFAULT : m;
    }

    /** The Start setting; "continue" (FF8: not yet) starts normally. */
    private String quickboot() {
        String q = prefs.getString("quickboot", "");
        return "continue".equals(q) ? "" : q;
    }

    private static final String GAMENATIVE_HINT = "Downloaded FF8 with GameNative? Its internal storage is private to "
            + "GameNative, so other apps cannot read it. Use GameNative's external storage (SD card) option, then pick "
            + "GameNative/Steam/steamapps/common/FINAL FANTASY VIII on the card. Or copy the folder from a PC.";

    /** FF7Recomp 2.0.31: Android's folder picker will not open Android/data, so a copy made there is found here. */
    private static final String APP_FOLDER_HINT = "Copying from a PC over USB? Put the \"FINAL FANTASY VIII\" (or "
            + "\"FINAL FANTASY VIII Remastered\") folder in Android/data/com.ff8recomp/files/game: FF8Recomp finds it there "
            + "by itself (Android does not let the folder picker open Android/data, so don't pick it there).";

    private View gamePage() {
        LinearLayout col = column();
        buildBar = null;
        buildLine = null;
        jobLine = null;
        col.addView(heading("Your FINAL FANTASY VIII"));
        // the Steam download or the import (JobService, GitHub #53): running, or stopped part way
        String pendingJob = JobService.pending(this);
        if (JobService.running != null) {
            col.addView(text(JobService.title(JobService.running) + ". It goes on with the launcher in the background; "
                    + "if the game needs building for this device, that starts right after.", 15, TEXT));
            col.addView(space(10));
            jobLine = text(JobService.status, 15, ACCENT);
            col.addView(jobLine);
            col.addView(space(14));
            col.addView(button("Pause", v -> { JobService.pause(); if (jobLine != null) jobLine.setText("Pausing…"); }));
            col.addView(space(14));
            col.addView(text("Game files: " + install.game.getAbsolutePath(), 12, DIM));
            return scroll(col);
        }
        if (pendingJob != null && !GameBuild.running) {
            String why = JobService.paused ? "Paused." : JobService.status != null && JobService.status.startsWith("Stopped")
                    ? JobService.status : "It was interrupted before it finished.";
            col.addView(text(JobService.title(pendingJob) + ": " + why
                    + (why.contains("Continue") ? "" : " Continue goes on where it stopped; nothing done so far is lost."), 15, TEXT));
            col.addView(space(14));
            ViewGroup b = buttonRow();
            b.addView(button("Continue", v -> { askNotifications(); if (JobService.resume(this)) refresh(); }));
            b.addView(button("Cancel", v -> { JobService.forget(this); refresh(); }));
            col.addView(b);
            col.addView(space(14));
        }
        if (!install.hasGame()) {
            col.addView(text("FF8Recomp needs your copy of FINAL FANTASY VIII from Steam: the 2013 release or the "
                    + "Remastered, English. Download it here with your Steam account, or pick the game's folder if "
                    + "you already have it on this device: steamapps/common/FINAL FANTASY VIII (the one with "
                    + "FF8_EN.exe and Data) or FINAL FANTASY VIII Remastered (the one with main.zzz). FF8Recomp "
                    + "then turns the game into a native Android app on this device.", 15, TEXT));
            col.addView(space(14));
            String copied = install.copiedIntoAppFolder();
            if (copied != null) {
                col.addView(text("Game files were found in FF8Recomp's own folder ("
                        + android.net.Uri.parse(copied).getPath() + ").", 15, ACCENT));
                col.addView(space(8));
                col.addView(button("Use the copied game files", v -> startJob(JobService.IMPORT, copied)));
                col.addView(space(14));
            }
            col.addView(button(install.downloadBegun() ? "Go on downloading from Steam" : "Connect to Steam…",
                    v -> steamDownload()));
            col.addView(text("Sign in once with the Steam app on your phone (a QR code; no password is typed here), "
                    + "then choose which FINAL FANTASY VIII to play. The download goes on with the launcher in the "
                    + "background, with Pause; if it stops, it goes on where it was.", 13, DIM));
            col.addView(space(14));
            col.addView(button("Find my FF8 folder…", v -> pick(PICK_GAME)));
            col.addView(space(8));
            col.addView(text(APP_FOLDER_HINT, 13, DIM));
            col.addView(space(8));
            col.addView(text(GAMENATIVE_HINT, 13, DIM));
        } else if (GameBuild.running) {
            col.addView(text("Building the game for this device. This happens once and takes several minutes, "
                    + "longer on slower phones (the bar can stay at 4% for several minutes while the "
                    + "game's code is read). You can leave the launcher; it keeps going in the background. "
                    + "If it is paused or stopped, Continue building goes on where it was.", 15, TEXT));
            col.addView(space(14));
            buildLine = text(GameBuild.stage + " · " + GameBuild.percent + "%", 15, ACCENT);
            col.addView(buildLine);
            col.addView(space(6));
            buildBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            buildBar.setMax(100);
            buildBar.setIndeterminate(GameBuild.percent <= 0);
            buildBar.setProgress(GameBuild.percent);
            buildBar.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            col.addView(buildBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));
            col.addView(space(14));
            // GitHub #53: stop for now, keeping what is done
            col.addView(button("Pause", v -> {
                BuildService.pause();
                if (buildLine != null) buildLine.setText("Pausing…");
            }));
        } else if (GameBuild.error == null && build.resumable()) {
            // paused, or stopped by the system or a restart (#53): the work done so far is kept
            col.addView(text((GameBuild.paused
                    ? "Building is paused at " + GameBuild.percent + "%. Continue building goes on where it stopped."
                    : "The last build was interrupted before it finished. Continue building goes on where it "
                      + "stopped; nothing done so far is lost.")
                    + (build.built() ? " Until then, Play starts the game built before." : ""), 15, TEXT));
            col.addView(space(14));
            col.addView(button("Continue building", v -> startBuild()));
            col.addView(space(8));
            col.addView(button("Import again from another folder…", v -> pick(PICK_GAME)));
        } else if (build.built()) {
            col.addView(text("Ready. The game is built for this device: press Play.", 15, TEXT));
            col.addView(space(14));
            col.addView(button("Import again from another folder…", v -> pick(PICK_GAME)));
            col.addView(space(8));
            col.addView(button("Build again", v -> { new File(build.work, "stamp").delete(); startBuild(); }));
        } else {
            col.addView(text(GameBuild.error != null
                    ? "The last build stopped: " + GameBuild.error
                    + (build.resumable() ? "\nTry again goes on where it stopped." : "")
                    : build.relinkOnly()
                    ? "The app was updated: link the game with the new engine (a few seconds)."
                    : "Your game files are here. One more step: build the game for this device (once: several "
                      + "minutes).", 15, GameBuild.error != null ? DIM : TEXT));
            col.addView(space(14));
            col.addView(button(GameBuild.error != null ? "Try again" : build.relinkOnly() ? "Update the game" : "Build for this device",
                    v -> startBuild()));
            col.addView(space(8));
            col.addView(button("Import again from another folder…", v -> pick(PICK_GAME)));
        }
        if (install.hasGame() && !GameBuild.running) {
            col.addView(space(8));
            col.addView(button("Repair from Steam", v -> steamDownload()));
            col.addView(text("Checks every game file against Steam's copy and downloads only the missing or damaged ones.", 13, DIM));
            final String cur = install.edition(), oth = GameInstall.other(cur);
            col.addView(space(14));
            col.addView(heading("Editions"));
            if (install.has(oth)) {
                boolean othBuilt = new GameBuild(this, oth).built();
                col.addView(text("Both editions are on this device and share your saves. Play starts the "
                        + GameInstall.editionName(cur) + "." + (othBuilt ? "" : " The " + GameInstall.editionName(oth)
                        + " still has to be built for this device."), 15, TEXT));
                col.addView(space(8));
                col.addView(button("Play the " + GameInstall.editionName(oth) + " instead", v -> switchEdition(oth)));
                col.addView(text("Switches at once. Save states are kept for each edition by itself.", 13, DIM));
                if (!othBuilt && build.built()) {
                    col.addView(space(8));
                    col.addView(button("Build the " + GameInstall.editionName(oth) + " too", v -> startBuild()));
                }
                col.addView(space(8));
                col.addView(button("Remove the " + GameInstall.editionName(oth) + "\u2026", v -> removeEdition(oth)));
            } else {
                col.addView(text("This device has the " + GameInstall.editionName(cur) + ". The "
                        + GameInstall.editionName(oth) + " can be installed beside it; both share your saves, and you "
                        + "switch between them here without downloading or building again.", 15, TEXT));
                col.addView(space(8));
                col.addView(button("Add the " + GameInstall.editionName(oth) + " from Steam\u2026", v -> steamOtherEdition()));
                col.addView(text((GameInstall.ED_REMASTERED.equals(oth) ? "About 2.8 GB" : "About 1.7 GB")
                        + ", if your Steam account has it. Or pick its folder with Import again.", 13, DIM));
            }
        }
        if (install.hasGame() && !GameBuild.running) {
            col.addView(space(14));
            android.widget.CheckBox q = new android.widget.CheckBox(this);
            q.setText("Quiet build: takes nearly twice as long, but the device stays much cooler");
            q.setChecked(prefs.getBoolean("quiet_build", false));
            q.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("quiet_build", on).apply());
            col.addView(q);
        }
        col.addView(space(14));
        col.addView(text("Game files: " + install.game.getAbsolutePath() + "\nBuild log: "
                + build.log.getAbsolutePath(), 12, DIM));
        return scroll(col);
    }

    /** Chocobo World (GitHub #28): the 2013 release's PocketStation game, Chocobo_EN.exe, run by the x86
     *  interpreter in its own process (ChocoboActivity). Boko goes between it and FF8 through save/chocorpg. */
    private View chocoboPage() {
        LinearLayout col = column();
        col.addView(heading("Chocobo World"));
        col.addView(text("The PocketStation game that came with FINAL FANTASY VIII, as the 2013 release has it (Chocobo_EN.exe). "
                + "Boko explores, fights and finds items; what he brings back you collect in FF8. FF8 and Chocobo World share "
                + "the save folder, as on PC.", 15, TEXT));
        col.addView(space(10));
        File exe = ChocoboWorld.exe(install.game);
        if (exe != null) {
            Button play = button("Play Chocobo World", v -> startChocobo());
            col.addView(play);
            col.addView(space(6));
            col.addView(text("Controls: the d-pad or left stick moves, A (or X) is the PocketStation's button, B or Start "
                    + "leaves. On a touch screen: the pad on the left, the button on the right, Exit at the top.", 13, DIM));
            col.addView(space(12));
            col.addView(small("Replace Chocobo_EN.exe…", v -> pick(PICK_CHOCOBO)));
        } else {
            col.addView(text("Chocobo_EN.exe is not on this device yet. It is in the 2013 release's folder, beside FF8_EN.exe: "
                    + "Game files > Repair from Steam downloads it, or choose the file here.", 15, TEXT));
            col.addView(space(8));
            col.addView(button("Choose Chocobo_EN.exe on this device…", v -> pick(PICK_CHOCOBO)));
            if (install.has(GameInstall.ED_2013)) {
                col.addView(space(6));
                col.addView(button("Repair from Steam", v -> steamDownload()));
            }
        }
        return scroll(col);
    }

    private void startChocobo() {
        File exe = ChocoboWorld.exe(install.game);
        if (exe == null) { show("chocobo"); return; }
        String bad = ChocoboWorld.check(exe);
        if (bad != null) { android.widget.Toast.makeText(this, "Chocobo World: " + bad, android.widget.Toast.LENGTH_LONG).show(); return; }
        startActivity(new Intent(this, ChocoboActivity.class)
                .putExtra("game", install.game.getAbsolutePath()).putExtra("exe", exe.getAbsolutePath()));
    }

    private void startBuild() {
        if (GameBuild.running || !install.hasGame()) return;
        GameBuild.quiet = prefs.getBoolean("quiet_build", false);
        askNotifications();
        BuildService.start(this);
        show("game");
    }

    /** Background work shows its progress, Pause and Continue in a notification (API 33+ asks). */
    private void askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] { android.Manifest.permission.POST_NOTIFICATIONS }, 9);
    }

    // ---- RetroArch shader presets (SlangShaders, src/ffnx_port/slang.cpp; FF7Recomp #114/#125) ----

    private String slangPreset() { return prefs.getString("slang_preset", ""); }

    private void slangSection(LinearLayout col) {
        col.addView(heading("RetroArch shaders"));
        col.addView(text("Any RetroArch shader preset (.slangp): CRT-Royale, Guest's CRT shaders, handheld LCDs, upscalers and more, "
                + "with their own settings. It takes the place of the CRT filter above on the main screen.", 14, DIM));
        String cur = slangPreset();
        boolean have = !cur.isEmpty() && new File(SlangShaders.root(install.files), cur).isFile();
        col.addView(text("Shader: " + (have ? SlangShaders.label(cur) : "none"), 16, TEXT));
        String[] st = SlangShaders.lastStatus(install.files);
        if (have && st != null && !"on".equals(st[0]))
            col.addView(text("Last time it did not run (" + st[0] + (st[2].isEmpty() ? "" : ": " + st[2]) + "). The game used its own picture instead.", 14, DIM));
        boolean pack = SlangShaders.havePack(install.files);
        col.addView(button(pack || !SlangShaders.presets(install.files).isEmpty() ? "Choose a shader…" : "Download RetroArch shaders (about 40 MB)",
            v -> { if (pack || !SlangShaders.presets(install.files).isEmpty()) slangChooser(); else slangDownload(); }));
        if (have) col.addView(small("Shader settings…", v -> slangParams(cur)));
        if (have) col.addView(small("Turn the shader off", v -> { prefs.edit().putString("slang_preset", "").apply(); show("settings"); }));
        if (pack) col.addView(small("Download RetroArch shaders again", v -> slangDownload()));
        col.addView(text("Your own presets work too: copy their folder into Android/data/com.ff8recomp/files/shaders.", 13, DIM));
    }

    private void slangDownload() {
        if (busy) return;
        background(() -> {
            progress("Downloading RetroArch shaders");
            String err = SlangShaders.download(install.files, this::progress);
            runOnUiThread(() -> show("settings"));
            return err != null ? "Not downloaded: " + err : "RetroArch shaders downloaded. Choose one with Choose a shader.";
        });
    }

    private void slangChooser() {
        final java.util.List<String> all = SlangShaders.presets(install.files);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        android.widget.EditText search = new android.widget.EditText(this);
        search.setHint("Search (crt, royale, guest, lcd...)");
        search.setSingleLine(true);
        box.addView(search);
        final java.util.List<String> shown = new java.util.ArrayList<>(all);
        final android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        Runnable fill = () -> {
            String q = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            shown.clear();
            ad.clear();
            // every word typed must be in the shown name ("crt royale", "crt / crt-royale")
            String[] words = q.isEmpty() ? new String[0] : q.split("[\\s/]+");
            for (String p : all) {
                String l = SlangShaders.label(p);
                String ll = l.toLowerCase(java.util.Locale.ROOT);
                boolean ok = true;
                for (String w : words) if (!w.isEmpty() && !ll.contains(w)) { ok = false; break; }
                if (ok) { shown.add(p); ad.add(l); }
            }
        };
        fill.run();
        android.widget.ListView list = new android.widget.ListView(this);
        list.setAdapter(ad);
        box.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360)));
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) {}
            public void afterTextChanged(android.text.Editable e) { fill.run(); }
        });
        final AlertDialog[] dlg = new AlertDialog[1];
        list.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= shown.size()) return;
            prefs.edit().putString("slang_preset", shown.get(pos)).apply();
            if (dlg[0] != null) dlg[0].dismiss();
            show("settings");
        });
        dlg[0] = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Choose a shader (" + all.size() + ")")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .show();
        ff(dlg[0]);
    }

    private void slangParams(String preset) {
        final java.util.List<SlangShaders.Param> ps = SlangShaders.params(new File(SlangShaders.root(install.files), preset));
        final java.util.Map<String, Float> changed = SlangShaders.decode(prefs.getString("slang_params:" + preset, ""));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        if (ps.isEmpty()) box.addView(text("This shader has no settings.", 15, TEXT));
        for (SlangShaders.Param p : ps) {
            final float step = p.step > 0 ? p.step : (p.max - p.min) / 100f;
            final int steps = step > 0 ? Math.max(1, Math.round((p.max - p.min) / step)) : 1;
            Float v0 = changed.get(p.name);
            final float start = v0 != null ? v0 : p.initial;
            final TextView label = text("", 14, TEXT);
            final java.util.function.Consumer<Float> show = v -> label.setText((p.desc.isEmpty() ? p.name : p.desc) + ": " + fmt(v));
            show.accept(start);
            box.addView(label);
            android.widget.SeekBar bar = new android.widget.SeekBar(this);
            bar.setMax(steps);
            bar.setProgress(Math.round((start - p.min) / (step > 0 ? step : 1)));
            bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(android.widget.SeekBar b, int x, boolean user) {
                    if (!user) return;
                    float v = Math.min(p.max, p.min + x * step);
                    if (Math.abs(v - p.initial) < step / 2) changed.remove(p.name); else changed.put(p.name, v);
                    show.accept(v);
                }
                public void onStartTrackingTouch(android.widget.SeekBar b) {}
                public void onStopTrackingTouch(android.widget.SeekBar b) {}
            });
            box.addView(bar);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.addView(box);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(SlangShaders.label(preset))
            .setView(sv)
            .setPositiveButton("Save", (d, w) -> prefs.edit().putString("slang_params:" + preset, SlangShaders.encode(changed)).apply())
            .setNeutralButton("Defaults", (d, w) -> prefs.edit().remove("slang_params:" + preset).apply())
            .setNegativeButton("Cancel", null)
            .show());
    }

    private static String fmt(float v) {
        if (v == Math.rint(v)) return String.valueOf((int) v);
        return String.format(java.util.Locale.ROOT, "%.3f", v).replaceAll("0+$", "");
    }

    /** Settings > Display: frame generation with the player's own Lossless Scaling (GitHub #8). */
    private void frameGenSection(LinearLayout col) {
        col.addView(heading("Frame generation"));
        boolean have = FrameGen.dll(install.files).isFile();
        CheckBox on = new CheckBox(this);
        on.setText("Frame generation (Lossless Scaling)\nShows up to 60 frames a second by making frames between the game's own, "
                + "which keeps its normal speed. Needs Lossless Scaling (bought on Steam) and Vulkan 1.3. It adds a little "
                + "delay and uses more battery; fast scenes can look smeared");
        on.setTextColor(have ? TEXT : DIM);
        on.setTextSize(16);
        on.setEnabled(have);
        on.setChecked(have && prefs.getBoolean("framegen", false));
        on.setOnCheckedChangeListener((b, x) -> prefs.edit().putBoolean("framegen", x).apply());
        col.addView(on);
        if (have && prefs.getInt("renderer", 0) == 1) col.addView(text("It works with the Vulkan renderer only: choose Vulkan above.", 14, DIM));
        if (have && fpsMode() >= 3) col.addView(text("Frame rate is set to 60: there is nothing to make. Choose Original speed above to use it.", 14, DIM));
        if (!have) col.addView(text("FF8Recomp does not include it: it uses Lossless.dll (7 MB) from your own copy, "
                + "downloaded from your Steam account or chosen here.", 14, DIM));
        if (steam().signedIn()) col.addView(button(have ? "Get Lossless.dll from Steam again" : "Get Lossless.dll from your Steam", v -> background(() -> {
            String err = FrameGen.fromSteam(steam(), install.files, this::progress, FrameGen.BRANCHES);
            if (err != null) return "Not added: " + err;
            return frameGenAdded();
        })));
        else col.addView(button("Sign in to Steam to get Lossless.dll…", v -> steamSignIn()));
        col.addView(small("Choose a Lossless.dll on this device…", v -> pick(PICK_LOSSLESS)));
    }

    private String frameGenAdded() {
        prefs.edit().putBoolean("framegen", true).apply();
        runOnUiThread(() -> show("settings"));
        return "Lossless.dll added. Frame generation is on.";
    }

    /** The Steam download or the import, in JobService (GitHub #53: goes on in the background). */
    private void startJob(String kind, String arg) {
        if (busy || JobService.running != null || GameBuild.running) return;
        askNotifications();
        if (!JobService.start(this, kind, arg)) return;
        show("game");
    }

    // ------------------------------------------------------------------- actions
    private void pick(int what) {
        if (busy) return;
        Intent i;
        if (what == PICK_LOSSLESS || what == PICK_CHOCOBO) {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
        } else if (what == PICK_IRO || what == PICK_PSX) {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        } else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        }
        startActivityForResult(i, what);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == PICK_STORAGE) { pickedStorageFolder(data.getData()); return; }
        if (req == PICK_MODS_FOLDER) { pickedModsFolder(data.getData()); return; }
        if (req == PICK_SHORTCUT_ICON) { pinShortcut(shortcutProfile, data.getData()); return; }
        if (req == PICK_GAME) {
            // JobService (#53): the import goes on in the background, and Continue after a stop
            // needs the folder again, so the permission is kept until the import ends
            try { getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception e) { android.util.Log.w("FF7Jobs", "folder permission not kept: " + e); }
            startJob(JobService.IMPORT, data.getData().toString());
            return;
        }
        background(() -> {
            if (req == PICK_CHOCOBO) {
                try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                    if (in == null) return "Not added: the file cannot be read";
                    String err = ChocoboWorld.install(in, install.game);
                    return err != null ? "Not added: " + err : "Chocobo World added";
                }
            }
            if (req == PICK_LOSSLESS) {
                try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
                    if (in == null) return "Not added: the file cannot be read";
                    String err = FrameGen.install(in, install.files);
                    return err != null ? "Not added: " + err : frameGenAdded();
                }
            }
            if (req == PICK_PSX) return importPsx(data);
            if (req == PICK_IRO) {
                // .iro, .zip or .7z: Nexus Mods and other sites' downloads (unpacked like Get mods')
                java.util.List<Uri> picked = new java.util.ArrayList<>();
                if (data.getClipData() != null)
                    for (int k = 0; k < data.getClipData().getItemCount(); k++) picked.add(data.getClipData().getItemAt(k).getUri());
                else if (data.getData() != null) picked.add(data.getData());
                File inbox = new File(Storage.modsRoot(this), "downloads");
                inbox.mkdirs();
                java.util.List<String> added = new java.util.ArrayList<>(), failed = new java.util.ArrayList<>();
                for (int k = 0; k < picked.size(); k++) {
                    String tag = picked.size() > 1 ? " " + (k + 1) + " of " + picked.size() : "";
                    progress("Copying mod" + tag);
                    File copy = null;
                    try {
                        copy = install.importFile(picked.get(k), inbox);
                        final String name = copy.getName();
                        progress("Adding " + name);
                        added.add(downloader.installLocal(copy, (what, done, total) ->
                                progress("Unpacking " + name + (total > 0 ? " " + (done * 100 / total) + "%" : ""))));
                    } catch (java.io.IOException e) {
                        if (copy != null) copy.delete();
                        failed.add((copy != null ? copy.getName() : "a file") + ": " + e.getMessage());
                    }
                }
                StringBuilder msg = new StringBuilder();
                if (!added.isEmpty()) msg.append("Added: ").append(String.join(", ", added)).append(". Enable them in the list.");
                if (!failed.isEmpty()) msg.append(msg.length() > 0 ? "\n\n" : "").append("Not added:\n").append(String.join("\n", failed));
                return msg.length() > 0 ? msg.toString() : "No file was picked.";
            }
            File f = install.importFolder(data.getData(), library.dir, this::progress);
            return "Mod folder " + f.getName() + " added. Enable it in the list.";
        });
    }

    // ------------------------------------------------------------------- Steam achievements
    private SteamLink steam;
    /** Play synced the saves with Steam Cloud: sync again when the launcher is back and the game has closed. */
    private boolean cloudAfterGame;

    private SteamLink steam() {
        if (steam == null) steam = new SteamLink(this);
        return steam;
    }

    /** Settings > Steam while the Achievements page is off (FF8: not yet): the account Download
     *  from Steam and Repair from Steam use, and Sign out. */
    private void steamAccountSection(LinearLayout col) {
        SteamLink s = steam();
        if (!s.signedIn()) {
            col.addView(text("Connect to Steam (Game files) signs you in once by scanning a QR code with the Steam app "
                    + "on your phone: you never type your Steam password into FF8Recomp.", 14, DIM));
            col.addView(space(6));
            col.addView(small("Sign in with the Steam app…", v -> steamSignIn()));
            return;
        }
        col.addView(text("Signed in as " + s.account(), 16, ACCENT));
        col.addView(small("Sign out", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Sign out of Steam? Connect to Steam and Repair from Steam ask you to sign in again.")
                .setPositiveButton("Sign out", (d, x) -> { steam().signOut(); refresh(); })
                .setNegativeButton("Cancel", null)
                .show())));
    }

    private void steamSection(LinearLayout col) {
        SteamLink s = steam();
        if (!s.signedIn()) {
            col.addView(text("Earn FINAL FANTASY VIII's Steam achievements here, on your Steam account (the Steam "
                    + "release you built the game from). Sign in once by scanning a QR code with the Steam app on your "
                    + "phone: you never type your Steam password into FF8Recomp. Unlocks made offline are sent the next "
                    + "time you are online.", 14, DIM));
            col.addView(space(10));
            col.addView(button("Sign in with the Steam app…", v -> steamSignIn()));
            return;
        }
        int[] c = s.counts();
        col.addView(text("Signed in as " + s.account() + (c != null ? "  ·  " + c[0] + " of " + c[1] + " unlocked on Steam" : ""), 16, ACCENT));
        int w = s.waiting();
        if (w > 0) col.addView(text(w + " unlock(s) waiting to be sent to Steam", 13, DIM));
        if (c == null) col.addView(text("Your achievements have not been read from Steam yet: press Sync achievements while online.", 13, DIM));
        col.addView(space(8));
        ViewGroup r = buttonRow();
        r.addView(small("Sync achievements", v -> background(() -> {
            progress("Talking to Steam");
            java.util.List<String> got = steam().sync();
            return got.isEmpty() ? "Steam achievements are up to date." : "Sent to Steam: " + String.join(", ", got);
        })));
        r.addView(small("Sign out", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Sign out of Steam? Steam achievements and cloud saves stop until you sign in again.")
                .setPositiveButton("Sign out", (d, x) -> { steam().signOut(); refresh(); })
                .setNegativeButton("Cancel", null)
                .show())));
        col.addView(r);
        if (!CLOUD_SAVES) return;   // FF8: not yet

        col.addView(space(16));
        col.addView(heading("Steam Cloud saves"));
        CheckBox cs = new CheckBox(this);
        cs.setText("Sync my saves with Steam Cloud" + "\n" + "Your save files go to FINAL FANTASY VII's Steam Cloud before "
                + "and after you play, so you pick up where you left off on another device signed in to this Steam "
                + "account. A save about to be replaced is backed up first.");
        cs.setChecked(prefs.getBoolean("cloud_saves", false));
        cs.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean("cloud_saves", on).apply();
            if (on) background(() -> {
                progress("Syncing saves with Steam Cloud");
                String m = syncCloudSaves();
                return m != null ? m : "Last sync " + prefs.getString("cloud_last", "");
            });
            else refresh();
        });
        col.addView(cs);
        // where: the PC game's own saves (the same files: SteamFiles.PC_FOLDER) or FF7Recomp's folder
        RadioGroup where = new RadioGroup(this);
        String[][] whereOpts = {
            { "With the PC game too", "Save 1 to Save 10 are the same files as the PC version's (FINAL FANTASY VII on Steam)" },
            { "Android devices only", "Kept in their own FF7Recomp folder in Steam Cloud; the PC game's saves are left alone" } };
        boolean withPc = prefs.getBoolean("cloud_with_pc", true);
        for (int k = 0; k < 2; k++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            android.text.SpannableString label = new android.text.SpannableString(whereOpts[k][0] + "   " + whereOpts[k][1]);
            int at = whereOpts[k][0].length();
            label.setSpan(new android.text.style.ForegroundColorSpan(DIM), at, label.length(), 0);
            label.setSpan(new android.text.style.RelativeSizeSpan(0.85f), at, label.length(), 0);
            rb.setText(label);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final boolean pc = k == 0;
            rb.setOnClickListener(v -> {
                if (pc == prefs.getBoolean("cloud_with_pc", true)) return;
                prefs.edit().putBoolean("cloud_with_pc", pc).remove("cloud_last").apply();
                if (prefs.getBoolean("cloud_saves", false)) background(() -> {
                    progress("Syncing saves with Steam Cloud");
                    String m = syncCloudSaves();
                    return m != null ? m : "Last sync " + prefs.getString("cloud_last", "");
                });
                else refresh();
            });
            where.addView(rb);
            if (pc == withPc) rb.setChecked(true);
        }
        col.addView(where);
        col.addView(text("With the PC game: a save changed on only one side goes to the other. The first time, a save file "
                + "that differs on both sides keeps the newer one, and the other copy is backed up in "
                + new File(install.files, "steam/cloud-backup").getAbsolutePath() + ". The PC picks the saves up the next time FINAL "
                + "FANTASY VII starts there (with Steam Cloud on).", 13, DIM));
        if (prefs.getBoolean("cloud_saves", false)) {
            String last = prefs.getString("cloud_last", null);
            if (last != null) col.addView(text("Last sync " + last, 13, DIM));
            col.addView(space(6));
            col.addView(small("Sync saves now", v -> background(() -> {
                progress("Syncing saves with Steam Cloud");
                String m = syncCloudSaves();
                return m != null ? m : "Last sync " + prefs.getString("cloud_last", "");
            })));
        }
    }

    /** Connect to Steam, then download (or repair) the game: GameInstall.downloadFromSteam. A repair
     *  keeps the edition this device has; otherwise, once signed in, the player picks the edition
     *  (a stopped download goes on with the one it was getting). */
    private void steamDownload() {
        if (busy) return;
        if (!steam().signedIn()) { steamSignIn(this::steamDownload); return; }
        if (install.hasGame()) { startSteamJob(install.remastered() ? SteamFiles.EDITION_REMASTERED : SteamFiles.EDITION_2013); return; }
        String going = prefs.getString("steam_edition", null);
        if (install.downloadBegun() && going != null) { startSteamJob(going); return; }
        steamPickEdition(null);
    }

    /** The other edition from Steam (Game files, when a game is in): switching without a folder. */
    private void steamOtherEdition() {
        if (busy) return;
        if (!steam().signedIn()) { steamSignIn(this::steamOtherEdition); return; }
        steamPickEdition(install.remastered() ? SteamFiles.EDITION_2013 : SteamFiles.EDITION_REMASTERED);
    }

    /** Play the other edition (both are here): a few renames, nothing is downloaded or built. */
    private void switchEdition(String ed) {
        if (busy || GameBuild.running || JobService.running != null) return;
        if (TestControl.gamePid(this) > 0) { tell("The game is running: quit it first, then switch."); return; }
        try { install.activate(ed); }
        catch (Exception e) { tell("Not switched: " + e.getMessage()); return; }
        build = new GameBuild(this);
        show("game");
    }

    private void removeEdition(String ed) {
        if (busy || GameBuild.running || JobService.running != null) return;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Remove the " + GameInstall.editionName(ed) + " from this device? Its game files ("
                        + (GameInstall.ED_REMASTERED.equals(ed) ? "2.8 GB" : "1.7 GB") + "), its build and its save states go. "
                        + "Your saves stay. You can add it again later.")
                .setPositiveButton("Remove", (d, x) -> background(() -> {
                    progress("Removing the " + GameInstall.editionName(ed));
                    install.remove(ed);
                    return null;
                }))
                .setNegativeButton("Cancel", null).show());
    }

    private void startSteamJob(String edition) {
        prefs.edit().putString("steam_edition", edition).apply();
        startJob(JobService.STEAM, edition);
    }

    /** Asks Steam which editions the account owns; both: the player picks (want: only that one). */
    private void steamPickEdition(String want) {
        AlertDialog wait = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Checking which FINAL FANTASY VIII your Steam account has\u2026").setCancelable(false).show());
        new Thread(() -> {
            int own; String err = null;
            try { own = steam().ownedEditions(); } catch (Exception e) { own = 0; err = SteamLink.message(e); }
            final int o = own; final String e = err;
            runOnUiThread(() -> {
                wait.dismiss();
                boolean has13 = (o & SteamLink.OWN_2013) != 0, hasRe = (o & SteamLink.OWN_REMASTERED) != 0;
                if (want != null) {
                    boolean ok = SteamFiles.EDITION_REMASTERED.equals(want) ? hasRe : has13;
                    if (ok) startSteamJob(want);
                    else tell(e != null ? "Steam: " + e : "This Steam account does not own FINAL FANTASY VIII"
                            + (SteamFiles.EDITION_REMASTERED.equals(want) ? " Remastered." : " (the 2013 release)."));
                    return;
                }
                if (has13 || hasRe) chooseEdition(has13, hasRe);
                else tell(e != null ? "Steam: " + e : "This Steam account does not own FINAL FANTASY VIII (the 2013 release or the Remastered).");
            });
        }, "steam-owned").start();
    }

    /** Signed in: which FINAL FANTASY VIII to play. Both editions are listed; one the account does
     *  not have is shown, not offered. */
    private void chooseEdition(boolean has13, boolean hasRe) {
        String[] names = { "FINAL FANTASY VIII Remastered", "FINAL FANTASY VIII (2013 release)" };
        String[] notes = { "HD character models, portraits and menus, the Remastered's own recording of the music, "
                + "and English, French, German, Spanish or Italian. About 2.8 GB.",
                "The original PC look, with the game's own MIDI music, in English. About 1.7 GB." };
        boolean[] owned = { hasRe, has13 };
        LinearLayout box = column();
        box.setPadding(dp(16), dp(8), dp(16), dp(4));
        box.addView(text("Connected to Steam. Which one do you want to play? Mods work with both, and you can add "
                + "the other one later under Game files.", 15, TEXT));
        AlertDialog[] dlg = new AlertDialog[1];
        for (int i = 0; i < 2; i++) {
            final String ed = i == 0 ? SteamFiles.EDITION_REMASTERED : SteamFiles.EDITION_2013;
            box.addView(space(10));
            View b = button(names[i], v -> { if (dlg[0] != null) dlg[0].dismiss(); startSteamJob(ed); });
            b.setEnabled(owned[i]);
            b.setAlpha(owned[i] ? 1f : 0.45f);
            box.addView(b);
            box.addView(text(owned[i] ? notes[i] : "Not on this Steam account.", 13, DIM));
        }
        box.addView(space(10));
        View both = button("Download both", v -> { if (dlg[0] != null) dlg[0].dismiss(); startSteamJob(JobService.BOTH); });
        both.setEnabled(has13 && hasRe);
        both.setAlpha(has13 && hasRe ? 1f : 0.45f);
        box.addView(both);
        box.addView(text(has13 && hasRe ? "Installs both side by side, sharing your saves. Switch between them under Game files "
                + "without downloading or building again. About 4.5 GB." : "Your Steam account has only one of them.", 13, DIM));
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        dlg[0] = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Which FINAL FANTASY VIII?").setView(scroll).setNegativeButton("Cancel", null).show());
    }

    private void tell(String message) {
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(message).setPositiveButton("OK", null).show());
    }

    /** Cloud saves (the Steam page): before Play and after the game. */
    private boolean cloudSaves() { return CLOUD_SAVES && steam().signedIn() && prefs.getBoolean("cloud_saves", false); }

    /** Syncs the saves with Steam Cloud; returns what changed (for a message) or null when nothing did. */
    private String syncCloudSaves() {
        try {
            SteamFiles.SyncResult r = new SteamFiles(steam()).syncSaves(new File(install.game, "save"), prefs.getBoolean("cloud_with_pc", true));
            prefs.edit().putString("cloud_last", new java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
                    .format(new java.util.Date()) + ": " + r).apply();
            return r.up.isEmpty() && r.down.isEmpty() ? null : r.toString();
        } catch (Exception e) {
            android.util.Log.w("FF7SteamFiles", "cloud saves: " + SteamLink.message(e));
            prefs.edit().putString("cloud_last", "not synced: " + SteamLink.message(e)).apply();
            return null;
        }
    }

    private void steamSignIn() { steamSignIn(null); }

    /** then: runs after a successful sign-in (instead of the "signed in" message). */
    private void steamSignIn(Runnable then) {
        LinearLayout box = column();
        box.setPadding(dp(16), dp(12), dp(16), dp(4));
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView how = text("On your phone: open the Steam app, tap the Steam Guard shield, then \"Scan a QR code\", "
                + "and approve the sign-in.", 15, TEXT);
        box.addView(how);
        ImageView qr = new ImageView(this);
        qr.setBackgroundColor(Color.WHITE);
        // The dialog's title, text, status line and Cancel button take about 220 dp. On a short
        // landscape screen (a 1080p handheld is 360-450 dp tall) a fixed 260 dp code pushed the
        // bottom of the code off the dialog (#19), so the code shrinks to fit the screen's height.
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int size = Math.max(dp(150), Math.min(dp(260), Math.min(dm.widthPixels, dm.heightPixels) - dp(220)));
        box.addView(qr, new LinearLayout.LayoutParams(size, size));
        TextView st = text("Connecting to Steam…", 13, DIM);
        box.addView(st);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);   // never cut off
        scroll.addView(box);
        final java.util.concurrent.Future<?>[] cancel = new java.util.concurrent.Future<?>[1];
        final boolean[] open = { true };
        AlertDialog dlg = ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Sign in to Steam")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .show());
        dlg.setOnDismissListener(d -> {
            open[0] = false;
            if (cancel[0] != null) cancel[0].cancel(true);
        });
        new Thread(() -> steam().signInQr(new SteamLink.QrListener() {
            @Override public void qr(String url) {
                android.graphics.Bitmap bm = qrBitmap(url, size);
                runOnUiThread(() -> { qr.setImageBitmap(bm); st.setText("Waiting for the Steam app…"); });
            }
            @Override public void done(String error) {
                runOnUiThread(() -> {
                    if (open[0]) dlg.dismiss();
                    refresh();
                    // without the Achievements page (FF8: not yet), achievements that could not be
                    // read do not matter: signed in is signed in
                    boolean inAnyway = !ACHIEVEMENTS && error != null && error.startsWith("signed in") && steam().signedIn();
                    if ((error == null || inAnyway) && then != null) {
                        then.run();
                    } else if (error == null || inAnyway) {
                        int[] c = ACHIEVEMENTS ? steam().counts() : null;
                        toastDialog("Signed in to Steam as " + steam().account() + "."
                                + (c != null ? " " + c[0] + " of " + c[1] + " FINAL FANTASY VIII achievements unlocked." : ""));
                    } else if (then != null && error.startsWith("signed in") && steam().signedIn()) {
                        then.run();   // signed in; only the achievements could not be read yet
                    } else if (!error.equals("cancelled")) {
                        toastDialog(error.startsWith("signed in") ? "S" + error.substring(1) : "Not signed in: " + error);
                    }
                });
            }
        }, cancel), "steam-sign-in").start();
    }

    private static android.graphics.Bitmap qrBitmap(String text, int size) {
        try {
            com.google.zxing.common.BitMatrix m = new com.google.zxing.qrcode.QRCodeWriter()
                    .encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size);
            int[] px = new int[size * size];
            for (int y = 0; y < size; y++)
                for (int x = 0; x < size; x++) px[y * size + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            return android.graphics.Bitmap.createBitmap(px, size, size, android.graphics.Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    /** PlayStation memory cards picked on the Save states page, each into its own GAME file. */
    private String importPsx(Intent data) throws java.io.IOException {
        java.util.List<Uri> uris = new java.util.ArrayList<>();
        if (data.getClipData() != null)
            for (int k = 0; k < data.getClipData().getItemCount(); k++) uris.add(data.getClipData().getItemAt(k).getUri());
        else if (data.getData() != null) uris.add(data.getData());
        StringBuilder msg = new StringBuilder();
        File saveDir = new File(install.game, "save");
        for (Uri u : uris) {
            String label = uris.size() > 1 ? displayName(u) + ": " : "";
            progress("Reading the saves");
            byte[] b;
            try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                if (in == null) throw new java.io.IOException("cannot open the file");
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) {
                    o.write(buf, 0, n);
                    if (o.size() > PsxSaves.MAX_ZIP) break;
                }
                b = o.toByteArray();
            } catch (java.io.IOException e) {
                msg.append(label).append("Not imported: ").append(e.getMessage()).append("\n");
                continue;
            }
            if (PsxSaves.isZip(b)) {
                // a zip (Export saves', a problem report, a pack from a website): each save in it
                if (b.length > PsxSaves.MAX_ZIP) { msg.append(label).append("Not imported: this zip is too big for a pack of saves\n"); continue; }
                java.util.List<PsxSaves.Entry> es;
                try { es = PsxSaves.unzip(b); }
                catch (java.io.IOException e) { msg.append(label).append("Not imported: ").append(e.getMessage()).append("\n"); continue; }
                int found = 0;
                for (PsxSaves.Entry e : es) {
                    boolean likely = PsxSaves.saveName(e.name);
                    if (e.data == null) {
                        if (likely) msg.append(e.name).append(": Not imported: too big to be a save\n");
                        continue;
                    }
                    if (!likely && !PsxSaves.isPcSave(e.data)) continue;   // a readme, a log...
                    found++;
                    msg.append(e.name).append(": ").append(importOne(e.data, saveDir)).append("\n");
                }
                if (found == 0) msg.append(label).append("Not imported: there are no FINAL FANTASY VII saves in this zip\n");
                continue;
            }
            if (b.length > PsxSaves.MAX_FILE) { msg.append(label).append("Not imported: this file is too big to be a save or a memory card\n"); continue; }
            msg.append(label).append(importOne(b, saveDir)).append("\n");
        }
        return msg.toString().trim();
    }

    /** One save file or memory card into the first free save file; a line saying where it went. */
    private static String importOne(byte[] b, File saveDir) {
        try {
            PsxSaves.Result r = PsxSaves.importAny(b, saveDir);
            String game = "Save " + r.gameNumber;
            return r.saves + (r.saves == 1 ? " save" : " saves") + " imported into " + game
                    + ". In game: Continue, then pick " + game + ".";
        } catch (java.io.IOException e) {
            return "Not imported: " + e.getMessage();
        }
    }

    private String displayName(Uri u) {
        try (android.database.Cursor c = getContentResolver().query(u, new String[] { android.provider.OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) {}
        String p = u.getLastPathSegment();
        return p == null ? "file" : p.substring(p.lastIndexOf('/') + 1);
    }

    /** Export saves (FF9 parity): game/save/*.ff7 in one zip, saved to Downloads, then the share sheet. */
    private void exportSaves() {
        if (busy) return;
        background(() -> {
            progress("Packing the saves");
            File zip = PsxSaves.exportZip(new File(install.game, "save"), new File(getCacheDir(), "export"));
            Uri uri = Reports.toDownloads(this, zip);
            int n = 0;
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(zip)) { n = z.size(); }
            final String name = zip.getName();
            runOnUiThread(() -> {
                Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, "FF8Recomp saves")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                send.setClipData(android.content.ClipData.newRawUri(name, uri));
                try { startActivity(Intent.createChooser(send, "Send the saves")); } catch (Exception ignored) {}
            });
            return "Saved to Downloads: " + name + " (" + n + (n == 1 ? " save file" : " save files")
                    + "). Import saves takes this zip back, here or on another device.";
        });
    }

    // ------------------------------------------------------------------- save states
    private RetroAchievementsLink ra() { return new RetroAchievementsLink(this, install.files); }

    /** The achievements the game tracks (src/ffnx_port/achievements.cpp): RetroAchievements' FF8
     *  set when signed in (Casual; FF7Recomp 2.0.33-2.0.39), else (ACHIEVEMENTS) the local set. */
    private View achievementsPage() {
        RetroAchievementsLink link = ra();
        boolean raOn = RETRO_ACHIEVEMENTS && link.signedIn();
        Achievements ach = new Achievements(install.files, raOn);
        LinearLayout col = column();
        if (ACHIEVEMENTS) {
            col.addView(heading("Steam"));
            steamSection(col);
            col.addView(space(18));
        }
        if (RETRO_ACHIEVEMENTS) {
            col.addView(heading("RetroAchievements"));
            if (!raOn) {
                col.addView(text("Sign in with your RetroAchievements account to earn FINAL FANTASY VIII's RetroAchievements set "
                        + "here. RetroAchievements allows recompiled ports like this one in Casual mode only, so unlocks count as "
                        + "Casual, never Hardcore. Your password is sent to RetroAchievements once and is not kept on this device.", 14, DIM));
                col.addView(button("Sign in to RetroAchievements…", v -> raSignIn()));
            } else {
                int waiting = link.waiting();
                col.addView(text("Signed in as " + link.user() + "  ·  Casual mode"
                        + (waiting > 0 ? "  ·  " + waiting + " unlock" + (waiting == 1 ? "" : "s") + " waiting to be sent" : ""), 16, ACCENT));
                if (link.signInExpired()) {
                    col.addView(text("RetroAchievements no longer accepts this sign-in (it expired, or the password changed). Sign in again: "
                            + "you can keep playing, and your unlocks wait here until then.", 16, TEXT));
                    col.addView(button("Sign in again…", v -> raSignIn()));
                }
                col.addView(text("This is RetroAchievements' own FINAL FANTASY VIII set, made for the PlayStation version. "
                        + "Achievements that read what this port fills in from the running game work here; the ones that read "
                        + "other PlayStation memory are marked \"not in this port yet\" and can't unlock until that memory is "
                        + "mirrored. The set is updated each time you press Play.", 14, DIM));
                LinearLayout r = row();
                r.addView(small("Update now", v -> background(() -> {
                    progress("Getting RetroAchievements");
                    String got = ra().prepare();
                    return got == null ? null : got + " achievements can unlock in this port.";
                })));
                r.addView(small("Sign out", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("Sign out of RetroAchievements?"
                                + (link.waiting() > 0 ? " Unlocks not sent yet are sent if you sign in again." : ""))
                        .setPositiveButton("Sign out", (d, w) -> { ra().signOut(); refresh(); })
                        .setNegativeButton("Cancel", null)
                        .show())));
                col.addView(r);
            }
            col.addView(space(18));
        }
        if (!raOn && !ACHIEVEMENTS) return scroll(col);
        col.addView(heading(raOn ? "FINAL FANTASY VIII (RetroAchievements)" : "Achievements"));
        if (!raOn) col.addView(text("Unlocked while you play; a notice shows in game. This is a local set, kept on this device.", 14, DIM));
        if (!ach.haveSet) {
            col.addView(text(raOn ? "\nPress Play (or Update now) to get the set." : "\nStart the game once to set them up.", 16, DIM));
            return scroll(col);
        }
        col.addView(text(ach.unlockedCount() + " of " + ach.list.size() + " unlocked  ·  " + ach.points(true) + " of "
                + ach.points(false) + " points" + (raOn ? "  ·  " + ach.runnable() + " can unlock in this port" : ""), 16, ACCENT));
        java.text.DateFormat df = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT);
        for (Achievements.Ach a : ach.list) {
            LinearLayout r = column();
            r.setPadding(0, dp(8), 0, dp(8));
            boolean on = a.unlockedAt != 0;
            r.addView(text((on ? "★ " : "☆ ") + a.title + "  (" + a.points + ")", 18, on ? TEXT : DIM));
            String when = on ? (a.unlockedAt > 1 ? "  ·  unlocked " + df.format(new java.util.Date(a.unlockedAt * 1000)) : "  ·  unlocked") : "";
            r.addView(text(a.description + when + (!on && !a.runsHere ? "  ·  not in this port yet" : ""), 13, DIM));
            col.addView(r);
        }
        return scroll(col);
    }

    /** The player's own RetroAchievements username and password (the password only goes to RA). */
    private void raSignIn() {
        LinearLayout f = column();
        f.setPadding(dp(24), dp(8), dp(24), dp(8));
        EditText user = new EditText(this);
        user.setHint("RetroAchievements username");
        user.setSingleLine(true);
        EditText pass = new EditText(this);
        pass.setHint("Password");
        pass.setSingleLine(true);
        pass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        f.addView(user);
        f.addView(pass);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("RetroAchievements (Casual)")
                .setView(f)
                .setPositiveButton("Sign in", (d, w) -> {
                    String u = user.getText().toString(), p = pass.getText().toString();
                    if (u.trim().isEmpty() || p.isEmpty()) return;
                    background(() -> {
                        progress("Signing in to RetroAchievements");
                        String name = ra().signIn(u, p);
                        progress("Getting RetroAchievements");
                        String got;
                        try { got = ra().prepare(); } catch (Exception e) { return "Signed in as " + name + ". The set could not be downloaded yet: " + e.getMessage(); }
                        return "Signed in as " + name + ". " + got + " of FINAL FANTASY VIII's achievements can unlock in this port (Casual mode).";
                    });
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    // ------------------------------------------------------------------ report a problem
    private boolean reportSaves = true, reportState = true, reportBusy;
    private String reportDone;   // the last zip's name and size, as saved to Downloads

    private View reportPage() {
        LinearLayout col = column();
        col.addView(heading("Report a problem"));
        col.addView(text("One zip with what it takes to look into a problem: the game's logs, how it last closed, your "
                + "device, settings and mod list. Not your game files, mods or Steam sign-in. Nothing is sent "
                + "anywhere until you share it.", 14, DIM));
        String exit = Reports.lastGameExit(this);
        if (exit != null) { col.addView(space(4)); col.addView(text("The game last closed: " + exit, 14, TEXT)); }
        col.addView(space(4));
        java.util.List<File> saves = Reports.saves(this);
        CheckBox s = new CheckBox(this);
        s.setText(saves.isEmpty() ? "Your saves (none yet)" : "Your saves (" + saves.size() + (saves.size() == 1 ? " file)" : " files)"));
        s.setEnabled(!saves.isEmpty());
        s.setChecked(reportSaves && !saves.isEmpty());
        s.setOnCheckedChangeListener((b, on) -> reportSaves = on);
        col.addView(s);
        File st = Reports.latestState(this);
        CheckBox t = new CheckBox(this);
        t.setText(st == null ? "Your newest save state (none yet)"
                : "Your newest save state: " + st.getName().replace(".ff7s", "") + ", "
                  + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(new java.util.Date(st.lastModified()))
                  + " (" + Math.max(1, st.length() >> 20) + " MB)");
        t.setEnabled(st != null);
        t.setChecked(reportState && st != null);
        t.setOnCheckedChangeListener((b, on) -> reportState = on);
        col.addView(t);
        col.addView(text("Saves let the problem be replayed where it happens. A zip attached on GitHub is public: "
                + "untick them, or share the zip privately, if you'd rather.", 13, DIM));
        col.addView(space(6));
        ViewGroup row = buttonRow();
        Button save = button(reportBusy ? "Packing…" : "Save to Downloads", v -> makeReport(false));
        Button share = button("Share…", v -> makeReport(true));
        save.setEnabled(!reportBusy);
        share.setEnabled(!reportBusy);
        row.addView(save);
        row.addView(share);
        col.addView(row);
        if (reportDone != null) col.addView(text(reportDone, 15, ACCENT));
        col.addView(space(10));
        col.addView(text("Then open an issue on GitHub (the device lines are filled in) and drag the zip from Downloads "
                + "into the comment box. On another device, copy the zip over first.", 14, DIM));
        col.addView(button("Open a GitHub issue", v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Reports.issueUrl(this))); }
            catch (Exception e) { toastDialog("No browser to open " + Reports.ISSUES); }
        }));
        col.addView(space(16));
        Button quit = button("Quit FF8Recomp", v -> quitApp());   // GitHub #42; in the menu until 0.4.27
        helpOf.put(quit, "Closes FF8Recomp.");
        col.addView(quit);
        return scroll(col);
    }

    /** Builds the zip off the UI thread, saves it to Downloads, then shares it (share: true). */
    private void makeReport(boolean share) {
        if (reportBusy) return;
        reportBusy = true;
        reportDone = null;
        refresh();
        final boolean saves = reportSaves, state = reportState;
        new Thread(() -> {
            String done;
            Uri uri = null;
            File zip = null;
            try {
                zip = Reports.build(this, saves, state);
                uri = Reports.toDownloads(this, zip);
                done = "Saved to Downloads: " + zip.getName() + " (" + String.format(java.util.Locale.US, "%.1f MB", zip.length() / 1048576.0) + ")";
            } catch (Exception e) {
                done = "Could not make the report: " + e.getMessage();
            }
            final String msg = done;
            final Uri u = uri;
            final String name = zip == null ? "" : zip.getName();
            runOnUiThread(() -> {
                reportBusy = false;
                reportDone = msg;
                if (page.equals("report")) {
                    refresh();
                    if (content.getChildAt(0) instanceof ScrollView) {   // the result line in view
                        ScrollView sv = (ScrollView) content.getChildAt(0);
                        sv.post(() -> sv.smoothScrollTo(0, Math.max(0, sv.getChildAt(0).getHeight() - sv.getHeight())));
                    }
                }
                if (share && u != null) {
                    Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                            .putExtra(Intent.EXTRA_STREAM, u)
                            .putExtra(Intent.EXTRA_SUBJECT, "FF8Recomp problem report")
                            .putExtra(Intent.EXTRA_TEXT, "FF8Recomp " + Reports.version(this) + " on " + Reports.device())
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    send.setClipData(android.content.ClipData.newRawUri(name, u));
                    try { startActivity(Intent.createChooser(send, "Send the report")); }
                    catch (Exception e) { toastDialog("Nothing on this device can share a file"); }
                }
            });
        }).start();
    }

    private View statesPage() {
        if (states == null) states = new SaveStates(install.files);
        LinearLayout col = column();
        col.addView(heading("Save states"));
        col.addView(text("In game, with the current slot: " + ButtonMap.stateHelp(prefs) + ". Select+Left / Right "
                + "picks another slot. \"Play from here\" starts the game at that moment.", 14, DIM));
        col.addView(space(10));
        if (SAVE_IMPORT) {
            ViewGroup saveButtons = buttonRow();
            saveButtons.addView(small("Import saves…", v -> pick(PICK_PSX)));
            saveButtons.addView(small("Export saves", v -> exportSaves()));
            col.addView(saveButtons);
            col.addView(text("Export saves puts all your save files (Save 1-10) in one zip in Downloads, to keep or to "
                    + "move to another device. Import saves takes several files at once, or a zip of them.", 13, DIM));
            col.addView(text("PC: a save file (save00.ff7…save09.ff7) from the current Steam release (in "
                    + "%LOCALAPPDATA%\\FINAL FANTASY VII Steam Edition on the PC; Steam Cloud saves on the Achievements page "
                    + "can also share them), the 2013 Steam release (Documents\\Square Enix\\FINAL FANTASY VII Steam\\user_…), "
                    + "the original PC release or a 7th Heaven install. PlayStation: a memory card from DuckStation (.mcd), ePSXe (.mcr), "
                    + "RetroArch (.srm), DexDrive (.gme) or PSP (.vmp); DuckStation keeps its cards in "
                    + "Android/data/com.github.stenzek.duckstation/files/memcards. Copy the file somewhere you can pick it "
                    + "(Download, for example) first. The saves go into a new save file (Save 2, Save 3… in the game), so "
                    + "none of yours are overwritten.", 13, DIM));
        }
        col.addView(space(10));
        saveFilesSection(col);
        col.addView(space(10));
        col.addView(heading("Save state slots"));
        int cur = states.current();
        for (int n = 1; n <= SaveStates.SLOTS; n++) {
            SaveStates.Slot sl = states.read(n);
            ViewGroup bs = buttonRow();
            LinearLayout info = column();
            info.addView(text("Slot " + n + (n == cur ? "  (current)" : ""), smallScreen ? 16 : 18, TEXT));
            String sub;
            if (!sl.exists) sub = "Empty";
            else if (!sl.readable) sub = "From an older version of the app (cannot be loaded)";
            else sub = (sl.location.isEmpty() ? "?" : sl.location) + "  ·  " + sl.playTime() + "  ·  saved " + sl.when;
            info.addView(text(sub, 13, DIM));
            final int k = n;
            if (sl.readable && install.hasGame()) bs.addView(small("Play from here", v -> playFrom(k)));
            if (n != cur) bs.addView(small("Make current", v -> {
                try { states.setCurrent(k); } catch (Exception e) { toastDialog("Could not set the slot: " + e); }
                refresh();
            }));
            if (sl.exists) bs.addView(small("Delete", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage("Delete save state slot " + k + "? This cannot be undone.")
                    .setPositiveButton("Delete", (d, w) -> { states.delete(k); refresh(); })
                    .setNegativeButton("Cancel", null)
                    .show())));
            LinearLayout r = details(info, bs);
            r.setPadding(0, dp(6), 0, dp(6));
            col.addView(r);
        }
        return scroll(col);
    }

    /** The game's saves (Slot 1 / Slot 2, saves 01-30 in Continue): move one to another place, or delete it. */
    private void saveFilesSection(LinearLayout col) {
        final File dir = new File(install.game, "save/user_0");
        col.addView(heading("Save files"));
        col.addView(text("The saves the game's Continue menu shows (Slot 1 and Slot 2, 30 saves each). Move puts one "
                + "in another place, swapping the two when that place is in use; Delete removes one (its last "
                + "deleted copy is kept in save-trash).", 13, DIM));
        boolean any = false;
        for (int s = 1; s <= SaveFiles.SLOTS; s++) {
            for (int n = 1; n <= SaveFiles.SAVES; n++) {
                String d = SaveFiles.describe(dir, s, n);
                if (d == null) continue;
                any = true;
                final int ks = s, kn = n;
                final String name = SaveFiles.label(s, n);
                LinearLayout info = column();
                info.addView(text(name, smallScreen ? 16 : 18, TEXT));
                info.addView(text(d, 13, DIM));
                ViewGroup bs = buttonRow();
                bs.addView(small("Move…", v -> moveSaveFile(dir, ks, kn)));
                bs.addView(small("Delete", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("Delete " + name + " (" + d + ")?")
                        .setPositiveButton("Delete", (dl, w) -> {
                            try { SaveFiles.delete(dir, ks, kn, new File(install.files, "save-trash")); }
                            catch (Exception e) { toastDialog("Could not delete " + name + ": " + e.getMessage()); }
                            refresh();
                        })
                        .setNegativeButton("Cancel", null)
                        .show())));
                LinearLayout r = details(info, bs);
                r.setPadding(0, dp(6), 0, dp(6));
                col.addView(r);
            }
        }
        if (!any) col.addView(text("No saves yet.", 14, DIM));
    }

    private void moveSaveFile(File dir, int fromSlot, int from) {
        int total = SaveFiles.SLOTS * SaveFiles.SAVES - 1;
        String[] items = new String[total];
        int[][] to = new int[total][];
        int i = 0;
        for (int s = 1; s <= SaveFiles.SLOTS; s++)
            for (int n = 1; n <= SaveFiles.SAVES; n++) {
                if (s == fromSlot && n == from) continue;
                to[i] = new int[] { s, n };
                items[i++] = SaveFiles.label(s, n) + (SaveFiles.file(dir, s, n).exists() ? "  (swap with it)" : "  (empty)");
            }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Move " + SaveFiles.label(fromSlot, from) + " to")
                .setItems(items, (d, w) -> {
                    try { SaveFiles.move(dir, fromSlot, from, to[w][0], to[w][1]); }
                    catch (Exception e) { toastDialog("Could not move " + SaveFiles.label(fromSlot, from) + ": " + e.getMessage()); }
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private static long sPlayPressed = -15000;   // elapsedRealtime of the last Play
    private boolean front;                       // between onResume and onPause
    private int clearTries;
    private final Runnable clearModCacheLater = () -> { if (front) clearModCacheAfterGame(); };

    /** #34 (FF7Recomp #75): empties the mod cache after a game, when "Clear it when the game closes"
     *  is on. The flag is saved, so a launcher restarted while the game ran still clears it. A game
     *  about to start (Play pressed in the last 15 s) or still on its way out is looked at again later. */
    private void clearModCacheAfterGame() {
        if (!prefs.getBoolean("modcache_used", false)) return;
        boolean starting = busy || android.os.SystemClock.elapsedRealtime() - sPlayPressed < 15000;
        if (starting || TestControl.gamePid(this) > 0) {
            ticker.removeCallbacks(clearModCacheLater);
            if (clearTries++ < 20) ticker.postDelayed(clearModCacheLater, 2000);
            return;
        }
        prefs.edit().putBoolean("modcache_used", false).apply();
        if (!prefs.getBoolean("modcache_clear_on_close", false) || install == null) return;
        File dir = modCache();
        new Thread(() -> {
            long n = dir.exists() ? Storage.size(dir) : 0;
            if (TestControl.gamePid(this) > 0) return;     // started again meanwhile
            ModDownloader.deleteTree(dir);
            android.util.Log.i("FF8Launcher", "mod cache cleared after the game (" + ModDownloader.human(n) + ")");
        }, "modcache-clear").start();
    }

    /** Play, resuming save-state slot n (this launch only; the Start setting is unchanged). */
    private void playFrom(int n) {
        play("resume " + n);
    }

    private void play() { play(null); }

    private void play(String quickbootOverride) {
        if (busy || !install.hasGame()) return;
        if (!ready()) { show("game"); return; }
        sPlayPressed = android.os.SystemClock.elapsedRealtime();
        background(() -> {
            progress("Preparing");
            String missing = install.missingMessage();
            if (missing != null) return missing;
            library.load();
            install.gameLanguage = prefs.getInt("game_language", 1);
            library.language = install.hasLanguage(install.gameLanguage) ? GameInstall.languageCode(install.gameLanguage) : "en";
            library.save();
            install.installRuntime();
            boolean steamOn = false;
            if ((ACHIEVEMENTS || STEAM_ACHIEVEMENTS) && steam().signedIn()) {
                progress("Checking Steam achievements");
                try { steam().sync(); } catch (Exception e) { android.util.Log.w("FF7Steam", "offline: " + SteamLink.message(e)); }
                steamOn = steam().active();
            }
            install.steamAchievements = steamOn;
            if (RETRO_ACHIEVEMENTS && ra().signedIn()) {   // RetroAchievements' set and your unlocks (Casual)
                progress("Getting RetroAchievements");
                try { ra().prepare(); } catch (Exception e) { android.util.Log.w(RetroAchievementsLink.TAG, "offline: " + e.getMessage()); }
            } else {
                new File(install.files, "achievements/ra-set.txt").delete();
            }
            if (cloudSaves()) {
                progress("Syncing saves with Steam Cloud");
                syncCloudSaves();
                cloudAfterGame = true;
            }
            install.crtFilter = prefs.getBoolean("crt_filter", false);
            install.crtStyle = prefs.getInt("crt_style", 0);
            install.sharpen = prefs.getInt("sharpen", 0);   // FF7Recomp 2.0.37
            FrameGen.write(install.files, prefs.getBoolean("framegen", false) && FrameGen.dll(install.files).isFile());
            {   // the RetroArch shader preset (Vulkan and OpenGL ES)
                String sp = slangPreset();
                SlangShaders.write(install.files, sp, SlangShaders.decode(prefs.getString("slang_params:" + sp, "")));
            }
            install.analogControls = FF7_CONTROLLER_EXTRAS && prefs.getBoolean("analog_controls", false);
            install.resolutionScale = prefs.getInt("resolution", 0);
            install.openGl = prefs.getInt("renderer", 0) == 1;
            install.ffnxOptions = FfnxOptions.chosen(prefs);
            int aspect = prefs.getInt("aspect", 2);   // 3: 16:9 stretched by Android (GameActivity), FFNx renders 16:9
            install.fillHeight = aspect == 4;   // 4: FFNx renders 4:3 with battles at full height (#14)
            install.writeFfnxToml(fpsMode(), boosterSpeed() > 1, aspect == 3 ? 2 : aspect == 4 ? 0 : aspect, prefs.getBoolean("show_fps", false), library.mods,
                                  renderScaleCap());
            refreshCaches();                                                   // FF7Recomp #106
            install.writeQuickboot(quickbootOverride != null ? quickbootOverride : quickboot());
            install.writeModCacheLimit(prefs.getInt("modcache_limit_mb", 0));   // #34
            prefs.edit().putBoolean("modcache_used", true).apply();
            // the boosters and controller extras that are off (FF8: not yet) start neutral: 1x speed,
            // random battles on, no battle enhancement, no save anywhere, 1x gil / EXP / AP, no
            // hold-to-repeat
            install.writeBoosters(boosterSpeed(), BOOSTERS && prefs.getBoolean("no_encounters", false),
                                  BOOSTERS && prefs.getBoolean("battle_plus", false),
                                  prefs.getInt("perf", 1) != 2, BOOSTERS && prefs.getBoolean("save_anywhere", false),
                                  BOOSTERS ? prefs.getInt("gil", 1) : 1, expSetting(), BOOSTERS ? prefs.getInt("ap", 1) : 1,
                                  FF7_CONTROLLER_EXTRAS && prefs.getBoolean("autofire", false),
                                  prefs.getInt("rumble", 0),
                                  Math.max(1, Math.min(10, prefs.getInt("draw", 1))), prefs.getInt("speed_steps", 0),   // FF8 #21, #18
                                  prefs.getBoolean("catch_up", true));
            install.writeCompanion("off");   // battle windows stay on the top screen
            // the second screen's panels off (FF8: not yet): landscape, nothing on another display
            final boolean panels = SECOND_SCREEN;
            runOnUiThread(() -> startActivity(new Intent(this, GameActivity.class)
                    .putExtra("touch_controls", prefs.getInt("touch_controls", 0))
                    .putExtra("touch_layout", prefs.getString("touch_layout", ""))
                    .putExtra("touch_layout_square", TouchControls.savedLayout(prefs, "touch_layout_square"))   // #66
                    .putExtra("touch_hidden", prefs.getString("touch_hidden", ""))   // FF7Recomp #88
                    .putExtra("touch_extra", prefs.getBoolean("touch_extra", false))
                    .putExtra("touch_lstick", prefs.getBoolean("touch_lstick", false))   // FF7Recomp #95
                    .putExtra("touch_float", prefs.getBoolean("touch_float", false))
                    .putExtra("touch_float_l", prefs.getInt("touch_float_l", 100))
                    .putExtra("touch_float_r", prefs.getInt("touch_float_r", 100))
                    .putExtra("touch_haptic", prefs.getInt("touch_haptic", 0))       // FF7Recomp #98
                    .putExtra("touch_dpad", prefs.getInt("touch_dpad", 0))   // FF7Recomp #147
                    .putExtra("touch_autohide", prefs.getInt("touch_autohide", 0))
                    .putExtra("portrait", panels && prefs.getBoolean("portrait", false))
                    .putExtra("split", panels && prefs.getBoolean("split", false))
                    .putExtra("side", panels && prefs.getBoolean("side", false))
                    .putExtra("side_left", prefs.getBoolean("side_left", false))
                    .putExtra("panel_button", panels && prefs.getBoolean("panel_button", false))
                    .putExtra("panel_key", panels ? prefs.getInt("panel_key", 0) : 0)   // FF7Recomp #87
                    .putExtra("bottom_screen", panels && prefs.getBoolean("bottom_screen", true))
                    .putExtra("bottom_buttons", prefs.getBoolean("bottom_buttons", true))
                    .putExtra("ds_view", prefs.getBoolean("ds_view", false))
                    .putExtra("ds_view_below", prefs.getBoolean("ds_view_below", false))
                    .putExtra("battle_menu", prefs.getBoolean("battle_menu", true))
                    .putExtra("hp_over_game", prefs.getBoolean("hp_over_game", false))   // #40
                    .putExtra("battle_menu_hide", prefs.getBoolean("battle_menu_hide", true))
                    .putExtra("battle_menu_full", prefs.getBoolean("battle_menu_full", false))
                    .putExtra("crt_filter", prefs.getBoolean("crt_filter", false))
                    .putExtra("aspect", prefs.getInt("aspect", 2))
                    .putExtra("pip", prefs.getBoolean("pip", false))   // FF7Recomp #106
                    .putExtra("fps", fpsMode()), gameDisplayOptions()));
            return null;
        });
    }

    /** Swap screens (Settings > Screen, GitHub #41): the game starts on the second display and
     *  GameActivity puts the panels on the main one. Null (this display) otherwise. */
    private android.os.Bundle gameDisplayOptions() {
        android.view.Display d = swapDisplay();
        if (d == null) return null;
        android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
        o.setLaunchDisplayId(d.getDisplayId());
        return o.toBundle();
    }

    /** The display the game goes to when the screens are swapped, or null when they are not. */
    private android.view.Display swapDisplay() {
        if (!SECOND_SCREEN || !prefs.getBoolean("swap_screens", false) || !prefs.getBoolean("bottom_screen", true)) return null;
        android.hardware.display.DisplayManager dm = (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
        android.view.Display[] ds = dm.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        return ds.length > 0 ? ds[0] : null;
    }

    /** The start speed (1-3); older settings had only the 2x "turbo" switch. */
    /** Performance's render scale cap: the 640x480 multiple nearest the screen (Balanced; 2 on
     *  a 1080p Thor, 2 on a 720p device, 3 at 1440p), one less (Cooler), none (Best). Rounding
     *  up drew 2560x1440 for the Thor's 1080p screen: 1.8x the pixels it shows (GPU 71% busy
     *  in the field at 120 FPS with ChaOS). */
    private int renderScaleCap() {
        int perf = prefs.getInt("perf", 1);
        if (perf == 2) return 0;
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        android.view.Display gd = swapDisplay();   // the screen the game will be on
        (gd != null ? gd : getWindowManager().getDefaultDisplay()).getRealMetrics(dm);
        int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
        int match = Math.max(1, (shortSide + 240) / 480);
        return perf == 0 ? Math.max(1, match - 1) : match;
    }

    /** Settings > Controller: one row per button (ButtonMap), and a way back to the usual layout. */
    private void fillButtonMap(LinearLayout maps) {
        maps.removeAllViews();
        final int[] map = ButtonMap.read(prefs);
        for (int i = 0; i < ButtonMap.NAMES.length; i++) {
            final int b = i;
            maps.addView(settingRow(ButtonMap.NAMES[b], map[b] == b ? "itself" : "works as " + ButtonMap.NAMES[map[b]],
                    "What " + ButtonMap.NAMES[b] + " does in the game. Choosing one that is in use swaps the two.", v ->
                    new android.app.AlertDialog.Builder(this).setTitle(ButtonMap.NAMES[b] + " works as")
                            .setSingleChoiceItems(ButtonMap.NAMES, map[b], (d, which) -> {
                                ButtonMap.choose(prefs, b, which);
                                d.dismiss();
                                fillButtonMap(maps);
                                maps.getChildAt(b).requestFocus();
                            }).setNegativeButton("Cancel", null).show()));
        }
        maps.addView(settingRow("Reset the buttons", "", "Every button back to what it does in the game.", v -> { ButtonMap.reset(prefs); fillButtonMap(maps); }));
        theme(maps);
    }

    /** Settings > Controller: which buttons save and load a state (issue #14). */
    private void fillStateButtons(LinearLayout rows) {
        rows.removeAllViews();
        for (int i = 0; i < 2; i++) {
            final boolean load = i == 1;
            final String name = load ? "Load state" : "Save state", combo = ButtonMap.stateCombo(prefs, load);
            rows.addView(settingRow(name, combo == null ? "no button" : combo.replace("+", " + "), "The button pressed together with Select.", v ->
                    new android.app.AlertDialog.Builder(this).setTitle(name + ": Select and")
                            .setSingleChoiceItems(ButtonMap.STATE_NAMES, ButtonMap.stateButton(prefs, load), (d, which) -> {
                                ButtonMap.chooseState(prefs, load, which);
                                d.dismiss();
                                fillStateButtons(rows);
                                rows.getChildAt(load ? 1 : 0).requestFocus();   // the rows are new: the pad's place
                            }).setNegativeButton("Cancel", null).show()));
        }
        rows.addView(settingRow("Swap save and load", "", "The save and load buttons change places.", v -> { ButtonMap.swapState(prefs); fillStateButtons(rows); rows.getChildAt(2).requestFocus(); }));
        theme(rows);
    }

    private int boosterSpeed() {
        if (!BOOSTERS) return 1;
        return prefs.getInt("speed", prefs.getBoolean("turbo", false) ? 2 : 1);
    }

    // ------------------------------------------------------------- profiles and setups (FF7Recomp 2.0)
    /** The installed file of a catalog mod, if it is still there. */
    private String catalogFile(String id) {
        ModCatalog.Installed in = catalog.installed.get(id.toLowerCase(java.util.Locale.ROOT));
        if (in == null || in.file == null || !new File(library.dir, in.file).exists()) return null;
        return in.file;
    }

    /** Mods page: which profile is in use, switching and managing them, and the downloads a
     *  ready-made setup still waits for. */
    private View profileBar() {
        LinearLayout box = column();
        box.setPadding(0, 0, 0, dp(6));
        String active = library.activeProfile();
        java.util.List<String> names = library.profileNames();
        java.util.List<ModLibrary.Entry> wait = library.waitingFor(active);
        // one a setup waits for is installed now (it came while another profile was in use)
        boolean nowThere = false;
        for (ModLibrary.Entry e : wait) if (!e.id.isEmpty() && catalogFile(e.id) != null) nowThere = true;
        if (nowThere) {
            try { library.switchProfile(active, this::catalogFile); } catch (Exception e) { android.util.Log.w("FF7Recomp", "profile: " + e); }
            wait = library.waitingFor(active);
        }
        ViewGroup r = buttonRow();
        android.text.SpannableStringBuilder t = new android.text.SpannableStringBuilder("Profile  ");
        int from = t.length();
        t.append(active);
        t.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), from, t.length(), 0);
        t.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), from, t.length(), 0);
        TextView label = text("", 17, DIM);
        label.setText(t);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(0, dp(6), dp(10), dp(6));
        r.addView(label);
        if (names.size() > 1) r.addView(small("Switch…", v -> switchProfileDialog()));
        r.addView(small("New…", v -> newProfileDialog()));
        r.addView(small("Rename…", v -> renameProfileDialog(active)));
        if (names.size() > 1) r.addView(small("Delete…", v -> deleteProfileDialog()));
        r.addView(small("Share…", v -> shareProfileDialog()));
        r.addView(small("Home shortcut…", v -> shortcutDialog(active)));
        r.addView(small("Ready-made setups…", v -> {
            catCategory = null;
            catInstalledOnly = catLatest = catUpdates = catCommunity = false;
            catSetups = true;
            show("catalog");
        }));
        box.addView(r);
        if (!wait.isEmpty()) {
            StringBuilder n = new StringBuilder();
            java.util.List<ModCatalog.Mod> missing = new java.util.ArrayList<>();
            boolean allQueued = true;
            for (ModLibrary.Entry e : wait) {
                ModCatalog.Mod cm = e.id.isEmpty() ? null : catalog.byId(e.id);
                n.append(n.length() > 0 ? ", " : "").append(cm != null ? cm.name : e.name.isEmpty() ? e.id : e.name);
                if (cm != null) {
                    missing.add(cm);
                    if (queue.pending(cm) == null) allQueued = false;
                }
            }
            box.addView(text("⬇ This profile waits for " + wait.size() + (wait.size() == 1 ? " download: " : " downloads: ") + n
                    + (allQueued ? ". Each mod switches on in its place when it finishes." : "."), 13, 0xFFE0C080));
            if (!allQueued && !missing.isEmpty()) {
                ViewGroup b = buttonRow();
                b.addView(small("Download them", v -> enqueueSetup(missing)));
                box.addView(b);
            }
        }
        return box;
    }

    private void switchProfileDialog() {
        java.util.List<String> names = library.profileNames();
        String active = library.activeProfile();
        String[] items = new String[names.size()];
        for (int i = 0; i < items.length; i++) items[i] = names.get(i) + (names.get(i).equalsIgnoreCase(active) ? "   ✓" : "");
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Switch profile")
                .setItems(items, (d, w) -> switchTo(names.get(w)))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void switchTo(String name) {
        if (name.equalsIgnoreCase(library.activeProfile())) return;
        try { library.switchProfile(name, this::catalogFile); }
        catch (Exception e) { toastDialog("Could not switch the profile: " + e.getMessage()); return; }
        ensureConflicts();
        refresh();
        android.widget.Toast.makeText(this, "Profile: " + name, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** A name for a profile, or null (and says why). except: the profile being renamed. */
    private String profileName(String typed, String except) {
        String n = typed.trim().replaceAll("\\s+", " ");
        if (n.length() > 40) n = n.substring(0, 40).trim();
        if (n.isEmpty()) { toastDialog("Give the profile a name."); return null; }
        String file = library.profileFile(n).getName();
        for (String x : library.profileNames()) {
            if (except != null && x.equalsIgnoreCase(except)) continue;
            if (x.equalsIgnoreCase(n) || library.profileFile(x).getName().equalsIgnoreCase(file)) {
                toastDialog("There is a profile called “" + x + "” already.");
                return null;
            }
        }
        return n;
    }

    private EditText nameBox(String text, LinearLayout into) {
        EditText e = new EditText(this);
        e.setHint("Name");
        e.setSingleLine(true);
        e.setText(text);
        e.setSelection(text.length());
        into.setPadding(dp(24), dp(8), dp(24), dp(8));
        into.addView(e);
        return e;
    }

    private void newProfileDialog() {
        LinearLayout f = column();
        EditText name = nameBox("", f);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("New profile")
                .setMessage("Start from the mods of “" + library.activeProfile() + "”, or with every mod off. Your mods stay installed either way.")
                .setView(f)
                .setPositiveButton("Copy this one", (d, w) -> makeProfile(name.getText().toString(), true))
                .setNeutralButton("All mods off", (d, w) -> makeProfile(name.getText().toString(), false))
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void makeProfile(String typed, boolean copy) {
        String n = profileName(typed, null);
        if (n == null) return;
        try { library.newProfile(n, copy); }
        catch (Exception e) { toastDialog("Could not make the profile: " + e.getMessage()); return; }
        ensureConflicts();
        refresh();
    }

    private void renameProfileDialog(String from) {
        LinearLayout f = column();
        EditText name = nameBox(from, f);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Rename “" + from + "”")
                .setView(f)
                .setPositiveButton("Rename", (d, w) -> {
                    String n = profileName(name.getText().toString(), from);
                    if (n == null || n.equals(from)) return;
                    try { library.renameProfile(from, n); }
                    catch (Exception e) { toastDialog("Could not rename the profile: " + e.getMessage()); return; }
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void deleteProfileDialog() {
        String active = library.activeProfile();
        java.util.List<String> others = new java.util.ArrayList<>();
        for (String x : library.profileNames()) if (!x.equalsIgnoreCase(active)) others.add(x);
        if (others.isEmpty()) return;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Delete a profile")
                .setItems(others.toArray(new String[0]), (d, w) -> {
                    String x = others.get(w);
                    ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setMessage("Delete the profile “" + x + "”? Only its list goes: the mods stay installed.")
                            .setPositiveButton("Delete", (d2, w2) -> { library.deleteProfile(x); refresh(); })
                            .setNegativeButton("Cancel", null)
                            .show());
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Get mods > Setups: each ready-made setup as a card. */
    private void fillSetups(LinearLayout list) {
        TextView intro = text("Mod lists put together and tested on our device. Using one makes a new profile with its mods "
                + "in the right order and downloads what's missing; your other profiles stay as they are.", 14, DIM);
        intro.setPadding(0, 0, 0, dp(6));
        list.addView(intro);
        // FF8's list starts empty: setups are added to it (no app update needed) once tested on our device
        if (setups.list.isEmpty()) list.addView(text("No ready-made setups yet. They arrive with the mod catalogs once they're tested; press Refresh to check.", 16, DIM));
        for (Setups.Setup st : setups.list) {
            View d = new View(this);
            d.setBackgroundColor(0x30FFFFFF);
            list.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            LinearLayout card = column();
            card.setPadding(0, dp(8), 0, dp(8));
            TextView t = text(st.name, 18, TEXT);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(t);
            card.addView(text(st.summary, 14, TEXT));
            StringBuilder mods = new StringBuilder();
            long kb = 0;
            int toGet = 0, listed = 0;
            for (Setups.Item it : st.mods) {
                ModCatalog.Mod cm = catalog.byId(it.catalogId);
                if (cm == null) continue;      // not in this player's catalogs
                listed++;
                boolean have = catalogFile(it.catalogId) != null;
                if (!have) { kb += cm.sizeKb; toGet++; }
                mods.append(mods.length() > 0 ? "\n" : "").append(have ? "✓  " : "•  ").append(cm.name)
                        .append(have || cm.sizeKb <= 0 ? "" : "   " + cm.sizeText());
            }
            if (mods.length() > 0) {
                TextView ml = text(mods.toString(), 13, DIM);
                ml.setPadding(dp(8), dp(4), 0, dp(4));
                card.addView(ml);
            }
            String line = st.mods.isEmpty() ? "Every mod off"
                    : listed == 0 ? "Not in your mod catalogs"
                    : toGet == 0 ? "Everything is installed already"
                    : "To download: " + ModDownloader.human(kb * 1024) + " (" + toGet + " of " + listed + (listed == 1 ? " mod)" : " mods)");
            if (!st.tested.isEmpty()) line += "   ·   " + st.tested;
            card.addView(text(line, 13, ACCENT));
            ViewGroup b = buttonRow();
            Button use = small("Use this setup", v -> useSetupDialog(st));
            use.setTag("focus:setup:" + st.id);
            b.addView(use);
            card.addView(b);
            list.addView(card);
        }
    }

    private void useSetupDialog(Setups.Setup st) {
        java.util.List<ModCatalog.Mod> missing = new java.util.ArrayList<>();
        long kb = 0;
        for (Setups.Item it : st.mods) {
            ModCatalog.Mod cm = catalog.byId(it.catalogId);
            if (cm != null && catalogFile(it.catalogId) == null) { missing.add(cm); kb += cm.sizeKb; }
        }
        String name = st.name;
        for (int k = 2; profileNameTaken(name); k++) name = st.name + " " + k;
        final String profile = name;
        String msg = st.description + "\n\n"
                + (st.mods.isEmpty() ? "" : missing.isEmpty() ? "Everything it needs is installed already.\n\n"
                : "It downloads " + missing.size() + (missing.size() == 1 ? " mod" : " mods") + " (" + ModDownloader.human(kb * 1024)
                  + "). Each one switches on in its place when it finishes; you can play meanwhile.\n\n")
                + "It becomes a new profile, “" + profile + "”. Your other profiles stay as they are; switch back on the Mods page.";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(st.name)
                .setMessage(msg)
                .setPositiveButton("Use it", (d, w) -> useSetup(st, profile, missing))
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** TestControl's profile hooks (adb; FF7Recomp 2.0's profiles, checked on the device without
     *  tapping): --es test_profile NAME switches to it (a new name starts with every mod off), as
     *  Switch… does; --es test_setup ID uses that ready-made setup, as its Use it does. In the
     *  launcher, not the receiver: a setup queues downloads, and the page must show the switch. */
    private void testProfiles(Intent i, int tries) {
        if (i == null || !MODS) return;
        String prof = i.getStringExtra(TestControl.EXTRA_PROFILE), setup = i.getStringExtra(TestControl.EXTRA_SETUP);
        if (prof == null && setup == null) return;
        if (busy) {
            if (tries < 40) ticker.postDelayed(() -> testProfiles(i, tries + 1), 250);
            return;
        }
        i.removeExtra(TestControl.EXTRA_PROFILE);
        i.removeExtra(TestControl.EXTRA_SETUP);
        if (prof != null && !prof.trim().isEmpty()) {
            switchTo(prof.trim());
            android.util.Log.i("FF7Recomp", "test: profile " + library.activeProfile());
        }
        if (setup == null) return;
        Setups.Setup st = null;
        for (Setups.Setup x : setups.list) if (x.id.equalsIgnoreCase(setup)) st = x;
        if (st == null) { android.util.Log.w("FF7Recomp", "test: no ready-made setup " + setup); toastDialog("No ready-made setup called " + setup); return; }
        java.util.List<ModCatalog.Mod> missing = new java.util.ArrayList<>();
        for (Setups.Item it : st.mods) {
            ModCatalog.Mod cm = catalog.byId(it.catalogId);
            if (cm != null && catalogFile(it.catalogId) == null) missing.add(cm);
        }
        String name = st.name;
        for (int k = 2; profileNameTaken(name); k++) name = st.name + " " + k;
        useSetup(st, name, missing);
        android.util.Log.i("FF7Recomp", "test: setup " + st.id + " as profile " + name + ", " + missing.size() + " to download");
    }

    private boolean profileNameTaken(String n) {
        String file = library.profileFile(n).getName();
        for (String x : library.profileNames())
            if (x.equalsIgnoreCase(n) || library.profileFile(x).getName().equalsIgnoreCase(file)) return true;
        return false;
    }

    private void useSetup(Setups.Setup st, String profile, java.util.List<ModCatalog.Mod> missing) {
        java.util.List<ModLibrary.Entry> es = new java.util.ArrayList<>();
        for (Setups.Item it : st.mods) {
            ModCatalog.Mod cm = catalog.byId(it.catalogId);
            if (cm == null) continue;
            ModLibrary.Entry e = new ModLibrary.Entry();
            String f = catalogFile(it.catalogId);
            if (f != null) {
                e.path = f;
                // the mod's own option choices, then the setup's
                for (ModLibrary.Mod m : library.mods) if (m.file.equalsIgnoreCase(f)) e.chosen.putAll(m.chosen);
            } else {
                e.id = it.catalogId;
                e.name = cm.name;
            }
            e.enabled = true;
            e.chosen.putAll(it.options);
            es.add(e);
        }
        try { library.useSetup(profile, es, this::catalogFile); }
        catch (Exception e) { toastDialog("Could not use the setup: " + e.getMessage()); return; }
        if (!missing.isEmpty()) enqueueSetup(missing);
        if (st.id.startsWith("community:")) { String cid = st.id.substring(10); new Thread(() -> community.used(cid)).start(); }
        ensureConflicts();
        show("mods");
        android.widget.Toast.makeText(this, "Profile: " + profile, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** A setup's downloads, with what they require; no conflict question: the setup was tested
     *  as a whole. */
    private void enqueueSetup(java.util.List<ModCatalog.Mod> wanted) {
        java.util.List<ModCatalog.Mod> order = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : wanted) addWithRequirements(m, order, 0);
        java.util.List<ModCatalog.Mod> todo = new java.util.ArrayList<>();
        for (ModCatalog.Mod m : order) if (catalog.installedOf(m) == null && queue.pending(m) == null) todo.add(m);
        if (!todo.isEmpty()) enqueue(todo);
    }

    // ------------------------------------------------------------------ community setups (FF7Recomp 2.0)
    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    private boolean communityLoading;

    private void loadCommunity() {
        if (communityLoading) return;
        communityLoading = true;
        community.serverUrl = setups.communityUrl;
        final boolean newest = communityNewest;
        new Thread(() -> {
            community.load(newest);
            runOnUiThread(() -> {
                communityLoading = false;
                if ("catalog".equals(page) && catCommunity) refresh();
            });
        }).start();
    }

    /** Get mods > Community: what players shared, most used and liked first; this phone's own. */
    private void fillCommunity(LinearLayout list) {
        community.serverUrl = setups.communityUrl;
        TextView intro = text("Setups other players shared. Each was checked before it was published, and they use mods from "
                + "Junction VIII's catalog only. Share your own from the Mods page (Share…).", 14, DIM);
        intro.setPadding(0, 0, 0, dp(6));
        list.addView(intro);
        if (!community.available()) {
            list.addView(text("Community setups open soon.", 16, DIM));
            return;
        }
        ViewGroup sort = buttonRow();
        Button pop = small(communityNewest ? "Popular" : "● Popular", v -> { communityNewest = false; community.loaded = false; refresh(); });
        Button nw = small(communityNewest ? "● New" : "New", v -> { communityNewest = true; community.loaded = false; refresh(); });
        sort.addView(compact(pop));
        sort.addView(compact(nw));
        sort.addView(compact(small("⟳", v -> { community.loaded = false; refresh(); })));
        list.addView(sort);
        if (!community.loaded) {
            list.addView(text("Loading…", 16, DIM));
            loadCommunity();
            return;
        }
        if (community.error != null) {
            list.addView(text("Couldn't load the community setups: " + community.error, 14, 0xFFFFC060));
            return;
        }
        if (!community.mine.isEmpty()) {
            TextView h = text("Shared from this device", 15, ACCENT);
            h.setPadding(0, dp(8), 0, dp(2));
            list.addView(h);
            for (Community.Shared s : community.mine) {
                String st = "approved".equals(s.status) ? "Published  ·  used by " + s.uses + "  ·  👍 " + s.votes
                        : "pending".equals(s.status) ? "Waiting for review" : "Not published";
                LinearLayout info = column();
                info.addView(text(s.name, 15, TEXT));
                info.addView(text(st, 13, DIM));
                ViewGroup bs = buttonRow();
                bs.addView(small("Withdraw", v -> ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("Withdraw “" + s.name + "”? It is deleted from the server, with its uses and votes.")
                        .setPositiveButton("Withdraw", (d, w) -> new Thread(() -> {
                            String err = community.withdraw(s);
                            runOnUiThread(() -> { if (err != null) toastDialog("Not withdrawn: " + err); community.loaded = false; refresh(); });
                        }).start())
                        .setNegativeButton("Cancel", null).show())));
                list.addView(details(info, bs));
            }
        }
        if (community.list.isEmpty()) list.addView(text("Nothing published yet. Be the first: Mods > Share….", 16, DIM));
        for (Community.Shared s : community.list) {
            View d = new View(this);
            d.setBackgroundColor(0x30FFFFFF);
            list.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
            LinearLayout card = column();
            card.setPadding(0, dp(8), 0, dp(8));
            TextView t = text(s.name, 18, TEXT);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(t);
            if (!s.description.isEmpty()) card.addView(text(s.description, 14, TEXT));
            StringBuilder mods = new StringBuilder();
            long kb = 0;
            int toGet = 0, listed = 0;
            for (Setups.Item it : s.mods) {
                ModCatalog.Mod cm = catalog.byId(it.catalogId);
                if (cm == null) continue;
                listed++;
                boolean have = catalogFile(it.catalogId) != null;
                if (!have) { kb += cm.sizeKb; toGet++; }
                mods.append(mods.length() > 0 ? "\n" : "").append(have ? "✓  " : "•  ").append(cm.name);
            }
            if (mods.length() > 0) {
                TextView ml = text(mods.toString(), 13, DIM);
                ml.setPadding(dp(8), dp(4), 0, dp(4));
                card.addView(ml);
            }
            card.addView(text("Used by " + s.uses + "  ·  👍 " + s.votes + "   ·   "
                    + (toGet == 0 ? "everything installed" : "to download: " + ModDownloader.human(kb * 1024)), 13, ACCENT));
            ViewGroup b = buttonRow();
            b.addView(small("Use this setup", v -> useSetupDialog(s.asSetup())));
            b.addView(small(s.voted ? "👍 Liked" : "👍 Like", v -> new Thread(() -> {
                String err = community.vote(s, !s.voted);
                runOnUiThread(() -> { if (err != null) toastDialog("Not counted: " + err); refresh(); });
            }).start()));
            card.addView(b);
            list.addView(card);
        }
    }

    /** Mods page > Share…: this profile's catalog mods, in order with their options, to the
     *  community server (published after review). */
    private void shareProfileDialog() {
        community.serverUrl = setups.communityUrl;
        if (!community.available()) { toastDialog("Community setups open soon: sharing works once the server is up."); return; }
        java.util.List<java.util.Map.Entry<String, java.util.Map<String, Integer>>> mods = new java.util.ArrayList<>();
        java.util.List<String> left = new java.util.ArrayList<>();
        for (ModLibrary.Mod m : library.mods) {
            if (!m.enabled || m.error != null) continue;
            ModCatalog.Installed in = catalog.installedByFile(m.file);
            if (in == null || catalog.byId(in.id) == null) { left.add(m.title()); continue; }
            mods.add(new java.util.AbstractMap.SimpleEntry<>(in.id, new java.util.LinkedHashMap<>(m.chosen)));
        }
        if (mods.isEmpty()) {
            toastDialog("This profile has no catalog mods switched on. Only mods from Junction VIII's catalog can be shared.");
            return;
        }
        LinearLayout f = column();
        EditText name = nameBox(library.activeProfile(), f);
        EditText about = new EditText(this);
        about.setHint("What it's for (optional)");
        about.setMinLines(2);
        about.setMaxLines(4);
        f.addView(about);
        String msg = "Shares this profile's " + mods.size() + (mods.size() == 1 ? " mod" : " mods") + " in their order, with their options. "
                + "A person checks it before it is published under Get mods > Community.\n\n"
                + "FF8Recomp sends the mod list, the name and description, and a random ID made for this app; nothing else."
                + (left.isEmpty() ? "" : "\n\nLeft out (not from a catalog): " + android.text.TextUtils.join(", ", left));
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Share “" + library.activeProfile() + "”")
                .setMessage(msg)
                .setView(f)
                .setPositiveButton("Share", (d, w) -> {
                    String n = name.getText().toString().trim(), a = about.getText().toString().trim();
                    background(() -> {
                        progress("Sharing");
                        String err = community.share(n, a, mods, appVersion());
                        community.loaded = false;
                        return err != null ? "Not shared: " + err
                                : "Sent for review. Once it's published it appears under Get mods > Community, where you can follow it.";
                    });
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void saveProfile() {
        try { library.save(); } catch (Exception e) { toastDialog("Could not save the mod list: " + e); }
    }

    /** Nothing is using the files now (a build, a download, the game), else says so and returns false. */
    private boolean canMoveStorage() {
        if (busy) return false;
        if (GameBuild.running) { toastDialog("Not moved: the game is being built. Wait for the build to finish."); return false; }
        if (JobService.running != null || JobService.pending(this) != null) { toastDialog("Not moved: finish or cancel the download or import on the Game files page first."); return false; }
        if (sQueue != null && sQueue.pendingCount() > 0) { toastDialog("Not moved: mods are downloading. Wait for them, or cancel them, first."); return false; }
        if (TestControl.gamePid(this) > 0) { toastDialog("Not moved: close the game first."); return false; }
        return true;
    }

    /** Every per-process object points at the old folder: start the launcher afresh. */
    private void restartLauncher() {
        startActivity(Intent.makeRestartActivityTask(new android.content.ComponentName(this, LauncherActivity.class)));
        Runtime.getRuntime().exit(0);
    }

    /** Settings > Storage: move everything to internal storage, the SD card or a custom folder, then restart the launcher. */
    private void moveStorage(int place, File custom) {
        if (!canMoveStorage()) return;
        long size = Storage.size(install.files);
        String where = place == Storage.CUSTOM ? custom.getAbsolutePath() : place == Storage.SD ? "the SD card" : "internal storage";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Move your game files, mods, saves and save states (" + ModDownloader.human(size) + ") to "
                        + where + "? The launcher restarts when it is done.")
                .setPositiveButton("Move", (d, w) -> background(() -> {
                    Storage.move(this, place, custom, this::progress);
                    runOnUiThread(this::restartLauncher);
                    return null;
                }))
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Settings > Storage > Mods folder (FF7Recomp #120): All files access first, then the folder. */
    private void modsFolder() {
        if (!canMoveStorage()) return;
        accessFor = PICK_MODS_FOLDER;
        if (Storage.allFilesAccess(this)) { pick(PICK_MODS_FOLDER); return; }
        askAllFilesAccess("To keep your mods in a folder you choose");
    }

    /** The folder picked for Settings > Storage > Mods folder. */
    private void pickedModsFolder(Uri tree) {
        File to = Storage.treeToPath(tree);
        String why = Storage.modsRefusal(this, to);
        if (why != null) { toastDialog("Not moved. " + why); return; }
        moveMods(to);
    }

    /** Move the mods to `to` (null: back with the game files), then restart the launcher. */
    private void moveMods(File to) {
        if (!canMoveStorage()) return;
        File from = Storage.modsRoot(this);
        long size = 0;
        for (String k : Storage.MOD_DIRS) size += Storage.size(new File(from, k));
        String where = to != null ? to.getAbsolutePath() : "the game files' folder (" + install.files.getAbsolutePath() + ")";
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("Move your mods, mod lists and mod downloads (" + ModDownloader.human(size) + ") to " + where
                        + "? The launcher restarts when it is done.")
                .setPositiveButton("Move", (d, w) -> background(() -> {
                    Storage.moveMods(this, to, this::progress);
                    runOnUiThread(this::restartLauncher);
                    return null;
                }))
                .setNegativeButton("Cancel", null)
                .show());
    }

    /** Settings > Storage > Custom folder (GitHub #61): All files access first, then the folder. */
    private void customStorage() {
        if (!canMoveStorage()) return;
        accessFor = PICK_STORAGE;
        if (Storage.allFilesAccess(this)) { pick(PICK_STORAGE); return; }
        askAllFilesAccess("To keep your files in a folder you choose");
    }

    private void askAllFilesAccess(String why) {
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(why + ", FF8Recomp needs Android's \"All files access\" "
                        + "(apps can only use their own Android/data folder without it). Turn it on for FF8Recomp on the "
                        + "next screen, then go back and pick the folder.")
                .setPositiveButton("Continue", (d, w) -> {
                    wantStorageFolder = true;
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        try {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        }
                    } else {
                        requestPermissions(new String[] { android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                android.Manifest.permission.READ_EXTERNAL_STORAGE }, 10);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 10 && wantStorageFolder) storageAccessBack();
    }

    /** The folder picked for Settings > Storage > Custom folder. */
    private void pickedStorageFolder(Uri tree) {
        File to = Storage.treeToPath(tree);
        String why = Storage.customRefusal(this, to);
        if (why != null) { toastDialog("Not moved. " + why); return; }
        if (to.isDirectory() && !Storage.emptyEnough(to)) {
            if (!Storage.looksLikeOurs(to)) {
                toastDialog("Not moved: " + to.getAbsolutePath() + " already has other files in it. Pick an empty folder, "
                        + "or create a new one in the folder picker.");
                return;
            }
            ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setMessage(to.getAbsolutePath() + " already has FF8Recomp's files in it (a backup, or a synced copy). "
                            + "Use the files there? Your current files stay where they are ("
                            + install.files.getAbsolutePath() + "); delete them yourself once you no longer need them. "
                            + "The launcher restarts.")
                    .setPositiveButton("Use them", (d, w) -> {
                        try { Storage.useCustom(this, to); restartLauncher(); }
                        catch (java.io.IOException e) { toastDialog("Not changed: " + e.getMessage()); }
                    })
                    .setNegativeButton("Cancel", null)
                    .show());
            return;
        }
        moveStorage(Storage.CUSTOM, to);
    }

    // ------------------------------------------------------------- Sound, Game options
    /** Settings > Sound and Game options: FFNx.toml keys (FfnxOptions; FF9Recomp's Memoria page). */
    private void ffnxSections(LinearLayout col) {
        java.util.Map<String, String> last = lastToml();
        col.addView(heading("Sound"));
        col.addView(text("The game's own volumes, under the device's volume. Default: as the game" + (MODS ? " or a mod" : "") + " sets it.", 14, DIM));
        for (FfnxOptions.Opt o : FfnxOptions.SOUND) ffnxRow(col, o, last);
        col.addView(space(16));
        col.addView(heading("Game options"));
        col.addView(text(MODS ? "FFNx settings (its FFNx.toml, written before each start). A mod may set these too; what you "
                + "change here wins. A ticked box shows how the game last started."
                : "FFNx settings (its FFNx.toml, written before each start). A ticked box shows how the game last started.", 14, DIM));
        for (FfnxOptions.Opt o : FfnxOptions.GAME) ffnxRow(col, o, last);
        col.addView(small("Put Sound and Game options back to the defaults", v -> {
            SharedPreferences.Editor e = prefs.edit();
            for (FfnxOptions.Opt o : FfnxOptions.all()) e.remove(FfnxOptions.PREFIX + o.key);
            e.apply();
            refresh();
        }));
        col.addView(space(16));
    }

    private void ffnxRow(LinearLayout col, FfnxOptions.Opt o, java.util.Map<String, String> last) {
        final String key = FfnxOptions.PREFIX + o.key;
        if (o.isSwitch()) {
            CheckBox cb = new CheckBox(this);
            cb.setText(o.label + (o.help == null ? "" : "\n" + o.help));
            cb.setTextColor(TEXT);
            cb.setTextSize(16);
            String v = prefs.getString(key, null);
            if (v == null) v = last.get(o.key);
            cb.setChecked(v == null ? o.defOn : v.equals("true"));
            cb.setOnCheckedChangeListener((b, on) -> prefs.edit().putString(key, on ? "true" : "false").apply());
            col.addView(cb);
            return;
        }
        // a volume: - and + step it, the middle button puts it back to Default
        final int[] at = { FfnxOptions.index(o, prefs.getString(key, null)) };
        ViewGroup r = buttonRow();
        final Button mid = small(o.label + ": " + o.names[at[0]], null);
        Runnable store = () -> {
            if (at[0] == 0) prefs.edit().remove(key).apply(); else prefs.edit().putString(key, o.values[at[0]]).apply();
            mid.setText(o.label + ": " + o.names[at[0]]);
        };
        r.addView(compact(small("−", v -> { at[0] = Math.min(o.values.length - 1, Math.max(at[0], 1) + 1); store.run(); })));
        mid.setOnClickListener(v -> { at[0] = 0; store.run(); });
        r.addView(mid);
        r.addView(compact(small("+", v -> { at[0] = Math.max(1, at[0] - 1); store.run(); })));
        if (o.help != null) r.addView(text(o.help, 13, DIM));
        col.addView(r);
    }

    /** FFNx.toml as the game last started with it: key -> value (quotes off). */
    private java.util.Map<String, String> lastToml() {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        File f = new File(install.game, "FFNx.toml");
        if (!f.isFile()) return m;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("^([A-Za-z0-9_]+)\\s*=\\s*(.*?)\\s*$");
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            for (String line; (line = r.readLine()) != null; ) {
                java.util.regex.Matcher mm = p.matcher(line);
                if (mm.matches()) m.put(mm.group(1), mm.group(2).replace("\"", ""));
            }
        } catch (java.io.IOException ignored) {}
        return m;
    }

    // ------------------------------------------------------------------- plumbing
    private interface Job { String run() throws Exception; }

    private boolean warmingMods;

    /** Read the mods refresh() could not, off the UI thread, then refresh again. */
    private void warmMods() {
        if (warmingMods) return;
        warmingMods = true;
        new Thread(() -> {
            long t0 = android.os.SystemClock.uptimeMillis();
            try { library.warm(); } catch (Throwable t) { android.util.Log.w("FF7Recomp", "mod info: " + t); }
            android.util.Log.i("FF7Recomp", "mod info read in the background: " + (android.os.SystemClock.uptimeMillis() - t0) + " ms");
            runOnUiThread(() -> {
                warmingMods = false;
                if (!isFinishing() && !isDestroyed()) refresh();
            });
        }, "mod-info").start();
    }

    private void background(Job job) {
        busy = true;
        playButton.setEnabled(false);
        new Thread(() -> {
            String msg;
            try { msg = job.run(); } catch (Exception e) { msg = "Failed: " + e.getMessage(); }
            final String m = msg;
            runOnUiThread(() -> {
                busy = false;
                refresh();
                if (m != null) toastDialog(m);
            });
        }).start();
    }

    private void progress(String what) {
        runOnUiThread(() -> status.setText(what + "…"));
    }

    /** Quit (GitHub #42): the launcher closes; a game still running is closed too, if you say so. */
    private void quitApp() {
        int pid = TestControl.gamePid(this);
        if (pid <= 0) { finishAndRemoveTask(); return; }
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("The game is still running. Close it too? Anything since your last save is lost.")
                .setPositiveButton("Close both", (d, w) -> {
                    android.os.Process.killProcess(pid);
                    finishAndRemoveTask();
                })
                .setNegativeButton("Cancel", null).show());
    }

    private void toastDialog(String msg) {
        if (msg.startsWith("Failed") || msg.startsWith("Not ")) sound(Sfx.ERROR);
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage(msg).setPositiveButton("OK", null).show());
    }

    /** The pad: A confirms, B goes back, Start plays (D-pad focus navigation is Android's). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (isNav(code)) lastNavKey = System.currentTimeMillis();
            else if ((code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BACK) && e.getRepeatCount() == 0) sound(Sfx.CANCEL);
        }
        if (code == KeyEvent.KEYCODE_BUTTON_A)
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER, e.getRepeatCount()));
        if (code == KeyEvent.KEYCODE_BUTTON_B)
            return super.dispatchKeyEvent(new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(), KeyEvent.KEYCODE_BACK, e.getRepeatCount()));
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && e.getAction() == KeyEvent.ACTION_DOWN && getCurrentFocus() != null
                && isInside(getCurrentFocus(), mainMenu)) {             // from the menu into the page: its first row
            View f = firstFocusable(content);
            boolean ok = f != null && f.requestFocus();
            if (ok) { lastNavKey = System.currentTimeMillis(); return true; }
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {   // the page's tabs
            if (e.getAction() == KeyEvent.ACTION_UP) switchTab(code == KeyEvent.KEYCODE_BUTTON_R1 ? 1 : -1);
            return true;
        }
        if (code == KeyEvent.KEYCODE_BUTTON_START) {
            if (e.getAction() == KeyEvent.ACTION_UP) play();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private static boolean isInside(View v, View group) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) if (p == group) return true;
        return false;
    }

    /** The first view a controller can stop on in g, top to bottom. */
    private static View firstFocusable(View g) {
        if (g.getVisibility() != View.VISIBLE) return null;
        if (g.isFocusable() && g.isEnabled() && !(g instanceof ScrollView)) return g;
        if (g instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) g).getChildCount(); i++) {
            View f = firstFocusable(((ViewGroup) g).getChildAt(i));
            if (f != null) return f;
        }
        return null;
    }

    private static boolean isNav(int code) {
        return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_TAB;
    }

    private void hideSystemBars() {
        Compat.hideSystemBars(getWindow());
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        shadow(t);
        return t;
    }

    /** FF7's menu text: a hard drop shadow down and to the right. */
    private void shadow(TextView t) {
        float d = getResources().getDisplayMetrics().density;
        t.setShadowLayer(1.2f * d, 1.4f * d, 1.4f * d, 0xE0000000);
    }

    /** A window: diagonal blue gradient, light outer border, darker inner line. */
    private android.graphics.drawable.Drawable window(int top, int bottom, int cornerDp) {
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] { top, bottom });
        fill.setCornerRadius(dp(cornerDp));
        fill.setStroke(dp(2), 0xFFBDBDBD);
        GradientDrawable inner = new GradientDrawable();
        inner.setColor(0);
        inner.setCornerRadius(Math.max(0, dp(cornerDp) - dp(2)));
        inner.setStroke(Math.max(1, dp(1)), 0xFF1A1A1A);
        android.graphics.drawable.LayerDrawable l = new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[] { fill, inner });
        l.setLayerInset(1, dp(2), dp(2), dp(2), dp(2));
        return l;
    }

    /** A command in the menu window: plain text, the glove cursor points at it. which: the page
     *  it shows, or null for Play. */
    // ---- a home-screen shortcut per mod profile: it switches to that profile and plays (FF7Recomp #119) ----
    private static final String EXTRA_PROFILE = "play_profile";
    private String shortcutProfile;

    private void shortcutDialog(String profile) {
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            toastDialog("Your home screen app doesn't take shortcuts from apps.");
            return;
        }
        shortcutProfile = profile;
        ff(new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Home shortcut for “" + profile + "”")
                .setMessage("A shortcut on your home screen that switches to this profile and starts the game, "
                        + "without the launcher. Its icon:")
                .setPositiveButton("FF8Recomp's icon", (d, w) -> pinShortcut(profile, null))
                .setNeutralButton("Pick an image…", (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
                    try { startActivityForResult(i, PICK_SHORTCUT_ICON); }
                    catch (Exception e) { toastDialog("No app here can pick an image."); }
                })
                .setNegativeButton("Cancel", null)
                .show());
    }

    private void pinShortcut(String profile, android.net.Uri image) {
        if (profile == null) return;
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null) return;
        android.graphics.drawable.Icon icon = android.graphics.drawable.Icon.createWithResource(this, getApplicationInfo().icon);
        if (image != null) {
            try (java.io.InputStream in = getContentResolver().openInputStream(image)) {
                android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeStream(in);
                if (b == null) throw new java.io.IOException("not an image");
                int side = Math.min(b.getWidth(), b.getHeight());     // the middle square, 256 px
                android.graphics.Bitmap sq = android.graphics.Bitmap.createBitmap(b, (b.getWidth() - side) / 2, (b.getHeight() - side) / 2, side, side);
                icon = android.graphics.drawable.Icon.createWithBitmap(android.graphics.Bitmap.createScaledBitmap(sq, 256, 256, true));
            } catch (Exception e) {
                toastDialog("Could not use that image: " + e.getMessage());
                return;
            }
        }
        Intent open = new Intent(this, LauncherActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .putExtra(EXTRA_PROFILE, profile)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "profile:" + profile.toLowerCase(java.util.Locale.ROOT))
                .setShortLabel(profile.length() > 25 ? profile.substring(0, 25) : profile)
                .setLongLabel("FF8: " + profile)
                .setIcon(icon)
                .setIntent(open)
                .build();
        try {
            if (!sm.requestPinShortcut(info, null)) toastDialog("Your home screen app refused the shortcut.");
        } catch (Exception e) {
            toastDialog("Could not add the shortcut: " + e.getMessage());
        }
    }

    /** Opened from a profile shortcut: switch to the profile and press Play once ready. */
    private void openProfileShortcut(Intent i) {
        if (i == null) return;
        String name = i.getStringExtra(EXTRA_PROFILE);
        if (name == null) return;
        i.removeExtra(EXTRA_PROFILE);
        sQuickLaunched = true;   // not again by Quick Launch
        String found = null;
        for (String n : library.profileNames()) if (n.equalsIgnoreCase(name)) found = n;
        if (found == null) { toastDialog("There is no profile called “" + name + "” any more. Delete the shortcut, or make a new one."); return; }
        if (!found.equalsIgnoreCase(library.activeProfile())) switchTo(found);
        playWhenReady(0);
    }

    private void playWhenReady(int tries) {
        if (TestControl.gamePid(this) > 0) return;          // already playing
        if (busy || !install.hasGame() || !ready()) {
            if (tries < 40) ticker.postDelayed(() -> playWhenReady(tries + 1), 250);
            return;
        }
        play();
    }

    /** Settings > Display > Launcher rotation: landscape only, or with the device (and Android's
     *  own rotation lock). */
    private void applyLauncherRotation() {
        setRequestedOrientation(prefs.getBoolean("launcher_rotate", false)
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        arrangeLauncher(c.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT);
    }

    /** Landscape: the menu column on the left of the page. Portrait: the menu as a row across the
     *  top (scrolling sideways), the page below it. */
    private void arrangeLauncher(boolean portrait) {
        if (launcherRoot == null) return;
        if (portrait == launcherPortrait && launcherRoot.getChildCount() > 0) return;
        launcherPortrait = portrait;
        launcherRoot.removeAllViews();
        if (launcherSide.getParent() != null) ((ViewGroup) launcherSide.getParent()).removeView(launcherSide);
        for (LinearLayout r : new LinearLayout[] { mainMenu, settingsSide, settingsToc }) {
            r.setOrientation(portrait ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            for (int i = 0; i < r.getChildCount(); i++) {
                View v = r.getChildAt(i);
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp == null) continue;
                lp.width = portrait ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT;
                v.setLayoutParams(lp);
            }
        }
        int menuW = portrait ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(smallScreen ? 152 : 200);
        for (LinearLayout r : new LinearLayout[] { mainMenu, settingsSide }) {
            ViewGroup.LayoutParams lp = r.getLayoutParams();
            if (lp != null) { lp.width = menuW; r.setLayoutParams(lp); }
        }
        launcherSide.setPadding(0, 0, portrait ? 0 : (smallScreen ? dp(8) : dp(14)), portrait ? (smallScreen ? dp(6) : dp(10)) : 0);
        launcherRoot.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (portrait) {
            if (sideScrollH == null) {
                sideScrollH = new android.widget.HorizontalScrollView(this);
                sideScrollH.setHorizontalScrollBarEnabled(false);
            }
            sideScrollH.addView(launcherSide);
            launcherRoot.addView(sideScrollH, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            launcherRoot.addView(launcherRight, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        } else {
            sideScroll.addView(launcherSide);
            launcherRoot.addView(sideScroll, new LinearLayout.LayoutParams(dp(smallScreen ? 160 : 214), ViewGroup.LayoutParams.MATCH_PARENT));
            launcherRoot.addView(launcherRight, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
    }

    private Button menuItem(String label, String which) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(smallScreen ? 13 : 16);
        b.setSingleLine(true);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][] { { -android.R.attr.state_enabled }, {} }, new int[] { 0xFF8E8E8E, TEXT }));
        shadow(b);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setBackground(null);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(new HandCursor(getResources().getDisplayMetrics().density), null, null, null);
        b.setCompoundDrawablePadding(dp(6));
        b.setStateListAnimator(null);
        b.setFocusable(true);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setOnClickListener(v -> { if (which == null) play(); else show(which); });
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                dp(which == null ? (smallScreen ? 34 : 42) : (smallScreen ? 28 : 34))));
        if (which != null) nav.put(which, b);
        if ("home".equals(which)) {
            b.setOnClickListener(v -> play());
            b.setOnFocusChangeListener((v, has) -> { if (has && !page.equals("home") && System.currentTimeMillis() - lastNavKey < 600) show("home"); });
        }
        return b;
    }

    /** Checkboxes, radio buttons and text fields inside v, in the window colours. */
    private void theme(View v) {
        if (v.isClickable() || v instanceof Button) {
            v.setSoundEffectsEnabled(false);
            v.setAccessibilityDelegate(clickSound);
        }
        if (v instanceof android.widget.AbsListView)     // dialog lists make their rows later
            ((ViewGroup) v).setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override public void onChildViewAdded(View parent, View child) { theme(child); }
                @Override public void onChildViewRemoved(View parent, View child) { }
            });
        if (v instanceof CheckBox || v instanceof RadioButton) {
            android.widget.CompoundButton c = (android.widget.CompoundButton) v;
            c.setButtonTintList(new android.content.res.ColorStateList(
                    new int[][] { { android.R.attr.state_checked }, {} }, new int[] { ACCENT, 0xFFBDBDBD }));
            c.setTextColor(TEXT);
            shadow(c);
            // a clear mark on the one the controller is on (a faint ripple was all there was:
            // mod options could not be told apart with a D-pad, GitHub #47)
            GradientDrawable hot = new GradientDrawable();
            hot.setColor(0x40FFFFFF);
            hot.setStroke(Math.max(1, dp(1)), 0xFFBDBDBD);
            hot.setCornerRadius(dp(6));
            android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
            sl.addState(new int[] { android.R.attr.state_focused }, hot);
            sl.addState(new int[] {}, new android.graphics.drawable.ColorDrawable(0));
            c.setBackground(sl);
            if (c.getPaddingRight() < dp(8)) c.setPadding(c.getPaddingLeft(), c.getPaddingTop(), dp(8), c.getPaddingBottom());
        } else if (v instanceof EditText) {
            EditText e = (EditText) v;
            e.setTextColor(TEXT);
            e.setHintTextColor(DIM);
            e.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFBDBDBD));
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) theme(g.getChildAt(i));
        }
    }

    /** A dialog in a window like the rest of the launcher. */
    private AlertDialog ff(AlertDialog d) {
        if (d.getWindow() != null) {
            android.graphics.drawable.InsetDrawable bg = new android.graphics.drawable.InsetDrawable(window(WIN_TOP, WIN_BOTTOM, 10), dp(16));
            d.getWindow().setBackgroundDrawable(bg);
            theme(d.getWindow().getDecorView());
            cursorOnFocus(d.getWindow().getDecorView());
            if (testW > 0) {   // TestControl SCREEN: the dialog within that screen too
                d.getWindow().setGravity(Gravity.TOP | Gravity.START);
                d.getWindow().setLayout(Math.max(testW, testH), Math.min(testW, testH));
            }
        }
        d.setOnKeyListener((di, code, e) -> {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B) sound(Sfx.CANCEL);
                else if (isNav(code)) lastNavKey = System.currentTimeMillis();
            }
            return false;
        });
        for (int which : new int[] { AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL }) {
            Button b = d.getButton(which);
            if (b != null) { b.setTextColor(ACCENT); shadow(b); }
        }
        return d;
    }

    private TextView heading(String s) {
        TextView t = text(s, smallScreen ? 18 : 22, TEXT);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(8));
        if (tocHeadings != null) tocHeadings.add(t);
        return t;
    }

    /** Fills the Settings table of contents from the headings the page was built with. */
    private void buildSettingsToc(ScrollView sv) {
        settingsToc.removeAllViews();
        tocEntries.clear();
        tocCurrent = -1;
        final java.util.List<TextView> heads = tocHeadings == null ? new java.util.ArrayList<>() : tocHeadings;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (final TextView h : heads) {
            String name = h.getText().toString();
            if (!seen.add(name)) continue;   // a heading used twice ("Controller") is listed once
            Button b = new Button(this);
            b.setText(name);
            b.setAllCaps(false);
            b.setTextSize(smallScreen ? 13 : 15);
            b.setSingleLine(true);
            b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            b.setTextColor(DIM);
            shadow(b);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            b.setBackground(null);
            b.setPadding(dp(smallScreen ? 10 : 14), 0, dp(4), 0);
            b.setStateListAnimator(null);
            b.setFocusable(true);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setOnClickListener(v -> {
                int y = topIn(h, sv);
                if (y != Integer.MIN_VALUE) sv.smoothScrollTo(0, Math.max(0, y - dp(4)));
            });
            b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(smallScreen ? 26 : 32)));
            b.setTag(h);
            settingsToc.addView(b);
            tocEntries.add(b);
        }
        theme(settingsToc);
        sv.post(() -> markSettingsToc(sv, sv.getScrollY()));
    }

    /** Highlights the section whose heading was passed last (the one being read). */
    private void markSettingsToc(ScrollView sv, int scrollY) {
        int cur = 0;
        boolean atEnd = sv.getChildCount() > 0 && scrollY + sv.getHeight() >= sv.getChildAt(0).getHeight() - dp(2);
        for (int i = 0; i < tocEntries.size(); i++) {
            int y = topIn((View) tocEntries.get(i).getTag(), sv);
            if (y != Integer.MIN_VALUE && y <= scrollY + dp(24)) cur = i;
        }
        if (atEnd && scrollY > 0) cur = tocEntries.size() - 1;   // the last short section can't reach the top
        if (tocEntries.isEmpty() || cur == tocCurrent) return;
        tocCurrent = cur;
        for (int i = 0; i < tocEntries.size(); i++) {
            Button b = tocEntries.get(i);
            b.setTextColor(i == cur ? ACCENT : DIM);
            b.setTypeface(i == cur ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        // the left menu scrolls along when the list is taller than the screen
        Button c = tocEntries.get(cur);
        if (c.getHeight() > 0) c.requestRectangleOnScreen(new android.graphics.Rect(0, -dp(8), c.getWidth(), c.getHeight() + dp(8)), false);
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(smallScreen ? 15 : 17);
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][] { { -android.R.attr.state_enabled }, {} }, new int[] { 0xFF8E8E8E, Color.WHITE }));
        shadow(b);
        b.setStateListAnimator(null);
        android.graphics.drawable.StateListDrawable sl = new android.graphics.drawable.StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] { android.R.attr.state_pressed }, window(HOT_TOP, HOT_BOTTOM, 6));
        sl.addState(new int[] {}, window(BTN_TOP, BTN_BOTTOM, 6));
        b.setBackground(sl);
        b.setFocusable(true);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), dp(8), dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    /** A row's button, as small as its label. */
    private Button compact(Button b) {
        b.setTextSize(14);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        return b;
    }

    private Button small(String label, View.OnClickListener l) {
        Button b = button(label, l);
        b.setTextSize(smallScreen ? 14 : 15);
        if (smallScreen) {
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setPadding(dp(12), b.getPaddingTop(), dp(12), b.getPaddingBottom());
        }
        return b;
    }

    /** Buttons side by side, going on to the next line when they don't fit rather than being
     *  squeezed or cut off (GitHub #47). */
    private ViewGroup buttonRow() {
        return new FlowRow(this);
    }

    /** A line's details and its buttons: side by side, or on a small screen the buttons under the
     *  details, which then keep the whole width. */
    private LinearLayout details(View info, View buttons) {
        LinearLayout r = smallScreen ? column() : row();
        if (smallScreen) {
            r.addView(info, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            r.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            r.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            r.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return r;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private View space(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        return v;
    }

    /** EXP from battles: Game boosters' (FF7) or Settings > Battles' (FF8, 0x allowed, #20). */
    private int expSetting() {
        int e = prefs.getInt("exp", 1);
        return e >= 0 && e <= 10 ? e : 1;
    }

    /** A title (first line, the rest the explanation) over a row of choices, kept as the int
     *  launcher setting `key` (FF7Recomp #98). */
    private LinearLayout choiceRow(String title, String[] names, int[] values, String key, int def) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(this);
        label.setText(title);
        label.setTextColor(TEXT);
        label.setTextSize(16);
        label.setPadding(0, dp(8), 0, 0);
        box.addView(label);
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.HORIZONTAL);
        int cur = prefs.getInt(key, def);
        for (int i = 0; i < names.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(names[i]);
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            final int v = values[i];
            rb.setOnClickListener(x -> prefs.edit().putInt(key, v).apply());
            group.addView(rb);
            if (v == cur) rb.setChecked(true);
        }
        box.addView(group);
        return box;
    }

    /** A Game boosters row: 1x / 2x / 5x / 10x, kept in the launcher setting `key`. */
    private void multiplierRow(LinearLayout col, String title, String key) {
        multiplierRow(col, title, key, new int[] { 1, 2, 5, 10 });
    }

    private void multiplierRow(LinearLayout col, String title, String key, int[] choices) {
        col.addView(text(title, 16, TEXT));
        RadioGroup gg = new RadioGroup(this);
        gg.setOrientation(LinearLayout.HORIZONTAL);
        int cur = prefs.getInt(key, 1);
        for (int gm : choices) {
            RadioButton rb = new RadioButton(this);
            rb.setText(gm + "×   ");
            rb.setTextColor(TEXT);
            rb.setTextSize(16);
            rb.setId(View.generateViewId());
            final int v = gm;
            rb.setOnClickListener(x -> prefs.edit().putInt(key, v).apply());
            gg.addView(rb);
            if (gm == cur) rb.setChecked(true);
        }
        col.addView(gg);
    }

    private ScrollView scroll(View child) {
        ScrollView s = new ScrollView(this);
        s.addView(child);
        return s;
    }

}
