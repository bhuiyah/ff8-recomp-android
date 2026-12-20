package com.ff8recomp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The pieces the DS view (DsView) is drawn with, read from the player's own game files: the menu's
 * letters (sysfld), icons, labels and digits (iconfl), the GFs' portraits (gf_big) and the Triple
 * Triad cards. The 2013 release has them in menu.fs (256 x 256 TEX sheets), the Remastered in
 * main.zzz (PNG sheets of the same layout, 4 times the size, and its own card sheets and cloth).
 * Every position below is in the 256 x 256 sheet's pixels; k is the sheet's scale.
 */
final class DsArt {
    private static final String TAG = "FF8DsArt";

    /** FF8 draws its 384 x 224 menu plane on a 4:3 screen: a square card picture is 0.78 as wide as it is
     *  tall there (measured: the card faces lie on the menu portraits at 0.765 - 0.784). */
    static final float CARD_ASPECT = 0.78f;

    private final File game;
    private final boolean hd;
    private final Map<String, long[]> at = new HashMap<>();        // name -> {offset, size, compression}

    Bitmap letters;                                                // 512 x 256 (sysfld00 + 01), white
    private final Bitmap[] icons = new Bitmap[4];                  // iconfl00-03 in their light grey
    private final Bitmap[] digits = new Bitmap[3];                 // iconfl01: white, yellow, red
    private Bitmap elements;                                       // Remastered: text_0's coloured ones; else iconfl03's strip
    private final Bitmap[] gfSheets = new Bitmap[2];
    Bitmap cloth;                                                  // the card table (the 2013 release: its leather, tiled)
    private final Map<Integer, Bitmap> cards = new HashMap<>();    // index * 2 + red, finished
    private final Map<Integer, Bitmap> sheets = new HashMap<>();   // card sheets read so far
    private final java.util.Set<Integer> asked = new java.util.HashSet<>();
    Runnable changed = () -> { };

    /** The card of each character id (Squall .. Ward), in the game's card order. */
    static final int[] CHAR_CARD = { 109, 105, 104, 103, 106, 102, 108, 107, 101, 100, 99 };
    static final int BACK = 110;

    private DsArt(File game) {
        this.game = game;
        hd = new File(game, GameInstall.REMASTER_MARKER).isFile();
    }

    /** Null when the files are not there. Off the UI thread. */
    static DsArt load(File game) {
        try {
            DsArt a = new DsArt(game);
            if (a.hd) a.indexZzz(); else a.indexFs();
            a.read();
            return a.letters != null && a.icons[1] != null && a.digits[0] != null ? a : null;
        } catch (Throwable e) {
            Log.w(TAG, "ds view art: " + e);
            return null;
        }
    }

