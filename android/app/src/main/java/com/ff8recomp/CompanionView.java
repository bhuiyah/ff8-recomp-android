package com.ff8recomp;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The AYN Thor's bottom screen while the game runs (docs/ROADMAP.md M7): where the party is,
 * play time and gil; a row of tabs (Auto, Materia, Map, Items, Key items, Extras); the party
 * (HP, MP / ATB, Limit) beside the tab's panel; and a touch command deck. Auto picks the panel
 * by itself: the enemies (what Sense would tell) in battle, the map on the world map, the items
 * elsewhere. « hides the party so the panel takes the whole width.
 *
 * State comes from the game ten times a second (src/ffnx_port/companion.cpp); the buttons send
 * a short pad press or a command that the game thread runs (save / load state, boosters).
 * Nothing from the game ships here: names and the map come from the player's own copy.
 */
public class CompanionView extends View {
    private static native String nativeState();
    /** The game's snapshot (JSON), for the top screen's booster icons (GameActivity). */
    static String snapshot() { return nativeState(); }
    private static native void nativeCommand(int cmd);

    /** The speed for labels: "1.5" or "2" (FF8 #18 sends "speedx"; otherwise the whole number). */
    static String speedText(JSONObject s) {
        String x = s.optString("speedx", "");
        return x.isEmpty() ? String.valueOf(Math.max(1, s.optInt("speed", 1))) : x;
    }
    private static native void nativeTap(int buttons);
    private static native void nativeSetArea(int top, int bottom);
    private static native void nativeBattleTap(float x, float y);
    private static native void nativeBattleBack();

    static final int CMD_SPEED = 1, CMD_SAVE = 2, CMD_LOAD = 3, CMD_BATTLES = 4, CMD_BPLUS = 5, CMD_FPS = 6, CMD_ESCAPE = 8 /* FF7Recomp #166 */, CMD_LEAVE = -1 /* handled here */;   // companion.cpp / boosters.cpp
    private static final int PAD_Y = 0x8000;   // Triangle: the game's main menu

    // FF7's menu colours
    // FF8's warm orange, the launcher's (LauncherActivity WIN_* / HOT_* / ACCENT)
    private static final int WHITE = 0xFFFFFFFF, LIGHT = 0xFFFFF7EE, LABEL = 0xFFFFD9A8, DIM = 0xFFE0B48C,
            GOLD = 0xFFFFE3A0, LOW = 0xFFFFD040, DIVIDER = 0x38FFF0E0;
    private static final int WIN_TOP = 0xFFD7731C, WIN_BOTTOM = 0xFF6E2A07, BORDER = 0xFFFBEBDD, BORDER_IN = 0xFF8A4B22;
    private static final int HOT_TOP = 0xFFFFA34A, HOT_BOTTOM = 0xFFC25A14, TRACK = 0xFF2A1004;
    private static final int BTN_TOP = 0xFFA9531A, BTN_BOTTOM = 0xFF4F1C06, BG = 0xFF0B0604;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private JSONObject state = new JSONObject();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint emoji = new Paint(Paint.ANTI_ALIAS_FLAG);
    private volatile android.graphics.Bitmap worldMap;   // WorldMap: drawn from the game files
    volatile android.graphics.Bitmap worldMap8;  // WorldMap8: FF8's, the same way
    private final Paint mapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private volatile android.graphics.Bitmap[] portraits;   // Portraits: from the game files
    private final RectF r = new RectF();
    final SharedPreferences prefs;   // DsView reads it too (WorldPlaces8's places visited)

    private static final class Button {
        final String label, icon; final int cmd, pad; final RectF box = new RectF();
        Button(String label, String icon, int cmd, int pad) { this.label = label; this.icon = icon; this.cmd = cmd; this.pad = pad; }
    }
    private final Button[] buttons = {
        new Button("Menu", "☰", 0, PAD_Y),
        new Button("Save", "💾", CMD_SAVE, 0),
        new Button("Load", "📂", CMD_LOAD, 0),
        new Button("Speed", "⏩", CMD_SPEED, 0),          // game boosters (docs/ROADMAP.md M8)
        new Button("Battles", "🛡", CMD_BATTLES, 0),
        new Button("Battle+", "✚", CMD_BPLUS, 0),
        new Button("Battle FPS", "🎞", CMD_FPS, 0),      // FF8 (#25): Original speed <-> Fast battles
        new Button("Escape", "🏃", CMD_ESCAPE, 0),       // auto escape (FF7Recomp #166)
        new Button("Leave", "⏏", CMD_LEAVE, 0),          // FF9Recomp #123: last; it asks first (FF8's panels have no Extras tab)
    };
    private Button pressed;
    // Settings > Screen > Second screen buttons (requested in the comments): off, the panels
    // take the deck's place and the controller does everything.
    private boolean deck = true;
    /** Side by side: the header's hide button (null: none), on the header's left or right end. */
    private Runnable onHide;
    private boolean hideAtLeft, hidePressed;
    private final RectF hideBox = new RectF();
    void setOnHide(Runnable r, boolean atLeft) { onHide = r; hideAtLeft = atLeft; if (r == null) hideBox.setEmpty(); invalidate(); }
    void setDeck(boolean on) { deck = on; if (!on) for (Button b : buttons) b.box.setEmpty(); invalidate(); }

    // ---- tabs ---------------------------------------------------------------------------------
    private static final String[] TABS = { "Auto", "Materia", "Map", "Items", "Key items", "Extras" };
    /** FF8's tabs (companion_ff8.cpp's snapshot, "game":"ff8"): as many as FF7's, so the layout is shared. */
    private static final String[] TABS8 = { "Auto", "Junction", "Magic", "GF", "Items", "Cards", "Map" };
    private static final int V_ENEMIES = 0, V_MATERIA = 1, V_MAP = 2, V_ITEMS = 3, V_KEYS = 4, V_EXTRAS = 5;
    private static final int V_JUNCTION = 6, V_MAGIC = 7, V_GF = 8, V_CARDS = 9;
    /** Missable warnings (Missables.java, as FF9Recomp 1.0): a gold strip on FF8's Auto tab while the story
     *  is in a stretch with things that can't be done later; a tap opens its list (V_MISS). It opens by
     *  itself once per stretch. Settings > Screen > Missable warnings turns it off. */
    private static final int V_MISS = 10;
    /** FF8's area map (fieldmap_ff8.cpp): the field the party is in, from the game's own files. */
    private static final int V_FIELD = 11;
    private boolean missOpen, missOn = true;
    private int missTestSc;   // test only (TestControl SET miss_test_sc): this story value instead of the game's
    private final RectF missBox = new RectF();
    private boolean ff8() { return "ff8".equals(state.optString("game")); }
    private String[] tabs() { return ff8() ? TABS8 : TABS; }
    private int tab;                                   // 0 Auto, else the view (V_MATERIA..V_EXTRAS)
    private boolean wide;                              // the party column hidden («)
    private final RectF[] tabBoxes = new RectF[Math.max(TABS.length, TABS8.length) + 1];
    private int pressedTab = -1;
    private final RectF panelBox = new RectF();
    private final float[] scroll = new float[12];
    private final float[] contentH = new float[12];
    private int shownView = V_ITEMS;
    private float dragY0, dragScroll0;
    private boolean dragging, dragMoved;
    // Extras: its toggle buttons, as drawn (box, command)
    private final List<RectF> toggleBoxes = new ArrayList<>();
    private final List<Integer> toggleCmds = new ArrayList<>();

    // Pixel Guide (a game guide app, requested in the comments): a book at the top right opens
    // it here on the bottom screen; when it is not installed the book offers to install it.
    // FF7Recomp #168: GuideApp, Game Twin or Pixel Guide (Settings > Second screen > Guide app)
    private String guideSetting = "";
    private GuideApp guideApp = GuideApp.GAME_TWIN;
    private android.content.Intent guide;          // null: not installed
    private long guideCheckedAt;

    private void refreshGuide() {
        guideCheckedAt = android.os.SystemClock.uptimeMillis();
        guideApp = GuideApp.pick(getContext(), guideSetting);
        guide = guideApp.launchIntent(getContext());
    }
    private final RectF bookBox = new RectF();
    private boolean bookPressed;
    private int areaTop = -1, areaBottom = -1;   // the game's battle windows (native code draws there)
    private JSONArray regions;                   // their layout: [sx0, sy0, sx1, sy1, dx, dy, dw, dh]
    private boolean battleNow;
    private String flash;            // a short note after a button ("Saving...")
    private long flashUntil;

    // Cutscenes (a movie, or a field scene that has taken the player's control; companion.cpp
    // "cine") dim the screen with a slow ease, like a theatre's lights. A state has to hold a
    // moment before the lights change, so a script that drops control for a frame does not flicker.
    private static final float DIM_MAX = 0.85f;
    private static final long DIM_HOLD_IN = 250, DIM_HOLD_OUT = 400, DIM_IN_MS = 1200, DIM_OUT_MS = 700;
    private float dim;                   // 0 lit .. 1 dimmed (drawn as DIM_MAX black)
    private boolean dimTarget, seenCine;
    private long seenSince;
    private android.animation.ValueAnimator dimAnim;

    // FF9Recomp #123 (FF7Recomp 2.0.69): the guide's book can be left off, and the game left from here
    private boolean guideButton = true;
    boolean guideButton() { return guideButton; }
    private Runnable onLeave;
    void setOnLeave(Runnable r) { onLeave = r; }
    void leaveTap() { if (onLeave != null) onLeave.run(); }
    private boolean dimScenes = true;    // Settings > Screen > Dim the panels in cutscenes (FF7Recomp #141); off: always lit

