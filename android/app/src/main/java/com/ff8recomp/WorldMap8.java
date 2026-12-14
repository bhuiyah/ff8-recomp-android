package com.ff8recomp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * FF8's world map picture for the bottom screen's Map tab (CompanionView), drawn once from the
 * player's own game files and cached, as WorldMap does for FF7. Nothing from the game ships
 * with the app; the picture is made on the device.
 *
 * world\dat\wmx.obj (2013: Data/lang-en/world.fs; Remastered: data\world.fs in main.zzz) holds
 * the world as 32 x 24 segments of 0x9000 bytes, each {u32 group, 16 u32 block offsets} with
 * 4 x 4 blocks of 2048 units: {u8 polygons, u8 vertices, u8 normals, pad}, polygons of 16 bytes
 * (u8 vertex x3, normal x3, u/v x3, texture, ground type, 2 flags), vertices {s16 x, y, z, pad}
 * (z grows north). The texture byte picks a TIM of world\dat\texl.obj (high nibble, 0x12800
 * bytes each, 256 x 256 at 8 bits with 16 CLUTs) and its CLUT (low nibble, one per 64 x 64
 * tile). Seen from above, every triangle is painted with its own texels; the sea (ground type
 * 34) takes the animated water at run time, so it is tinted blue here.
 *
 * Map coordinates: x 0..WORLD_W east, z 0..WORLD_H south (the picture's).
 */
final class WorldMap8 {
    private static final String TAG = "FF8WorldMap";
    static final int SEG = 8192, WORLD_W = 32 * SEG, WORLD_H = 24 * SEG;
    private static final int PX = 64;                         // pixels per segment
    private static final int W = 32 * PX, H = 24 * PX;        // 2048 x 1536
    private static final int SEG_BYTES = 0x9000, TIM_BYTES = 0x12800;
    private static final int VERSION = 1;                     // bump to redraw cached maps

    private static volatile Bitmap cached;

    private WorldMap8() {}

    /** The map, drawn on first use and kept in files/worldmap8-<v>.png. Null when the game files
     *  have no world map. Call off the UI thread. */
    static Bitmap get(File filesDir, File gameDir) {
        Bitmap b = cached;
        if (b != null) return b;
        synchronized (WorldMap8.class) {
            if (cached != null) return cached;
            File png = new File(filesDir, "worldmap8-" + VERSION + ".png");
            if (png.isFile()) cached = BitmapFactory.decodeFile(png.getAbsolutePath());
            if (cached == null) {
                try {
                    long t0 = System.currentTimeMillis();
                    byte[][] f = worldFiles(gameDir);
                    if (f == null) return null;
                    cached = draw(f[0], f[1]);
                    try (FileOutputStream o = new FileOutputStream(png)) {
                        cached.compress(Bitmap.CompressFormat.PNG, 100, o);
                    }
                    Log.i(TAG, "world map drawn in " + (System.currentTimeMillis() - t0) + " ms");
                } catch (Throwable e) {
                    Log.w(TAG, "world map: " + e);
                    cached = null;
                }
            }
            return cached;
        }
    }

    // ---- the world archive --------------------------------------------------------------------

    /** { wmx.obj, texl.obj } from either edition's world archive, or null. */
    private static byte[][] worldFiles(File game) throws Exception {
        File fs = new File(game, "Data/lang-en/world.fs");
        if (fs.isFile()) {
            byte[] fl = readAll(new File(game, "Data/lang-en/world.fl")), fi = readAll(new File(game, "Data/lang-en/world.fi"));
            try (RandomAccessFile f = new RandomAccessFile(fs, "r")) {
                return pick(f, 0, fl, fi);
            }
        }
        File zzz = new File(game, "main.zzz");
        if (!zzz.isFile()) return null;
        try (RandomAccessFile f = new RandomAccessFile(zzz, "r")) {
            // the TOC: u32 count, then {u32 name length, name, u64 position, u32 size}
            int n = readLe32(f);
            long fiPos = -1, flPos = -1, fsPos = -1;
            int fiLen = 0, flLen = 0;
            for (int i = 0; i < n; i++) {
                int len = readLe32(f);
                if (len <= 0 || len > 1024) return null;
                byte[] nm = new byte[len];
                f.readFully(nm);
                long pos = readLe32(f) & 0xFFFFFFFFL;
                pos |= (readLe32(f) & 0xFFFFFFFFL) << 32;
                int size = readLe32(f);
                String s = new String(nm, StandardCharsets.ISO_8859_1).toLowerCase();
                if (s.equals("data\\world.fi")) { fiPos = pos; fiLen = size; }
                else if (s.equals("data\\world.fl")) { flPos = pos; flLen = size; }
                else if (s.equals("data\\world.fs")) fsPos = pos;
            }
            if (fiPos < 0 || flPos < 0 || fsPos < 0) return null;
            return pick(f, fsPos, read(f, flPos, flLen), read(f, fiPos, fiLen));
        }
    }

    private static byte[][] pick(RandomAccessFile f, long base, byte[] fl, byte[] fi) throws Exception {
        String[] names = new String(fl, StandardCharsets.ISO_8859_1).split("\r?\n");
        byte[] wmx = null, texl = null;
        for (int k = 0; k < names.length && 12 * k + 12 <= fi.length; k++) {
            String nm = names[k].trim().toLowerCase();
            boolean isWmx = nm.endsWith("\\wmx.obj"), isTexl = nm.endsWith("\\texl.obj");
            if (!isWmx && !isTexl) continue;
            int size = le32(fi, 12 * k), off = le32(fi, 12 * k + 4), comp = le32(fi, 12 * k + 8);
            byte[] d;
            if (comp == 0) d = read(f, base + (off & 0xFFFFFFFFL), size);
            else if (comp == 1) {
                byte[] h = read(f, base + (off & 0xFFFFFFFFL), 4);
                int clen = le32(h, 0);
                d = lzs(read(f, base + (off & 0xFFFFFFFFL) + 4, clen), size);
            } else continue;   // LZ4 entries: not seen in world.fs
            if (isWmx) wmx = d; else texl = d;
        }
        return wmx != null && texl != null && wmx.length >= 768 * SEG_BYTES && texl.length >= 16 * TIM_BYTES ? new byte[][] { wmx, texl } : null;
    }

    // ---- drawing ------------------------------------------------------------------------------

    private static Bitmap draw(byte[] wmx, byte[] texl) {
        // the 16 (or 20) TIMs: 16 CLUTs of 256 colours each, then 256 x 256 indices
        int ntim = Math.min(20, texl.length / TIM_BYTES);
        int[][] clut = new int[ntim][];
        int[] pixOff = new int[ntim], pixW = new int[ntim];
        for (int t = 0; t < ntim; t++) {
            int o = t * TIM_BYTES;
            int cl = le32(texl, o + 8), cw = le16(texl, o + 16), ch = le16(texl, o + 18);
            int[] c = new int[cw * ch];
            for (int i = 0; i < cw * ch; i++) c[i] = rgb(le16(texl, o + 20 + 2 * i));
            clut[t] = c;
            int io = o + 8 + cl;
            pixW[t] = le16(texl, io + 8) * 2;
            pixOff[t] = io + 12;
        }
        int[] px = new int[W * H];
        java.util.Arrays.fill(px, 0xFF1C3A6C);
        float s = PX / (float) SEG;
        for (int sg = 0; sg < 768; sg++) {
            int so = sg * SEG_BYTES, sx = sg % 32, sz = sg / 32;
            for (int bl = 0; bl < 16; bl++) {
                int o = so + le32(wmx, so + 4 + 4 * bl);
                if (o < so || o + 4 > so + SEG_BYTES) continue;
                int np = wmx[o] & 0xFF, nv = wmx[o + 1] & 0xFF, vo = o + 4 + np * 16;
                if (vo + nv * 8 > so + SEG_BYTES) continue;
                float ox = sx * PX + (bl % 4) * (PX / 4f), oz = sz * PX + (bl / 4) * (PX / 4f);
                for (int p = 0; p < np; p++) {
                    int q = o + 4 + 16 * p;
                    int a = wmx[q] & 0xFF, b = wmx[q + 1] & 0xFF, c = wmx[q + 2] & 0xFF;
                    if (a >= nv || b >= nv || c >= nv) continue;
                    int tex = wmx[q + 12] & 0xFF, tim = tex >> 4, ground = wmx[q + 13] & 0xFF;
                    if (tim >= ntim) continue;
                    fill(px, texl, clut[tim], (tex & 15) * 256, pixOff[tim], pixW[tim], ground == 34,
                         ox + s16(wmx, vo + 8 * a) * s, oz - s16(wmx, vo + 8 * a + 4) * s, wmx[q + 6] & 0xFF, wmx[q + 7] & 0xFF,
                         ox + s16(wmx, vo + 8 * b) * s, oz - s16(wmx, vo + 8 * b + 4) * s, wmx[q + 8] & 0xFF, wmx[q + 9] & 0xFF,
                         ox + s16(wmx, vo + 8 * c) * s, oz - s16(wmx, vo + 8 * c + 4) * s, wmx[q + 10] & 0xFF, wmx[q + 11] & 0xFF);
                }
            }
        }
        return Bitmap.createBitmap(px, W, H, Bitmap.Config.ARGB_8888);
    }

    /** One triangle, each pixel its texel (UVs interpolated); sea texels tinted blue. */
    private static void fill(int[] px, byte[] texl, int[] clut, int cbase, int po, int pw, boolean sea,
                             float ax, float ay, int au, int av, float bx, float by, int bu, int bv,
                             float cx, float cy, int cu, int cv) {
        float den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
        if (den == 0) return;
        int x0 = Math.max(0, (int) Math.min(ax, Math.min(bx, cx))), x1 = Math.min(W - 1, (int) Math.max(ax, Math.max(bx, cx)));
        int y0 = Math.max(0, (int) Math.min(ay, Math.min(by, cy))), y1 = Math.min(H - 1, (int) Math.max(ay, Math.max(by, cy)));
        for (int y = y0; y <= y1; y++)
            for (int x = x0; x <= x1; x++) {
                float qx = x + 0.5f, qy = y + 0.5f;
                float l1 = ((by - cy) * (qx - cx) + (cx - bx) * (qy - cy)) / den;
                float l2 = ((cy - ay) * (qx - cx) + (ax - cx) * (qy - cy)) / den;
                float l3 = 1 - l1 - l2;
                if (l1 < -0.02f || l2 < -0.02f || l3 < -0.02f) continue;
                int u = Math.max(0, Math.min(255, (int) (l1 * au + l2 * bu + l3 * cu)));
                int v = Math.max(0, Math.min(255, (int) (l1 * av + l2 * bv + l3 * cv)));
                int idx = po + v * pw + u;
                int col = idx < texl.length ? clut[Math.min(clut.length - 1, cbase + (texl[idx] & 0xFF))] : 0xFF808080;
                if (sea) {
                    int lum = (((col >> 16) & 255) + ((col >> 8) & 255) + (col & 255)) / 3;
                    float k = 0.75f + lum / 400f;
                    col = 0xFF000000 | (Math.min(255, (int) (28 * k)) << 16) | (Math.min(255, (int) (62 * k)) << 8) | Math.min(255, (int) (112 * k));
                }
                px[y * W + x] = col;
            }
    }

    private static int rgb(int c) {
        int r = (c & 31) * 255 / 31, g = (c >> 5 & 31) * 255 / 31, b = (c >> 10 & 31) * 255 / 31;
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    /** FF8's LZS (Okumura LZSS, N 4096, F 18, threshold 2). */
    private static byte[] lzs(byte[] in, int outLen) {
        final int N = 4096, F = 18;
        byte[] ring = new byte[N], out = new byte[outLen];
        int r = N - F, flags = 0, ip = 0, op = 0;
        while (op < outLen) {
            flags >>= 1;
            if ((flags & 256) == 0) {
                if (ip >= in.length) break;
                flags = (in[ip++] & 0xFF) | 0xFF00;
            }
            if ((flags & 1) != 0) {
                if (ip >= in.length) break;
                byte c = in[ip++];
                out[op++] = c; ring[r] = c; r = (r + 1) & (N - 1);
            } else {
                if (ip + 1 >= in.length) break;
                int i = (in[ip] & 0xFF) | ((in[ip + 1] & 0xF0) << 4), j = (in[ip + 1] & 0x0F) + 2;
                ip += 2;
                for (int k = 0; k <= j && op < outLen; k++) {
                    byte c = ring[(i + k) & (N - 1)];
                    out[op++] = c; ring[r] = c; r = (r + 1) & (N - 1);
                }
            }
        }
        return out;
    }

    private static byte[] readAll(File f) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) { return read(r, 0, (int) r.length()); }
    }
    private static byte[] read(RandomAccessFile f, long pos, int n) throws Exception {
        byte[] b = new byte[Math.max(0, n)];
        f.seek(pos);
        f.readFully(b);
        return b;
    }
    private static int readLe32(RandomAccessFile f) throws Exception {
        byte[] b = new byte[4];
        f.readFully(b);
        return le32(b, 0);
    }
    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }
    private static int le16(byte[] b, int o) { return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8; }
    private static int s16(byte[] b, int o) { return (short) le16(b, o); }
}