    private void read() throws Exception {
        Bitmap l0 = sheet("sysfld00", 7), l1 = sheet("sysfld01", 7);
        if (l0 == null || l1 == null) return;
        Bitmap l = Bitmap.createBitmap(l0.getWidth() * 2, l0.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(l);
        c.drawBitmap(l0, 0, 0, null);
        c.drawBitmap(l1, l0.getWidth(), 0, null);
        letters = l;
        measure();
        for (int i = 0; i < 4; i++) icons[i] = sheet("iconfl0" + i, 2);
        digits[0] = icons[1];
        digits[1] = sheet("iconfl01", 6);
        digits[2] = sheet("iconfl01", 5);
        elements = hd ? png("textures\\cards\\text_0.png") : sheet("iconfl03", 9);
        for (int i = 0; i < 2; i++) gfSheets[i] = hd ? png("textures\\hires\\gf_big0" + i + ".tex.png") : tex("gf_big0" + i, 0);
        if (hd) cloth = png("textures\\cards\\back_0.png");
        else {
            Bitmap hide = tex("magita", 0);
            if (hide != null) {
                cloth = Bitmap.createBitmap(310, 270, Bitmap.Config.ARGB_8888);
                Paint p = new Paint();
                p.setShader(new android.graphics.BitmapShader(hide, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR));
                new Canvas(cloth).drawRect(0, 0, 310, 270, p);
            }
        }
        for (int id : CHAR_CARD) { finish(id, false); finish(id, true); }
        finish(BACK, false);
    }

    // ---- letters ------------------------------------------------------------------------------

    private static final String[] ROWS = {
        " 0123456789%/:!?…+-=*", "&\u0001\u0001()·.,~”“‘#$’_ABCDE", "FGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstu",
        "vwxyzÀÁÂÄÇÈÉÊËÌÍÎÏÑÒÓ", "ÔÖÙÚÛÜŒßàáâäçèéêëìíîï", "ñòóôöùúûüœ\u0001[]■◎◆\u0001\u0001□★" };
    private final int[][] glyph = new int[256 + 8][];              // left and right edge in the 24 x 24 cell
    private static final Map<Character, Integer> CODE = new HashMap<>();
    static {
        for (int r = 0; r < ROWS.length; r++) for (int i = 0; i < ROWS[r].length(); i++)
            if (ROWS[r].charAt(i) > 1) CODE.put(ROWS[r].charAt(i), r * 21 + i);
        CODE.put('\'', CODE.get('’'));
        CODE.put('"', CODE.get('”'));
        CODE.put('–', CODE.get('-'));
        CODE.put('—', CODE.get('-'));
    }
    private float lk;                                              // letter sheet pixels per dot

    private void measure() {
        lk = letters.getHeight() / 256f;
        int cell = Math.round(24 * lk);
        int[] px = new int[cell * cell];
        for (int g : CODE.values()) {
            int x = g % 21 * cell, y = g / 21 * cell, a = cell, b = -1;
            if (x + cell > letters.getWidth() || y + cell > letters.getHeight()) continue;
            letters.getPixels(px, 0, cell, x, y, cell, cell);
            for (int j = 0; j < cell; j++) for (int i = 0; i < cell; i++)
                if ((px[j * cell + i] >>> 24) > 90) { a = Math.min(a, i); b = Math.max(b, i); }
            glyph[g] = b < 0 ? new int[] { 0, Math.round(6.5f * lk) } : new int[] { a, b + 1 };
        }
    }

    private final Paint ink = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();

    private static int code(char c) { Integer g = CODE.get(c); return g == null ? CODE.get('?') : g; }
    private static float extra(char c) { return c == 'i' || c == 'l' || c == '1' || c == 'I' ? 1f : 0; }   // dots

    /** Width at a capital height of cap (a capital is 18 of the cell's 24 dots). */
    float width(String s, float cap) {
        float w = 0, k = cap / 18f;
        for (int i = 0; i < s.length(); i++) { int[] g = glyph[code(s.charAt(i))]; if (g != null) w += (g[1] - g[0]) / lk + 2.25f + extra(s.charAt(i)); }
        return w * k;
    }

    /** One line; y is the top of the capitals. */
    void text(Canvas c, String s, float x, float y, float cap, int color) {
        float k = cap / 18f;
        int cell = Math.round(24 * lk);
        ink.setAlpha(color >>> 24);
        ink.setColorFilter((color & 0xFFFFFF) == 0xFFFFFF ? null : new android.graphics.LightingColorFilter(color & 0xFFFFFF, 0));
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int g = code(ch);
            int[] e = glyph[g];
            if (e == null) continue;
            float in = extra(ch) / 2;
            if (ch != ' ') {
                int a = Math.max(0, e[0] - Math.round(lk)), b = Math.min(cell, e[1] + Math.round(lk));
                src.set(g % 21 * cell + a, g / 21 * cell, g % 21 * cell + b, (g / 21 + 1) * cell - Math.round(lk));   // the last line is the next row's
                float gx = x + (in + (a - e[0]) / lk) * k;
                dst.set(gx, y - 1.5f * k, gx + (b - a) / lk * k, y + 21.5f * k);
                c.drawBitmap(letters, src, dst, ink);
            }
            x += ((e[1] - e[0]) / lk + 2.25f + extra(ch)) * k;
        }
        ink.setColorFilter(null);
        ink.setAlpha(255);
    }

    // ---- icons --------------------------------------------------------------------------------

