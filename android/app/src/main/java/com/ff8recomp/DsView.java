package com.ff8recomp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The second screen's "DS view" (Settings > Screen > Second screen style), beside CompanionView's
 * panels: one big thing a screen, made of FF8's own pieces (DsArt). The party is a Triple Triad hand
 * down the right side, each on their own card: blue is well, red in danger, face down KO.
 *
 * Walking: the area's floor plan on the card table. World map: the globe (DsGlobe). Battle: the member
 * whose turn it is and the enemy as cards, with the commands, lists and targets between them; HP and time
 * stay on the top screen (BattleHud). A card opens that member's junctions; More holds every other page
 * and the app's tools. Nothing large is on both screens: with the game's own menu open the hand goes away.
 * Laid out on 1240 x 1080 units (the AYN Thor's lower screen). The state and the touches are
 * CompanionView's: the same feed and commands.
 */
final class DsView {
    private static final float W = 1240, H = 1080;
    private static final int WHITE = 0xFFFFFFFF, SOFT = 0xFFC8C8C8, GREY = 0xFF8C8C8C, YELLOW = 0xFFF6F03C, GOLD = 0xFFFFD65A;

    private static final int HOME = 0, JUNCTION = 1, MAGIC = 2, GF = 3, ITEMS = 4, CARDS = 5, MISSABLE = 6, RECORDS = 7, WORLD = 8, MORE = 9;
    private static final int K_PAGE = 200, K_MEMBER = 201, K_GUIDE = 203, K_CMD = 204, K_MENU = 205, K_ENEMY = 207, K_SUMMON = 208, K_NOTICE = 209, K_LEAVE = 210;

    private final CompanionView v;
    private volatile DsArt art;
    private final DsGlobe globe = new DsGlobe();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), pic = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private float scale = 1, left, top;

    private int page = HOME, member, enemy;
    private boolean battleBefore;
    private JSONObject s = new JSONObject();

    private static final class Hit {
        final RectF box; final int kind, a;
        Hit(RectF box, int kind, int a) { this.box = box; this.kind = kind; this.a = a; }
    }
    private final List<Hit> hits = new ArrayList<>();
    private Hit pressed;
    private final RectF list = new RectF();              // the part of the page that scrolls (empty: none)
    private float scroll, scrollMax, scroll0, downY;
    private boolean moved, dragging;
    private int scrollFor = -1, cursorSeen = -1;
    private String picked = "";
    private int pickedElem;
    private String summon;                               // a GF tapped on the left: its list entry is taken as soon as the list is up
    private long summonAt;
    private JSONArray lastCmds;
    private int lastWho;

    DsView(CompanionView v) {
        this.v = v;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Off the UI thread. */
    void load(java.io.File game) {
        DsArt a = DsArt.load(game);
        if (a != null) a.changed = v::postInvalidate;
        art = a;
        v.postInvalidate();
    }

    boolean ready() { return art != null; }

    // ---- pieces -------------------------------------------------------------------------------

    private Canvas c;

    private void text(String t, float x, float y, float cap, int color) { art.text(c, t, x, y, cap, color); }
    private void right(String t, float x, float y, float cap, int color) { art.text(c, t, x - art.width(t, cap), y, cap, color); }
    private void centre(String t, float x, float y, float cap, int color) { art.text(c, t, x - art.width(t, cap) / 2, y, cap, color); }

    /** Text no wider than max: smaller (to 25 units), then cut. mid is the middle of the capitals; align 0 left, 1 centre. */
    private void fit(String t, float x, float mid, float cap, float max, int color, int align) {
        float w = art.width(t, cap);
        if (w > max) {
            cap = Math.max(25, cap * max / w);
            while (t.length() > 1 && art.width(t, cap) > max + 1) t = t.substring(0, t.length() - 1);
            w = art.width(t, cap);
        }
        art.text(c, t, align == 0 ? x : x - w / 2, mid - cap / 2, cap, color);
    }

    /** Text with a dark edge: it reads on the map too. */
    private void edged(String t, float x, float y, float cap, int color) {
        for (int i = 0; i < 8; i++) art.text(c, t, x + (float) Math.cos(i * Math.PI / 4) * 3.2f, y + (float) Math.sin(i * Math.PI / 4) * 3.2f, cap, 0xFF000000);
        art.text(c, t, x, y, cap, color);
    }

    private static int grey(int g, float k) { int q = Math.min(255, Math.round(g * k)); return 0xFF000000 | q << 16 | q << 8 | q; }

    /** The menu's grey window, with one of its small labels on the frame. */
    private void window(float x, float y, float w, float h, int tag, float shade) {
        int[] g = { grey(58, shade), grey(98, shade), grey(104, shade), grey(100, shade) };
        fill.setColor(0xFFFFFFFF);
        fill.setShader(new LinearGradient(x, 0, x + w, 0, g, new float[] { 0, 0.45f, 0.6f, 1 }, Shader.TileMode.CLAMP));
        c.drawRect(x, y, x + w, y + h, fill);
        fill.setShader(null);
        int[] up = { 12, 150, 150, 84 }, down = { 12, 30, 30, 58 };
        for (int i = 0; i < 4; i++) {
            fill.setColor(grey(up[i], shade));
            c.drawRect(x + i, y + i, x + w - i, y + i + 1, fill);
            c.drawRect(x + i, y + i, x + i + 1, y + h - i, fill);
            fill.setColor(grey(down[i], shade));
            c.drawRect(x + i, y + h - i - 1, x + w - i, y + h - i, fill);
            c.drawRect(x + w - i - 1, y + i, x + w - i, y + h - i, fill);
        }
        if (tag >= 0) art.tag(c, tag, x + 18, Math.max(0, y - 6), 36);
    }

    private void rule(float x0, float x1, float y) {
        fill.setColor(0xFF464646);
        c.drawRect(x0, y, x1, y + 3, fill);
        fill.setColor(0xFF868686);
        c.drawRect(x0, y + 3, x1, y + 5, fill);
    }

    private void hit(float x, float y, float w, float h, int kind, int a) {
        hits.add(new Hit(new RectF(x, y, x + w, y + h), kind, a));
        if (pressed == null || moved || pressed.kind != kind || pressed.a != a) return;
        fill.setColor(0x40FFFFFF);                       // the touch answers
        c.drawRect(x + 4, y + 4, x + w - 4, y + h - 4, fill);
    }

    private void button(float x, float y, float w, float h, String t, int kind, int a, int color) {
        window(x, y, w, h, DsArt.T_NONE, 1);
        fit(t, x + w / 2, y + h / 2, 40, w - 30, color, 1);
        hit(x, y, w, h, kind, a);
    }

    /** The menu's hand, its finger at tip, breathing a little as the game's waits. */
    private void pointer(float tip, float mid, float h) {
        float bob = (float) Math.sin(SystemClock.uptimeMillis() / 160.0) * 4, w = h * 47.4f / 27.5f;
        art.hand(c, tip - w + bob, mid - h * 0.44f, h);
        v.postInvalidateDelayed(33);
    }

    private void cardAt(int index, boolean red, float x, float y, float h, float light) {
        float w = h * DsArt.CARD_ASPECT;
        fill.setColor(0x70000000);
        c.drawRect(x + 7, y + 9, x + w + 7, y + h + 9, fill);
        Bitmap b = art.card(index, red);
        if (b == null) b = art.card(DsArt.BACK, false);
        r.set(x, y, x + w, y + h);
        if (b != null) c.drawBitmap(b, null, r, pic);
        if (light < 1) {
            fill.setColor(Math.round(255 * (1 - light)) << 24);
            c.drawRect(r, fill);
        }
    }

    /** The game writes HP yellow from where a Limit Break is possible (32 %); the card turns red there. */
    private static boolean low(JSONObject m) { return m.optInt("hp") * 100L <= m.optInt("mhp") * 32L; }
    private static int memberCard(JSONObject m) {
        int id = m.optInt("id");
        return m.optInt("hp") <= 0 || id < 0 || id > 10 ? DsArt.BACK : DsArt.CHAR_CARD[id];
    }

    private JSONObject party(int i) {
        JSONArray a = s.optJSONArray("party");
        return a == null ? null : a.optJSONObject(i);
    }

    /** The party down the right side; sel: the one whose page is open slides out, the others go dark. */
    private void hand(int sel) {
        final float ch = 268, cw = ch * DsArt.CARD_ASPECT;
        for (int i = 0; i < 3; i++) {
            JSONObject m = party(i);
            if (m == null) continue;
            float y = 12 + i * 356, x = 1066 - cw / 2 - (sel == i ? 48 : 0);
            boolean red = low(m);
            cardAt(memberCard(m), red, x, y, ch, sel < 0 || sel == i ? 1 : 0.5f);
            art.tag(c, DsArt.T_HP, 936, y + ch + 29, 34);
            art.number(c, m.optInt("hp"), 1200, y + ch + 10, 62, m.optInt("hp") <= 0 ? 2 : red ? 1 : 0);
            hit(900, y - 6, 332, 350, K_MEMBER, i);
        }
    }

    private void cloth(boolean hand) {
        Bitmap b = art.cloth;
        if (b == null) c.drawColor(0xFF3A2A14);
        else {
            r.set(0, 0, W * 1.19f, H * 1.2f);
            if (b.getWidth() < 400) r.set(0, 0, W, H);
            c.drawBitmap(b, null, r, pic);
        }
        fill.setColor(0x19000000);
        c.drawRect(0, 0, W, H, fill);
        if (!hand) return;
        fill.setColor(0xFF000000);
        fill.setShader(new LinearGradient(850, 0, 970, 0, 0x00000000, 0xA8000000, Shader.TileMode.CLAMP));
        c.drawRect(850, 0, W, H, fill);
        fill.setShader(null);
    }

    private String place() {
        String t = s.optString("loc");
        if (t.startsWith("Menu - ")) t = t.substring(7);
        if (!t.isEmpty()) lastPlace = t;                 // after a battle the game has none until you are back
        return lastPlace;
    }
    private String lastPlace = "";
    private void heading(String t, float w) {
        window(8, 8, w, 120, DsArt.T_INFO, 1);
        fit(t, 40, 78, 48, w - 64, WHITE, 0);
    }

    /**
     * What can be missed here (Missables), under the place's name: one line, as on the panels' Auto tab. On
     * reaching a new stretch of the story it unfolds by itself for a while; a touch folds it and opens it.
     */
    private void notice(float w) {
        Missables.Stretch m = v.missables();
        if (m == null) { noticeFor = null; return; }
        long now = SystemClock.uptimeMillis();
        if (noticeFor != m) {
            noticeFor = m;
            noticeOpen = v.newStretch(m);
            noticeUntil = now + 12000;
            noticeAt = 0;
        }
        if (noticeOpen && noticeUntil > 0 && now > noticeUntil) noticeOpen = false;
        noticeAt += ((noticeOpen ? 1 : 0) - noticeAt) * 0.3f;
        if (Math.abs(noticeAt - (noticeOpen ? 1 : 0)) < 0.01f) noticeAt = noticeOpen ? 1 : 0;
        List<String> l = new ArrayList<>();
        for (String t : m.things) {
            boolean one = true;
            for (String k : wrap(t, w - 110, 34)) { l.add((one ? "*" : " ") + k); one = false; }
        }
        float h = NOTICE_H + noticeAt * Math.min(700, l.size() * 50 + 14);
        window(8, 136, w, h, DsArt.T_NOTICE, 1);
        fit("Can be missed here: " + m.things.length, 40, 136 + 49, 36, w - 120, GOLD, 0);
        float ax = w - 36, ay = 136 + 47, up = 1 - 2 * noticeAt;      // the little arrow turns over as it opens
        tri(ax - 13, ay - 8 * up, ax + 13, ay - 8 * up, ax, ay + 10 * up, GOLD);
        if (noticeAt > 0) {
            c.save();
            c.clipRect(12, 136 + 76, 4 + w, 136 + h - 6);
            for (int i = 0; i < l.size(); i++) bullet(l.get(i), 40, 136 + 88 + i * 50, 34);
            c.restore();
        }
        hit(8, 132, w, h + 18, K_NOTICE, 0);
    }
    private static final float NOTICE_H = 78;
    private Missables.Stretch noticeFor;
    private boolean noticeOpen;
    private long noticeUntil;
    private float noticeAt;

    /** A line of a list; one that starts an entry ('*') has the gold diamond. */
    private void bullet(String t, float x, float y, float cap) {
        if (t.charAt(0) == '*') {
            c.save();
            c.rotate(45, x + 10, y + cap / 2);
            fill.setColor(GOLD);
            c.drawRect(x + 2, y + cap / 2 - 8, x + 18, y + cap / 2 + 8, fill);
            c.restore();
        }
        text(t.substring(1), x + 36, y, cap, WHITE);
    }

    /** The buttons along the bottom: words, kind, argument each. */
    private void foot(float w, Object... q) {
        int n = q.length / 3;
        float bw = (w - (n - 1) * 8) / n;
        for (int i = 0; i < n; i++) {
            int k = (Integer) q[3 * i + 1], a = (Integer) q[3 * i + 2];
            float x = 8 + i * (bw + 8);
            button(x, 960, bw, 112, (String) q[3 * i], k, a, WHITE);
            if (k == K_GUIDE && !v.hasGuide()) {         // not installed yet: the green dot, as on the panels
                fill.setColor(GuideInstaller.busy ? 0xFFE0B020 : 0xFF40B060);
                c.drawCircle(x + bw - 24, 984, 9, fill);
            }
        }
    }

    // ---- the screen ---------------------------------------------------------------------------

    void draw(Canvas canvas, int vw, int vh, JSONObject state) {
        s = state;
        c = canvas;
        boolean battle = "battle".equals(s.optString("mode"));
        if (battle != battleBefore) {
            battleBefore = battle;
            page = HOME; enemy = 0; pressed = null; picked = ""; pickedElem = 0; lastCmds = null; summon = null;
        }
        c.drawColor(0xFF000000);
        if (art == null) return;
        hits.clear();
        list.setEmpty();
        scale = Math.min(vw / W, vh / H);
        left = (vw - W * scale) / 2;
        top = (vh - H * scale) / 2;
        c.save();
        c.translate(left, top);
        c.scale(scale, scale);
        c.clipRect(0, 0, W, H);
        if (!(battle && page == HOME) && page != scrollFor) { scrollFor = page; scroll = 0; }
        switch (page) {
        case JUNCTION: junction(); break;
        case MAGIC: magic(); break;
        case GF: gfs(); break;
        case ITEMS: items(); break;
        case CARDS: cards(); break;
        case MISSABLE: missable(); break;
        case RECORDS: records(); break;
        case WORLD: world(true); break;
        case MORE: more(battle); break;
        default:
            if (battle) battle();
            else if ("cards".equals(s.optString("mode"))) table();
            else if ("world".equals(v.lastPlay)) world(false);
            else walking();
        }
        String t = v.note();
        if (t != null) {
            float w = Math.min(W - 60, art.width(t, 40) + 80);
            window((W - w) / 2, 800, w, 100, DsArt.T_NONE, 1);
            fit(t, W / 2, 850, 40, w - 40, GOLD, 1);
        }
        c.restore();
    }

    // ---- walking ------------------------------------------------------------------------------

    private final Path screen = new Path();
    private final Matrix matrix = new Matrix();
    private float[] walls = new float[0];
    private float fx0, fx1, fz0, fz1, px, pz;
    private Object framed, floorShape;
    private final android.graphics.Region floorArea = new android.graphics.Region();
    private long mapAt;

    private void walking() {
        boolean hand = !"menu".equals(s.optString("mode"));     // the game's menu shows the party itself
        cloth(hand);
        float w = hand ? 876 : 1224;
        float from = v.missables() != null ? 148 + NOTICE_H + 8 : 148;
        if (v.fmGeo != null) floor(new RectF(30, from, w - 10, 944));
        heading(place(), w);
        notice(w);
        if (v.guideButton()) foot(w, "More", K_PAGE, MORE, "Guide", K_GUIDE, 0);
        else foot(w, "More", K_PAGE, MORE);   // Settings: no Guide button
        if (hand) hand(-1);
    }

    private void floor(RectF in) {
        long now = System.nanoTime();
        float dt = mapAt == 0 ? 0.016f : Math.min(0.1f, (now - mapAt) / 1e9f);
        mapAt = now;
        if (framed == null) { fx0 = v.fmMinX; fx1 = v.fmMaxX; fz0 = v.fmMinZ; fz1 = v.fmMaxZ; }
        if (framed != v.fmGeo) {
            framed = v.fmGeo;
            px = v.fmTx; pz = v.fmTz;
        }
        float k = Math.min(1, dt * 6), pk = Math.min(1, dt * 10);
        fx0 += (v.fmMinX - fx0) * k; fx1 += (v.fmMaxX - fx1) * k; fz0 += (v.fmMinZ - fz0) * k; fz1 += (v.fmMaxZ - fz1) * k;
        px += (v.fmTx - px) * pk; pz += (v.fmTz - pz) * pk;
        float sc = Math.min(in.width() / (fx1 - fx0), in.height() / (fz1 - fz0));
        float ox = in.centerX() - (fx0 + fx1) / 2 * sc, oz = in.centerY() + (fz0 + fz1) / 2 * sc;
        c.save();
        c.clipRect(0, 130, in.right + 10, 958);
        matrix.setScale(sc, sc);
        matrix.postTranslate(ox, oz);
        // levels (FF7Recomp 2.0.62): the floors above and below yours faint and under it, yours as always
        final int me = v.fmGroups > 1 ? v.fmMe : -1;
        for (int pass = 0; pass < 2; pass++) for (int g = 0; g < v.fmFloors.size(); g++) {
            boolean mine = me < 0 || g == me;
            if (mine != (pass == 1)) continue;
            v.fmFloors.get(g).transform(matrix, screen);
            fill.setColor(mine ? 0xE0FAE8BA : 0x48FAE8BA);   // pale, as if cut out and laid on the cloth
            c.drawPath(screen, fill);
            float[] wl = v.fmWallsOf.get(g);
            if (walls.length < wl.length) walls = new float[wl.length];
            for (int i = 0; i + 1 < wl.length; i += 2) { walls[i] = ox + wl[i] * sc; walls[i + 1] = oz - wl[i + 1] * sc; }
            line.setColor(mine ? 0xFF3A1C08 : 0x663A1C08);
            line.setStrokeWidth(mine ? 5 : 3);
            c.drawLines(walls, 0, wl.length, line);
        }
        for (float[] l : v.fmLadders) {                   // ladder ends on your level, with the way they go
            if (me >= 0 && (int) l[3] != me) continue;
            ladder(ox + l[0] * sc, oz - l[1] * sc, (int) l[2]);
        }

        float T = (now % 1_000_000_000_000L) / 1e9f;
        List<RectF> taken = new ArrayList<>();
        float X = ox + px * sc, Y = oz - pz * sc;
        if (v.fmHavePlayer) taken.add(new RectF(X - 32, Y - 96, X + 32, Y + 14));
        JSONObject m = s.optJSONObject("map");
        JSONArray pts = m == null ? null : m.optJSONArray("pts");
        for (int i = 0; pts != null && i < pts.length(); i++) {
            JSONArray q = pts.optJSONArray(i);
            if (q == null) continue;
            float x = ox + q.optInt(1) * sc, y = oz - q.optInt(2) * sc, glow = 0.5f + 0.5f * (float) Math.sin(T * 2.4 + i);
            boolean elsewhere = v.fmAbove(v.fmPointGroup(m, i)) != 0;   // on another level: faint
            if (elsewhere) c.saveLayerAlpha(x - 60, y - 60, x + 60, y + 60, 90);
            switch (q.optInt(0)) {
            case 6: drawPoint(x, y, q.optInt(3) == 1, glow); break;
            case 7: savePoint(x, y, glow); break;
            case 10:
                halo(x, y, 40, 0xFFC830, 0.45f + 0.4f * glow);
                star(x, y);
                break;
            case 13:                                     // the story goes on here: a yellow sign with "!"
                halo(x, y, 44, 0xFFE85A, 0.5f + 0.4f * glow);
                storyMark(x, y);
                break;
            case 11:
                c.save();
                c.rotate(8, x, y);
                cardAt(DsArt.BACK, false, x - 21, y - 27, 54, 1);
                c.restore();
                break;
            default:                                     // people without a game or a gift: they are on the top screen
                if (elsewhere) c.restore();
                continue;
            }
            if (elsewhere) c.restore();
            taken.add(new RectF(x - 30, y - 30, x + 30, y + 30));
        }
        float cx = ox + (v.fmMinX + v.fmMaxX) / 2 * sc, cy = oz - (v.fmMinZ + v.fmMaxZ) / 2 * sc;
        List<float[]> names = new ArrayList<>();
        for (int i = 0; i < v.fmExits.size(); i++) {
            float[] e = v.fmExits.get(i);
            float x1 = ox + e[0] * sc, y1 = oz - e[1] * sc, x2 = ox + e[2] * sc, y2 = oz - e[3] * sc, mx = (x1 + x2) / 2, my = (y1 + y2) / 2;
            float nx = y1 - y2, ny = x2 - x1, n = (float) Math.hypot(nx, ny);
            if (n < 0.01f) { nx = mx - cx; ny = my - cy; n = Math.max(0.01f, (float) Math.hypot(nx, ny)); }
            nx /= n; ny /= n;
            if (!outward(mx, my, nx, ny, cx, cy, ox, oz, sc)) { nx = -nx; ny = -ny; }
            int way = v.fmAbove(i < v.fmExitGroup.size() ? v.fmExitGroup.get(i) : -1);
            if (way != 0) c.saveLayerAlpha(mx - 60, my - 60, mx + 60, my + 60, 120);   // an exit on another level: fainter
            arrow(mx, my, (float) Math.toDegrees(Math.atan2(ny, nx)));
            if (way != 0) { c.restore(); step(mx + 34, my - 30, way > 0); }      // with the way to it
            taken.add(new RectF(mx - 30, my - 30, mx + 30, my + 30));
            names.add(new float[] { mx, my, i });
        }
        if (v.fmHavePlayer) you(X, Y);
        for (float[] e : names) {
            String t = v.fmExitLabels.get((int) e[2]);
            if (t.isEmpty()) continue;
            float cap = 30, w = art.width(t, cap);
            float[][] spots = { { e[0] - w / 2, e[1] - 72 }, { e[0] - w / 2, e[1] + 40 }, { e[0] + 42, e[1] - 15 }, { e[0] - w - 42, e[1] - 15 },
                    { e[0] - w / 2, e[1] - 132 }, { e[0] - w / 2, e[1] + 96 } };
            RectF best = null;
            for (float[] p : spots) {
                float x = Math.max(16, Math.min(in.right - w, p[0])), y = Math.max(in.top - 8, Math.min(916, p[1]));
                RectF b = new RectF(x - 6, y - 8, x + w + 6, y + cap + 10);
                boolean free = true;
                for (RectF o : taken) if (RectF.intersects(o, b)) { free = false; break; }
                if (best == null || free) best = b;
                if (free) break;
            }
            taken.add(best);
            edged(t, best.left + 6, best.top + 8, cap, WHITE);
        }
        c.restore();
        v.postInvalidateDelayed(33);
    }

    /** Where the story goes on (kind 13): a yellow diamond with "!", outlined dark. */
    private void storyMark(float x, float y) {
        Path d = new Path();
        d.moveTo(x, y - 26); d.lineTo(x + 22, y); d.lineTo(x, y + 26); d.lineTo(x - 22, y); d.close();
        fill.setColor(0xFFFFE85A);
        c.drawPath(d, fill);
        line.setColor(0xFF281C00);
        line.setStrokeWidth(4);
        c.drawPath(d, line);
        fill.setColor(0xFF281C00);
        c.drawRect(x - 3.5f, y - 15, x + 3.5f, y + 4, fill);
        c.drawCircle(x, y + 11, 4, fill);
    }

    /** A small yellow arrowhead: up a level (or down). */
    private void step(float x, float y, boolean up) {
        Path t = new Path();
        float h = up ? -13 : 13;
        t.moveTo(x, y + h); t.lineTo(x + 15, y - h); t.lineTo(x - 15, y - h); t.close();
        fill.setColor(0xFFFFE85A);
        c.drawPath(t, fill);
        line.setColor(0xFF281C00);
        line.setStrokeWidth(3);
        c.drawPath(t, line);
    }

    /** A ladder's end on the plan: dark rails and rungs, and the way it goes (1 up, 2 down). */
    private void ladder(float x, float y, int way) {
        fill.setColor(0xFF3A1C08);
        c.drawRect(x - 14, y - 24, x - 8, y + 24, fill);
        c.drawRect(x + 8, y - 24, x + 14, y + 24, fill);
        for (int k = 0; k < 4; k++) c.drawRect(x - 9, y - 20 + k * 13, x + 9, y - 15 + k * 13, fill);
        if (way != 0) step(x, way == 1 ? y - 44 : y + 44, way == 1);
    }

    /** Whether an exit's way out lies along its line's normal: the side with less floor, else the one away from the middle. */
    private boolean outward(float mx, float my, float nx, float ny, float cx, float cy, float ox, float oz, float sc) {
        if (floorShape != v.fmGeo) {
            floorShape = v.fmGeo;
            floorArea.setPath(v.fmFloor, new android.graphics.Region(-32000, -32000, 32000, 32000));
        }
        int ahead = 0, behind = 0;
        for (float d = 10; d <= 900; d += 10) {
            if (floorArea.contains(Math.round((mx + nx * d - ox) / sc), Math.round((my + ny * d - oz) / sc))) ahead++;
            if (floorArea.contains(Math.round((mx - nx * d - ox) / sc), Math.round((my - ny * d - oz) / sc))) behind++;
        }
        if (Math.abs(ahead - behind) > 1) return ahead < behind;
        return nx * (mx - cx) + ny * (my - cy) >= 0;
    }

    private void halo(float x, float y, float rad, int rgb, float a) {
        fill.setColor(0xFF000000);
        fill.setShader(new RadialGradient(x, y, rad, Math.round(255 * a) << 24 | rgb, rgb, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, rad, fill);
        fill.setShader(null);
    }

    private void drawPoint(float x, float y, boolean empty, float glow) {
        if (!empty) halo(x, y, 46, 0xA030F0, 0.55f + 0.4f * glow);
        Path p = new Path();
        p.moveTo(x, y - 25); p.lineTo(x + 19, y); p.lineTo(x, y + 25); p.lineTo(x - 19, y); p.close();
        if (!empty) {
            fill.setColor(0xFF000000);
            fill.setShader(new LinearGradient(x - 12, y - 20, x + 12, y + 20, 0xFFF6DCFF, 0xFFC060F0, Shader.TileMode.CLAMP));
            c.drawPath(p, fill);
            fill.setShader(null);
        }
        line.setColor(empty ? 0xFF7A4A90 : 0xFF3A0A50);
        line.setStrokeWidth(empty ? 5 : 4);
        c.drawPath(p, line);
    }

    private void savePoint(float x, float y, float glow) {
        halo(x, y, 50, 0x2070FF, 0.5f + 0.4f * glow);
        line.setStrokeWidth(8);
        line.setColor(0xFF1C50C0);
        c.drawCircle(x, y, 20, line);
        line.setStrokeWidth(3);
        line.setColor(0xFFD8ECFF);
        c.drawCircle(x, y, 20, line);
        fill.setColor(0xFFE8F4FF);
        c.drawCircle(x, y, 7, fill);
    }

    private void star(float x, float y) {
        Path p = new Path();
        for (int i = 0; i < 10; i++) {
            double a = -Math.PI / 2 + i * Math.PI / 5, q = i % 2 == 0 ? 25 : 11;
            float sx = x + (float) (Math.cos(a) * q), sy = y + (float) (Math.sin(a) * q);
            if (i == 0) p.moveTo(sx, sy); else p.lineTo(sx, sy);
        }
        p.close();
        fill.setColor(0xFFFFE03C);
        c.drawPath(p, fill);
        line.setColor(0xFF4A3000);
        line.setStrokeWidth(4);
        c.drawPath(p, line);
    }

    private void tri(float x0, float y0, float x1, float y1, float x2, float y2, int color) {
        Path p = new Path();
        p.moveTo(x0, y0); p.lineTo(x1, y1); p.lineTo(x2, y2); p.close();
        fill.setColor(color);
        c.drawPath(p, fill);
    }

    private void arrow(float x, float y, float deg) {
        c.save();
        c.translate(x, y);
        c.rotate(deg);
        tri(-30, -21, 32, 0, -30, 21, 0xFF180E06);
        tri(-24, -13, 20, 0, -24, 0, 0xFFFFFFFF);
        tri(-24, 0, 20, 0, -24, 13, 0xFFC4C4C4);
        c.restore();
    }

    private void oval(float x, float y, float w, float h, int color) {
        fill.setColor(color);
        r.set(x - w, y - h, x + w, y + h);
        c.drawOval(r, fill);
    }

    /** Where you are: the yellow marker the battles put over whose turn it is. */
    private void you(float x, float y) {
        oval(x, y, 21, 9, 0x80000000);
        oval(x, y, 10, 8, 0xFF282828);
        oval(x, y, 7, 5.5f, 0xFFFFFFFF);
        y -= 14 + 5 * (float) Math.abs(Math.sin(SystemClock.uptimeMillis() / 330.0));
        tri(x - 32, y - 62, x + 32, y - 62, x, y, 0xFF1E1E00);
        tri(x - 27, y - 59, x + 5, y - 59, x, y - 8, 0xFFFFF654);
        tri(x + 5, y - 59, x + 27, y - 59, x, y - 8, 0xFFBEB018);
    }

    /** While the card game is on above: the record, on the table. */
    private void table() {
        cloth(false);
        heading("Triple Triad", 1224);
        JSONObject t = s.optJSONObject("tt");
        if (t == null) return;
        String[] n = { "Won", "Lost", "Draws", "Kinds of card", "Rare cards" };
        int[] q = { t.optInt("wins"), t.optInt("losses"), t.optInt("draws"), t.optInt("kinds"), t.optInt("rare") };
        window(220, 300, 800, 500, DsArt.T_NONE, 1);
        for (int i = 0; i < 5; i++) { text(n[i], 270, 340 + i * 90, 44, WHITE); right(String.valueOf(q[i]), 970, 340 + i * 90, 44, WHITE); }
    }

    // ---- the world ----------------------------------------------------------------------------

    private float wx = -1, wz;

    private void world(boolean flat) {
        boolean hand = !"menu".equals(s.optString("mode")) && !flat;
        JSONObject wm = s.optJSONObject("wmap");
        JSONArray p = wm == null ? null : wm.optJSONArray("p");
        if (p != null && p.length() >= 2) { wx = p.optInt(0) / (float) WorldMap8.WORLD_W; wz = p.optInt(1) / (float) WorldMap8.WORLD_H; }
        Bitmap map = v.worldMap8;
        float w = hand ? 876 : 1224;
        if (map == null) fit("The world map is being painted", 8 + w / 2, 540, 40, w - 40, SOFT, 1);
        else if (flat) {
            float mh = 804, mw = mh * map.getWidth() / map.getHeight();
            fill.setColor(0xFF1C3A6C);
            c.drawRect(8, 136, 1232, 952, fill);
            RectF at = new RectF(620 - mw / 2, 142, 620 + mw / 2, 142 + mh);
            c.drawBitmap(map, null, at, pic);
            WorldPlaces8.Place[] ps = WorldPlaces8.all();
            float[] sx = new float[ps.length], sy = new float[ps.length];
            for (int i = 0; i < ps.length; i++) { sx[i] = at.left + ps[i].x / (float) WorldMap8.WORLD_W * mw; sy[i] = at.top + ps[i].z / (float) WorldMap8.WORLD_H * mh; }
            places(ps, sx, sy, new float[] { 14, 142, 1226, 946 }, wx >= 0 ? at.left + wx * mw : Float.NaN, at.top + wz * mh, 24);
            if (wx >= 0) you(at.left + wx * mw, at.top + wz * mh);
        } else {
            final float up = v.missables() != null ? NOTICE_H + 8 : 0, d = 806 - up, gx = 8 + (w - d) / 2, gy = 142 + up;
            fill.setColor(0xFF000000);
            fill.setShader(new RadialGradient(gx + d / 2, gy + d / 2, d / 2 + 26, new int[] { 0xFF4678D2, 0x804678D2, 0x004678D2 },
                    new float[] { 0.93f, 0.95f, 1 }, Shader.TileMode.CLAMP));
            c.drawCircle(gx + d / 2, gy + d / 2, d / 2 + 26, fill);
            fill.setShader(null);
            globe.want(map, wx < 0 ? 0.5f : wx, wx < 0 ? 0.5f : wz, Math.round(d * scale), v::postInvalidate);
            DsGlobe.Picture g = globe.now;
            if (g != null) {
                r.set(gx, gy, gx + d, gy + d);
                c.drawBitmap(g.b, null, r, pic);
                WorldPlaces8.Place[] ps = WorldPlaces8.all();
                float[] sx = new float[ps.length], sy = new float[ps.length];
                for (int i = 0; i < ps.length; i++) {
                    float[] q = DsGlobe.where(g, ps[i].x / (float) WorldMap8.WORLD_W, ps[i].z / (float) WorldMap8.WORLD_H);
                    sx[i] = q == null ? Float.NaN : gx + d / 2 + q[0] * d / 2;
                    sy[i] = q == null ? Float.NaN : gy + d / 2 + q[1] * d / 2;
                }
                places(ps, sx, sy, new float[] { 14, gy, w - 6, gy + d }, wx >= 0 ? gx + d / 2 : Float.NaN, gy + d / 2 - g.up * d / 2, 28);
                if (wx >= 0) you(gx + d / 2, gy + d / 2 - g.up * d / 2);
            }
        }
        v.postInvalidateDelayed(40);
        heading(place(), w);
        if (!flat) notice(w);
        foot(w, "More", K_PAGE, MORE, flat ? "Globe" : "Whole world", K_PAGE, flat ? HOME : WORLD);
        if (hand) hand(-1);
    }

    /** The towns and places on the world (WorldPlaces8): marks by kind, names in the game's letters wherever one fits. */
    private void places(WorldPlaces8.Place[] all, float[] sx, float[] sy, float[] box, float px, float py, float cap) {
        int n = all.length;
        if (n == 0) return;
        int story = s.optInt("sc"), time = s.optInt("time");
        WorldPlaces8.Place[] ps = WorldPlaces8.seen(all, story, time, v.prefs);   // no name where this save hasn't been
        int next = WorldPlaces8.next(all, story);
        float r = cap * 0.36f;
        float[] w = new float[n];
        for (int i = 0; i < n; i++) w[i] = art.width(ps[i].name, cap);
        List<float[]> busy = new ArrayList<>();
        if (!Float.isNaN(px)) busy.add(new float[] { px - 34, py - 96, px + 34, py + 16 });   // the party's marker
        float[][] at = WorldPlaces8.names(ps, sx, sy, w, cap + 6, r, box, busy);
        for (int i = 0; i < n; i++) {
            if (!WorldPlaces8.in(sx[i], sy[i], box)) continue;
            float q = ps[i].kind == WorldPlaces8.TOWN ? r : r * 0.75f;
            fill.setColor(0xFF101828);
            c.drawCircle(sx[i], sy[i], q + 3, fill);
            fill.setColor(WorldPlaces8.colour(ps[i].kind));
            c.drawCircle(sx[i], sy[i], q, fill);
        }
        if (next >= 0 && WorldPlaces8.in(sx[next], sy[next], box)) {   // where the story goes next: a yellow ring
            float ph = (System.nanoTime() % 1_400_000_000L) / 1.4e9f;
            line.setColor((int) (255 * (1 - ph)) << 24 | 0xFFE85A);
            line.setStrokeWidth(6);
            c.drawCircle(sx[next], sy[next], r + 12 + 26 * ph, line);
            line.setColor(0xFFFFE85A);
            c.drawCircle(sx[next], sy[next], r + 9, line);
        }
        for (int i = 0; i < n; i++)
            if (at[i] != null) edged(ps[i].name, at[i][0], at[i][1] + 3, cap, ps[i].kind == WorldPlaces8.TOWN ? WHITE : 0xFFD8DCE8);
    }

    // ---- pages --------------------------------------------------------------------------------

    private static final String[] STATS = { "HP", "Str", "Vit", "Mag", "Spr", "Spd", "Eva", "Hit", "Luck" };

    private void junction() {
        JSONObject m = party(member);
        if (m == null) { member = 0; m = party(0); }
        if (m == null) { page = HOME; return; }
        JSONArray ids = m.optJSONArray("gfid"), names = m.optJSONArray("gf");
        int n = ids == null ? 0 : ids.length();
        window(8, 8, 876, 372, DsArt.T_GF, 1);
        if (n == 0) centre("No GF junctioned", 446, 176, 40, SOFT);
        boolean one = n <= 6;                            // up to six in a row with their names, more in two rows
        int per = one ? Math.max(4, n) : (n + 1) / 2;
        float gap = 20, gw = Math.min(one ? 186 : 100, (836 - gap * (per - 1)) / per), gh = gw * 1.5f, step = gw + gap;
        for (int i = 0; i < n; i++) {
            float x = 8 + (876 - (Math.min(n, per) * step - gap)) / 2 + i % per * step, y = one ? 42 + (279 - gh) / 2 : 40 + i / per * (gh + 14);
            fill.setColor(0xFF0A0A0A);
            c.drawRect(x - 3, y - 3, x + gw + 3, y + gh + 3, fill);
            art.gf(c, ids.optInt(i), new RectF(x, y, x + gw, y + gh), 1);
            if (one) fit(names == null ? "" : names.optString(i), x + gw / 2, 347, 30, gw + gap - 6, WHITE, 1);
        }
        window(8, 388, 876, 564, DsArt.T_NONE, 1);
        JSONArray st = m.optJSONArray("st"), jx = m.optJSONArray("jx");
        String[] spell = new String[9];
        for (int i = 0; jx != null && i < jx.length(); i++) {
            JSONObject o = jx.optJSONObject(i);
            for (int k = 0; o != null && k < 9; k++) if (STATS[k].equals(o.optString("s"))) spell[k] = o.optString("n");
        }
        for (int i = 0; i < 9; i++) {
            boolean big = i < 5;
            float x = big ? 34 : 36 + (i - 5) % 2 * 424, y = big ? 410 + i * 72 : 794 + (i - 5) / 2 * 76, cap = big ? 44 : 34, mid = y + (big ? 30 : 25);
            art.stat(c, i, x, y, big ? 66 : 54);
            fit(spell[i] == null ? "----" : spell[i], x + (big ? 146 : 92), mid, cap, big ? 420 : 176, spell[i] == null ? 0xFF3C3C3C : WHITE, 0);
            if (st != null) right((i == 6 ? st.optInt(i) * 100 / 255 : st.optInt(i)) + (i == 6 || i == 7 ? "%" : ""), big ? 852 : x + 388, mid - cap / 2, cap, WHITE);
        }
        rule(32, 860, 776);
        foot(876, "Back", K_PAGE, HOME, "Magic", K_PAGE, MAGIC, "Open Menu", K_MENU, 0);
        hand(member);
    }

    /** The part of a page that scrolls, n things per to a row: clips to it and returns the first row's top. */
    private float rows(float x, float y, float w, float h, int n, int per, float rh) {
        list.set(x, y, x + w, y + h);
        scrollMax = Math.max(0, (n + per - 1) / per * rh - h);
        scroll = Math.max(0, Math.min(scrollMax, scroll));
        if (scrollMax > 0) {
            float th = Math.max(60, h * h / (h + scrollMax)), ty = y + (h - th) * scroll / scrollMax;
            fill.setColor(0x90FFFFFF);
            c.drawRect(x + w + 2, ty, x + w + 8, ty + th, fill);
        }
        c.save();
        c.clipRect(x - 4, y, x + w, y + h);
        return y - scroll;
    }

    private void magic() {
        JSONObject m = party(member);
        if (m == null) { page = HOME; return; }
        window(8, 8, 876, 944, DsArt.T_NONE, 1);
        fit(m.optString("name") + "'s magic", 40, 62, 48, 800, WHITE, 0);
        rule(32, 860, 104);
        JSONArray a = m.optJSONArray("mag");
        int n = a == null ? 0 : a.length();
        if (n == 0) centre("None", 446, 480, 44, SOFT);
        float y0 = rows(30, 118, 832, 822, n, 2, 68);
        for (int i = 0; i < n; i++) {
            JSONArray q = a.optJSONArray(i);
            float x = 40 + i % 2 * 420, y = y0 + i / 2 * 68 + 34;
            if (q == null || y < 80 || y > 980) continue;
            fit(q.optString(0), x, y, 38, 280, WHITE, 0);
            right(String.valueOf(q.optInt(1)), x + 380, y - 19, 38, SOFT);
        }
        c.restore();
        foot(876, "Back", K_PAGE, JUNCTION, "More", K_PAGE, MORE);
        hand(member);
    }

    private void gfs() {
        window(8, 8, 1224, 944, DsArt.T_GF, 1);
        JSONArray a = s.optJSONArray("gfs");
        int n = a == null ? 0 : a.length();
        if (n == 0) centre("None yet", W / 2, 480, 44, SOFT);
        float y0 = rows(30, 48, 1180, 892, n, 4, 440);
        for (int i = 0; i < n; i++) {
            JSONObject g = a.optJSONObject(i);
            float x = 60 + i % 4 * 290, y = y0 + i / 4 * 440;
            if (g == null || y > 960 || y < -440) continue;
            boolean ko = g.optInt("hp") <= 0;
            fill.setColor(0xFF0A0A0A);
            c.drawRect(x - 3, y + 5, x + 213, y + 326, fill);
            art.gf(c, g.optInt("id", -1), new RectF(x, y + 8, x + 210, y + 323), ko ? 0.35f : 1);
            fit(g.optString("name"), x + 105, y + 354, 34, 270, WHITE, 1);
            art.tag(c, DsArt.T_HP, x + 4, y + 387, 26);
            art.number(c, g.optInt("hp"), x + 204, y + 374, 46, ko ? 2 : 0);
        }
        c.restore();
        foot(1224, "Back", K_PAGE, HOME, "More", K_PAGE, MORE);
    }

    private void items() {
        window(8, 8, 1224, 944, DsArt.T_ITEM, 1);
        JSONArray a = s.optJSONArray("inv");
        int n = a == null ? 0 : a.length();
        if (n == 0) centre("Nothing yet", W / 2, 480, 44, SOFT);
        float y0 = rows(30, 48, 1180, 892, n, 2, 74);
        for (int i = 0; i < n; i++) {
            JSONArray q = a.optJSONArray(i);
            float x = 50 + i % 2 * 600, y = y0 + i / 2 * 74 + 37;
            if (q == null || y < 0 || y > 990) continue;
            fit(q.optString(0), x, y, 40, 430, WHITE, 0);
            right(String.valueOf(q.optInt(1)), x + 540, y - 20, 40, SOFT);
        }
        c.restore();
        foot(1224, "Back", K_PAGE, HOME, "More", K_PAGE, MORE);
    }

    /** The collection, laid out on the table. */
    private void cards() {
        cloth(false);
        JSONArray a = s.optJSONArray("cards");
        int n = a == null ? 0 : a.length();
        JSONObject t = s.optJSONObject("tt");
        heading(t == null ? "Cards" : "Won " + t.optInt("wins") + "   Lost " + t.optInt("losses") + "   Draws " + t.optInt("draws"), 1224);
        if (n == 0) edged("No cards yet", W / 2 - art.width("No cards yet", 44) / 2, 520, 44, WHITE);
        float y0 = rows(20, 140, 1196, 812, n, 5, 334);
        for (int i = 0; i < n; i++) {
            JSONArray q = a.optJSONArray(i);
            float x = 44 + i % 5 * 236, y = y0 + i / 5 * 334 + 12;
            if (q == null || y > 960 || y < -340) continue;
            int id = q.optInt(3, -1);
            cardAt(id < 0 ? DsArt.BACK : id, false, x + 10, y, 244, 1);
            String k = q.optString(0);
            float cap = Math.max(24, Math.min(32, 32 * 228 / Math.max(1, art.width(k, 32))));
            while (k.length() > 1 && art.width(k, cap) > 232) k = k.substring(0, k.length() - 1);
            edged(k, x + 105 - art.width(k, cap) / 2, y + 264, cap, WHITE);
            if (q.optInt(1) > 1) { String z = "" + q.optInt(1); edged(z, x + 188 - art.width(z, 40), y + 192, 40, WHITE); }
        }
        c.restore();
        foot(1224, "Back", K_PAGE, HOME, "More", K_PAGE, MORE);
    }

    private void missable() {
        window(8, 8, 1224, 944, DsArt.T_INFO, 1);
        Missables.Stretch m = v.missables();
        List<String> l = new ArrayList<>();
        if (m != null) for (String t : m.things) {
            boolean one = true;
            for (String k : wrap(t, 1070, 38)) { l.add((one ? "*" : " ") + k); one = false; }
            l.add("");
        }
        fit(m == null ? "Nothing to miss here right now" : m.heading(), 40, 84, 44, 1160, m == null ? SOFT : GOLD, 0);
        float y0 = rows(30, 140, 1180, 800, l.size(), 1, 58);
        for (int i = 0; i < l.size(); i++) {
            String t = l.get(i);
            if (t.isEmpty()) continue;
            float y = y0 + i * 58 + 8;
            bullet(t, 48, y, 38);
        }
        c.restore();
        foot(1224, "Back", K_PAGE, HOME, "More", K_PAGE, MORE);
    }

    private List<String> wrap(String t, float max, float cap) {
        List<String> out = new ArrayList<>();
        StringBuilder l = new StringBuilder();
        for (String w : t.split(" ")) {
            if (l.length() > 0 && art.width(l + " " + w, cap) > max) { out.add(l.toString()); l.setLength(0); }
            if (l.length() > 0) l.append(' ');
            l.append(w);
        }
        if (l.length() > 0) out.add(l.toString());
        return out;
    }

    private void records() {
        window(8, 8, 1224, 944, DsArt.T_INFO, 1);
        JSONObject t = s.optJSONObject("tt");
        if (t == null) t = new JSONObject();
        long z = s.optLong("time");
        String[][] q = { { "Play time", String.format(java.util.Locale.US, "%d:%02d", z / 3600, z / 60 % 60) }, { "Gil", String.valueOf(s.optLong("gil")) },
                { "Disc", String.valueOf(s.optInt("disc")) }, { "Card games won", "" + t.optInt("wins") }, { "Card games lost", "" + t.optInt("losses") },
                { "Kinds of card", "" + t.optInt("kinds") }, { "Rare cards", "" + t.optInt("rare") } };
        for (int i = 0; i < q.length; i++) { text(q[i][0], 120, 90 + i * 118, 48, SOFT); right(q[i][1], 1120, 90 + i * 118, 48, WHITE); }
        foot(1224, "Back", K_PAGE, HOME, "More", K_PAGE, MORE);
    }

    private void more(boolean battle) {
        cloth(false);
        fill.setColor(0x70000000);
        c.drawRect(0, 0, W, H, fill);
        boolean fast = s.optInt("speed", 1) > 1, none = s.optInt("noenc") == 1, esc = s.optInt("esc") == 1;
        Object[][] a = { { "Junction", K_PAGE, JUNCTION }, { "Magic", K_PAGE, MAGIC }, { "GF", K_PAGE, GF }, { "Items", K_PAGE, ITEMS }, { "Cards", K_PAGE, CARDS },
                { "Can be missed", K_PAGE, MISSABLE }, { "Records", K_PAGE, RECORDS } };
        Object[][] b = { { battle ? "Cancel" : "Open Menu", K_MENU, 0 }, { "Save state", K_CMD, CompanionView.CMD_SAVE }, { "Load state", K_CMD, CompanionView.CMD_LOAD },
                { fast ? "Speed " + CompanionView.speedText(s) + "x" : "Speed", K_CMD, CompanionView.CMD_SPEED },
                { none ? "Battles off" : "Battles on", K_CMD, CompanionView.CMD_BATTLES }, { v.battleFpsText(), K_CMD, CompanionView.CMD_FPS },
                { esc ? "Auto escape on" : "Auto escape", K_CMD, CompanionView.CMD_ESCAPE },   // FF7Recomp #166
                { v.guideButton() ? "Guide" : "", K_GUIDE, 0 } };
        window(60, 24, 540, 920, DsArt.T_NONE, 1);
        window(608, 24, 572, 920, DsArt.T_NONE, 1);
        for (int i = 0; i < 7; i++) {
            float y = 36 + i * 128;
            fit((String) a[i][0], 150, y + 64, 44, 420, i == 5 && v.missables() != null ? GOLD : WHITE, 0);
            hit(64, y, 532, 128, (Integer) a[i][1], (Integer) a[i][2]);
        }
        for (int i = 0; i < b.length; i++) {   // eight on the right: rows of 112
            float y = 32 + i * 112;
            boolean on = i == 3 && fast || i == 4 && none || i == 6 && esc;
            fit((String) b[i][0], 690, y + 56, 44, 470, on ? YELLOW : WHITE, 0);
            if (!((String) b[i][0]).isEmpty()) hit(612, y, 564, 112, (Integer) b[i][1], (Integer) b[i][2]);
        }
        button(60, 952, 540, 116, "Leave the game", K_LEAVE, 0, WHITE);   // asks first (FF9Recomp #123)
        button(608, 952, 572, 116, "Close", K_PAGE, HOME, WHITE);
    }

    // ---- battle -------------------------------------------------------------------------------

    private List<JSONObject> enemies() {
        List<JSONObject> l = new ArrayList<>();
        JSONArray a = s.optJSONArray("enemies");
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) l.add(a.optJSONObject(i));
        return l;
    }

    private void battle() {
        JSONObject bm = v.battleMenuOn() ? s.optJSONObject("bm") : null;
        String view = bm == null ? "" : bm.optString("view");
        int who = bm == null ? -1 : bm.optInt("who", -1);
        if (who >= 0 && party(who) != null) lastWho = who;
        boolean lists = view.equals("magic") || view.equals("item") || view.equals("gf") || view.equals("draw");
        Map<Integer, String> labels = BattleHud.enemyLabels(s.optJSONArray("enemies"));
        if (bm != null) {
            v.battleDrawn(lists || view.equals("cmd") || view.equals("stock") || view.equals("tgt"));
            try { CompanionView.nativeBattleMenuLayout(2); } catch (UnsatisfiedLinkError ignored) { }   // the D-pad follows the lists' two columns
        }
        if (!lists) cursorSeen = -1;
        if (view.equals("tgt")) targets(bm, labels);
        else if (lists) battleList(bm, view);
        else {
            member(who);
            commands(bm, view, who);
        }
        if (summon != null) {                            // GF, tapped on the left: the list is up, take its line
            JSONObject l = bm == null ? null : bm.optJSONObject("list");
            JSONArray q = l == null ? null : l.optJSONArray("items");
            if (SystemClock.uptimeMillis() - summonAt > 4000) summon = null;
            else if (view.equals("gf")) for (int i = 0; q != null && i < q.length(); i++) {
                JSONObject o = q.optJSONObject(i);
                if (o == null || !o.optString("n").equals(summon)) continue;
                summon = null;
                CompanionView.nativeBattleMenu(CompanionView.BM_LIST, i, 0);
                break;
            }
        }
        foe(view, bm, labels);
        if (v.guideButton()) foot(1224, "Back", CompanionView.BM_BACK, 0, "More", K_PAGE, MORE, "Guide", K_GUIDE, 0);
        else foot(1224, "Back", CompanionView.BM_BACK, 0, "More", K_PAGE, MORE);
    }

    /** Left: the card of whoever's turn it is, and the GFs to call with one touch. */
    private void member(int who) {
        JSONObject m = party(who >= 0 ? who : lastWho);
        if (m == null) return;
        cardAt(memberCard(m), low(m), 154 - 134 * DsArt.CARD_ASPECT, 12, 268, who >= 0 ? 1 : 0.45f);
        fit(m.optString("name"), 154, 318, 42, 280, who >= 0 ? WHITE : GREY, 1);
        window(8, 372, 292, 580, DsArt.T_GF, who >= 0 ? 1 : 0.7f);
        JSONArray ids = m.optJSONArray("gfid"), names = m.optJSONArray("gf");
        int n = ids == null ? 0 : ids.length();
        if (n == 0) { fit("None", 154, 660, 36, 240, GREY, 1); return; }
        boolean can = who >= 0 && gfRow() >= 0, two = n > 4;   // more than four: portraits only, two to a row
        float rh = Math.min(two ? 180 : 137, 548f / (two ? (n + 1) / 2 : n));
        // one to a row: portrait and name as one block, centred in the window (x 8 to 300)
        float widest = 0;
        for (int i = 0; !two && i < n; i++)
            widest = Math.max(widest, Math.min(156, art.width(names == null ? "" : names.optString(i), 34)));
        float left = 154 - (100 + 12 + widest) / 2;
        for (int i = 0; i < n; i++) {
            float x = two ? 24 + i % 2 * 134 : left, y = 398 + (two ? i / 2 : i) * rh, w = two ? 126 : 100, h = Math.min(two ? 170 : 118, rh - 10);
            fill.setColor(0xFF0A0A0A);
            c.drawRect(x - 3, y - 3, x + w + 3, y + h + 3, fill);
            art.gf(c, ids.optInt(i), new RectF(x, y, x + w, y + h), can ? 1 : 0.5f);
            if (!two) fit(names == null ? "" : names.optString(i), left + 112, y + h / 2, 34, 156, can ? WHITE : GREY, 0);
            if (can) hit(two ? x - 4 : 12, y - 4, two ? 134 : 284, h + 8, K_SUMMON, i);
        }
    }

    /** The command row that is GF, when the commands are up; else -1. */
    private int gfRow() {
        JSONObject bm = s.optJSONObject("bm");
        JSONArray q = bm == null || !"cmd".equals(bm.optString("view")) ? null : bm.optJSONArray("cmds");
        for (int i = 0; q != null && i < q.length(); i++) if (q.optJSONObject(i) != null && q.optJSONObject(i).optInt("id") == CompanionView.CMD_ID_GF) return i;
        return -1;
    }

    private void commands(JSONObject bm, String view, int who) {
        boolean live = view.equals("cmd");
        window(308, 8, 520, 944, DsArt.T_COMMAND, live || view.equals("stock") ? 1 : 0.7f);
        if (view.equals("list")) { centre("Choose on the", 568, 400, 42, WHITE); centre("main screen", 568, 470, 42, WHITE); return; }
        if (view.equals("stock")) { stock(bm); return; }
        JSONArray q = bm == null ? null : bm.optJSONArray("cmds");
        if (live && q != null && q.length() > 0) { lastCmds = q; cmdsOf = who; }
        else q = cmdsOf == lastWho ? lastCmds : null;    // between turns: the same member's, grey
        if (q == null || q.length() == 0) return;
        int cur = bm == null ? 0 : bm.optInt("cc");
        boolean limit = live && who >= 0 && (bm.optInt("ready") & 1 << who) != 0;
        for (int i = 0; i < 4; i++) {
            float y = 44 + i * 226;
            if (i > 0) rule(332, 804, y);
            JSONObject o = i < q.length() ? q.optJSONObject(i) : null;
            if (o == null || o.optInt("id") == 0 || o.optString("n").isEmpty()) continue;
            boolean split = i == 0 && limit;
            float mid = y + (split ? 62 : 113);
            fit(o.optString("n"), 490, mid, split ? 56 : 66, 320, live ? WHITE : GREY, 0);
            if (live) hit(312, y + 4, 512, split ? 112 : 218, CompanionView.BM_CMD, i);
            if (live && cur == i) {
                pointer(476, mid, 84);
                if (SystemClock.uptimeMillis() - limitAt > 3000) { picked = o.optString("n"); pickedElem = 0; }
            }
            if (!split) continue;                        // the Limit, where Right on Attack has it
            JSONObject l = bm.optJSONObject("limit");
            int col = SystemClock.uptimeMillis() / 300 % 2 == 0 ? YELLOW : 0xFFFFB428;
            fit(l == null || l.optString("n").isEmpty() ? "Limit Break" : l.optString("n"), 490, y + 170, 50, 320, col, 0);
            tri(452, y + 150, 476, y + 170, 452, y + 190, col);
            hit(312, y + 118, 512, 104, CompanionView.BM_LIMIT, 0);
            v.postInvalidateDelayed(100);
        }
    }
    private long limitAt;
    private int cmdsOf = -1, aimed = -1;
    private long aimedAt;

    private void stock(JSONObject bm) {
        JSONObject l = bm.optJSONObject("list");
        int cur = l == null ? 0 : l.optInt("cur");
        fit(bm.optString("spell"), 568, 130, 56, 460, YELLOW, 1);
        for (int i = 0; i < 2; i++) {
            float y = 240 + i * 300;
            rule(332, 804, y);
            text(i == 0 ? "Stock" : "Cast", 490, y + 120, 66, WHITE);
            hit(312, y + 5, 512, 295, CompanionView.BM_STOCK, i);
            if (cur == i) pointer(476, y + 153, 84);
        }
    }

    private void battleList(JSONObject bm, String view) {
        boolean draw = view.equals("draw"), gf = view.equals("gf");
        window(8, 8, 820, 944, DsArt.T_NONE, 1);
        text(draw ? "Draw" : gf ? "GF" : view.equals("item") ? "Item" : "Magic", 40, 50, 48, SOFT);
        rule(32, 804, 116);
        JSONObject l = bm.optJSONObject("list");
        JSONArray q = l == null ? null : l.optJSONArray("items");
        int cur = l == null ? -1 : l.optInt("cur"), per = draw ? 1 : 2;
        List<Integer> shown = new ArrayList<>();         // the item list keeps blank places; an entry's number stays the game's
        for (int i = 0; q != null && i < q.length(); i++) if (q.optJSONObject(i) != null && !q.optJSONObject(i).optString("n").isEmpty()) shown.add(i);
        float rh = draw ? 150 : 104, w = draw ? 780 : 390;
        int key = -10 - Math.abs(view.hashCode() % 1000), at = shown.indexOf(cur);
        if (scrollFor != key) { scrollFor = key; scroll = 0; cursorSeen = -1; }
        if (cur != cursorSeen && at >= 0 && pressed == null) {   // keep the game's cursor in view
            float cy = at / per * rh;
            if (cy < scroll) scroll = cy;
            if (cy + rh > scroll + 810) scroll = cy + rh - 810;
            cursorSeen = cur;
        }
        if (shown.isEmpty()) centre("Nothing here", 418, 480, 44, SOFT);
        float y0 = rows(28, 130, 784, 810, shown.size(), per, rh), hx = 0, hy = -1;
        for (int k = 0; k < shown.size(); k++) {
            int idx = shown.get(k);
            JSONObject o = q.optJSONObject(idx);
            float x = 30 + k % per * w, y = y0 + k / per * rh, mid = y + rh / 2, tx = x + 76;
            if (y > 940 || y + rh < 130) continue;
            boolean grey = o.optInt("g") == 1;
            int e = o.optInt("e");
            if (e != 0) { art.element(c, Integer.numberOfTrailingZeros(e) & 7, tx, mid - 22, 44); tx += 50; }
            String n = draw ? "" : String.valueOf(o.optInt("c"));
            float nw = n.isEmpty() ? 0 : art.width(n, 32) + 16;
            fit(o.optString("n"), tx, mid, draw ? 52 : 36, x + w - 18 - nw - tx, grey ? GREY : WHITE, 0);
            if (!n.isEmpty()) right(n, x + w - 18, mid - 16, 32, grey ? GREY : SOFT);
            float a = Math.max(130, y), b = Math.min(940, y + rh);
            if (b - a > 50) hit(x, a, w, b - a, draw ? CompanionView.BM_DRAW : CompanionView.BM_LIST, idx);
            if (idx == cur) { hx = x + 72; hy = mid; picked = o.optString("n"); pickedElem = e; }
        }
        if (hy >= 0) pointer(hx, hy, 40);
        c.restore();
    }

    /** Who it is for: everyone as cards, theirs red, yours blue; the side the action is meant for first. */
    private void targets(JSONObject bm, Map<Integer, String> labels) {
        window(8, 8, 820, 944, DsArt.T_TARGET, 1);
        JSONObject t = bm.optJSONObject("tgt");
        int cur = t == null ? 0 : t.optInt("cur");
        boolean foes = t == null || t.optInt("side", 1) != 0;
        fit(picked.isEmpty() ? "Choose a target" : picked, 40, 84, 48, 760, SOFT, 0);
        rule(32, 804, 124);
        List<JSONObject> en = enemies();
        JSONArray pa = s.optJSONArray("party");
        for (int side = 0; side < 2; side++) {
            boolean them = foes == (side == 0);
            int n = them ? en.size() : pa == null ? 0 : pa.length();
            float y = side == 0 ? 150 : 560, w = 784f / Math.max(3, n), ch = Math.min(266, (w - 16) / DsArt.CARD_ASPECT), cw = ch * DsArt.CARD_ASPECT;
            for (int i = 0; i < n; i++) {
                JSONObject o = them ? en.get(i) : party(i);
                if (o == null) continue;
                int slot = them ? o.optInt("slot") + 3 : i, card = them ? o.optInt("card", -1) : memberCard(o);
                float mx = 26 + (784 - n * w) / 2 + (i + 0.5f) * w;
                boolean on = (cur & 1 << slot) != 0;
                if (on) { fill.setColor(YELLOW); c.drawRect(mx - cw / 2 - 7, y - 7, mx + cw / 2 + 7, y + ch + 7, fill); }
                cardAt(card < 0 ? DsArt.BACK : card, them || low(o), mx - cw / 2, y, ch, 1);
                String nm = them ? labels.get(o.optInt("slot")) : o.optString("name");
                fit(nm == null || nm.isEmpty() ? "Enemy" : nm, mx, y + ch + 36, 36, w - 10, on ? YELLOW : WHITE, 1);
                String eff = them ? CompanionView.elementEffect(o, pickedElem) : null;
                if (eff != null) fit(eff, mx, y + ch + 82, 32, w - 10, eff.equals("Weak") ? YELLOW : SOFT, 1);
                else if (!them) art.number(c, o.optInt("hp"), mx + 60, y + ch + 60, 44, o.optInt("hp") <= 0 ? 2 : low(o) ? 1 : 0);
                hit(mx - w / 2, y - 10, w, ch + 120, CompanionView.BM_TARGET, slot);
                if (on) pointer(mx - cw / 2 + 80, y + ch * 0.82f, 44);
            }
        }
    }

    /** Right: the enemy looked at (a touch on its card, the next one), what hurts it and what it carries to draw. */
    private void foe(String view, JSONObject bm, Map<Integer, String> labels) {
        List<JSONObject> en = enemies();
        if (en.isEmpty()) return;
        if (view.equals("tgt")) {                        // the one the hand is on
            JSONObject t = bm.optJSONObject("tgt");
            int cur = t == null ? 0 : t.optInt("cur");
            for (int i = 0; i < en.size(); i++) if ((cur & 1 << en.get(i).optInt("slot") + 3) != 0) { enemy = i; break; }
        }
        if (enemy >= en.size()) enemy = 0;
        JSONObject e = en.get(enemy);
        int card = e.optInt("card", -1);
        cardAt(card < 0 ? DsArt.BACK : card, true, 1034 - 134 * DsArt.CARD_ASPECT, 12, 268, 1);
        String nm = labels.get(e.optInt("slot"));
        fit(nm == null || nm.isEmpty() ? "Enemy" : nm, 1034, 318, 42, 390, WHITE, 1);
        if (en.size() > 1) {
            tri(1178, 116, 1212, 146, 1178, 176, WHITE);
            hit(836, 8, 396, 340, K_ENEMY, 0);
        }
        window(836, 372, 396, 212, DsArt.T_NONE, 1);
        int weak = mask(e, "weak"), soak = mask(e, "absorb") | mask(e, "void");
        if (weak != 0 && soak != 0) {
            text("Weak to", 860, 418, 30, SOFT);
            elements(weak, 1024, 402, 196, false);
            rule(856, 1212, 476);
            text("No use", 860, 516, 30, SOFT);
            elements(soak, 1024, 500, 196, false);
        } else {
            text(weak == 0 && soak != 0 ? "No use" : "Weak to", 860, 400, 33, SOFT);
            if (weak == 0 && soak == 0) text("Nothing", 860, 486, 36, WHITE);
            else elements(weak != 0 ? weak : soak, 860, 474, 356, true);
        }
        window(836, 592, 396, 360, DsArt.T_NONE, 1);
        text("Draw", 860, 620, 33, SOFT);
        JSONArray d = e.optJSONArray("draws");
        int n = d == null ? 0 : d.length();
        if (n == 0) text("Nothing", 860, 700, 36, WHITE);
        for (int i = 0; i < n; i++) {
            JSONArray q = d.optJSONArray(i);
            if (q == null) continue;
            float y = 676 + i * 68;
            if (q.optInt(1) != 0) art.element(c, Integer.numberOfTrailingZeros(q.optInt(1)) & 7, 858, y, 54);
            fit(q.optString(0), 926, y + 27, 38, 290, q.optInt(2) == 1 ? YELLOW : WHITE, 0);   // a GF to draw stands out
        }
    }

    private static final String[] ELEMENTS = { "Fire", "Ice", "Thunder", "Earth", "Poison", "Wind", "Water", "Holy" };
    private static int mask(JSONObject e, String k) {
        JSONArray a = e.optJSONArray(k);
        int m = 0;
        for (int i = 0; a != null && i < a.length(); i++) for (int j = 0; j < 8; j++) if (ELEMENTS[j].equals(a.optString(i))) m |= 1 << j;
        return m;
    }
    private void elements(int m, float x, float y, float w, boolean names) {
        int n = Integer.bitCount(m);
        names &= n <= 2;
        float step = names ? w / 2 : Math.min(64, w / n), h = names ? 58 : Math.min(54, step);
        for (int j = 0; j < 8; j++) if ((m & 1 << j) != 0) {
            float iw = art.element(c, j, x, y, h);
            if (names) fit(ELEMENTS[j], x + iw + 8, y + h / 2, 33, (n == 1 ? w : step) - iw - 14, WHITE, 0);
            x += step;
        }
    }

    // ---- touch --------------------------------------------------------------------------------

    boolean touch(MotionEvent e) {
        if (art == null) return true;
        float x = (e.getX() - left) / scale, y = (e.getY() - top) / scale;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            pressed = null;
            moved = false;
            for (Hit h : hits) if (h.box.contains(x, y)) pressed = h;
            downY = y;
            scroll0 = scroll;
            dragging = !list.isEmpty() && list.contains(x, y);
            break;
        case MotionEvent.ACTION_MOVE:
            if (dragging && scrollMax > 0) {
                if (Math.abs(y - downY) > 18) moved = true;
                if (moved) scroll = scroll0 - (y - downY);
            }
            break;
        case MotionEvent.ACTION_UP: {
            Hit h = pressed;
            pressed = null;
            dragging = false;
            if (h != null && !moved && h.box.contains(x, y)) tap(h);
            break;
        }
        case MotionEvent.ACTION_CANCEL:
            pressed = null;
            dragging = false;
            break;
        default: break;
        }
        v.invalidate();
        return true;
    }

    private void tap(Hit h) {
        v.tapFeel();
        JSONObject bm = s.optJSONObject("bm");
        switch (h.kind) {
        case K_PAGE: page = h.a; break;
        case K_MEMBER:
            if ((page == JUNCTION || page == MAGIC) && member == h.a) page = HOME;   // the card again: back in the hand
            else { member = h.a; if (page != MAGIC) page = JUNCTION; }
            break;
        case K_GUIDE: v.guideTap(); break;
        case K_LEAVE: page = HOME; v.leaveTap(); break;
        case K_CMD: v.command(h.a); break;
        case K_MENU: page = HOME; v.menuTap(); break;
        case K_NOTICE: noticeOpen = !noticeOpen; noticeUntil = 0; break;
        case K_ENEMY: enemy++; break;
        case K_SUMMON: {
            JSONObject m = bm == null ? null : party(bm.optInt("who", -1));
            JSONArray n = m == null ? null : m.optJSONArray("gf");
            int row = gfRow();
            if (n == null || row < 0) break;
            summon = n.optString(h.a);
            summonAt = SystemClock.uptimeMillis();
            CompanionView.nativeBattleMenu(CompanionView.BM_CMD, row, 0);
            break;
        }
        case CompanionView.BM_TARGET: {                  // tapped again while the hand is on its way: let it get there
            long now = SystemClock.uptimeMillis();
            if (h.a == aimed && now - aimedAt < 1500) break;
            aimed = h.a;
            aimedAt = now;
            CompanionView.nativeBattleMenu(h.kind, h.a, 0);
            break;
        }
        case CompanionView.BM_LIMIT: {
            JSONObject l = bm == null ? null : bm.optJSONObject("limit");
            if (l != null) { picked = l.optString("n"); pickedElem = 0; limitAt = SystemClock.uptimeMillis(); }
            CompanionView.nativeBattleMenu(h.kind, 0, 0);
            break;
        }
        default: CompanionView.nativeBattleMenu(h.kind, h.a, 0);
        }
    }
}