    private void updateDim(boolean cine) {
        if (!dimScenes) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (cine != seenCine) { seenCine = cine; seenSince = now; }
        if (cine == dimTarget || now - seenSince < (cine ? DIM_HOLD_IN : DIM_HOLD_OUT)) return;
        dimTarget = cine;
        if (dimAnim != null) dimAnim.cancel();
        dimAnim = android.animation.ValueAnimator.ofFloat(dim, cine ? 1f : 0f);
        dimAnim.setDuration((long) ((cine ? DIM_IN_MS : DIM_OUT_MS) * Math.abs((cine ? 1f : 0f) - dim)));
        dimAnim.setInterpolator(new android.view.animation.PathInterpolator(0.45f, 0f, 0.2f, 1f));
        dimAnim.addUpdateListener(a -> { dim = (float) a.getAnimatedValue(); invalidate(); });
        dimAnim.start();
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            try { state = new JSONObject(nativeState()); } catch (JSONException e) { state = new JSONObject(); }
            fieldMapPoll();
            updateDim(state.optInt("cine") == 1);
            String md = state.optString("mode");
            if ("field".equals(md) || "world".equals(md)) lastPlay = md;
            if (guide == null && android.os.SystemClock.uptimeMillis() - guideCheckedAt > 2000) refreshGuide();
            String gs = GuideInstaller.status;
            if (gs != null && System.currentTimeMillis() < GuideInstaller.statusUntil) { flash = gs; flashUntil = GuideInstaller.statusUntil; }
            invalidate();
            handler.postDelayed(this, 100);
        }
    };

    public CompanionView(Context c) {
        super(c);
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        stroke.setStyle(Paint.Style.STROKE);
        emoji.setTextAlign(Paint.Align.CENTER);
        setBackground(null);       // battle: the game's windows show through the top band
        setWillNotDraw(false);
        refreshGuide();
        for (int i = 0; i < tabBoxes.length; i++) tabBoxes[i] = new RectF();
        prefs = c.getSharedPreferences("companion", Context.MODE_PRIVATE);
        tab = Math.max(0, Math.min(TABS8.length - 1, prefs.getInt("tab", 0)));
        wide = prefs.getBoolean("wide", false);
        wmWhole = prefs.getBoolean("wm_whole", false);
        android.content.SharedPreferences lp = c.getSharedPreferences("launcher", Context.MODE_PRIVATE);
        missOn = lp.getBoolean("missables", true);   // Settings > Screen
        dimScenes = lp.getBoolean("panel_dim", true);
        guideButton = lp.getBoolean("guide_button", true);
        guideSetting = lp.getString("guide_app", "");   // FF7Recomp #168
        refreshGuide();   // FF9Recomp #123: Settings > Screen
        missTestSc = lp.getInt("miss_test_sc", 0);
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            java.io.File game = new java.io.File(Storage.root(app), "game");
            portraits = Portraits.load(game);
            gameFont = GameFont.load(game);     // the game's own font (FF9Recomp 0.1.17 does the same)
            postInvalidate();
            worldMap = WorldMap.get(app.getFilesDir(), game);
            postInvalidate();
            worldMap8 = WorldMap8.get(app.getFilesDir(), game);
            postInvalidate();
        }, "world-map").start();
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); handler.post(poll); }
    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(poll);
        if (dimAnim != null) dimAnim.cancel();
        super.onDetachedFromWindow();
    }

    // ---- drawing helpers ----------------------------------------------------------------------

    /** A tall, narrow area (Side by side: the panels at the game's right on one screen). The panels
     *  then stack: a two-row header, tabs and deck, the party above the details. */
    private boolean narrow() { return getWidth() < getHeight() * 0.8f; }

    private float u() {
        return narrow() ? Math.min(getHeight() / 1500f, getWidth() / 620f) : Math.min(getHeight() / 1080f, getWidth() / 1240f);
    }

    /** A window as the launcher draws them: orange gradient, cream border, a thin brown line inside. */
    private void window(Canvas c, float l, float t, float rr, float b) {
        panel(c, l, t, rr, b, WIN_TOP, WIN_BOTTOM);
    }

    /** A launcher button (the tabs, the deck): the darker orange; lit or selected, the bright one. */
    private void button(Canvas c, RectF box, boolean lit) {
        panel(c, box.left, box.top, box.right, box.bottom, lit ? HOT_TOP : BTN_TOP, lit ? HOT_BOTTOM : BTN_BOTTOM);
    }

    private void panel(Canvas c, float l, float t, float rr, float b, int top, int bottom) {
        r.set(l, t, rr, b);
        float u = u();
        fill.setColor(0xFFFFFFFF);   // the paint's alpha scales the shader: a translucent color left by the last draw dimmed it
        fill.setShader(new LinearGradient(l, t, rr, b, top, bottom, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, 14 * u, 14 * u, fill);
        fill.setShader(null);
        stroke.setColor(BORDER);
        stroke.setStrokeWidth(4 * u);
        c.drawRoundRect(r, 14 * u, 14 * u, stroke);
        r.inset(3.5f * u, 3.5f * u);
        stroke.setColor(BORDER_IN);
        stroke.setStrokeWidth(1.5f * u);
        c.drawRoundRect(r, 11 * u, 11 * u, stroke);
        r.set(l, t, rr, b);
    }

    /** A gold window: the selected tab, a lit booster, a warning banner. */
    private void goldWindow(Canvas c, RectF b, boolean solid) {
        float u = u();
        fill.setColor(0xFFFFFFFF);
        fill.setShader(solid ? new LinearGradient(b.left, b.top, b.left, b.bottom, HOT_TOP, HOT_BOTTOM, Shader.TileMode.CLAMP)
                             : new LinearGradient(b.left, b.top, b.right, b.bottom, 0xFF5A2608, 0xFF2A1004, Shader.TileMode.CLAMP));
        c.drawRoundRect(b, 14 * u, 14 * u, fill);
        fill.setShader(null);
        stroke.setColor(0xFFFFD08A);
        stroke.setStrokeWidth(4 * u);
        c.drawRoundRect(b, 14 * u, 14 * u, stroke);
    }

    private void bar(Canvas c, float l, float t, float w, float h, double frac, int color) {
        bar(c, l, t, w, h, frac, color, color);
    }

    private void bar(Canvas c, float l, float t, float w, float h, double frac, int c0, int c1) {
        frac = Math.max(0, Math.min(1, frac));
        fill.setShader(null);
        fill.setColor(TRACK);
        r.set(l, t, l + w, t + h);
        c.drawRoundRect(r, h / 2, h / 2, fill);
        if (frac <= 0) return;
        fill.setShader(new LinearGradient(l, t, l + w, t, c0, c1, Shader.TileMode.CLAMP));
        r.set(l, t, l + Math.max(h, (float) (w * frac)), t + h);
        c.drawRoundRect(r, h / 2, h / 2, fill);
        fill.setShader(null);
    }

    /** FF7's text font from the game files, once read (null: Android's sans-serif). */
    private volatile GameFont gameFont;

    private void label(Canvas c, String s, float x, float y, float size, int color, Paint.Align a) {
        GameFont f = gameFont;
        if (f != null) { f.draw(c, s, x, y, size, color, a, text); return; }
        text.setTextSize(size);
        text.setColor(color);
        text.setTextAlign(a);
        c.drawText(s, x, y, text);
    }

    /** Text shrunk (to 70%) and then cut to fit maxW. */
    private void fitLabel(Canvas c, String s, float x, float y, float size, float maxW, int color, Paint.Align a) {
        float w = measure(s, size);
        if (w > maxW) {
            float sz = Math.max(size * 0.7f, size * maxW / w);
            if (measure(s, sz) > maxW) {
                int n = s.length();
                while (n > 0 && measure(s.substring(0, n) + "…", sz) > maxW) n--;
                s = s.substring(0, n) + "…";
            }
            size = sz;
        }
        label(c, s, x, y, size, color, a);
    }

    private float measure(String s, float size) {
        GameFont f = gameFont;
        if (f != null) return f.measure(s, size, text);
        text.setTextSize(size);
        return text.measureText(s);
    }

    private static String clock(long s) {
        return String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    private static String grouped(long v) { return String.format(java.util.Locale.US, "%,d", v); }

    @Override
    protected void onDraw(Canvas c) {
        if (dsOn()) { bmShown = false; ds.draw(c, getWidth(), getHeight(), state); }
        else drawPanels(c);
        if (bmShown) {
            // the game's windows off the top screen while the menu shows what they would; at
            // other times (between turns, a window the menu cannot show) only the HP / ATB list.
            // Either way the top screen's BattleHud shows the HP, for the whole battle.
            if (battleMenuHideTop && isShown()) {
                if (bmCovers) nativeBattleMenuShown(); else nativeBattleStatusHidden();
                bmDrawnAt = android.os.SystemClock.uptimeMillis();
            }
            postInvalidateDelayed(33);    // the hand's bob, the Limit flash (30 fps is plenty)
        }
        // the cinematic dim, over the panels and the game's battle windows below
        if (dim > 0.001f) {
            fill.setShader(null);
            fill.setColor(Color.BLACK);
            fill.setAlpha(Math.round(255 * DIM_MAX * dim));
            c.drawRect(0, 0, getWidth(), getHeight(), fill);
            fill.setAlpha(255);
        }
    }

    // ---- the screen ---------------------------------------------------------------------------

    private void drawPanels(Canvas c) {
        final float W = getWidth(), H = getHeight(), u = u(), pad = 14 * u;
        fill.setShader(null);
        bmShown = false;
        if (state.optInt("ready") != 1) {
            fill.setColor(Color.BLACK);
            c.drawRect(0, 0, W, H, fill);      // blank until a game is under way (companion.cpp)
            if (onHide != null) {              // but over or beside the game they can be put away
                float hs = 72 * u, hx = hideAtLeft ? pad + 12 * u : W - pad - 12 * u - hs;
                hideBox.set(hx, pad + 12 * u, hx + hs, pad + 12 * u + hs);
                drawHideButton(c, hideBox, u);
            }
            return;
        }
        final String mode = state.optString("mode");
        final boolean battle = "battle".equals(mode);
        battleNow = battle;
        final boolean nar = narrow();
        float deckH = deck ? (nar ? 212 * u : 110 * u) : 0, deckT = deck ? H - pad - deckH : H;

        JSONArray layout = state.optJSONArray("layout");
        if (!battle) bmMore = bmFull;   // each battle starts as Settings chose (FF7Recomp 2.0.30)
        JSONObject bmOnly = battle && battleMenuOn && ff8() && !bmMore && onHide == null && (layout == null || layout.length() == 0)
                ? state.optJSONObject("bm") : null;
        if (bmOnly != null) {
            // the battle on its own: the turn, the commands and More (the HP is on the top screen)
            regions = null;
            fill.setColor(Color.BLACK);
            c.drawRect(0, 0, W, H, fill);
            bookBox.setEmpty();
            hideBox.setEmpty();
            panelBox.setEmpty();
            missBox.setEmpty();
            for (RectF tb : tabBoxes) tb.setEmpty();
            for (Button b : buttons) b.box.setEmpty();
            bmEnemy = -1;
            drawBattleMenu(c, new RectF(pad, pad, W - pad, H - pad), u, bmOnly, true);
            if (flash != null && System.currentTimeMillis() < flashUntil) {
                float fw = measure(flash, 36 * u) + 40 * u, fy = H - 40 * u;
                fill.setShader(null);
                fill.setColor(0xD0000000);
                r.set(W / 2 - fw / 2, fy - 44 * u, W / 2 + fw / 2, fy + 14 * u);
                c.drawRoundRect(r, 12 * u, 12 * u, fill);
                label(c, flash, W / 2, fy, 36 * u, 0xFFFFE060, Paint.Align.CENTER);
            }
            return;
        }
        if (battle && layout != null && layout.length() > 0) {
            drawBattleWindows(c, W, u, 24 * u, deckT);   // the game's windows on this screen (testing)
        } else {
            regions = null;
            fill.setColor(BG);
            c.drawRect(0, 0, W, H, fill);
            float top = pad, headH = nar ? 150 * u : 96 * u;
            drawHeader(c, pad, top, W - pad, top + headH, u);
            float tabT = top + headH + 12 * u, tabH = nar ? 134 * u : 62 * u;
            drawTabs(c, pad, tabT, W - pad, tabT + tabH, u);
            float bodyT = tabT + tabH + 12 * u, bodyB = deckT - (deck ? 12 * u : pad);
            int view = resolveView(mode);
            JSONObject bm = battle && battleMenuOn && tab == 0 && ff8() ? state.optJSONObject("bm") : null;
            if (bm != null) {
                drawBattleMenu(c, new RectF(pad, bodyT, W - pad, bodyB), u, bm, false);
            } else {
            bmEnemy = -1;
            boolean party = !wide;
            float panelL = pad, panelT = bodyT;
            if (party && nar) {              // the party across the top, the details below
                // as many cards as the party has (empty slots would only shrink them)
                JSONArray members = state.optJSONArray("party");
                int slots = Math.max(1, Math.min(3, members == null ? 0 : members.length()));
                float partyH = Math.min(slots * 180 * u + (slots - 1) * 12 * u, (bodyB - bodyT) * 0.5f);
                drawParty(c, pad, bodyT, W - pad, bodyT + partyH, u, battle, slots);
                panelT = bodyT + partyH + 12 * u;
            } else if (party) {
                float colW = Math.min(420 * u, W * 0.36f);
                drawParty(c, pad, bodyT, pad + colW, bodyB, u, battle, 3);
                panelL = pad + colW + 12 * u;
            }
            panelBox.set(panelL, panelT, W - pad, bodyB);
            window(c, panelBox.left, panelBox.top, panelBox.right, panelBox.bottom);
            if (view != shownView) { shownView = view; }
            float in = 20 * u;
            RectF inner = new RectF(panelBox.left + in, panelBox.top + 12 * u, panelBox.right - in, panelBox.bottom - 12 * u);
            wmBox.setEmpty();
            Missables.Stretch miss = missOn && ff8() && tab == 0 && !battle ? Missables.at(missTestSc > 0 ? missTestSc : state.optInt("sc")) : null;
            if (miss != null && prefs.getInt("miss_seen", 0) != miss.from) {   // a new stretch: open its list once
                prefs.edit().putInt("miss_seen", miss.from).apply();
                missOpen = true;
                flash = "Can be missed here: see Auto";
                flashUntil = System.currentTimeMillis() + 3000;
            }
            missBox.setEmpty();
            if (miss != null) {
                missBox.set(inner.left, inner.top, inner.right, inner.top + 60 * u);
                drawMissStrip(c, missBox, miss, u);
                inner.top = missBox.bottom + 10 * u;
                if (missOpen) view = V_MISS;
                if (view != shownView) shownView = view;
            }
            c.save();
            c.clipRect(panelBox.left + 4 * u, Math.max(panelBox.top + 4 * u, inner.top - 6 * u), panelBox.right - 4 * u, panelBox.bottom - 4 * u);
            float maxScroll = Math.max(0, contentH[view] - inner.height());
            scroll[view] = Math.max(0, Math.min(maxScroll, scroll[view]));
            float y0 = inner.top - scroll[view];
            toggleBoxes.clear();
            toggleCmds.clear();
            float end;
            switch (view) {
            case V_ENEMIES: end = drawEnemies(c, inner, y0, u); break;
            case V_MATERIA: end = drawMateria(c, inner, y0, u); break;
            case V_MAP: drawMap(c, inner, u); end = y0 + inner.height(); scroll[view] = 0; break;
            case V_FIELD: drawFieldMap(c, inner, u); end = y0 + inner.height(); scroll[view] = 0; break;
            case V_KEYS: end = drawList(c, inner, y0, u, state.optJSONArray("keys"), false); break;
            case V_EXTRAS: end = drawExtras(c, inner, y0, u); break;
            case V_JUNCTION: end = drawJunction(c, inner, y0, u); break;
            case V_MAGIC: end = drawMagic(c, inner, y0, u); break;
            case V_GF: end = drawGfs(c, inner, y0, u); break;
            case V_CARDS: end = drawCards(c, inner, y0, u); break;
            case V_MISS: end = drawMissables(c, inner, y0, u, miss); break;
            default: end = drawList(c, inner, y0, u, state.optJSONArray("inv"), true); break;
            }
            contentH[view] = end - y0;
            c.restore();
            if (contentH[view] > inner.height() + 1) {     // a scroll thumb
                float trackH = panelBox.height() - 40 * u, th = Math.max(40 * u, trackH * inner.height() / contentH[view]);
                float ty = panelBox.top + 20 * u + (trackH - th) * (scroll[view] / Math.max(1, contentH[view] - inner.height()));
                fill.setColor(0x60FFFFFF);
                r.set(panelBox.right - 12 * u, ty, panelBox.right - 7 * u, ty + th);
                c.drawRoundRect(r, 3 * u, 3 * u, fill);
            }
            }
        }
        drawDeck(c, W, u, pad, deckT, deckH, battle);
        if (flash != null && System.currentTimeMillis() < flashUntil) {
            float fy = deckT - 22 * u;
            float fw = measure(flash, 36 * u) + 40 * u;
            fill.setShader(null);
            fill.setColor(0xD0000000);
            r.set(W / 2 - fw / 2, fy - 44 * u, W / 2 + fw / 2, fy + 14 * u);
            c.drawRoundRect(r, 12 * u, 12 * u, fill);
            label(c, flash, W / 2, fy, 36 * u, 0xFFFFE060, Paint.Align.CENTER);
        }
    }

    /** The Auto tab's gold strip: how many things can be missed in this stretch; ▾ opens the list. */
    private void drawMissStrip(Canvas c, RectF r, Missables.Stretch m, float u) {
        fill.setShader(new LinearGradient(r.left, 0, r.right, 0, 0xFF4A3408, 0xFF2A1E05, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, 10 * u, 10 * u, fill);
        fill.setShader(null);
        Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(2 * u);
        edge.setColor(0xFFD6B050);
        c.drawRoundRect(r, 10 * u, 10 * u, edge);
        label(c, "Can be missed here: " + m.things.length, r.left + 18 * u, r.centerY() + 10 * u, 27 * u, GOLD, Paint.Align.LEFT);
        label(c, missOpen ? "▴" : "▾", r.right - 20 * u, r.centerY() + 11 * u, 32 * u, GOLD, Paint.Align.RIGHT);
    }

    /** The stretch's list: its heading, then each thing as a wrapped paragraph with a gold bullet. */
    private float drawMissables(Canvas c, RectF in, float y, float u, Missables.Stretch m) {
        if (m == null) return y;
        float size = 26 * u, lh = 36 * u, bullet = 30 * u;
        label(c, m.heading(), in.left, y + 30 * u, 24 * u, LABEL, Paint.Align.LEFT);
        y += 52 * u;
        for (String s : m.things) {
            fill.setShader(null);
            fill.setColor(GOLD);
            c.drawCircle(in.left + 8 * u, y + lh / 2, 5 * u, fill);
            for (String l : wrapText(s, in.width() - bullet, size)) {
                label(c, l, in.left + bullet, y + lh / 2 + 9 * u, size, LIGHT, Paint.Align.LEFT);
                y += lh;
            }
            y += 12 * u;
        }
        label(c, "Settings > Screen turns these off.", in.left, y + 26 * u, 22 * u, DIM, Paint.Align.LEFT);
        return y + 40 * u;
    }

    /** s broken into lines no wider than maxW at the given size. */
    private List<String> wrapText(String s, float maxW, float size) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String word : s.split(" ")) {
            String t = cur.length() == 0 ? word : cur + " " + word;
            if (cur.length() > 0 && measure(t, size) > maxW) { out.add(cur.toString()); cur.setLength(0); cur.append(word); }
            else { cur.setLength(0); cur.append(t); }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private int resolveView(String mode) {
        if (ff8()) {
            final int[] v8 = { V_ENEMIES, V_JUNCTION, V_MAGIC, V_GF, V_ITEMS, V_CARDS, V_FIELD };
            if (tab > 0) return v8[Math.min(tab, v8.length - 1)];
            if ("battle".equals(mode)) return V_ENEMIES;
            if ("world".equals(mode) && worldMap8 != null) return V_FIELD;   // the world map too (#34)
            return "field".equals(mode) && fmGeo != null && state.has("map") ? V_FIELD : V_JUNCTION;   // walking: the map
        }
        if (tab > 0) return tab;                       // TABS[i] is view i past Auto
        if ("battle".equals(mode)) return V_ENEMIES;
        if ("world".equals(mode)) return V_MAP;
        return V_ITEMS;
    }

    private void drawHeader(Canvas c, float l, float t, float rr, float b, float u) {
        window(c, l, t, rr, b);
        float h = b - t;
        final boolean nar = narrow();
        final float l0 = l, r0 = rr;   // the second row (narrow) keeps the whole width
        if (onHide != null) {          // Side by side: hide the panels, on the edge next to the game
            float hs = nar ? 56 * u : Math.min(h - 24 * u, 72 * u);
            float hx = hideAtLeft ? l + 12 * u : rr - 12 * u - hs;
            hideBox.set(hx, t + 12 * u, hx + hs, t + 12 * u + hs);
            drawHideButton(c, hideBox, u);
            if (hideAtLeft) l = hideBox.right - 6 * u; else rr = hideBox.left - 6 * u;
        } else hideBox.setEmpty();
        if (!guideButton) {            // left off (Settings): an empty box at the edge, the rest moves up to it
            bookBox.set(rr - 14 * u, t + 12 * u, rr - 14 * u, t + 12 * u);
        } else {                       // the book, top right: Pixel Guide on this screen
            float s = (nar ? 72 * u : h) - 24 * u, bw = s * 1.25f;
            bookBox.set(rr - 14 * u - bw, t + 12 * u, rr - 14 * u, t + 12 * u + s);
            if (bookPressed) {
                fill.setShader(null);
                fill.setColor(0x55FFFFFF);
                c.drawRoundRect(bookBox, 12 * u, 12 * u, fill);
            }
            drawBook(c, bookBox, u);
            if (guide == null) {       // not installed: a download badge (tap to install)
                float br = 14 * u, bx = bookBox.right - br, by = bookBox.bottom - br;
                fill.setColor(GuideInstaller.busy ? 0xFFE0B020 : 0xFF40B060);
                c.drawCircle(bx, by, br, fill);
                stroke.setColor(Color.WHITE);
                stroke.setStrokeWidth(3.5f * u);
                c.drawLine(bx, by - br * 0.55f, bx, by + br * 0.45f, stroke);
                c.drawLine(bx - br * 0.45f, by, bx, by + br * 0.45f, stroke);
                c.drawLine(bx + br * 0.45f, by, bx, by + br * 0.45f, stroke);
            }
        }
        String gil = grouped(state.optLong("gil")) + " G", time = clock(state.optLong("time"));
        if (nar) {                     // the location beside the book; time and gil below it
            String where = state.optString("loc");
            fitLabel(c, where.isEmpty() ? "-" : where, l + 24 * u, t + 56 * u, 40 * u, bookBox.left - l - 40 * u, WHITE, Paint.Align.LEFT);
            float y = t + h - 26 * u;
            label(c, "Time", l0 + 24 * u, y, 24 * u, LABEL, Paint.Align.LEFT);
            label(c, time, l0 + 24 * u + measure("Time ", 24 * u), y, 34 * u, WHITE, Paint.Align.LEFT);
            label(c, gil, r0 - 24 * u, y, 34 * u, GOLD, Paint.Align.RIGHT);
            label(c, "Gil", r0 - 24 * u - measure(gil + " ", 34 * u), y, 24 * u, LABEL, Paint.Align.RIGHT);
            return;
        }
        float gx = bookBox.left - 34 * u, gw = Math.max(measure(gil, 36 * u), measure("Gil", 24 * u));
        label(c, "Gil", gx - gw, t + 36 * u, 24 * u, LABEL, Paint.Align.LEFT);
        label(c, gil, gx - gw, t + 76 * u, 36 * u, GOLD, Paint.Align.LEFT);
        float tx = gx - gw - 34 * u, tw = measure(time, 36 * u);
        label(c, "Time", tx - tw, t + 36 * u, 24 * u, LABEL, Paint.Align.LEFT);
        label(c, time, tx - tw, t + 76 * u, 36 * u, WHITE, Paint.Align.LEFT);
        String where = state.optString("loc");
        fitLabel(c, where.isEmpty() ? "-" : where, l + 24 * u, t + h / 2 + 15 * u, 44 * u, tx - tw - l - 50 * u, WHITE, Paint.Align.LEFT);
    }

    private void drawTabs(Canvas c, float l, float t, float rr, float b, float u) {
        float gap = 10 * u, small = 70 * u;
        final String[] TABS = tabs();
        int rows = narrow() ? 2 : 1, first = rows == 1 ? TABS.length + 1 : 4;   // narrow: 4 tabs, then the rest and «
        float rowH = (b - t - gap * (rows - 1)) / rows;
        for (int i = 0; i <= TABS.length; i++) {
            int row = i < first ? 0 : 1, from = row == 0 ? 0 : first, to = row == 0 ? first : TABS.length + 1;
            boolean last = to == TABS.length + 1;       // the row with « at its end
            int n = to - from - (last ? 1 : 0);
            float w = (rr - l - (last ? small + gap * n : gap * (n - 1))) / n;
            float x0 = l + (i - from) * (w + gap), x1 = i < TABS.length ? x0 + w : rr, y0 = t + row * (rowH + gap);
            RectF box = tabBoxes[i];
            box.set(x0, y0, x1, y0 + rowH);
            boolean sel = i < TABS.length && i == tab;
            button(c, box, sel);
            if (i == pressedTab) {
                fill.setColor(0x40FFFFFF);
                c.drawRoundRect(box, 14 * u, 14 * u, fill);
            }
            String s = i < TABS.length ? TABS[i] : (wide ? "»" : "«");
            fitLabel(c, s, box.centerX(), box.centerY() + 11 * u, 31 * u, box.width() - 16 * u, WHITE, Paint.Align.CENTER);
        }
    }

    private static final int[] PORTRAIT = { 0xFF7A6430, 0xFF5A4636, 0xFF7A3446, 0xFF8A3A6A, 0xFF8A4020,
                                            0xFF3A6A3A, 0xFF4A4A7A, 0xFF6A1A22, 0xFF3A5A7A };

    /** The party: a card each (portrait letter, name, Lv, HP, MP or ATB, Limit). */
    private void drawParty(Canvas c, float l, float t, float rr, float b, float u, boolean battle, int slots) {
        JSONArray party = state.optJSONArray("party");
        int n = party == null ? 0 : party.length();
        float gap = 12 * u, cardH = Math.min(260 * u, (b - t - (slots - 1) * gap) / slots);
        for (int i = 0; i < slots; i++) {
            float ct = t + i * (cardH + gap), cb = ct + cardH;
            window(c, l, ct, rr, cb);
            JSONObject m = i < n ? party.optJSONObject(i) : null;
            if (m == null) continue;
            String name = m.optString("name");
            int id = m.optInt("id");
            android.graphics.Bitmap[] faces = portraits;
            android.graphics.Bitmap face = faces != null && id >= 0 && id < faces.length ? faces[id] : null;
            // the game's own face (64 x 96, Portraits) where the files have it, else a letter tile
            float ph = Math.min(cardH - 36 * u, 120 * u);
            float ps = face != null ? ph * Portraits.FACE_W / Portraits.FACE_H : Math.min(92 * u, ph);
            float px = l + 18 * u, py = ct + (cardH - (face != null ? ph : ps)) / 2;
            fill.setShader(null);
            r.set(px, py, px + ps, py + (face != null ? ph : ps));
            if (face != null) {
                c.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(r, 8 * u, 8 * u, android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                c.drawBitmap(face, null, r, mapPaint);
                c.restore();
            } else {
                fill.setColor(PORTRAIT[Math.max(0, Math.min(8, id))]);
                c.drawRoundRect(r, 8 * u, 8 * u, fill);
                label(c, name.isEmpty() ? "?" : name.substring(0, 1), px + ps / 2, py + ps / 2 + ps * 0.2f, ps * 0.58f, WHITE, Paint.Align.CENTER);
            }
            stroke.setColor(BORDER);
            stroke.setStrokeWidth(3 * u);
            c.drawRoundRect(r, 8 * u, 8 * u, stroke);
            float x = px + ps + 18 * u, xr = rr - 18 * u;
            label(c, "Lv " + m.optInt("lv"), xr, ct + 52 * u, 26 * u, LABEL, Paint.Align.RIGHT);
            fitLabel(c, name, x, ct + 52 * u, 36 * u, xr - x - measure("Lv 99", 26 * u) - 12 * u, WHITE, Paint.Align.LEFT);
            int hp = m.optInt("hp"), mhp = Math.max(1, m.optInt("mhp"));
            double hf = (double) hp / mhp;
            float lw = 58 * u, bx = x + lw, bw = xr - bx - 96 * u, rowH = Math.min(42 * u, (cb - ct - 80 * u) / 3f);
            float y = ct + 66 * u + rowH * 0.75f;
            label(c, "HP", x, y, 24 * u, LABEL, Paint.Align.LEFT);
            bar(c, bx, y - 14 * u, bw, 12 * u, hf, hf <= 0.25 ? 0xFFE0B020 : 0xFF5EC8F0, hf <= 0.25 ? 0xFFF0D060 : 0xFF2F6FD8);
            label(c, String.valueOf(hp), xr, y, 26 * u, hf <= 0.25 ? LOW : WHITE, Paint.Align.RIGHT);
            y += rowH;
            if (ff8()) {
                List<String> gfs = strings(m.optJSONArray("gf"));
                label(c, "GF", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                fitLabel(c, gfs.isEmpty() ? "-" : android.text.TextUtils.join(", ", gfs), bx, y, 26 * u, xr - bx, gfs.isEmpty() ? DIM : WHITE, Paint.Align.LEFT);
                y += rowH;
                JSONArray jx = m.optJSONArray("jx");
                int atb8 = m.optInt("atb", -1);
                if (battle && atb8 >= 0 && y < cb - 8 * u) {
                    label(c, "ATB", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                    bar(c, bx, y - 14 * u, bw, 12 * u, atb8 / 65535.0, 0xFFF0E070, 0xFFC09020);
                    if (atb8 >= 65000) label(c, "READY", xr, y, 24 * u, GOLD, Paint.Align.RIGHT);
                } else if (y < cb - 8 * u) {
                    label(c, "J", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                    int nj = jx == null ? 0 : jx.length();
                    fitLabel(c, nj == 0 ? "No junctions" : nj + " junction" + (nj == 1 ? "" : "s"), bx, y, 24 * u, xr - bx, nj == 0 ? DIM : LIGHT, Paint.Align.LEFT);
                }
                continue;
            }
            int atb = m.optInt("atb", -1);
            if (battle && atb >= 0) {
                boolean ready = atb >= 65000;
                label(c, "ATB", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                bar(c, bx, y - 14 * u, bw, 12 * u, atb / 65535.0, 0xFFF0E070, 0xFFC09020);
                if (ready) label(c, "READY", xr, y, 24 * u, GOLD, Paint.Align.RIGHT);
            } else {
                int mp = m.optInt("mp"), mmp = Math.max(1, m.optInt("mmp"));
                label(c, "MP", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                bar(c, bx, y - 14 * u, bw, 12 * u, (double) mp / mmp, 0xFF7CE07C, 0xFF2E9E4E);
                label(c, String.valueOf(mp), xr, y, 26 * u, WHITE, Paint.Align.RIGHT);
            }
            y += rowH;
            if (y < cb - 8 * u) {
                int lim = m.optInt("limit");
                label(c, "LMT", x, y, 24 * u, LABEL, Paint.Align.LEFT);
                bar(c, bx, y - 14 * u, bw, 12 * u, lim / 255.0, 0xFFF07FB0, 0xFFC0306E);
                label(c, lim >= 255 ? "LIMIT" : "Lv " + m.optInt("limlv"), xr, y, 24 * u, lim >= 255 ? 0xFFFF90C8 : DIM, Paint.Align.RIGHT);
            }
        }
    }

    // ---- panels -------------------------------------------------------------------------------

    private void divider(Canvas c, RectF in, float y, float u) {
        fill.setShader(null);
        fill.setColor(DIVIDER);
        c.drawRect(in.left, y, in.right, y + 2 * u, fill);
    }

    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            String s = a.optString(i);
            if (!s.isEmpty() && !out.contains(s)) out.add(s);   // two drop slots can hold the same item
        }
        return out;
    }

    /** A row: a label on the left and chips (or plain text) packed from the right, wrapping. */
    private float chipRow(Canvas c, RectF in, float y, float u, String name, List<String> items, int chipFill,
                          int chipText, boolean chips) {
        float rowH = 54 * u, size = 28 * u, chipPad = 14 * u, gap = 10 * u;
        float labelW = measure(name, 30 * u) + 30 * u;
        label(c, name, in.left, y + 37 * u, 30 * u, LABEL, Paint.Align.LEFT);
        if (items.isEmpty()) {
            label(c, "-", in.right, y + 37 * u, 30 * u, DIM, Paint.Align.RIGHT);
            divider(c, in, y + rowH, u);
            return y + rowH + 2 * u;
        }
        float x = in.right, line = 0, minX = in.left + labelW;
        if (!chips) {
            fitLabel(c, android.text.TextUtils.join(" · ", items), in.right, y + 37 * u, 30 * u, in.right - minX, chipText, Paint.Align.RIGHT);
            divider(c, in, y + rowH, u);
            return y + rowH + 2 * u;
        }
        for (String s : items) {
            float w = measure(s, size) + 2 * chipPad;
            if (x - w < minX && x < in.right) { line++; x = in.right; }
            float cy = y + 8 * u + line * (rowH - 6 * u);
            r.set(x - w, cy, x, cy + 40 * u);
            fill.setShader(null);
            fill.setColor(chipFill);
            c.drawRoundRect(r, 20 * u, 20 * u, fill);
            stroke.setColor(chipText & 0x90FFFFFF);
            stroke.setStrokeWidth(2 * u);
            c.drawRoundRect(r, 20 * u, 20 * u, stroke);
            label(c, s, x - w / 2, cy + 29 * u, size, chipText, Paint.Align.CENTER);
            x -= w + gap;
        }
        float h = rowH + line * (rowH - 6 * u);
        divider(c, in, y + h, u);
        return y + h + 2 * u;
    }

    /** Battle: each kind of enemy once (HP of each), then what Sense would tell about it. */
    private float drawEnemies(Canvas c, RectF in, float y, float u) {
        JSONArray en = state.optJSONArray("enemies");
        if (en == null || en.length() == 0) {
            label(c, "battle".equals(state.optString("mode")) ? "No enemies left" : "Enemy details show here in battle",
                  in.centerX(), in.top + 70 * u, 32 * u, DIM, Paint.Align.CENTER);
            return y + 100 * u;
        }
        Map<String, List<JSONObject>> kinds = new LinkedHashMap<>();
        for (int i = 0; i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e == null) continue;
            String k = e.optString("name");
            if (k.isEmpty()) k = "#" + e.optInt("slot");
            List<JSONObject> l = kinds.get(k);
            if (l == null) kinds.put(k, l = new ArrayList<>());
            l.add(e);
        }
        boolean firstKind = true;
        for (Map.Entry<String, List<JSONObject>> k : kinds.entrySet()) {
            JSONObject e = k.getValue().get(0);
            if (!firstKind) y += 18 * u;
            firstKind = false;
            float nameW = measure(k.getKey(), 38 * u);
            label(c, k.getKey(), in.left, y + 42 * u, 38 * u, WHITE, Paint.Align.LEFT);
            label(c, "Lv " + e.optInt("lv"), in.left + nameW + 14 * u, y + 42 * u, 30 * u, LABEL, Paint.Align.LEFT);
            boolean many = k.getValue().size() > 1;
            if (many) y += 56 * u;
            int nth = 0;
            for (JSONObject one : k.getValue()) {
                int hp = one.optInt("hp"), mhp = Math.max(1, one.optInt("mhp"));
                String hpText = grouped(hp) + " / " + grouped(mhp);
                if (many) {                           // one line each: A, B, C ... and HP
                    label(c, String.valueOf((char) ('A' + nth++)), in.left, y + 30 * u, 26 * u, LABEL, Paint.Align.LEFT);
                    label(c, hpText, in.right, y + 30 * u, 28 * u, hp > 0 ? WHITE : DIM, Paint.Align.RIGHT);
                    bar(c, in.left + 40 * u, y + 18 * u, in.width() - 40 * u - measure("99,999 / 99,999", 28 * u) - 20 * u, 14 * u,
                        (double) hp / mhp, 0xFF60D070, 0xFF9AE88A);
                    y += 46 * u;
                } else {
                    label(c, hpText, in.right, y + 42 * u, 34 * u, WHITE, Paint.Align.RIGHT);
                    bar(c, in.left, y + 60 * u, in.width(), 18 * u, (double) hp / mhp, 0xFF60D070, 0xFF9AE88A);
                    y += 92 * u;
                }
            }
            y = chipRow(c, in, y, u, "Weak", strings(e.optJSONArray("weak")), 0xFF6A1E1E, 0xFFFF9A8A, true);
            List<String> abs = strings(e.optJSONArray("absorb"));
            if (!abs.isEmpty()) y = chipRow(c, in, y, u, "Absorbs", abs, 0xFF0E4A50, 0xFF8AF0F0, true);
            List<String> vd = strings(e.optJSONArray("void"));
            if (!vd.isEmpty()) y = chipRow(c, in, y, u, "Void", vd, 0xFF2A2E3E, 0xFFD0D4E0, true);
            List<String> hv = strings(e.optJSONArray("half"));
            if (!hv.isEmpty()) y = chipRow(c, in, y, u, "Halves", hv, 0xFF1E3060, 0xFFA8C4FF, true);
            y = chipRow(c, in, y, u, "Steal", strings(e.optJSONArray("steal")), 0, GOLD, false);
            y = chipRow(c, in, y, u, "Drops", strings(e.optJSONArray("drop")), 0, WHITE, false);
            String morph = e.optString("morph");
            if (!morph.isEmpty()) y = chipRow(c, in, y, u, "Morph", java.util.Collections.singletonList(morph), 0, 0xFFE0B0FF, false);
            List<String> imm = strings(e.optJSONArray("immune"));
            if (!imm.isEmpty()) y = chipRow(c, in, y, u, "Immune", imm, 0xFF2A2E3E, 0xFFC0C4D0, true);
            List<String> st = strings(e.optJSONArray("status"));
            if (!st.isEmpty()) y = chipRow(c, in, y, u, "Status", st, 0xFF4A3A0A, 0xFFFFE080, true);
        }
        return y + 10 * u;
    }

    /** Equipped materia per party member: AP toward the next level, gold when mastered. */
    private float drawMateria(Canvas c, RectF in, float y, float u) {
        JSONArray party = state.optJSONArray("party");
        for (int i = 0; party != null && i < party.length(); i++) {
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            if (i > 0) y += 16 * u;
            String name = m.optString("name");
            float nw = measure(name, 36 * u);
            label(c, name, in.left, y + 40 * u, 36 * u, WHITE, Paint.Align.LEFT);
            List<String> eq = new ArrayList<>();
            for (String k : new String[] { "wpn", "arm", "acc" }) if (!m.optString(k).isEmpty()) eq.add(m.optString(k));
            fitLabel(c, android.text.TextUtils.join(" · ", eq), in.right, y + 38 * u, 24 * u, in.width() - nw - 30 * u, LABEL, Paint.Align.RIGHT);
            y += 54 * u;
            JSONArray mats = m.optJSONArray("mat");
            if (mats == null || mats.length() == 0) {
                label(c, "No materia", in.left, y + 34 * u, 28 * u, DIM, Paint.Align.LEFT);
                y += 50 * u;
                continue;
            }
            for (int k = 0; k < mats.length(); k++) {
                JSONObject t = mats.optJSONObject(k);
                if (t == null) continue;
                long ap = t.optLong("ap"), nx = t.optLong("nx");
                String right;
                int rc = WHITE;
                double frac;
                if (nx == -1) { right = "mastered"; rc = GOLD; frac = 1; }
                else if (nx < 0) { right = "-"; rc = DIM; frac = 0; }
                else { right = grouped(ap) + " / " + grouped(nx) + " AP"; frac = (double) ap / Math.max(1, nx); }
                String lv = t.optInt("lvs") > 1 ? "  Lv " + t.optInt("lv") : "";
                float rw = measure(right, 28 * u);
                fitLabel(c, t.optString("n") + lv, in.left, y + 32 * u, 30 * u, in.width() - rw - 20 * u, WHITE, Paint.Align.LEFT);
                label(c, right, in.right, y + 32 * u, 28 * u, rc, Paint.Align.RIGHT);
                if (nx == -1) bar(c, in.left, y + 44 * u, in.width(), 9 * u, 1, 0xFFC09020, 0xFFF5D86A);
                else bar(c, in.left, y + 44 * u, in.width(), 9 * u, frac, 0xFF2F6FD8, 0xFF7FC8FF);
                y += 64 * u;
            }
        }
        return y + 10 * u;
    }

    /** Items (with counts) or key items, in two columns. */
    /** FF8: a member's name as a section title in the panels below. */
    private float memberTitle(Canvas c, RectF in, float y, float u, String name) {
        label(c, name, in.left, y + 40 * u, 34 * u, GOLD, Paint.Align.LEFT);
        divider(c, in, y + 54 * u, u);
        return y + 60 * u;
    }

    /** FF8: each party member's junctioned GFs and the magic on each stat. */
    private float drawJunction(Canvas c, RectF in, float y, float u) {
        JSONArray party = state.optJSONArray("party");
        for (int i = 0; party != null && i < party.length(); i++) {
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            y = memberTitle(c, in, y, u, m.optString("name"));
            y = chipRow(c, in, y, u, "GF", strings(m.optJSONArray("gf")), 0xFF3A2A5A, 0xFFD8C8FF, true);
            JSONArray jx = m.optJSONArray("jx");
            List<String> js = new ArrayList<>();
            for (int k = 0; jx != null && k < jx.length(); k++) {
                JSONObject o = jx.optJSONObject(k);
                if (o != null) js.add(o.optString("s") + " " + o.optString("n"));
            }
            y = chipRow(c, in, y, u, "Junction", js, 0xFF1E3A5A, 0xFFB8D8FF, true);
            y += 12 * u;
        }
        return y;
    }

    /** FF8: each party member's magic stock (up to 32 spells, 100 each). */
    private float drawMagic(Canvas c, RectF in, float y, float u) {
        JSONArray party = state.optJSONArray("party");
        for (int i = 0; party != null && i < party.length(); i++) {
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            y = memberTitle(c, in, y, u, m.optString("name"));
            JSONArray mag = m.optJSONArray("mag");
            if (mag == null || mag.length() == 0) {
                label(c, "No magic", in.left, y + 40 * u, 28 * u, DIM, Paint.Align.LEFT);
                y += 60 * u;
            } else y = drawList(c, in, y, u, mag, true);
            y += 8 * u;
        }
        return y;
    }

    /** FF8: the GFs the party has, with their HP and EXP. */
    private float drawGfs(Canvas c, RectF in, float y, float u) {
        JSONArray gfs = state.optJSONArray("gfs");
        if (gfs == null || gfs.length() == 0) {
            label(c, "No GFs yet", in.centerX(), in.top + 70 * u, 32 * u, DIM, Paint.Align.CENTER);
            return y + 100 * u;
        }
        float rowH = 58 * u;
        for (int i = 0; i < gfs.length(); i++) {
            JSONObject g = gfs.optJSONObject(i);
            if (g == null) continue;
            fitLabel(c, g.optString("name"), in.left, y + 40 * u, 32 * u, in.width() * 0.45f, WHITE, Paint.Align.LEFT);
            label(c, "HP " + g.optInt("hp") + "   EXP " + grouped(g.optLong("exp")), in.right, y + 40 * u, 26 * u, LIGHT, Paint.Align.RIGHT);
            fill.setShader(null);
            fill.setColor(0x18FFFFFF);
            c.drawRect(in.left, y + rowH - 2 * u, in.right, y + rowH, fill);
            y += rowH;
        }
        return y + 10 * u;
    }

    /** FF8: Triple Triad: the record, then the cards held (rare ones in blue). */
    private float drawCards(Canvas c, RectF in, float y, float u) {
        JSONObject tt = state.optJSONObject("tt");
        if (tt != null) {
            String rec = "Won " + tt.optInt("wins") + " · lost " + tt.optInt("losses") + " · draws " + tt.optInt("draws");
            label(c, tt.optInt("total") + " cards, " + tt.optInt("kinds") + " kinds, " + tt.optInt("rare") + " rare", in.left, y + 40 * u, 30 * u, GOLD, Paint.Align.LEFT);
            label(c, rec, in.left, y + 82 * u, 26 * u, LIGHT, Paint.Align.LEFT);
            divider(c, in, y + 98 * u, u);
            y += 104 * u;
        }
        JSONArray cards = state.optJSONArray("cards");
        if (cards == null || cards.length() == 0) {
            label(c, "No cards yet", in.left, y + 40 * u, 28 * u, DIM, Paint.Align.LEFT);
            return y + 60 * u;
        }
        return drawList(c, in, y, u, cards, true);
    }

    private float drawList(Canvas c, RectF in, float y, float u, JSONArray a, boolean counts) {
        int n = a == null ? 0 : a.length();
        if (n == 0) {
            label(c, counts ? "No items" : "No key items", in.centerX(), in.top + 70 * u, 32 * u, DIM, Paint.Align.CENTER);
            return y + 100 * u;
        }
        int cols = in.width() > 560 * u ? 2 : 1;
        float gap = 36 * u, cw = (in.width() - gap * (cols - 1)) / cols, rowH = 52 * u;
        int rows = (n + cols - 1) / cols;
        for (int i = 0; i < n; i++) {
            int col = i / rows, row = i % rows;       // down the first column, then the next
            float x = in.left + col * (cw + gap), ry = y + row * rowH;
            String name;
            int qty = -1, color = WHITE;
            if (counts) {
                JSONArray it = a.optJSONArray(i);
                if (it == null) continue;
                name = it.optString(0);
                qty = it.optInt(1);
                if (it.optInt(2) == 1) color = 0xFFB8D0FF;    // weapons, armor, accessories
            } else name = a.optString(i);
            float qw = qty >= 0 ? measure(String.valueOf(qty), 28 * u) + 12 * u : 0;
            fitLabel(c, name, x, ry + 36 * u, 29 * u, cw - qw, color, Paint.Align.LEFT);
            if (qty >= 0) label(c, String.valueOf(qty), x + cw, ry + 36 * u, 28 * u, LIGHT, Paint.Align.RIGHT);
            fill.setShader(null);
            fill.setColor(0x18FFFFFF);
            c.drawRect(x, ry + rowH - 2 * u, x + cw, ry + rowH, fill);
        }
        return y + rows * rowH + 10 * u;
    }

    // ---- FF8's area map (Map tab; Auto while walking) -----------------------------------------
    // The shapes of the field the party is in come from nativeMap() when the snapshot's map
    // revision changes (src/ffnx_port/fieldmap_ff8.cpp): [kind, 0, coords..., label?] with kind
    // 0 floor triangle, 9 wall edge, 8 exit line (label: where it leads). The snapshot's "map"
    // has the player p:[x, z, degrees] and pts:[[kind, x, z, state]]: 6 draw point (state 1: empty), 7 save
    // point, 10 something to find, 11 a card player, 12 something else that answers.
    // Map units: +x right, +z up (the field camera's view, turned flat).
    // Levels (FF7Recomp 2.0.62): "lv" gives each shape's level, "levels" their heights (the walkmesh's
    // pieces, which meet only by ladders, jumps or scripts), and shapes of kind 12 are a ladder's end
    // (the second value: 1 it goes up from there, 2 down). Levels whose heights overlap (120 units to
    // spare) are one group. The live "lv" is the player's level, "plv" each point's. The player's
    // group is drawn as always, the others faint under it.
    private static native String nativeMap();
    private int fmRev = -1;
    JSONObject fmGeo;                                   // these without "private" are read by DsView too
    final android.graphics.Path fmFloor = new android.graphics.Path();
    private final android.graphics.Path fmScreen = new android.graphics.Path();
    float[] fmWalls = new float[0];
    final List<android.graphics.Path> fmFloors = new ArrayList<>();   // each group's floor
    final List<float[]> fmWallsOf = new ArrayList<>();                // each group's walls
    final List<Integer> fmExitGroup = new ArrayList<>();
    final List<float[]> fmLadders = new ArrayList<>();                // x, z, way (1 up, 2 down), group
    int fmGroups = 1;
    private int[] fmLevelGroup = new int[0];
    private float[] fmGroupMid = { 0 };
    int fmMe = -1;                                                    // the player's group, -1 not known or one group
    /** Group g against the player's: 1 above, -1 below, 0 the same or not known. */
    int fmAbove(int g) {
        if (fmMe < 0 || g < 0 || g == fmMe || g >= fmGroupMid.length || fmMe >= fmGroupMid.length) return 0;
        return fmGroupMid[g] > fmGroupMid[fmMe] ? 1 : -1;
    }
    /** The group of live point i (the snapshot's map.plv), -1 not known. */
    int fmPointGroup(JSONObject m, int i) {
        JSONArray pl = m == null ? null : m.optJSONArray("plv");
        int lv = pl == null ? -1 : pl.optInt(i, -1);
        return lv >= 0 && lv < fmLevelGroup.length ? fmLevelGroup[lv] : -1;
    }
    private float[] fmWallsScr = new float[0];
    final List<float[]> fmExits = new ArrayList<>();
    final List<String> fmExitLabels = new ArrayList<>();
    private String fmName = "";
    float fmMinX, fmMaxX, fmMinZ, fmMaxZ;
    private float fmFx0, fmFx1, fmFz0, fmFz1;   // the field's bounds; the eased framing
    private boolean fmFramed;
    boolean fmHavePlayer;
    float fmTx, fmTz;
    private float fmPx, fmPz, fmDeg;          // the player, shown (eased) and reported
    private long fmRoomAt, fmLastDraw, fmLastTrail;
    private final float[] fmTrail = new float[2 * 40];
    private int fmTrailN, fmTrailHead;
    private final android.graphics.Matrix fmMatrix = new android.graphics.Matrix();

    private void fieldMapPoll() {
        JSONObject m = state.optJSONObject("map");
        if (m == null) return;
        int rev = m.optInt("rev", -1);
        if (rev != fmRev) {
            fmRev = rev;
            try { loadFieldMap(new JSONObject(nativeMap())); } catch (Throwable e) { fmGeo = null; }
            if (fmGeo != null) WorldPlaces8.entered(fmGeo.optString("id"), state.optInt("time"), prefs);   // been here (world map names)
        }
        JSONArray p = m.optJSONArray("p");
        int lv = m.optInt("lv", -1);                    // kept while the menu hides the player
        if (lv >= 0) fmMe = fmGroups > 1 && lv < fmLevelGroup.length ? fmLevelGroup[lv] : -1;
        if (p != null && p.length() >= 3) {
            fmTx = p.optInt(0); fmTz = p.optInt(1); fmDeg = p.optInt(2);
            if (!fmHavePlayer) { fmPx = fmTx; fmPz = fmTz; }
            fmHavePlayer = true;
        } else fmHavePlayer = false;
    }

    private void loadFieldMap(JSONObject g) {
        JSONArray s = g.optJSONArray("s");
        if (s == null || s.length() == 0) { fmGeo = null; return; }
        fmFloor.reset();
        fmExits.clear(); fmExitLabels.clear(); fmExitGroup.clear(); fmLadders.clear(); fmFloors.clear(); fmWallsOf.clear();
        List<Float> walls = new ArrayList<>();
        // levels into groups: height ranges that overlap, with 120 units to spare
        JSONArray lvs = g.optJSONArray("levels"), lvOf = g.optJSONArray("lv");
        int nl = lvs == null ? 0 : lvs.length();
        int[] grp = new int[nl];
        float[][] rg = new float[nl][2];
        for (int i = 0; i < nl; i++) { JSONArray r2 = lvs.optJSONArray(i); rg[i][0] = r2 == null ? 0 : r2.optInt(0); rg[i][1] = r2 == null ? 0 : r2.optInt(1); grp[i] = i; }
        for (boolean ch = true; ch; ) {
            ch = false;
            for (int i = 0; i < nl; i++) for (int j = 0; j < nl; j++)
                if (grp[i] != grp[j] && rg[i][0] - 120 <= rg[j][1] && rg[j][0] - 120 <= rg[i][1]) {
                    int a = Math.min(grp[i], grp[j]), b2 = Math.max(grp[i], grp[j]);
                    for (int k = 0; k < nl; k++) if (grp[k] == b2) grp[k] = a;
                    ch = true;
                }
        }
        java.util.Map<Integer, Integer> num = new java.util.HashMap<>();
        for (int i = 0; i < nl; i++) { Integer n = num.get(grp[i]); if (n == null) num.put(grp[i], n = num.size()); grp[i] = n; }
        fmGroups = Math.max(1, num.size());
        fmGroupMid = new float[fmGroups];
        float[] glo = new float[fmGroups], ghi = new float[fmGroups];
        java.util.Arrays.fill(glo, Float.MAX_VALUE); java.util.Arrays.fill(ghi, -Float.MAX_VALUE);
        for (int i = 0; i < nl; i++) { glo[grp[i]] = Math.min(glo[grp[i]], rg[i][0]); ghi[grp[i]] = Math.max(ghi[grp[i]], rg[i][1]); }
        for (int k = 0; k < fmGroups && nl > 0; k++) fmGroupMid[k] = (glo[k] + ghi[k]) / 2;
        fmLevelGroup = grp;
        fmMe = -1;
        List<List<Float>> wallsG = new ArrayList<>();
        for (int k = 0; k < fmGroups; k++) { fmFloors.add(new android.graphics.Path()); wallsG.add(new ArrayList<>()); }
        float ax = 1e9f, bx = -1e9f, az = 1e9f, bz = -1e9f;
        for (int i = 0; i < s.length(); i++) {
            JSONArray e = s.optJSONArray(i);
            if (e == null) continue;
            int kind = e.optInt(0), lv = lvOf == null ? -1 : lvOf.optInt(i, -1), gr = lv >= 0 && lv < nl ? grp[lv] : -1;
            if (kind == 0 && e.length() >= 8) {
                android.graphics.Path fp = fmFloors.get(Math.max(0, gr));
                for (int k = 0; k < 3; k++) {
                    float x = e.optInt(2 + 2 * k), z = e.optInt(3 + 2 * k);
                    if (k == 0) { fmFloor.moveTo(x, -z); fp.moveTo(x, -z); } else { fmFloor.lineTo(x, -z); fp.lineTo(x, -z); }
                    ax = Math.min(ax, x); bx = Math.max(bx, x); az = Math.min(az, z); bz = Math.max(bz, z);
                }
                fmFloor.close();
                fp.close();
            } else if (kind == 9 && e.length() >= 6) {
                for (int k = 2; k < 6; k++) { walls.add((float) e.optInt(k)); wallsG.get(Math.max(0, gr)).add((float) e.optInt(k)); }
            } else if (kind == 8 && e.length() >= 6) {
                fmExits.add(new float[] { e.optInt(2), e.optInt(3), e.optInt(4), e.optInt(5) });
                fmExitLabels.add(e.length() > 6 ? e.optString(6) : "");
                fmExitGroup.add(gr);
            } else if (kind == 12 && e.length() >= 4) {
                fmLadders.add(new float[] { e.optInt(2), e.optInt(3), e.optInt(1), gr });
            }
        }
        if (ax > bx) { fmGeo = null; return; }
        fmWalls = new float[walls.size()];
        for (int i = 0; i < fmWalls.length; i++) fmWalls[i] = walls.get(i);
        for (List<Float> wg : wallsG) {
            float[] a = new float[wg.size()];
            for (int i = 0; i < a.length; i++) a[i] = wg.get(i);
            fmWallsOf.add(a);
        }
        fmWallsScr = new float[fmWalls.length];
        float pad = Math.max(bx - ax, bz - az) * 0.08f + 80;
        fmMinX = ax - pad; fmMaxX = bx + pad; fmMinZ = az - pad; fmMaxZ = bz + pad;
        if (!fmFramed) { fmFx0 = fmMinX; fmFx1 = fmMaxX; fmFz0 = fmMinZ; fmFz1 = fmMaxZ; fmFramed = true; }
        fmGeo = g;
        fmName = g.optString("name", "");
        fmRoomAt = System.nanoTime();
        fmTrailN = 0;
        fmHavePlayer = false;
    }

    /** Where the story goes on: a yellow diamond with "!" (FF7Recomp 2.0.65's marker, kind 13). */
    private void drawStoryMark(Canvas c, float X, float Y, float u) {
        android.graphics.Path d = new android.graphics.Path();
        d.moveTo(X, Y - 14 * u); d.lineTo(X + 12 * u, Y); d.lineTo(X, Y + 14 * u); d.lineTo(X - 12 * u, Y); d.close();
        fill.setShader(null);
        fill.setColor(0xFFFFE85A);
        c.drawPath(d, fill);
        stroke.setStrokeWidth(2.5f * u);
        stroke.setColor(0xFF281C00);
        c.drawPath(d, stroke);
        fill.setColor(0xFF281C00);
        c.drawRect(X - 1.8f * u, Y - 8 * u, X + 1.8f * u, Y + 2 * u, fill);
        c.drawCircle(X, Y + 6 * u, 2.2f * u, fill);
    }

    /** A small yellow arrowhead: up a level (or down). */
    private void drawStep(Canvas c, float x, float y, float u, boolean up) {
        android.graphics.Path t = new android.graphics.Path();
        float h = up ? -7 * u : 7 * u;
        t.moveTo(x, y + h); t.lineTo(x + 8 * u, y - h); t.lineTo(x - 8 * u, y - h); t.close();
        fill.setShader(null);
        fill.setColor(0xFFFFE85A);
        c.drawPath(t, fill);
        stroke.setStrokeWidth(1.5f * u);
        stroke.setColor(0xFF281C00);
        c.drawPath(t, stroke);
    }

    /** A ladder's end: gold rails and rungs, with the way it goes (1 up, 2 down). */
    private void drawLadderIcon(Canvas c, float X, float Y, float u, int way, float alpha) {
        int al = (int) (255 * alpha);
        fill.setShader(null);
        fill.setColor(Color.argb(al, 60, 40, 8));
        c.drawRoundRect(new RectF(X - 10 * u, Y - 14 * u, X + 10 * u, Y + 14 * u), 4 * u, 4 * u, fill);
        fill.setColor(Color.argb(al, 245, 200, 74));
        c.drawRect(X - 7 * u, Y - 12 * u, X - 4 * u, Y + 12 * u, fill);
        c.drawRect(X + 4 * u, Y - 12 * u, X + 7 * u, Y + 12 * u, fill);
        for (int k = -1; k <= 2; k++) c.drawRect(X - 5 * u, Y + (k * 7 - 4) * u, X + 5 * u, Y + (k * 7 - 2) * u, fill);
        if (way != 0) drawStep(c, X, way == 1 ? Y - 24 * u : Y + 24 * u, u, way == 1);
    }

    private void drawFieldMap(Canvas c, RectF in, float u) {
        if ("world".equals(state.optString("mode"))) { drawWorld8(c, in, u); return; }
        if (fmGeo == null) {
            label(c, "The map appears when the party is on a field", in.centerX(), in.top + 70 * u, 28 * u, DIM, Paint.Align.CENTER);
            return;
        }
        long now = System.nanoTime();
        float dt = fmLastDraw == 0 ? 0.016f : Math.min(0.1f, (now - fmLastDraw) / 1e9f);
        fmLastDraw = now;
        float T = (now % 1_000_000_000_000L) / 1e9f;
        // ease the framing between fields, and the player between snapshots
        float k = Math.min(1, dt * 4);
        fmFx0 += (fmMinX - fmFx0) * k; fmFx1 += (fmMaxX - fmFx1) * k; fmFz0 += (fmMinZ - fmFz0) * k; fmFz1 += (fmMaxZ - fmFz1) * k;
        float pk = Math.min(1, dt * 10);
        fmPx += (fmTx - fmPx) * pk; fmPz += (fmTz - fmPz) * pk;
        RectF v = new RectF(in.left, in.top + 4 * u, in.right, in.bottom - 4 * u);
        float sc = Math.min(v.width() / (fmFx1 - fmFx0), v.height() / (fmFz1 - fmFz0));
        final float ox = v.centerX() - (fmFx0 + fmFx1) / 2 * sc, oz = v.centerY() + (fmFz0 + fmFz1) / 2 * sc;
        float fade = Math.min(1, (now - fmRoomAt) / 4e8f);

        fill.setShader(null);
        fill.setColor(0x9C120804);                     // a dark backdrop, so the floor reads on the window
        c.drawRoundRect(v, 12 * u, 12 * u, fill);
        c.save();
        c.clipRect(v);
        // floor: one path, so the triangles' shared edges leave no seams
        fmMatrix.setScale(sc, sc);
        fmMatrix.postTranslate(ox, oz);
        // levels: the other floors faint and under yours, yours as always; walls the walkmesh's outer edges
        final int me = fmGroups > 1 ? fmMe : -1;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        for (int pass = 0; pass < 2; pass++) for (int g = 0; g < fmFloors.size(); g++) {
            boolean mine = me < 0 || g == me;
            if (mine != (pass == 1)) continue;
            fmFloors.get(g).transform(fmMatrix, fmScreen);
            fill.setShader(null);
            fill.setColor(mine ? Color.argb((int) (235 * fade), 0x7A, 0x46, 0x1E) : Color.argb((int) (150 * fade), 0x3C, 0x24, 0x10));
            c.drawPath(fmScreen, fill);
            float[] wl = fmWallsOf.get(g);
            if (fmWallsScr.length < wl.length) fmWallsScr = new float[wl.length];
            for (int i = 0; i + 1 < wl.length; i += 2) { fmWallsScr[i] = ox + wl[i] * sc; fmWallsScr[i + 1] = oz - wl[i + 1] * sc; }
            stroke.setStrokeWidth((mine ? 3 : 2) * u);
            stroke.setColor(Color.argb((int) ((mine ? 230 : 80) * fade), 0xFF, 0xD9, 0xA8));
            c.drawLines(fmWallsScr, 0, wl.length, stroke);
        }
        // exits: breathing cyan gates, labelled with where they lead
        float br = 0.6f + 0.4f * (float) Math.sin(T * 2.5);
        for (int i = 0; i < fmExits.size(); i++) {
            float[] e = fmExits.get(i);
            float x1 = ox + e[0] * sc, y1 = oz - e[1] * sc, x2 = ox + e[2] * sc, y2 = oz - e[3] * sc;
            int way = fmAbove(fmExitGroup.get(i));
            float ef = way != 0 ? fade * 0.45f : fade;   // on another level: fainter, with the way to it
            stroke.setStrokeWidth(14 * u);
            stroke.setColor(Color.argb((int) (90 * br * ef), 0x60, 0xE0, 0xFF));
            c.drawLine(x1, y1, x2, y2, stroke);
            stroke.setStrokeWidth(5 * u);
            stroke.setColor(Color.argb((int) (255 * ef), 0x80, 0xEC, 0xFF));
            c.drawLine(x1, y1, x2, y2, stroke);
            if (way != 0) drawStep(c, (x1 + x2) / 2, (y1 + y2) / 2 - 20 * u, u, way > 0);
        }
        // ladder ends on your level, with the way they go
        for (float[] l : fmLadders) {
            if (me >= 0 && (int) l[3] != me) continue;
            drawLadderIcon(c, ox + l[0] * sc, oz - l[1] * sc, u, (int) l[2], fade);
        }
        // the labels after the gates, so no gate covers one; kept inside the panel
        for (int i = 0; i < fmExits.size(); i++) {
            String lab = fmExitLabels.get(i);
            if (lab.isEmpty()) continue;
            float[] e = fmExits.get(i);
            float mx = ox + (e[0] + e[2]) / 2 * sc, my = oz - (e[1] + e[3]) / 2 * sc;
            String s = "→ " + lab;
            float size = 24 * u, w = measure(s, size);
            float lx = Math.max(v.left + 6 * u, Math.min(v.right - w - 6 * u, mx - w / 2));
            float ly = my < v.centerY() ? my + 34 * u : my - 16 * u;   // inward, away from the edge
            ly = Math.max(v.top + 28 * u, Math.min(v.bottom - 8 * u, ly));
            fill.setColor(Color.argb((int) (170 * fade), 0x10, 0x08, 0x04));
            c.drawRoundRect(new RectF(lx - 8 * u, ly - 26 * u, lx + w + 8 * u, ly + 8 * u), 9 * u, 9 * u, fill);
            label(c, s, lx, ly, size, Color.argb((int) (255 * fade), 0xB0, 0xF2, 0xFF), Paint.Align.LEFT);
        }
        // draw points (pink diamonds) and save points (blue rings)
        JSONObject m = state.optJSONObject("map");
        JSONArray pts = m != null ? m.optJSONArray("pts") : null;
        boolean anyDraw = false, anySave = false, anyFind = false, anyCards = false, anyTalk = false, anyStory = false;
        // the small dots first, under everything else
        for (int i = 0; pts != null && i < pts.length(); i++) {
            JSONArray q = pts.optJSONArray(i);
            if (q == null || q.optInt(0) != 12) continue;
            if (fmAbove(fmPointGroup(m, i)) != 0) continue;   // people on another level: not shown
            anyTalk = true;
            float X = ox + q.optInt(1) * sc, Y = oz - q.optInt(2) * sc;
            fill.setColor(0xE6FFF3E0);
            c.drawCircle(X, Y, 5.5f * u, fill);
            stroke.setStrokeWidth(2 * u);
            stroke.setColor(0xFF2A1408);
            c.drawCircle(X, Y, 5.5f * u, stroke);
        }
        for (int i = 0; pts != null && i < pts.length(); i++) {
            JSONArray q = pts.optJSONArray(i);
            if (q == null) continue;
            int kind = q.optInt(0);
            float X = ox + q.optInt(1) * sc, Y = oz - q.optInt(2) * sc;
            boolean elsewhere = fmAbove(fmPointGroup(m, i)) != 0;   // on another level: faint
            if (elsewhere && kind == 12) continue;
            if (elsewhere) c.saveLayerAlpha(X - 60 * u, Y - 60 * u, X + 60 * u, Y + 60 * u, 90);
            float ph = (T * 0.8f + i * 0.31f) % 1f;
            if (kind == 13) {          // the story goes on here (a scene walked into): a yellow sign with "!"
                anyStory = true;
                float gl = 0.5f + 0.5f * (float) Math.sin(T * 3.4 + i);
                fill.setColor(Color.argb((int) (60 + 80 * gl), 0xFF, 0xE8, 0x5A));
                c.drawCircle(X, Y, (16 + 8 * gl) * u, fill);
                drawStoryMark(c, X, Y, u);
            } else if (kind == 10) {          // something to find: a gold dot with a glow
                anyFind = true;
                float gl = 0.5f + 0.5f * (float) Math.sin(T * 3 + i);
                fill.setColor(Color.argb((int) (50 + 70 * gl), 0xFF, 0xD2, 0x4A));
                c.drawCircle(X, Y, (15 + 7 * gl) * u, fill);
                fill.setColor(0xFFFFD24A);
                c.drawCircle(X, Y, 9 * u, fill);
                stroke.setStrokeWidth(2.5f * u);
                stroke.setColor(0xFF2A1408);
                c.drawCircle(X, Y, 9 * u, stroke);
            } else if (kind == 11) {   // a card player: a little card
                anyCards = true;
                c.save();
                c.rotate(-10, X, Y);
                RectF card = new RectF(X - 8 * u, Y - 11 * u, X + 8 * u, Y + 11 * u);
                fill.setColor(0xFF58D68A);
                c.drawRoundRect(card, 3 * u, 3 * u, fill);
                stroke.setStrokeWidth(2.5f * u);
                stroke.setColor(0xFF10301C);
                c.drawRoundRect(card, 3 * u, 3 * u, stroke);
                c.restore();
            } else if (kind == 6 && q.optInt(3) == 1) {   // a draw point with nothing left: its outline
                anyDraw = true;
                android.graphics.Path d = new android.graphics.Path();
                d.moveTo(X, Y - 14 * u); d.lineTo(X + 10 * u, Y); d.lineTo(X, Y + 14 * u); d.lineTo(X - 10 * u, Y); d.close();
                stroke.setStrokeWidth(3 * u);
                stroke.setColor(0xB0F0A0FF);
                c.drawPath(d, stroke);
            } else if (kind == 6) {
                anyDraw = true;
                fill.setColor(Color.argb((int) (120 * (1 - ph)), 0xE8, 0x70, 0xFF));
                c.drawCircle(X, Y, (12 + 20 * ph) * u, fill);
                android.graphics.Path d = new android.graphics.Path();
                d.moveTo(X, Y - 15 * u); d.lineTo(X + 11 * u, Y); d.lineTo(X, Y + 15 * u); d.lineTo(X - 11 * u, Y); d.close();
                fill.setColor(0xFFF0A0FF);
                c.drawPath(d, fill);
            } else if (kind == 7) {
                anySave = true;
                fill.setColor(Color.argb((int) (120 * (1 - ph)), 0x50, 0xA8, 0xFF));
                c.drawCircle(X, Y, (14 + 20 * ph) * u, fill);
                stroke.setStrokeWidth(4 * u);
                stroke.setColor(0xFF9CD0FF);
                c.drawCircle(X, Y, 12 * u, stroke);
                fill.setColor(0xFFE8F4FF);
                c.drawCircle(X, Y, 5 * u, fill);
            }
            if (elsewhere) c.restore();
        }
        // the player: trail, facing cone, pulsing ring
        if (fmHavePlayer) {
            if (now - fmLastTrail > 250_000_000L) {
                fmLastTrail = now;
                int last = (fmTrailHead + fmTrailN - 1) % 40;
                if (fmTrailN == 0 || Math.hypot(fmTrail[2 * last] - fmPx, fmTrail[2 * last + 1] - fmPz) > 40) {
                    int at = (fmTrailHead + fmTrailN) % 40;
                    fmTrail[2 * at] = fmPx; fmTrail[2 * at + 1] = fmPz;
                    if (fmTrailN < 40) fmTrailN++; else fmTrailHead = (fmTrailHead + 1) % 40;
                }
            }
            for (int i = 0; i < fmTrailN; i++) {
                int at = (fmTrailHead + i) % 40;
                fill.setColor(Color.argb((int) (40 + 150f * i / Math.max(1, fmTrailN)), 0xFF, 0x60, 0x50));
                c.drawCircle(ox + fmTrail[2 * at] * sc, oz - fmTrail[2 * at + 1] * sc, 4 * u, fill);
            }
            float X = ox + fmPx * sc, Y = oz - fmPz * sc;
            double a = Math.toRadians(fmDeg);
            float fx = (float) Math.sin(a), fz = (float) Math.cos(a);   // 0 = up, clockwise
            float cone = 90 * u;
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(X, Y);
            for (int j = -10; j <= 10; j++) {
                double aa = a + Math.toRadians(j * 3.5);
                path.lineTo(X + (float) Math.sin(aa) * cone, Y - (float) Math.cos(aa) * cone);
            }
            path.close();
            fill.setShader(new android.graphics.RadialGradient(X, Y, cone, 0x80FF5040, 0x00FF5040, android.graphics.Shader.TileMode.CLAMP));
            c.drawPath(path, fill);
            fill.setShader(null);
            float ph = (T * 0.9f) % 1f;
            stroke.setStrokeWidth(3 * u);
            stroke.setColor(Color.argb((int) (255 * (1 - ph)), 0xFF, 0x50, 0x40));
            c.drawCircle(X, Y, (14 + 30 * ph) * u, stroke);
            fill.setColor(Color.WHITE);
            c.drawCircle(X, Y, 12 * u, fill);
            fill.setColor(0xFFE02828);
            c.drawCircle(X, Y, 8.5f * u, fill);
            path.reset();
            path.moveTo(X + fx * 22 * u, Y - fz * 22 * u);
            path.lineTo(X - fz * 7 * u + fx * 9 * u, Y - fx * 7 * u - fz * 9 * u);
            path.lineTo(X + fz * 7 * u + fx * 9 * u, Y + fx * 7 * u - fz * 9 * u);
            path.close();
            fill.setColor(Color.WHITE);
            c.drawPath(path, fill);
        }
        c.restore();
        stroke.setStyle(Paint.Style.STROKE);
        // the place banner: slides in on a new field, then settles small in the corner
        String name = fmName.isEmpty() ? state.optString("loc", "") : fmName;
        if (!name.isEmpty()) {
            float age = (now - fmRoomAt) / 1e9f;
            float big = age < 2.2f ? 1 : Math.max(0, 1 - (age - 2.2f) / 0.5f), slide = Math.min(1, age / 0.35f);
            float size = (26 + 14 * big) * u, w = measure(name, size);
            float bx = v.right - w - 30 * u, by = v.top + 6 * u - (1 - slide) * 30 * u;
            fill.setColor(Color.argb((int) (200 * slide), 0x14, 0x08, 0x03));
            c.drawRoundRect(new RectF(bx - 14 * u, by, v.right - 6 * u, by + size + 18 * u), 12 * u, 12 * u, fill);
            label(c, name, bx, by + size + 4 * u, size, Color.argb((int) (255 * slide), 0xFF, 0xE3, 0xA0), Paint.Align.LEFT);
        }
        // the legend, bottom left
        List<String> legend = new ArrayList<>();
        legend.add("You");
        if (!fmExits.isEmpty()) legend.add("Exit");
        if (anyDraw) legend.add("Draw point");
        if (anySave) legend.add("Save point");
        if (anyFind) legend.add("Find");
        if (anyCards) legend.add("Card player");
        if (anyTalk) legend.add("Talk or look");
        if (anyStory) legend.add("Story");
        float lx = v.left + 10 * u, ly = v.bottom - 12 * u, size = 22 * u;
        float lw = 12 * u;
        for (String s : legend) lw += 30 * u + measure(s, size) + 18 * u;
        if (lw > v.width() - 20 * u) {                 // a full one: smaller, to fit across
            float f = (v.width() - 20 * u) / lw;
            size *= f; lw = 12 * u;
            for (String s : legend) lw += 30 * u * f + measure(s, size) + 18 * u * f;
        }
        float lk = size / (22 * u);
        fill.setColor(0xB0140803);
        c.drawRoundRect(new RectF(lx, ly - 34 * u, lx + lw, ly + 6 * u), 10 * u, 10 * u, fill);
        float x = lx + 12 * u, cy = ly - 14 * u;
        for (String s : legend) {
            int col = s.equals("You") ? 0xFFE02828 : s.equals("Exit") ? 0xFF80ECFF : s.equals("Draw point") ? 0xFFF0A0FF
                    : s.equals("Find") ? 0xFFFFD24A : s.equals("Card player") ? 0xFF58D68A : s.equals("Talk or look") ? 0xFFFFF3E0
                    : s.equals("Story") ? 0xFFFFE85A : 0xFF9CD0FF;
            fill.setColor(col);
            c.drawCircle(x + 9 * u * lk, cy, (s.equals("Talk or look") ? 5.5f : 8) * u * lk, fill);
            label(c, s, x + 26 * u * lk, ly - 6 * u, size, LIGHT, Paint.Align.LEFT);
            x += 30 * u * lk + measure(s, size) + 18 * u * lk;
        }
        postInvalidateDelayed(33);   // the markers breathe and the player glides
    }

    // ---- FF8's world map (#34): WorldMap8's picture, the party live on it -----------------------
    // The snapshot's "wmap":{"p":[x, z, deg]} is where the party is (x east, z south, world units
    // as WorldMap8's; deg 0 = north, clockwise). Close up, the view follows the party; a tap
    // shows the whole world (and back).
    private final RectF wmBox = new RectF();
    private boolean wmWhole;
    private float wmCx = -1, wmCz, wmSpan, wmPx = -1, wmPz, wmDeg;
    private long wmLastDraw;
    private final android.graphics.Matrix wmMatrix = new android.graphics.Matrix();

    private static native String nativeWorldPlaces();
    /** WorldPlaces8's list (JSON, "" while the game reads it). */
    static String worldPlacesJson() { return nativeWorldPlaces(); }

    /** The towns and places (WorldPlaces8): marks by kind, names wherever one fits, never over the party. */
    private void drawWorldPlaces(Canvas c, RectF v, float ox, float oz, float sc, float u, boolean close, float px, float py) {
        WorldPlaces8.Place[] all = WorldPlaces8.all();
        int n = all.length;
        if (n == 0) return;
        int story = state.optInt("sc"), time = state.optInt("time");
        WorldPlaces8.Place[] ps = WorldPlaces8.seen(all, story, time, prefs);   // no name where this save hasn't been
        int next = WorldPlaces8.next(all, story);
        float size = (close ? 26 : 20) * u, r = (close ? 9 : 6.5f) * u;
        float[] sx = new float[n], sy = new float[n], w = new float[n];
        for (int i = 0; i < n; i++) { sx[i] = ox + ps[i].x * sc; sy[i] = oz + ps[i].z * sc; w[i] = measure(ps[i].name, size); }
        List<float[]> busy = new ArrayList<>();
        busy.add(new float[] { v.right - 330 * u, v.top, v.right, v.top + 48 * u });     // the place's name
        busy.add(new float[] { v.left, v.bottom - 48 * u, v.left + 420 * u, v.bottom });  // what a tap does
        if (!Float.isNaN(px)) busy.add(new float[] { px - 26 * u, py - 26 * u, px + 26 * u, py + 26 * u });
        float[] box = { v.left + 4 * u, v.top + 4 * u, v.right - 4 * u, v.bottom - 4 * u };
        float[][] at = WorldPlaces8.names(ps, sx, sy, w, size, r, box, busy);
        fill.setShader(null);
        for (int i = 0; i < n; i++) {
            if (!v.contains(sx[i], sy[i])) continue;
            float q = ps[i].kind == WorldPlaces8.TOWN ? r : r * 0.75f;
            fill.setColor(0xFF101828);
            c.drawCircle(sx[i], sy[i], q + 2.5f * u, fill);
            fill.setColor(WorldPlaces8.colour(ps[i].kind));
            c.drawCircle(sx[i], sy[i], q, fill);
        }
        if (next >= 0) {                                 // where the story goes next: a yellow ring, or an arrow at the edge
            float nx = sx[next], ny = sy[next];
            float in = 18 * u;
            if (nx > v.left + in && nx < v.right - in && ny > v.top + in && ny < v.bottom - in) {
                float ph = (System.nanoTime() % 1_400_000_000L) / 1.4e9f;
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(4 * u);
                stroke.setColor(Color.argb((int) (255 * (1 - ph)), 0xFF, 0xE8, 0x5A));
                c.drawCircle(nx, ny, r + (8 + 18 * ph) * u, stroke);
                stroke.setColor(0xFFFFE85A);
                c.drawCircle(nx, ny, r + 6 * u, stroke);
            } else {
                float cx = v.centerX(), cy = v.centerY(), dx = nx - cx, dy = ny - cy;
                float t = Math.min((v.width() / 2 - in) / Math.max(1e-3f, Math.abs(dx)), (v.height() / 2 - in) / Math.max(1e-3f, Math.abs(dy)));
                float ax = cx + dx * t, ay = cy + dy * t, a = (float) Math.atan2(dy, dx);
                android.graphics.Path tri = new android.graphics.Path();
                tri.moveTo(ax + (float) Math.cos(a) * 16 * u, ay + (float) Math.sin(a) * 16 * u);
                tri.lineTo(ax + (float) Math.cos(a + 2.5) * 14 * u, ay + (float) Math.sin(a + 2.5) * 14 * u);
                tri.lineTo(ax + (float) Math.cos(a - 2.5) * 14 * u, ay + (float) Math.sin(a - 2.5) * 14 * u);
                tri.close();
                fill.setColor(0xFFFFE85A);
                c.drawPath(tri, fill);
                stroke.setStyle(Paint.Style.STROKE);
                stroke.setStrokeWidth(2 * u);
                stroke.setColor(0xFF281C00);
                c.drawPath(tri, stroke);
            }
        }
        for (int i = 0; i < n; i++) {
            if (at[i] == null) continue;
            float x = at[i][0], y = at[i][1] + size * 0.82f, d = 2 * u;
            for (int k = 0; k < 4; k++) label(c, ps[i].name, x + (k < 2 ? d : -d), y + (k % 2 == 0 ? d : -d), size, 0xFF101828, Paint.Align.LEFT);
            label(c, ps[i].name, x, y, size, ps[i].kind == WorldPlaces8.TOWN ? Color.WHITE : 0xFFD8DCE8, Paint.Align.LEFT);
        }
    }

    private void drawWorld8(Canvas c, RectF in, float u) {
        android.graphics.Bitmap map = worldMap8;
        if (map == null) {
            label(c, "The world map appears after the game files are found", in.centerX(), in.top + 70 * u, 28 * u, DIM, Paint.Align.CENTER);
            return;
        }
        long now = System.nanoTime();
        float dt = wmLastDraw == 0 ? 0.016f : Math.min(0.1f, (now - wmLastDraw) / 1e9f);
        wmLastDraw = now;
        float T = (now % 1_000_000_000_000L) / 1e9f;
        RectF v = new RectF(in.left, in.top + 4 * u, in.right, in.bottom - 4 * u);
        wmBox.set(v);
        JSONObject wm = state.optJSONObject("wmap");
        JSONArray p = wm != null ? wm.optJSONArray("p") : null;
        boolean have = p != null && p.length() >= 2;
        if (have) {
            float tx = p.optInt(0), tz = p.optInt(1);
            if (wmPx < 0 || Math.hypot(tx - wmPx, tz - wmPz) > 30000) { wmPx = tx; wmPz = tz; }   // a jump: no glide
            float pk = Math.min(1, dt * 10);
            wmPx += (tx - wmPx) * pk; wmPz += (tz - wmPz) * pk;
            if (p.length() >= 3) wmDeg = p.optInt(2);
        }
        // the view: the whole world (its open-sea border trimmed), or 7 segments across round the party
        final float W = WorldMap8.WORLD_W, H = WorldMap8.WORLD_H;
        float span, cx, cz;
        if (wmWhole || !have) {
            span = Math.max(0.92f * W, 0.95f * H * v.width() / v.height());
            cx = 0.5f * W; cz = 0.5f * H;
        } else {
            span = 7 * WorldMap8.SEG;
            float spanZ = span * v.height() / v.width();
            cx = Math.max(span / 2, Math.min(W - span / 2, wmPx));
            cz = Math.max(spanZ / 2, Math.min(H - spanZ / 2, wmPz));
        }
        if (wmCx < 0) { wmCx = cx; wmCz = cz; wmSpan = span; }
        float k = Math.min(1, dt * 5);
        wmCx += (cx - wmCx) * k; wmCz += (cz - wmCz) * k; wmSpan += (span - wmSpan) * k;
        float sc = v.width() / wmSpan;                       // screen pixels per world unit
        float ox = v.centerX() - wmCx * sc, oz = v.centerY() - wmCz * sc;

        fill.setShader(null);
        fill.setColor(0xFF1C3A6C);                          // the sea round the world's edge
        c.drawRoundRect(v, 12 * u, 12 * u, fill);
        c.save();
        c.clipRect(v);
        float bs = (float) WorldMap8.WORLD_W / map.getWidth();   // world units per bitmap pixel
        wmMatrix.setScale(bs * sc, bs * sc);
        wmMatrix.postTranslate(ox, oz);
        c.drawBitmap(map, wmMatrix, mapPaint);
        drawWorldPlaces(c, v, ox, oz, sc, u, !(wmWhole || !have), have ? ox + wmPx * sc : Float.NaN, have ? oz + wmPz * sc : 0);
        if (have) {
            float X = ox + wmPx * sc, Y = oz + wmPz * sc;
            double a = Math.toRadians(wmDeg);
            float fx = (float) Math.sin(a), fz = (float) Math.cos(a);   // 0 = up, clockwise
            boolean facing = p.length() >= 3;
            android.graphics.Path path = new android.graphics.Path();
            if (facing) {
                float cone = 80 * u;
                path.moveTo(X, Y);
                for (int j = -10; j <= 10; j++) {
                    double aa = a + Math.toRadians(j * 3.5);
                    path.lineTo(X + (float) Math.sin(aa) * cone, Y - (float) Math.cos(aa) * cone);
                }
                path.close();
                fill.setShader(new android.graphics.RadialGradient(X, Y, cone, 0x80FF5040, 0x00FF5040, android.graphics.Shader.TileMode.CLAMP));
                c.drawPath(path, fill);
                fill.setShader(null);
            }
            float ph = (T * 0.9f) % 1f;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3 * u);
            stroke.setColor(Color.argb((int) (255 * (1 - ph)), 0xFF, 0x50, 0x40));
            c.drawCircle(X, Y, (14 + 30 * ph) * u, stroke);
            fill.setColor(Color.WHITE);
            c.drawCircle(X, Y, 12 * u, fill);
            fill.setColor(0xFFE02828);
            c.drawCircle(X, Y, 8.5f * u, fill);
            if (facing) {
                path.reset();
                path.moveTo(X + fx * 22 * u, Y - fz * 22 * u);
                path.lineTo(X - fz * 7 * u + fx * 9 * u, Y - fx * 7 * u - fz * 9 * u);
                path.lineTo(X + fz * 7 * u + fx * 9 * u, Y + fx * 7 * u - fz * 9 * u);
                path.close();
                fill.setColor(Color.WHITE);
                c.drawPath(path, fill);
            }
        }
        c.restore();
        stroke.setColor(0x80FFFFFF);
        stroke.setStrokeWidth(2 * u);
        c.drawRoundRect(v, 12 * u, 12 * u, stroke);
        // the place, top right, and what a tap does, bottom left
        String name = state.optString("loc", "");
        if (!name.isEmpty()) {
            float size = 26 * u, w = measure(name, size);
            float bx = v.right - w - 30 * u, by = v.top + 6 * u;
            fill.setColor(0xC8140803);
            c.drawRoundRect(new RectF(bx - 14 * u, by, v.right - 6 * u, by + size + 18 * u), 12 * u, 12 * u, fill);
            label(c, name, bx, by + size + 4 * u, size, 0xFFFFE3A0, Paint.Align.LEFT);
        }
        String hint = !have ? "World map" : wmWhole ? "You  ·  tap for a close-up" : "You  ·  tap for the whole world";
        float size = 22 * u, lx = v.left + 10 * u, ly = v.bottom - 12 * u;
        float lw = 12 * u + (have ? 30 * u : 0) + measure(hint, size) + 18 * u;
        fill.setColor(0xB0140803);
        c.drawRoundRect(new RectF(lx, ly - 34 * u, lx + lw, ly + 6 * u), 10 * u, 10 * u, fill);
        float x = lx + 12 * u;
        if (have) {
            fill.setColor(0xFFE02828);
            c.drawCircle(x + 9 * u, ly - 14 * u, 8 * u, fill);
            x += 26 * u;
        }
        label(c, hint, x, ly - 6 * u, size, LIGHT, Paint.Align.LEFT);
        postInvalidateDelayed(33);   // the marker breathes and glides
    }

    /** The world map with where the party and its vehicles are (from the savemap when the party
     *  is not on the world map now). */
    private float drawMap(Canvas c, RectF in, float u) {
        android.graphics.Bitmap map = worldMap;
        if (map == null) {
            label(c, "The world map appears after the game files are found", in.centerX(), in.top + 70 * u, 28 * u, DIM, Paint.Align.CENTER);
            return in.top + 100 * u;
        }
        // the map trimmed of its open-sea border (the land spans 5..95% across, 3..97% down), as
        // big as the panel allows and centred; the legend sits inside it on the sea, bottom left
        final float cx0 = 0.05f, cx1 = 0.955f, cz0 = 0.03f, cz1 = 0.975f;
        float cw = (cx1 - cx0) * WorldMap.WORLD_W, ch = (cz1 - cz0) * WorldMap.WORLD_H;
        float mw = in.width(), mh = mw * ch / cw;
        if (mh > in.height()) { mh = in.height(); mw = mh * cw / ch; }
        RectF dst = new RectF(in.centerX() - mw / 2, in.centerY() - mh / 2, in.centerX() + mw / 2, in.centerY() + mh / 2);
        android.graphics.Rect src = new android.graphics.Rect(Math.round(cx0 * map.getWidth()), Math.round(cz0 * map.getHeight()),
                Math.round(cx1 * map.getWidth()), Math.round(cz1 * map.getHeight()));
        c.drawBitmap(map, src, dst, mapPaint);
        stroke.setColor(0x80FFFFFF);
        stroke.setStrokeWidth(2 * u);
        c.drawRect(dst, stroke);
        List<String> legend = new ArrayList<>();
        JSONArray veh = state.optJSONArray("veh");
        for (int i = 0; veh != null && i < veh.length(); i++) {
            JSONArray v = veh.optJSONArray(i);
            if (v == null) continue;
            String kind = v.optString(0);
            String e = vehicleEmoji(kind);
            float px = mapX(dst, v.optInt(1), cx0, cx1), py = mapY(dst, v.optInt(2), cz0, cz1);
            fill.setShader(null);
            fill.setColor(0xB0200C04);
            c.drawCircle(px, py, 22 * u, fill);
            emoji.setTextSize(28 * u);
            c.drawText(e, px, py + 10 * u, emoji);
            String n = vehicleName(kind);
            if (!legend.contains(e + " " + n)) legend.add(e + " " + n);
        }
        int wx = -1, wz = -1;
        if (state.has("wx")) { wx = state.optInt("wx"); wz = state.optInt("wz"); }
        else {
            JSONArray wl = state.optJSONArray("wlead");
            if (wl != null) { wx = wl.optInt(0); wz = wl.optInt(1); }
        }
        if (wx >= 0) {
            float px = mapX(dst, wx, cx0, cx1), py = mapY(dst, wz, cz0, cz1);
            float pulse = (float) (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 180.0));
            fill.setShader(null);
            fill.setColor(0x60FF3030);
            c.drawCircle(px, py, (14 + 10 * pulse) * u, fill);
            fill.setColor(Color.WHITE);
            c.drawCircle(px, py, 9 * u, fill);
            fill.setColor(0xFFE02828);
            c.drawCircle(px, py, 6.5f * u, fill);
            if (state.has("wx")) postInvalidateDelayed(50);   // keep the marker pulsing
            legend.add(0, "● You" + (state.has("wx") ? "" : " (last visit)"));
        }
        if (!legend.isEmpty()) {
            float lw = 16 * u;                         // the legend's width, to size its backing
            for (String s : legend) {
                int sp = s.indexOf(' ');
                lw += (s.startsWith("●") ? 26 * u : 34 * u) + measure(s.substring(sp + 1), 26 * u) + 24 * u;
            }
            RectF box = new RectF(dst.left + 10 * u, dst.bottom - 54 * u, dst.left + 10 * u + lw, dst.bottom - 10 * u);
            fill.setShader(null);
            fill.setColor(0xB0200C04);
            c.drawRoundRect(box, 12 * u, 12 * u, fill);
            float lx = box.left + 12 * u, ly = box.bottom - 13 * u;
            for (String s : legend) {
                boolean you = s.startsWith("●");
                if (you) {
                    fill.setColor(0xFFE02828);
                    c.drawCircle(lx + 9 * u, ly - 10 * u, 9 * u, fill);
                    label(c, s.substring(2), lx + 26 * u, ly, 26 * u, LIGHT, Paint.Align.LEFT);
                    lx += 26 * u + measure(s.substring(2), 26 * u) + 24 * u;
                } else {
                    int sp = s.indexOf(' ');
                    emoji.setTextSize(26 * u);
                    c.drawText(s.substring(0, sp), lx + 14 * u, ly, emoji);
                    label(c, s.substring(sp + 1), lx + 34 * u, ly, 26 * u, LIGHT, Paint.Align.LEFT);
                    lx += 34 * u + measure(s.substring(sp + 1), 26 * u) + 24 * u;
                }
            }
        }
        return in.bottom;
    }

    /** World x / z to the trimmed map drawn in dst. */
    private static float mapX(RectF dst, int x, float c0, float c1) {
        return dst.left + dst.width() * ((float) x / WorldMap.WORLD_W - c0) / (c1 - c0);
    }

    private static float mapY(RectF dst, int z, float c0, float c1) {
        return dst.top + dst.height() * ((float) z / WorldMap.WORLD_H - c0) / (c1 - c0);
    }

    private static String vehicleEmoji(String k) {
        switch (k) {
        case "highwind": return "✈️";
        case "buggy": return "🚙";
        case "bronco": return "🛩️";
        case "chocobo": return "🐤";
        default: return "•";
        }
    }

    private static String vehicleName(String k) {
        switch (k) {
        case "highwind": return "Highwind";
        case "buggy": return "Buggy";
        case "bronco": return "Tiny Bronco";
        case "chocobo": return "Chocobo";
        default: return k;
        }
    }

    /** The boosters as big buttons, a countdown banner when one runs, and the save's counters. */
    private float drawExtras(Canvas c, RectF in, float y, float u) {
        JSONObject st = state.optJSONObject("stats");
        if (st == null) st = new JSONObject();
        long cd = st.optLong("countdown");
        if (cd > 0) {
            RectF bn = new RectF(in.left, y + 4 * u, in.right, y + 64 * u);
            goldWindow(c, bn, false);
            label(c, "Countdown", bn.left + 20 * u, bn.centerY() + 11 * u, 30 * u, 0xFFFFE08A, Paint.Align.LEFT);
            label(c, String.format(java.util.Locale.US, "%d:%02d left", cd / 60, cd % 60), bn.right - 20 * u, bn.centerY() + 11 * u, 30 * u,
                  0xFFFFE08A, Paint.Align.RIGHT);
            y += 80 * u;
        }
        int speed = Math.max(1, state.optInt("speed", 1));
        String[] names = { "Speed", "No battles", "Battle+" };
        int[] cmds = { CMD_SPEED, CMD_BATTLES, CMD_BPLUS };
        boolean[] on = { speed > 1, state.optInt("noenc") == 1, state.optInt("bplus") == 1 };
        String[] val = { speed > 1 ? speedText(state) + "×" : "OFF", on[1] ? "ON" : "OFF", on[2] ? "ON" : "OFF" };
        float gap = 12 * u, bw = (in.width() - 2 * gap) / 3f, bh = 74 * u;
        boolean stack = bw < 250 * u;                   // narrow: one under another
        if (stack) bw = in.width();
        for (int i = 0; i < 3; i++) {
            float bx = stack ? in.left : in.left + i * (bw + gap), by = stack ? y + 4 * u + i * (bh + gap) : y + 4 * u;
            RectF b = new RectF(bx, by, bx + bw, by + bh);
            if (on[i]) {
                fill.setShader(new LinearGradient(b.left, b.top, b.left, b.bottom, HOT_TOP, HOT_BOTTOM, Shader.TileMode.CLAMP));
                c.drawRoundRect(b, 12 * u, 12 * u, fill);
                fill.setShader(null);
                stroke.setColor(GOLD);
                stroke.setStrokeWidth(4 * u);
                c.drawRoundRect(b, 12 * u, 12 * u, stroke);
            } else window(c, b.left, b.top, b.right, b.bottom);
            float tw = measure(names[i] + "  ", 30 * u), vw = measure(val[i], 28 * u);
            float sx = b.centerX() - (tw + vw) / 2;
            label(c, names[i] + "  ", sx, b.centerY() + 11 * u, 30 * u, on[i] ? GOLD : WHITE, Paint.Align.LEFT);
            label(c, val[i], sx + tw, b.centerY() + 11 * u, 28 * u, on[i] ? GOLD : LIGHT, Paint.Align.LEFT);
            toggleBoxes.add(b);
            toggleCmds.add(cmds[i]);
        }
        y += (stack ? 3 * bh + 2 * gap : bh) + 24 * u;
        String[][] rows = {
            { "Battles fought", grouped(st.optLong("battles")) },
            { "Escapes", grouped(st.optLong("escapes")) },
            { "Enemies defeated", grouped(st.optLong("kills")) },
            { "Chocobo races won", grouped(st.optLong("races")) },
            { "Key items", String.valueOf(strings(state.optJSONArray("keys")).size()) },
        };
        for (String[] row : rows) {
            label(c, row[0], in.left, y + 36 * u, 30 * u, LABEL, Paint.Align.LEFT);
            label(c, row[1], in.right, y + 36 * u, 30 * u, WHITE, Paint.Align.RIGHT);
            divider(c, in, y + 52 * u, u);
            y += 54 * u;
        }
        return y + 10 * u;
    }

    // ---- the deck -----------------------------------------------------------------------------

    private void drawDeck(Canvas c, float W, float u, float pad, float deckT, float deckH, boolean battle) {
        if (!deck) return;
        float gap = 12 * u;
        // FF8 has no Battle+ (FF7's battle boosters): its box stays empty, so it takes no taps. In its
        // place FF8 has Battle FPS (#25), when the game started in Original speed (1) or Fast battles (2).
        List<Button> shown = new ArrayList<>();
        int fps = state.optInt("fpsmode", -1);
        for (Button b : buttons) {
            if (ff8() ? b.cmd == CMD_BPLUS || (b.cmd == CMD_FPS && fps != 1 && fps != 2) : b.cmd == CMD_FPS) b.box.setEmpty();
            else if (b.cmd == CMD_LEAVE && onLeave == null) b.box.setEmpty();
            else shown.add(b);
        }
        int rows = narrow() ? 2 : 1, per = (shown.size() + rows - 1) / rows;
        float bh = (deckH - gap * (rows - 1)) / rows, x = pad, bw = 0;
        for (int i = 0; i < shown.size(); i++) {
            Button b = shown.get(i);
            if (i % per == 0) {            // a row: Leave is narrower (0.7), so the others' words fit
                float w = 0;
                for (int j = i; j < Math.min(shown.size(), i + per); j++) w += shown.get(j).cmd == CMD_LEAVE ? 0.7f : 1f;
                bw = (W - 2 * pad - gap * (per - 1)) / Math.max(w, per - 0.3f);
                x = pad;
            }
            float l = x, top = deckT + (i / per) * (bh + gap), bwi = b.cmd == CMD_LEAVE ? bw * 0.7f : bw;
            x += bwi + gap;
            b.box.set(l, top, l + bwi, top + bh);
            boolean on = (b.cmd == CMD_SPEED && state.optInt("speed", 1) > 1)
                    || (b.cmd == CMD_BATTLES && state.optInt("noenc") == 1)
                    || (b.cmd == CMD_BPLUS && state.optInt("bplus") == 1)
                    || (b.cmd == CMD_FPS && fps == 2)
                    || (b.cmd == CMD_ESCAPE && state.optInt("esc") == 1);
            button(c, b.box, on);
            if (b == pressed) {
                fill.setColor(0x55FFFFFF);
                c.drawRoundRect(b.box, 14 * u, 14 * u, fill);
            }
            String t = (battle && b.pad == PAD_Y) ? "Back" : b.label;
            if (b.cmd == CMD_SPEED && state.optInt("speed", 1) > 1) t = "Speed " + speedText(state) + "×";
            else if (b.cmd == CMD_BATTLES && state.optInt("noenc") == 1) t = "No battles";
            else if (b.cmd == CMD_FPS) t = per >= 8 ? (fps == 2 ? "30 FPS" : "15 FPS") : fps == 2 ? "Battles 30 FPS" : "Battles 15 FPS";   // eight: its icon says battles
            else if (b.cmd == CMD_ESCAPE && state.optInt("esc") == 1) t = "Escaping";
            emoji.setTextSize(30 * u);
            emoji.setColor(WHITE);
            c.drawText(b.icon, b.box.centerX(), b.box.top + bh * 0.40f, emoji);
            fitLabel(c, t, b.box.centerX(), b.box.top + bh * 0.80f, 30 * u, b.box.width() - 12 * u, WHITE, Paint.Align.CENTER);
        }
    }

    // ---- battle windows on this screen (Settings: off by default; companion_render.cpp) -------

    private void drawBattleWindows(Canvas c, float W, float u, float pad, float deckT) {
        JSONArray en = state.optJSONArray("enemies");
        int ne = en == null ? 0 : en.length();
        int rows = Math.max(1, (ne + 1) / 2);
        float rowH = 50 * u, enT = pad, enB = enT + 16 * u + rows * rowH;
        fill.setShader(null);
        fill.setColor(Color.BLACK);
        c.drawRect(0, 0, W, enB + pad, fill);
        window(c, pad, enT, W - pad, enB);
        float colW = (W - pad * 2 - 80 * u) / 2f;   // 20 margins, 40 between the columns
        for (int i = 0; i < ne; i++) {
            JSONObject e = en.optJSONObject(i);
            int hp = e.optInt("hp"), mhp = Math.max(1, e.optInt("mhp"));
            float x = pad + 20 * u + (i % 2) * (colW + 40 * u), y = enT + 8 * u + (i / 2) * rowH;
            String nm = e.optString("name");
            label(c, nm.isEmpty() ? "#" + e.optInt("slot") : nm, x, y + 28 * u, 28 * u, hp > 0 ? Color.WHITE : DIM, Paint.Align.LEFT);
            label(c, hp + "/" + mhp, x + colW, y + 28 * u, 26 * u, LIGHT, Paint.Align.RIGHT);
            bar(c, x, y + 36 * u, colW, 8 * u, (double) hp / mhp, 0xFFE05050);
        }
        // the game's windows in between (native code draws them; leave the area clear)
        int areaTop = (int) (enB + pad), areaBottom = (int) (deckT - pad);
        if (areaTop != this.areaTop || areaBottom != this.areaBottom) {
            this.areaTop = areaTop; this.areaBottom = areaBottom;
            nativeSetArea(areaTop, areaBottom);
        }
        fill.setColor(Color.BLACK);
        c.drawRect(0, areaBottom, W, getHeight(), fill);
        regions = state.optJSONArray("layout");
    }

    /** The hide button: a small window with a chevron pointing toward the panels' outer edge. */
    private void drawHideButton(Canvas c, RectF b, float u) {
        window(c, b.left, b.top, b.right, b.bottom);
        if (hidePressed) {
            fill.setShader(null);
            fill.setColor(0x55FFFFFF);
            c.drawRoundRect(b, 14 * u, 14 * u, fill);
        }
        stroke.setColor(WHITE);
        stroke.setStrokeWidth(5 * u);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        float cx = b.centerX(), cy = b.centerY(), dx = b.width() * 0.13f, dy = b.height() * 0.22f;
        // panels at the game's right hide to the right: the chevron points right (away from the game)
        float tip = hideAtLeft ? cx + dx : cx - dx, back = hideAtLeft ? cx - dx : cx + dx;
        c.drawLine(back, cy - dy, tip, cy, stroke);
        c.drawLine(tip, cy, back, cy + dy, stroke);
        stroke.setStrokeCap(Paint.Cap.BUTT);
    }

    /** An open book: two pages with a few lines, on the window's colours. */
    private void drawBook(Canvas c, RectF b, float u) {
        float cx = b.centerX(), w = b.width() * 0.42f, top = b.top + b.height() * 0.2f, bot = b.bottom - b.height() * 0.16f;
        float sag = b.height() * 0.08f;
        fill.setShader(null);
        for (int side = -1; side <= 1; side += 2) {
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(cx, top + sag);
            p.quadTo(cx + side * w * 0.5f, top - sag, cx + side * w, top);
            p.lineTo(cx + side * w, bot);
            p.quadTo(cx + side * w * 0.5f, bot - sag * 2, cx, bot);
            p.close();
            fill.setColor(0xFFF2EEDC);
            c.drawPath(p, fill);
            stroke.setColor(0xFF2A3A80);
            stroke.setStrokeWidth(3 * u);
            c.drawPath(p, stroke);
            stroke.setStrokeWidth(2 * u);
            stroke.setColor(0xFF8090B0);
            for (int k = 1; k <= 3; k++) {
                float y = top + sag + (bot - top - sag) * k / 4.5f;
                c.drawLine(cx + side * w * 0.18f, y, cx + side * w * 0.82f, y - sag * 0.6f, stroke);
            }
        }
    }

    /** Pixel Guide on this (the bottom) screen: the panels step aside, and its back button
     *  brings them back. Started straight from here, with no activity of ours on this screen:
     *  the Thor gives an app with an activity on the bottom screen that screen's volume (0 out
     *  of the box), which muted the game while the guide was open. Its launcher intent brings a
     *  guide that is already running back to the front, on the page it was left on. */
    private void openGuide() {
        try {
            android.content.Intent i = new android.content.Intent(guide);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
            if (getDisplay() != null) o.setLaunchDisplayId(getDisplay().getDisplayId());
            getContext().startActivity(i, o.toBundle());
            GameActivity.guideOpened(getDisplay() != null ? getDisplay().getDisplayId() : -1);
        } catch (RuntimeException e) {
            flash = guideApp.label + " could not open";
            flashUntil = System.currentTimeMillis() + 2500;
            invalidate();
        }
    }

    // ---- the DS view (DsView), Settings > Screen > Second screen style -------------------------
    // Drawn in the panels' place on a second screen of its own; the panels stay for the narrow
    // column beside the game and the ones that open over it. Until its art is read, and where it
    // can't be, the panels show.
    private DsView ds;
    String lastPlay = "";                    // field or world: what the menu was opened from
    private boolean dsOn() {
        return ds != null && ds.ready() && state.optInt("ready") == 1 && ff8() && onHide == null && (!narrow() || dsBelow);
    }
    /** Below the game on the only screen (Portrait, Split; FF7Recomp #145), where the area may be a tall one: the
     *  DS view is centred in it. Beside the game or over it (onHide) the panels stay. */
    private boolean dsBelow;
    void setDsBelow() { dsBelow = true; setDsView(true); }
    void setDsView(boolean on) {
        if (!on) { ds = null; return; }
        final DsView d = ds = new DsView(this);
        final Context app = getContext().getApplicationContext();
        new Thread(() -> d.load(new java.io.File(Storage.root(app), "game")), "ds-view").start();
    }
    boolean battleMenuOn() { return battleMenuOn; }
    /** The DS view drew the battle menu; covers: it shows what the game's own windows would (they can go). */
    void battleDrawn(boolean covers) { bmShown = true; bmCovers = covers; }
    boolean hasGuide() { return guide != null; }
    String note() { return flash != null && System.currentTimeMillis() < flashUntil ? flash : null; }
    Missables.Stretch missables() { return missOn ? Missables.at(missTestSc > 0 ? missTestSc : state.optInt("sc")) : null; }
    /** The first time this stretch is shown: its list opens by itself once, as on the panels. */
    boolean newStretch(Missables.Stretch m) {
        if (prefs.getInt("miss_seen", 0) == m.from) return false;
        prefs.edit().putInt("miss_seen", m.from).apply();
        return true;
    }
    void tapFeel() { Haptics.tap(this, android.view.HapticFeedbackConstants.VIRTUAL_KEY); }
    void guideTap() {
        refreshGuide();                      // installed or removed meanwhile
        if (guide != null) openGuide();
        else GuideInstaller.start(getContext(), guideApp, getDisplay() != null ? getDisplay().getDisplayId() : -1);
    }
    void command(int cmd) { for (Button b : buttons) if (b.cmd == cmd && b.pad == 0) fire(b); }
    void menuTap() { for (Button b : buttons) if (b.pad == PAD_Y) fire(b); }
    /** "" when the game runs at a frame rate battles can't be switched from. */
    String battleFpsText() {
        int fps = state.optInt("fpsmode", -1);
        return fps == 2 ? "Battles 30 FPS" : fps == 1 ? "Battles 15 FPS" : "";
    }

    // ---- the touch battle menu (battle_menu_ff8.cpp "bm"; FF7Recomp 2.0.1/2.0.2) --------------
    // In battle the Auto tab is the game's battle menu drawn for touch: the enemies across the
    // top (tap one for what Scan would tell), whose turn it is with the party's portraits and
    // ATB, then the commands as big buttons. A tap steers the game's own cursor there and presses
    // OK (native code, one D-pad step at a time); the game's cursor, moved by either, is drawn as
    // the gold outline and the hand. Lists the menu cannot draw yet (GF, Item, Draw...) stay on
    // the main screen, with Back here.

    static native void nativeBattleMenu(int kind, int a, int b);
    private static native void nativeBattleMenuShown();
    static native void nativeBattleMenuLayout(int per);   // the D-pad follows the lists' layout (battle_menu_ff8.cpp)
    private static native void nativeBattleStatusHidden();
    static final int CMD_ID_GF = 3;          // the kernel's battle command
    static final int BM_CMD = 1, BM_LIMIT = 2, BM_LIST = 4, BM_TARGET = 5, BM_BACK = 6, BM_DRAW = 7, BM_STOCK = 8,
            BM_ENEMY = 100, BM_ENEMY_BACK = 101, BM_GUIDE = 102, BM_MORE = 103;
    /** When the battle menu last had the game's windows off the top screen: the top screen's
     *  BattleHud shows the HP while it is recent (FF7Recomp 2.0.20). */
    private static volatile long bmDrawnAt;
    static boolean battleMenuActive() { return android.os.SystemClock.uptimeMillis() - bmDrawnAt < 700; }
    /** More: the header, tabs, enemy tiles and touch deck around the battle menu (Close or Auto hides them). */
    private boolean bmMore;
    private boolean bmCompact;               // the battle menu drawn on its own (no header, tabs or deck)
    private static final int DEFEND = 0xFFA83232, SMALL_CMD = 0xFF242C55;
    private static final String[] ELEMENTS8 = { "Fire", "Ice", "Thunder", "Earth", "Poison", "Wind", "Water", "Holy" };
    private boolean battleMenuOn = true;
    void setBattleMenu(boolean on) { battleMenuOn = on; }
    /** Settings > Screen: the game's own battle windows left off the top screen while the menu is here. */
    private boolean battleMenuHideTop = true;
    void setBattleMenuHideTop(boolean on) { battleMenuHideTop = on; }
    /** Settings > Screen > Battle menu "Always the full view" (FF7Recomp 2.0.30, Reddit): battles start
     *  with the header, tabs, party and touch deck around the commands (More already pressed). */
    private boolean bmFull;
    void setBattleMenuFull(boolean on) { bmFull = on; if (!battleNow) bmMore = on; }

    private static final class Hit {
        final RectF box; final int kind, a, b;
        Hit(RectF box, int kind, int a, int b) { this.box = box; this.kind = kind; this.a = a; this.b = b; }
    }
    private final List<Hit> bmHits = new ArrayList<>();
    private final RectF bmArea = new RectF(), bmListBox = new RectF();
    private boolean bmShown;                 // drawn this frame
    private boolean bmCovers;                // ... showing what the game's windows would (they can go)
    private int bmEnemy = -1;                // the enemy whose details are open (its slot), or -1
    private float bmScroll, bmScrollMax;     // the open list's scroll (pixels)
    private int bmLastCursor = -1;           // the list cursor last drawn (scroll follows it)
    private String bmListView = "";          // the list it belongs to
    private String bmLimitName = "";         // the Limit button's name, and when it was tapped
    private long bmLimitPicked;
    private String bmPicked = "";            // the spell the cursor was on (shown while targeting)
    private int bmPickedElem;
    private boolean bmDragging, bmDragMoved;
    private float bmDragY0, bmScroll0;
    private Hit bmPressed;

    private static int cmdColor(String n) {
        switch (n) {
        case "Attack": return 0xFF2A3E9E;
        case "Magic": return 0xFF2E8A4A;
        case "Defend": return DEFEND;
        case "GF": return 0xFF6C45C2;
        case "Item": return 0xFFC7841B;
        case "Draw": return 0xFF1F7FA8;
        case "Card": return 0xFF2E7D5B;
        default: return 0xFF4A5578;
        }
    }

    /** A hue-cycling colour (the game's Limit flash), at this moment. */
    private static int flashColor(float speed, float sat, float val) {
        float h = (android.os.SystemClock.uptimeMillis() * speed / 1000f * 360f) % 360f;
        return Color.HSVToColor(new float[] { h, sat, val });
    }

    private void bmButton(Canvas c, RectF b, int color, boolean flash, String label, float size, float u, boolean lit) {
        fill.setShader(null);
        fill.setColor(flash ? flashColor(0.8f, 0.65f, 0.85f) : color);
        float rad = Math.min(b.height(), b.width()) * 0.22f;
        c.drawRoundRect(b, rad, rad, fill);
        stroke.setColor(flash ? 0xFFFFFFFF : 0x90FFFFFF);
        stroke.setStrokeWidth((flash ? 5 : 3) * u);
        c.drawRoundRect(b, rad, rad, stroke);
        fitLabel(c, label, b.centerX(), b.centerY() + size * 0.36f, size, b.width() - 24 * u, WHITE, Paint.Align.CENTER);
        if (lit) bmCursor(c, b, u);
    }

    /** The game's cursor: a gold outline and the hand, bobbing at the left. */
    private void bmCursor(Canvas c, RectF b, float u) {
        stroke.setColor(0xFFFFD24A);
        stroke.setStrokeWidth(6 * u);
        float rad = Math.min(b.height(), b.width()) * 0.22f;
        r.set(b.left - 5 * u, b.top - 5 * u, b.right + 5 * u, b.bottom + 5 * u);
        c.drawRoundRect(r, rad + 5 * u, rad + 5 * u, stroke);
        float bob = (float) Math.sin(android.os.SystemClock.uptimeMillis() / 160.0) * 5 * u;
        emoji.setTextSize(44 * u);
        emoji.setColor(WHITE);
        c.drawText("👉", b.left - 6 * u + bob, b.centerY() + 16 * u, emoji);
    }

    /** FF8's portraits are 2:3 (64 x 96); the battle menu's frames keep that shape so the whole face shows. */
    private static final float FACE_ASPECT = (float) Portraits.FACE_W / Portraits.FACE_H;

    /** A party member's portrait in a frame; the frame flashes when their Limit is ready. */
    private void bmFace(Canvas c, JSONObject m, RectF b, float u, boolean ready) {
        int id = m.optInt("id");
        android.graphics.Bitmap[] faces = portraits;
        android.graphics.Bitmap f = faces != null && id >= 0 && id < faces.length ? faces[id] : null;
        fill.setShader(null);
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(b, 8 * u, 8 * u, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        fill.setColor(f != null ? 0xFF101830 : PORTRAIT[Math.max(0, Math.min(PORTRAIT.length - 1, id))]);
        c.drawRect(b, fill);
        if (f != null) {
            float s = Math.max(b.width() / f.getWidth(), b.height() / f.getHeight());
            float w = f.getWidth() * s, h = f.getHeight() * s;
            r.set(b.centerX() - w / 2, b.centerY() - h / 2, b.centerX() + w / 2, b.centerY() + h / 2);
            c.drawBitmap(f, null, r, mapPaint);
        } else {
            String n = m.optString("name");
            label(c, n.isEmpty() ? "?" : n.substring(0, 1), b.centerX(), b.centerY() + b.height() * 0.2f, b.height() * 0.58f, WHITE, Paint.Align.CENTER);
        }
        c.restore();
        stroke.setColor(ready ? flashColor(1.2f, 0.7f, 1f) : 0xFFDCDCF0);
        stroke.setStrokeWidth((ready ? 5 : 3) * u);
        c.drawRoundRect(b, 8 * u, 8 * u, stroke);
    }

    private JSONObject partyAt(int slot) {
        JSONArray p = state.optJSONArray("party");
        return p != null && slot >= 0 && slot < p.length() ? p.optJSONObject(slot) : null;
    }

    /** An enemy by its battle slot (3-7, as the target bits count them). */
    private JSONObject enemyAt(int actor) {
        JSONArray en = state.optJSONArray("enemies");
        for (int i = 0; en != null && i < en.length(); i++) {
            JSONObject e = en.optJSONObject(i);
            if (e != null && e.optInt("slot") + 3 == actor) return e;
        }
        return null;
    }

    private static List<String> elementNames(int mask) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 8; i++) if ((mask & (1 << i)) != 0) out.add(ELEMENTS8[i]);
        return out;
    }

    /** What an element mask does to an enemy: "Absorbs", "Immune", "Weak", "Half", or null. */
    static String elementEffect(JSONObject e, int mask) {
        if (e == null || mask == 0) return null;
        List<String> el = elementNames(mask);
        if (el.isEmpty()) return null;
        for (String s : el) if (strings(e.optJSONArray("absorb")).contains(s)) return "Absorbs";
        for (String s : el) if (strings(e.optJSONArray("void")).contains(s)) return "Immune";
        for (String s : el) if (strings(e.optJSONArray("weak")).contains(s)) return "Weak";
        for (String s : el) if (strings(e.optJSONArray("half")).contains(s)) return "Half";
        return null;
    }

    private float chip(Canvas c, String s, float right, float cy, float u, int bg, int fg) {
        float size = 22 * u, w = measure(s, size) + 18 * u;
        r.set(right - w, cy - 16 * u, right, cy + 16 * u);
        fill.setShader(null);
        fill.setColor(bg);
        c.drawRoundRect(r, 8 * u, 8 * u, fill);
        label(c, s, right - w / 2, cy + 8 * u, size, fg, Paint.Align.CENTER);
        return right - w - 6 * u;
    }

    private static int elementColor(String el) {
        switch (el) {
        case "Fire": return 0xFFE8643A;
        case "Ice": return 0xFF5BB8E8;
        case "Thunder": return 0xFFE8CF3A;
        case "Earth": return 0xFFA5793E;
        case "Poison": return 0xFF8FC44A;
        case "Wind": return 0xFF7ED6B0;
        case "Water": return 0xFF3A8FE8;
        case "Holy": return 0xFFF0F0C0;
        default: return 0xFFB0B0B0;
        }
    }

    /** The whole battle screen in the area below the tabs. */
    private void drawBattleMenu(Canvas c, RectF area, float u, JSONObject bm, boolean compact) {
        bmShown = true;
        bmCovers = false;
        bmCompact = compact;
        bmArea.set(area);
        bmHits.clear();
        fill.setShader(null);
        final boolean nar = narrow();
        float y = area.top, gap = 10 * u;

        // the enemies: a tile each (name, HP, weaknesses); tap for details (More only: the
        // compact screen leaves the HP to the top screen)
        JSONArray en = state.optJSONArray("enemies");
        int ne = en == null || compact ? 0 : en.length();
        if (ne > 0) {
            int per = nar ? 2 : 3, rows = (ne + per - 1) / per;
            float th = rows > 1 ? 92 * u : 112 * u, tw = (area.width() - gap * (per - 1)) / per;
            for (int i = 0; i < ne; i++) {
                JSONObject e = en.optJSONObject(i);
                if (e == null) continue;
                float tx = area.left + (i % per) * (tw + gap), ty = y + (i / per) * (th + gap);
                RectF b = new RectF(tx, ty, tx + tw, ty + th);
                fill.setColor(bmEnemy == e.optInt("slot") ? 0xFF5A2030 : 0xFF3A1620);
                c.drawRoundRect(b, 12 * u, 12 * u, fill);
                stroke.setColor(0x80FF8C96);
                stroke.setStrokeWidth(2 * u);
                c.drawRoundRect(b, 12 * u, 12 * u, stroke);
                int hp = e.optInt("hp"), mhp = Math.max(1, e.optInt("mhp"));
                String nm = e.optString("name");
                fitLabel(c, nm.isEmpty() ? "Enemy " + (e.optInt("slot") + 1) : nm, b.left + 14 * u, b.top + 32 * u, 26 * u, tw - 60 * u, WHITE, Paint.Align.LEFT);
                label(c, "ⓘ", b.right - 14 * u, b.top + 32 * u, 26 * u, 0xFFFFB3BB, Paint.Align.RIGHT);
                double f = (double) hp / mhp;
                bar(c, b.left + 14 * u, b.top + th * 0.48f, tw - 28 * u, 10 * u, f, f < 0.5 ? 0xFFFFB03A : 0xFF5AD17A);
                label(c, grouped(hp) + "/" + grouped(mhp), b.left + 14 * u, b.bottom - 14 * u, 22 * u, 0xFFDDDDDD, Paint.Align.LEFT);
                float cx = b.right - 12 * u;
                for (String w : strings(e.optJSONArray("weak"))) {
                    if (cx < b.left + tw * 0.55f) break;
                    cx = chip(c, w, cx, b.bottom - 22 * u, u, elementColor(w), 0xFF111111);
                }
                bmHits.add(new Hit(b, BM_ENEMY, e.optInt("slot"), 0));
            }
            y += rows * th + (rows - 1) * gap + gap;
        }

        int who = bm.optInt("who", -1), ready = bm.optInt("ready");
        String view = bm.optString("view", "");
        JSONObject me = who >= 0 ? partyAt(who) : null;
        // whose turn, with the others' HP and ATB (the game's HP window may be off the main screen)
        float sh = (nar ? 110 : 120) * u;
        RectF strip = new RectF(area.left, y, area.right, y + sh);
        window(c, strip.left, strip.top, strip.right, strip.bottom);
        JSONArray party = state.optJSONArray("party");
        int np = party == null || compact ? 0 : party.length();
        float othersW = compact ? 0 : Math.min(300 * u, strip.width() * 0.34f);
        if (compact && guideButton) {        // the guide's book at the strip's right: one tap in battle
            float bs = sh - 36 * u, bw = bs * 1.25f;
            RectF book = new RectF(strip.right - 18 * u - bw, strip.top + 18 * u, strip.right - 18 * u, strip.bottom - 18 * u);
            if (bmPressed != null && bmPressed.kind == BM_GUIDE) {
                fill.setColor(0x55FFFFFF);
                c.drawRoundRect(book, 12 * u, 12 * u, fill);
            }
            drawBook(c, book, u);
            if (guide == null) {
                float br = 12 * u;
                fill.setColor(GuideInstaller.busy ? 0xFFE0B020 : 0xFF40B060);
                c.drawCircle(book.right - br, book.bottom - br, br, fill);
            }
            bmHits.add(new Hit(new RectF(book.left - 12 * u, strip.top, strip.right, strip.bottom), BM_GUIDE, 0, 0));
            othersW = bw + 30 * u;
        }
        if (me != null) {
            boolean myReady = (ready & (1 << who)) != 0;
            RectF fb = new RectF(strip.left + 14 * u, strip.top + 12 * u, strip.left + 14 * u + (sh - 24 * u) * FACE_ASPECT, strip.bottom - 12 * u);
            bmFace(c, me, fb, u, myReady);
            float x = fb.right + 18 * u, xr = strip.right - othersW - 20 * u;
            fitLabel(c, me.optString("name") + "'s turn", x, strip.top + 44 * u, 32 * u, xr - x - (compact ? 0 : 160 * u), WHITE, Paint.Align.LEFT);
            if (compact) {                   // FF8 has no MP: the Limit, ready or not
                label(c, myReady ? "LIMIT ready" : "Limit", x, strip.top + 92 * u, 24 * u, myReady ? flashColor(1.2f, 0.6f, 1f) : LABEL, Paint.Align.LEFT);
            } else {
                int hp = me.optInt("hp"), mhp = Math.max(1, me.optInt("mhp"));
                label(c, "HP " + hp, xr, strip.top + 44 * u, 24 * u, hp * 4 <= mhp ? LOW : LABEL, Paint.Align.RIGHT);
                bar(c, x, strip.top + 66 * u, xr - x, 10 * u, (double) hp / mhp, 0xFF5AD17A);
                if (myReady) label(c, "LIMIT ready", x, strip.top + 102 * u, 24 * u, flashColor(1.2f, 0.6f, 1f), Paint.Align.LEFT);
            }
        } else {
            label(c, "Waiting…", strip.left + 30 * u, strip.centerY() + 12 * u, 34 * u, LABEL, Paint.Align.LEFT);
        }
        // the others (or everyone, while nobody's turn)
        float oy = strip.top + 14 * u, oh = (sh - 28 * u) / Math.max(1, np - (me != null ? 1 : 0));
        for (int i = 0; i < np; i++) {
            if (me != null && i == who) continue;
            JSONObject m = party.optJSONObject(i);
            if (m == null) continue;
            float fs = Math.min(oh - 6 * u, 44 * u);
            RectF fb = new RectF(strip.right - othersW, oy, strip.right - othersW + fs * FACE_ASPECT, oy + fs);
            bmFace(c, m, fb, u, (ready & (1 << i)) != 0);
            float bx = fb.right + 12 * u;
            label(c, m.optString("name"), bx, oy + fs * 0.45f, 20 * u, LABEL, Paint.Align.LEFT);
            int ohp = m.optInt("hp"), omhp = Math.max(1, m.optInt("mhp"));
            label(c, "HP " + ohp, strip.right - 18 * u, oy + fs * 0.45f, 20 * u, ohp * 4 <= omhp ? LOW : WHITE, Paint.Align.RIGHT);
            int atb = m.optInt("atb", 0);
            bar(c, bx, oy + fs * 0.62f, strip.right - 18 * u - bx, 8 * u, Math.max(0, atb) / 65535.0, 0xFFF0E070, 0xFFC09020);
            oy += oh;
        }
        y = strip.bottom + gap;
        RectF body = new RectF(area.left, y, area.right, area.bottom);
        bmListBox.setEmpty();

        if (!view.equals("magic") && !view.equals("item") && !view.equals("gf") && !view.equals("draw")) bmListView = "";
        if (bmEnemy >= 0) { drawEnemyDetail(c, body, u, enemyAt(bmEnemy + 3)); bmCovers = !"list".equals(view); return; }
        try { nativeBattleMenuLayout(narrow() ? 1 : 2); } catch (UnsatisfiedLinkError ignored) {}   // as drawBmList lays it out
        switch (view) {
        case "cmd": drawCommands(c, body, u, bm, who >= 0 && (ready & (1 << who)) != 0); bmCovers = true; break;
        case "magic": case "item": case "gf": case "draw": drawBmList(c, body, u, bm, view); bmCovers = true; break;
        case "stock": drawStock(c, body, u, bm); bmCovers = true; break;
        case "tgt": drawTargets(c, body, u, bm); bmCovers = true; break;
        case "list": backRow(c, body, u, "Choose on the main screen"); break;
        // between turns: the game's windows stay (a Limit's own prompts, such as Duel's, are drawn there)
        default: break;
        }
    }

    private float backRow(Canvas c, RectF body, float u, String title) {
        float h = 64 * u;
        RectF b = new RectF(body.left, body.top, body.left + 190 * u, body.top + h);
        bmButton(c, b, 0xFF3A3F5C, false, "↩ Back", 28 * u, u, false);
        bmHits.add(new Hit(b, BM_BACK, 0, 0));
        fitLabel(c, title, body.right - 10 * u, body.top + h / 2 + 10 * u, 28 * u, body.width() - 230 * u, LABEL, Paint.Align.RIGHT);
        return body.top + h + 10 * u;
    }

    /** A command place this character doesn't have: a faint outline, so the others stay put. */
    private void emptySlot(Canvas c, RectF b, float u) {
        stroke.setColor(0x30FFFFFF);
        stroke.setStrokeWidth(2 * u);
        float rad = Math.min(b.height(), b.width()) * 0.22f;
        c.drawRoundRect(b, rad, rad, stroke);
    }

    private void drawCommands(Canvas c, RectF body, float u, JSONObject bm, boolean limitReady) {
        JSONArray cmds = bm.optJSONArray("cmds");
        int cc = bm.optInt("cc");
        if (cmds == null || cmds.length() == 0) return;
        float gap = 12 * u;
        JSONObject first = cmds.optJSONObject(0);
        // The game's own command menu (FF7Recomp 2.0.30, Reddit): one column of four rows, Up / Down
        // between them, and the Limit to the right of Attack (holding Right on Attack shows it). The
        // buttons are laid out the same way, so the D-pad and stick move the highlight the way the
        // buttons look. A row a character has nothing in is a faint empty outline, so nothing moves
        // when the turn passes to someone with fewer commands.
        JSONObject o0 = cmds.optJSONObject(cc);
        // what targeting will say it is for (the Limit tapped a moment ago keeps its name)
        if (o0 != null && android.os.SystemClock.uptimeMillis() - bmLimitPicked > 3000) { bmPicked = o0.optString("n"); bmPickedElem = 0; }
        // Sizes from the room there is (FF7Recomp 2.0.21): four rows, the first a little taller,
        // each within limits, the block centred above Back / More.
        float smallH = 76 * u;
        int rows = 4;
        float room = body.height() - smallH - gap * (rows + 1);
        float unit = room / (rows + 0.25f);
        float rowH = Math.max(64 * u, Math.min(150 * u, unit));
        float bigH = Math.max(80 * u, Math.min(190 * u, unit * 1.25f));
        float block = bigH + (rows - 1) * (rowH + gap);
        float y = body.top + Math.max(0, (body.height() - smallH - gap - block) / 2);
        float left = body.left + body.width() * 0.05f, right = body.right - body.width() * 0.05f;
        // the first row: Attack, and the Limit to its right when it is ready (Right in the game)
        RectF atk = new RectF(left, y, limitReady ? (left + right) / 2 - gap / 2 : right, y + bigH);
        if (first != null) {
            bmButton(c, atk, cmdColor(first.optString("n")), false, first.optString("n"), (limitReady ? 44 : 52) * u, u, cc == 0);
            bmHits.add(new Hit(atk, BM_CMD, 0, 0));
        } else emptySlot(c, atk, u);
        if (limitReady) {
            JSONObject lim = bm.optJSONObject("limit");
            String ln = lim != null ? lim.optString("n") : "";
            bmLimitName = ln.isEmpty() ? "Limit Break" : ln;
            RectF lb = new RectF((left + right) / 2 + gap / 2, y, right, y + bigH);
            bmButton(c, lb, 0xFFC8322F, true, bmLimitName, 40 * u, u, false);
            bmHits.add(new Hit(lb, BM_LIMIT, 0, 0));
        }
        y += bigH + gap;
        // the game's rows 2-4 below it, one to a row
        for (int i = 1; i < rows; i++) {
            RectF b = new RectF(left, y, right, y + rowH);
            y += rowH + gap;
            JSONObject o = i < cmds.length() ? cmds.optJSONObject(i) : null;
            if (o == null || o.optInt("id") == 0 || o.optString("n").isEmpty()) {
                emptySlot(c, b, u);          // a command place this character doesn't have
                continue;
            }
            bmButton(c, b, cmdColor(o.optString("n")), false, o.optString("n"), 40 * u, u, cc == i);
            bmHits.add(new Hit(b, BM_CMD, i, 0));
        }
        // Back (the game's Cancel: the next ready member) and More / Close; FF8 has no rows to change
        // (side by side keeps its own layout: no More there, the panels are already all shown)
        float by = body.bottom - smallH;
        boolean more = onHide == null;
        RectF bk = new RectF(body.left, by, more ? body.centerX() - gap / 2 : body.right, body.bottom);
        bmButton(c, bk, SMALL_CMD, false, "Back", 28 * u, u, false);
        bmHits.add(new Hit(bk, BM_BACK, 0, 0));
        if (more) {
            RectF mo = new RectF(body.centerX() + gap / 2, by, body.right, body.bottom);
            bmButton(c, mo, SMALL_CMD, false, bmCompact ? "More" : "Close", 28 * u, u, false);
            bmHits.add(new Hit(mo, BM_MORE, 0, 0));
        }
    }

    private void drawBmList(Canvas c, RectF body, float u, JSONObject bm, String view) {
        JSONObject list = bm.optJSONObject("list");
        boolean draw = view.equals("draw");
        if (!view.equals(bmListView)) { bmListView = view; bmScroll = 0; bmLastCursor = -1; }   // a new list starts at its top
        float top = backRow(c, body, u, view.equals("magic") ? "Magic" : view.equals("item") ? "Item" : view.equals("gf") ? "GF"
                : "Draw: which magic?");
        if (list == null) return;
        JSONArray items = list.optJSONArray("items");
        int cursor = list.optInt("cur");
        if (items != null && cursor >= 0 && cursor < items.length()) {
            JSONObject o = items.optJSONObject(cursor);
            if (o != null) { bmPicked = o.optString("n"); bmPickedElem = o.optInt("e"); }
        }
        int per = narrow() || draw ? 1 : 2;
        float gap = 10 * u, rowH = (draw ? 96 : 76) * u, w = (body.width() - gap * (per - 1)) / per;
        bmListBox.set(body.left, top, body.right, body.bottom);
        // the entries that exist, in their order (the item list keeps blank places; their index stays the game's)
        List<Integer> shown = new ArrayList<>();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject o = items.optJSONObject(i);
            if (o != null && !o.optString("n").isEmpty()) shown.add(i);
        }
        int n = shown.size(), rows = (n + per - 1) / per;
        float contentH = rows * (rowH + gap);
        bmScrollMax = Math.max(0, contentH - bmListBox.height());
        int at = shown.indexOf(cursor);
        if (cursor != bmLastCursor && !bmDragging && at >= 0) {       // keep the game's cursor in view
            float cy = (at / per) * (rowH + gap);
            if (cy < bmScroll) bmScroll = cy;
            if (cy + rowH > bmScroll + bmListBox.height()) bmScroll = cy + rowH - bmListBox.height();
        }
        bmLastCursor = cursor;
        bmScroll = Math.max(0, Math.min(bmScrollMax, bmScroll));
        if (n == 0) { label(c, "Nothing here", body.centerX(), top + 60 * u, 30 * u, DIM, Paint.Align.CENTER); return; }
        c.save();
        c.clipRect(bmListBox.left - 60 * u, bmListBox.top - 8 * u, bmListBox.right + 8 * u, bmListBox.bottom);
        for (int k = 0; k < n; k++) {
            int idx = shown.get(k);
            JSONObject o = items.optJSONObject(idx);
            float x = body.left + (k % per) * (w + gap), ty = top + (k / per) * (rowH + gap) - bmScroll;
            if (ty + rowH < top - 10 * u || ty > body.bottom) continue;
            RectF b = new RectF(x, ty, x + w, ty + rowH);
            boolean grey = o.optInt("g") == 1;
            fill.setShader(null);
            fill.setColor(grey ? 0xFF1A2040 : view.equals("gf") ? 0xFF4A2F8A : view.equals("item") ? 0xFF6A4A14 : 0xFF1D2C78);
            c.drawRoundRect(b, 12 * u, 12 * u, fill);
            stroke.setColor(0x70FFFFFF);
            stroke.setStrokeWidth(2 * u);
            c.drawRoundRect(b, 12 * u, 12 * u, stroke);
            String costText = draw ? "" : view.equals("gf") ? "HP " + grouped(o.optInt("c")) : "×" + o.optInt("c");
            float costW = measure(costText, 24 * u) + 16 * u;
            float nx = b.left + 22 * u;
            List<String> names = elementNames(o.optInt("e"));
            if (!names.isEmpty()) {
                fill.setColor(elementColor(names.get(0)));
                c.drawCircle(nx + 7 * u, b.centerY(), 7 * u, fill);
                nx += 24 * u;
            }
            if (costText.isEmpty()) costW = 0;
            fitLabel(c, o.optString("n"), nx, b.centerY() + 11 * u, (draw ? 36 : 30) * u, b.right - nx - costW - 16 * u, grey ? DIM : WHITE, Paint.Align.LEFT);
            if (!costText.isEmpty()) label(c, costText, b.right - 16 * u, b.centerY() + 9 * u, 24 * u, grey ? DIM : 0xFFFFD24A, Paint.Align.RIGHT);
            if (idx == cursor) bmCursor(c, b, u);
            if (ty >= top - rowH / 2 && ty + rowH <= body.bottom + rowH / 2) bmHits.add(new Hit(b, draw ? BM_DRAW : BM_LIST, idx, 0));
        }
        c.restore();
        if (bmScrollMax > 0) {                       // a scroll thumb
            float trackH = bmListBox.height(), th = Math.max(40 * u, trackH * trackH / contentH);
            float tyy = bmListBox.top + (trackH - th) * (bmScroll / bmScrollMax);
            fill.setColor(0x60FFFFFF);
            r.set(body.right + 2 * u, tyy, body.right + 7 * u, tyy + th);
            c.drawRoundRect(r, 3 * u, 3 * u, fill);
        }
    }

    /** Draw's last question: keep the spell (Stock) or cast it now (Cast). */
    private void drawStock(Canvas c, RectF body, float u, JSONObject bm) {
        String spell = bm.optString("spell");
        float top = backRow(c, body, u, spell.isEmpty() ? "Draw" : "Draw " + spell);
        JSONObject list = bm.optJSONObject("list");
        int cur = list != null ? list.optInt("cur") : 0;
        float gap = 14 * u, h = Math.min(170 * u, (body.bottom - top - gap) / 2);
        String[] names = { "Stock", "Cast" };
        int[] colors = { 0xFF1F7FA8, 0xFF2759C4 };
        for (int i = 0; i < 2; i++) {
            RectF b = new RectF(body.left + body.width() * 0.08f, top + i * (h + gap), body.right - body.width() * 0.08f, top + i * (h + gap) + h);
            bmButton(c, b, colors[i], false, names[i], 46 * u, u, cur == i);
            bmHits.add(new Hit(b, BM_STOCK, i, 0));
        }
    }

    private void drawTargets(Canvas c, RectF body, float u, JSONObject bm) {
        JSONObject t = bm.optJSONObject("tgt");
        int cur = t != null ? t.optInt("cur") : 0;
        float top = backRow(c, body, u, (bmPicked.isEmpty() ? "" : bmPicked + " → ") + "choose a target");
        List<Integer> rows = new ArrayList<>();          // battle slots: enemies 3-7, then the party
        for (int a = 3; a < 8; a++) if (enemyAt(a) != null) rows.add(a);
        for (int a = 0; a < 3; a++) if (partyAt(a) != null) rows.add(a);
        if (rows.isEmpty()) return;
        java.util.Map<Integer, String> labels = BattleHud.enemyLabels(state.optJSONArray("enemies"));
        // The side the action is meant for gets the big buttons (FF7Recomp 2.0.25): the side the
        // game's hand started on (battle_menu_ff8.cpp "side": the enemies for Attack and attack
        // magic, the party for Cure or a Potion); the other side stays smaller but still there to pick.
        boolean forEnemies = t == null || t.optInt("side", 1) != 0;
        int nBig = 0, nSmall = 0;
        for (int a : rows) if ((a >= 3) == forEnemies) nBig++; else nSmall++;
        float gap = 8 * u;
        float avail = body.bottom - top - gap * (rows.size() - 1);
        float smallH = 0, bigH;
        if (nBig == 0 || nSmall == 0) bigH = Math.min(nSmall == 0 ? 130 * u : 84 * u, avail / rows.size());
        else {
            smallH = Math.min(60 * u, avail / rows.size());
            bigH = Math.max(smallH, Math.min(150 * u, (avail - nSmall * smallH) / nBig));
        }
        float y = top;
        for (int a : rows) {
            boolean enemy = a >= 3;
            boolean bigRow = enemy == forEnemies || nBig == 0;
            float rowH = bigRow || nSmall == 0 || nBig == 0 ? bigH : smallH;
            float nameSz = Math.max(26 * u, Math.min(42 * u, rowH * 0.36f));
            RectF b = new RectF(body.left, y, body.right, y + rowH);
            fill.setShader(null);
            fill.setColor(enemy ? 0xFF5A1F2A : 0xFF1F5A45);
            c.drawRoundRect(b, 12 * u, 12 * u, fill);
            stroke.setColor(0x70FFFFFF);
            stroke.setStrokeWidth(2 * u);
            c.drawRoundRect(b, 12 * u, 12 * u, stroke);
            float x = b.left + 22 * u;
            JSONObject o = enemy ? enemyAt(a) : partyAt(a);
            if (!enemy) {
                RectF fb = new RectF(x, b.top + 8 * u, x + (rowH - 16 * u) * FACE_ASPECT, b.bottom - 8 * u);
                bmFace(c, o, fb, u, false);
                x = fb.right + 16 * u;
            }
            String nm = enemy ? labels.get(o.optInt("slot")) : o.optString("name");
            if (nm == null || nm.isEmpty()) nm = "Enemy " + (a - 2);
            int hp = o.optInt("hp"), mhp = Math.max(1, o.optInt("mhp"));
            double hf = (double) hp / mhp;
            // the HP: a bar for an enemy (as on the top screen), the number too for the party
            float barW = Math.min(260 * u, b.width() * 0.3f), barR = b.right - 22 * u;
            if (!enemy) {
                String hpText = "HP " + grouped(hp);
                label(c, hpText, barR, b.centerY() + 9 * u, 24 * u, hf <= 0.25 ? LOW : 0xFFDDDDDD, Paint.Align.RIGHT);
                barR -= measure(hpText, 24 * u) + 16 * u;
            }
            bar(c, barR - barW, b.centerY() - 5 * u, barW, 10 * u, hf, hf > 0.5 ? 0xFF7AD07A : hf > 0.25 ? 0xFFE0B040 : 0xFFE05050);
            float rx = barR - barW - 14 * u;
            String eff = enemy ? elementEffect(o, bmPickedElem) : null;
            if (eff != null) {
                int bg = eff.equals("Weak") ? 0xFFFFD24A : eff.equals("Absorbs") ? 0xFF5AD17A : 0xFF9AA0A8;
                rx = chip(c, eff, rx, b.centerY(), u, bg, 0xFF1A1A1A);
            }
            fitLabel(c, nm, x, b.centerY() + nameSz * 0.34f, nameSz, rx - x - 10 * u, WHITE, Paint.Align.LEFT);
            if ((cur & (1 << a)) != 0) bmCursor(c, b, u);
            bmHits.add(new Hit(b, BM_TARGET, a, 0));
            y += rowH + gap;
        }
    }

    private void drawEnemyDetail(Canvas c, RectF body, float u, JSONObject e) {
        RectF b = new RectF(body.left, body.top, body.left + 190 * u, body.top + 64 * u);
        bmButton(c, b, 0xFF3A3F5C, false, "↩ Back", 28 * u, u, false);
        bmHits.add(new Hit(b, BM_ENEMY_BACK, 0, 0));
        if (e == null) { bmEnemy = -1; return; }
        RectF in = new RectF(body.left, b.bottom + 10 * u, body.right, body.bottom);
        fill.setShader(null);
        fill.setColor(0xFF2A1018);
        c.drawRoundRect(in, 14 * u, 14 * u, fill);
        c.save();
        c.clipRect(in);
        RectF inner = new RectF(in.left + 20 * u, in.top, in.right - 20 * u, in.bottom);
        // the Auto tab's enemy panel, for this one enemy
        JSONArray all = state.optJSONArray("enemies");
        try {
            JSONArray one = new JSONArray();
            one.put(e);
            state.put("enemies", one);
            drawEnemies(c, inner, inner.top + 4 * u, u);
        } catch (JSONException ignored) {
        } finally {
            try { state.put("enemies", all); } catch (JSONException ignored) { }
        }
        c.restore();
    }

    /** A tap on the battle menu (or a drag of its list). */
    private boolean battleMenuTouch(MotionEvent e) {
        if (!bmShown) return false;
        float x = e.getX(), y = e.getY(), u = u();
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            if (!bmArea.contains(x, y)) return false;
            bmPressed = null;
            for (Hit h : bmHits) if (h.box.contains(x, y)) bmPressed = h;
            bmDragging = !bmListBox.isEmpty() && bmListBox.contains(x, y);
            bmDragMoved = false;
            bmDragY0 = y;
            bmScroll0 = bmScroll;
            return true;
        case MotionEvent.ACTION_MOVE:
            if (bmDragging) {
                float dy = y - bmDragY0;
                if (Math.abs(dy) > 14 * u) bmDragMoved = true;
                if (bmDragMoved) { bmScroll = bmScroll0 - dy; invalidate(); }
            }
            return bmPressed != null || bmDragging;
        case MotionEvent.ACTION_UP: {
            Hit h = bmPressed;
            boolean moved = bmDragMoved;
            bmPressed = null; bmDragging = false; bmDragMoved = false;
            if (h == null || moved || !h.box.contains(x, y)) { invalidate(); return h != null || moved; }
            Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            if (h.kind == BM_ENEMY) bmEnemy = bmEnemy == h.a ? -1 : h.a;
            else if (h.kind == BM_ENEMY_BACK) bmEnemy = -1;
            else if (h.kind == BM_MORE) { bmMore = !bmMore; bmEnemy = -1; if (bmMore) tab = 0; }
            else if (h.kind == BM_GUIDE) {
                refreshGuide();              // installed or removed meanwhile
                if (guide != null) openGuide();
                else GuideInstaller.start(getContext(), guideApp, getDisplay() != null ? getDisplay().getDisplayId() : -1);
            }
            else {
                if (h.kind == BM_LIMIT) { bmPicked = bmLimitName; bmPickedElem = 0; bmLimitPicked = android.os.SystemClock.uptimeMillis(); }
                nativeBattleMenu(h.kind, h.a, h.b);
            }
            invalidate();
            return true;
        }
        case MotionEvent.ACTION_CANCEL:
            bmPressed = null; bmDragging = false;
            return false;
        default:
            return false;
        }
    }

    // ---- touch --------------------------------------------------------------------------------

    private boolean legacyBattle() { return battleNow && regions != null && regions.length() > 0; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY(), u = u();
        if (state.optInt("ready") != 1) {   // blank: no buttons but the hide button
            pressed = null;
            boolean on = onHide != null && hideBox.contains(x, y);
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) hidePressed = on;
            else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                boolean hide = hidePressed && on && act == MotionEvent.ACTION_UP;
                hidePressed = false;
                if (hide) {
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    onHide.run();
                }
            }
            invalidate();
            return true;
        }
        if (dsOn()) return ds.touch(e);
        if (battleMenuTouch(e)) return true;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            pressed = null;
            pressedTab = -1;
            dragging = false;
            bookPressed = !legacyBattle() && !bookBox.isEmpty() && bookBox.contains(x, y);
            if (bookPressed) { invalidate(); return true; }
            hidePressed = onHide != null && !legacyBattle() && !hideBox.isEmpty() && hideBox.contains(x, y);
            if (hidePressed) { invalidate(); return true; }
            for (Button b : buttons) if (b.box.contains(x, y)) pressed = b;
            if (pressed == null && legacyBattle()) {
                if (y >= areaTop && y < areaBottom) battleTap(x, y);
            } else if (pressed == null) {
                for (int i = 0; i < tabBoxes.length; i++) if (tabBoxes[i].contains(x, y)) pressedTab = i;
                if (pressedTab < 0 && panelBox.contains(x, y)) {
                    dragging = true;
                    dragMoved = false;
                    dragY0 = y;
                    dragScroll0 = scroll[shownView];
                }
            }
            invalidate();
            return true;
        case MotionEvent.ACTION_MOVE:
            if (dragging) {
                float dy = y - dragY0;
                if (Math.abs(dy) > 14 * u) dragMoved = true;
                if (dragMoved) { scroll[shownView] = dragScroll0 - dy; invalidate(); }
            }
            return true;
        case MotionEvent.ACTION_UP:
            if (hidePressed) {
                hidePressed = false;
                invalidate();
                if (hideBox.contains(x, y) && onHide != null) {
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    onHide.run();
                }
                return true;
            }
            if (bookPressed) {
                bookPressed = false;
                if (bookBox.contains(x, y)) {
                    refreshGuide();          // installed or removed meanwhile
                    if (guide != null) openGuide();   // new, or in front again where it was left (#30)
                    else GuideInstaller.start(getContext(), guideApp, getDisplay() != null ? getDisplay().getDisplayId() : -1);
                }
                invalidate();
                return true;
            }
            if (pressedTab >= 0) {
                int t = pressedTab;
                pressedTab = -1;
                if (tabBoxes[t].contains(x, y)) selectTab(t);
                invalidate();
                return true;
            }
            if (dragging) {
                dragging = false;
                if (!dragMoved && wmBox.contains(x, y)) {     // the world map: close up or the whole world
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    wmWhole = !wmWhole;
                    prefs.edit().putBoolean("wm_whole", wmWhole).apply();
                } else if (!dragMoved && missBox.contains(x, y)) {   // the missables strip: open or close its list
                    Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                    missOpen = !missOpen;
                } else if (!dragMoved) {
                    for (int i = 0; i < toggleBoxes.size(); i++) {
                        if (toggleBoxes.get(i).contains(x, y)) {
                            Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                            nativeCommand(toggleCmds.get(i));
                        }
                    }
                }
                invalidate();
                return true;
            }
            Button b = pressed;
            pressed = null;
            if (b != null && b.box.contains(x, y)) fire(b);
            invalidate();
            return true;
        case MotionEvent.ACTION_CANCEL:
            pressed = null;
            pressedTab = -1;
            bookPressed = false;
            hidePressed = false;
            dragging = false;
            invalidate();
            return true;
        default:
            return true;
        }
    }

    private void selectTab(int t) {
        Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        if (t == tabs().length) wide = !wide;        // « / »: the party column
        else if (t == 0 && tab == 0 && bmMore && battleNow) bmMore = false;   // Auto again: back to the battle on its own
        else tab = t;
        prefs.edit().putInt("tab", tab).putBoolean("wide", wide).apply();
    }

    /** A tap on the game's battle windows: back to the game's 2D coordinates through the
     *  layout native code drew them with; the game thread steers the cursor there. A tap
     *  outside them (choosing a target on the top screen) confirms. */
    private void battleTap(float x, float y) {
        Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        for (int i = 0; regions != null && i < regions.length(); i++) {
            JSONArray r = regions.optJSONArray(i);
            if (r == null || r.length() < 8) continue;
            float dx = (float) r.optDouble(4), dy = (float) r.optDouble(5), dw = (float) r.optDouble(6), dh = (float) r.optDouble(7);
            if (x < dx || x >= dx + dw || y < dy || y >= dy + dh) continue;
            float sx0 = (float) r.optDouble(0), sy0 = (float) r.optDouble(1), sx1 = (float) r.optDouble(2), sy1 = (float) r.optDouble(3);
            nativeBattleTap(sx0 + (x - dx) / dw * (sx1 - sx0), sy0 + (y - dy) / dh * (sy1 - sy0));
            return;
        }
        nativeBattleTap(-1, -1);
    }

    private void fire(Button b) {
        Haptics.tap(CompanionView.this, android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        // FF8 (FFNx's Steam layout): B (0x2000) opens the menu, Y (0x8000) is cancel, so Back
        // in a battle is a plain cancel; FF7's Back steps its battle windows (companion_render.cpp)
        final int pad = ff8() && b.pad == PAD_Y ? (battleNow ? 0x8000 : 0x2000) : b.pad;
        if (!ff8() && battleNow && b.pad == PAD_Y) { nativeBattleBack(); return; }
        if (b.cmd == CMD_LEAVE) { leaveTap(); return; }
        if (pad != 0) {
            // held long enough for the game to see it (it reads the pad once per frame)
            nativeTap(pad);
            handler.postDelayed(() -> nativeTap(0), 150);
            return;
        }
        nativeCommand(b.cmd);
        flash = b.cmd == CMD_SAVE ? "Saving state..." : b.cmd == CMD_LOAD ? "Loading state..." : null;
        flashUntil = System.currentTimeMillis() + 1500;
    }
}