    /** A piece of an icon sheet, h high at (x, y); returns its width. */
    private float piece(Canvas c, Bitmap b, float sx, float sy, float sw, float sh, float x, float y, float h) {
        if (b == null) return 0;
        float k = b.getWidth() / 256f, w = h * sw / sh;
        src.set(Math.round(sx * k), Math.round(sy * k), Math.round((sx + sw) * k), Math.round((sy + sh) * k));
        dst.set(x, y, x + w, y + h);
        c.drawBitmap(b, src, dst, ink);
        return w;
    }

    static final int T_COMMAND = 0, T_STATUS = 1, T_HELP = 2, T_GF = 3, T_TARGET = 4, T_INFO = 5, T_ABILITY = 6, T_HP = 7, T_ITEM = 8, T_NOTICE = 9, T_NONE = -1;
    private static final int[][] TAGS = { { 1, 16, 0, 90, 12 }, { 1, 32, 16, 64, 12 }, { 1, 96, 16, 48, 12 }, { 0, 144, 32, 30, 12 },
            { 0, 176, 32, 68, 12 }, { 0, 145, 64, 50, 12 }, { 0, 80, 64, 64, 12 }, { 0, 128, 0, 26, 12 }, { 0, 160, 16, 42, 12 }, { 0, 80, 48, 62, 12 } };
    /** One of the small grey labels on the menu's window frames. */
    float tag(Canvas c, int t, float x, float y, float h) { int[] q = TAGS[t]; return piece(c, icons[q[0]], q[1], q[2], q[3], q[4], x, y, h); }

    /** The menu's hand, pointing right. */
    float hand(Canvas c, float x, float y, float h) { return piece(c, icons[1], 208.3f, 0, 47.4f, 27.5f, x, y, h); }

    private static final int[][] STAT = { { 2, 0, 30 }, { 2, 32, 30 }, { 2, 64, 30 }, { 2, 95, 33 }, { 2, 128, 32 }, { 2, 160, 31 }, { 2, 192, 30 }, { 2, 223, 31 }, { 3, 0, 32 } };
    /** HP Str Vit Mag Spr Spd Eva Hit Luck, as the Junction page labels them. */
    float stat(Canvas c, int i, float x, float y, float h) { return piece(c, icons[STAT[i][0]], STAT[i][1], 224, STAT[i][2], 25, x, y, h); }

    /** The battle's HP digits, right-aligned; tone 0 white, 1 yellow, 2 red. h is the cell's height. */
    void number(Canvas c, int n, float right, float y, float h, int tone) {
        Bitmap b = digits[tone] != null ? digits[tone] : digits[0];
        String s = String.valueOf(n);
        float w = h * 16 / 24, x = right - s.length() * w * 0.97f;
        for (int i = 0; i < s.length(); i++) { piece(c, b, 96 + 16 * (s.charAt(i) - '0'), 128, 16, 24, x, y, h); x += w * 0.97f; }
    }

    /** An element (0 fire, ice, thunder, earth, poison, wind, water, 7 holy), h high. */
    float element(Canvas c, int e, float x, float y, float h) {
        if (elements == null) return 0;
        if (!hd) return piece(c, elements, e * 32 + 5, 64, 22, 24, x, y, h);   // without the bar that joins them there
        float k = elements.getWidth() / 768f;
        int sx = e % 4 * 192, sy = 48 + e / 4 * 48;
        src.set(Math.round(sx * k), Math.round(sy * k), Math.round((sx + 48) * k), Math.round((sy + 45) * k));
        float w = h * 0.92f;
        dst.set(x, y, x + w, y + h);
        c.drawBitmap(elements, src, dst, ink);
        return w;
    }

    /** Where each GF's face is in its 64 x 96 portrait (Quezacotl to Eden), measured on the art. */
    private static final int[][] GF_FACE = { { 28, 26 }, { 18, 46 }, { 24, 44 }, { 28, 46 }, { 24, 36 }, { 30, 46 }, { 22, 58 },
        { 24, 56 }, { 28, 34 }, { 32, 40 }, { 28, 44 }, { 30, 40 }, { 24, 64 }, { 24, 44 }, { 24, 40 }, { 20, 48 } };

    /** A GF's portrait (2 : 3), or, in a box wider than that, a part of it framed on the GF's face. */
    void gf(Canvas c, int id, RectF box, float alpha) {
        if (id < 0 || id > 15) return;
        Bitmap b = gfSheets[id / 4 % 2];
        if (b == null) return;
        float k = b.getWidth() / 256f, aspect = box.width() / box.height();
        int col = id % 4, row = id / 8;
        float cw = 64, ch = 96, fx = 32, fy = 48;
        if (aspect > 64f / 96 + 0.01f) {               // wider than the portrait: a part, the face in the middle
            cw = 50;
            ch = Math.min(96, cw / aspect);
            fx = GF_FACE[id][0];
            fy = GF_FACE[id][1];
        }
        float sx = Math.max(0, Math.min(64 - cw, fx - cw / 2)), sy = Math.max(0, Math.min(96 - ch, fy - ch / 2));
        src.set(Math.round((col * 64 + sx) * k), Math.round((row * 96 + sy) * k),
                Math.round((col * 64 + sx + cw) * k), Math.round((row * 96 + sy + ch) * k));
        ink.setAlpha(Math.round(255 * alpha));
        c.drawBitmap(b, src, box, ink);
        ink.setAlpha(255);
    }

    // ---- cards --------------------------------------------------------------------------------

    /** A finished card (its ground blue or red, the player's colours in Triple Triad), or null until it is read. */
    Bitmap card(int i, boolean red) {
        if (i < 0 || i > BACK) i = BACK;
        final int n = i, key = i * 2 + (red && i != BACK ? 1 : 0);
        synchronized (cards) {
            Bitmap b = cards.get(key);
            if (b != null || !asked.add(key)) return b;
        }
        new Thread(() -> {
            try { finish(n, red && n != BACK); } catch (Throwable e) { Log.w(TAG, "card " + n + ": " + e); }
            changed.run();
        }, "ds-card").start();
        return null;
    }

    private synchronized void finish(int i, boolean red) throws Exception {
        final int H = 384, W = Math.round(H * CARD_ASPECT);
        int s = hd ? i / 8 : i == BACK ? 0 : i / 11, at = hd ? i % 8 : i == BACK ? 11 : i % 11;
        if (hd && i == BACK) { s = 13; at = 6; }
        Bitmap b = sheets.get(s);
        if (b == null) {
            b = hd ? png("textures\\cards\\cards_" + s + ".png") : tex(String.format(Locale.ROOT, "mc%02d", s), 0);
            if (b == null) return;
            if (sheets.size() > 3) sheets.clear();
            sheets.put(s, b);
        }
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        if (i != BACK || !hd) {
            p.setShader(new LinearGradient(0, 0, W * 0.3f, H, red ? 0xFFCD6068 : 0xFF80A0D6, red ? 0xFF601422 : 0xFF223A78, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, W, H, p);
            p.setShader(null);
        }
        Rect from;
        RectF to = new RectF(0, 0, W, H);
        if (hd) {
            float k = b.getWidth() / 768f;
            int x = at % 2 * 192, y = at / 2 * 192;
            from = new Rect(Math.round(x * k), Math.round(y * k), Math.round((x + 190) * k), Math.round((y + 190) * k));
        } else {                                   // the card's ground is part of its picture there: the colour goes round it
            float k = b.getWidth() / 256f;
            int x = at % 4 * 64, y = at / 4 * 64;
            from = new Rect(Math.round((x + 1) * k), Math.round((y + 1) * k), Math.round((x + 62) * k), Math.round((y + 62) * k));
            if (i != BACK) to.inset(W * 0.045f, W * 0.045f);
        }
        c.drawBitmap(b, from, to, p);
        synchronized (cards) { cards.put(i * 2 + (red ? 1 : 0), out); }
    }

    // ---- the files ----------------------------------------------------------------------------

    private Bitmap sheet(String name, int palette) throws Exception {
        if (!hd) return tex(name, palette);
        String base = "textures\\hires\\" + name + ".tex\\";
        Bitmap b = png(base + "en\\" + palette + ".png");
        return b != null ? b : png(base + palette + ".png");
    }

    private Bitmap png(String name) throws Exception {
        byte[] d = bytes(name);
        return d == null ? null : BitmapFactory.decodeByteArray(d, 0, d.length);
    }

    /** A TEX sheet: 16-bit pixels, or 8-bit ones through one of its palettes. */
    private Bitmap tex(String name, int palette) throws Exception {
        byte[] raw = bytes(name + ".tex");
        if (raw == null || raw.length < 0xF0) return null;
        ByteBuffer t = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int w = t.getInt(0x3C), h = t.getInt(0x40), head = t.getInt(0) >= 2 ? 0xF0 : 0xEC, per = t.getInt(0x34), size = t.getInt(0x58), bytes = t.getInt(0x68);
        if (w <= 0 || h <= 0 || w > 2048 || h > 2048) return null;
        int[] px = new int[w * h];
        if (bytes == 2) {
            int o = raw.length - w * h * 2;
            if (o < head) return null;
            for (int i = 0; i < px.length; i++) {
                int v = t.getShort(o + 2 * i) & 0xFFFF;
                px[i] = 0xFF000000 | (v & 31) * 255 / 31 << 16 | (v >> 5 & 31) * 255 / 31 << 8 | (v >> 10 & 31) * 255 / 31;
            }
        } else {
            int o = head + 4 * size;
            if (per <= 0 || (palette + 1) * per > size || o + w * h > raw.length) return null;
            for (int i = 0; i < px.length; i++) {
                int v = t.getInt(head + 4 * (palette * per + Math.min(per - 1, raw[o + i] & 0xFF)));
                px[i] = v == 0 ? 0 : 0xFF000000 | v;
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    private byte[] bytes(String name) throws Exception {
        long[] e = at.get(name.toLowerCase(Locale.ROOT));
        if (e == null || e[1] <= 0 || e[1] > 32 << 20) return null;
        try (RandomAccessFile f = new RandomAccessFile(hd ? new File(game, "main.zzz") : new File(game, "Data/lang-en/menu.fs"), "r")) {
            f.seek(e[0]);
            if (e[2] == 0) { byte[] b = new byte[(int) e[1]]; f.readFully(b); return b; }
            int n = Integer.reverseBytes(f.readInt());
            if (n <= 0 || n > 1 << 22) return null;
            byte[] b = new byte[n];
            f.readFully(b);
            return Portraits.lzss(b, (int) e[1]);
        }
    }

    private void indexFs() throws Exception {
        File base = new File(game, "Data/lang-en");
        List<String> names = java.nio.file.Files.readAllLines(new File(base, "menu.fl").toPath(), StandardCharsets.ISO_8859_1);
        ByteBuffer idx = ByteBuffer.wrap(java.nio.file.Files.readAllBytes(new File(base, "menu.fi").toPath())).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < names.size() && 12 * i + 12 <= idx.capacity(); i++) {
            String n = names.get(i).trim().toLowerCase(Locale.ROOT);
            at.put(n.substring(n.lastIndexOf('\\') + 1), new long[] { idx.getInt(12 * i), idx.getInt(12 * i + 4), idx.getInt(12 * i + 8) });
        }
        for (long[] e : at.values()) { long size = e[0]; e[0] = e[1]; e[1] = size; }
    }

    private void indexZzz() throws Exception {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(new File(game, "main.zzz")), 1 << 16))) {
            int count = Integer.reverseBytes(in.readInt());
            byte[] name = new byte[512];
            for (int i = 0; i < count; i++) {
                int len = Integer.reverseBytes(in.readInt());
                if (len <= 0 || len > name.length) return;
                in.readFully(name, 0, len);
                long pos = Long.reverseBytes(in.readLong()), size = Integer.reverseBytes(in.readInt()) & 0xFFFFFFFFL;
                String n = new String(name, 0, len, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
                if (n.startsWith("textures\\hires\\") || n.startsWith("textures\\cards\\")) at.put(n, new long[] { pos, size, 0 });
            }
        }
    }
}
