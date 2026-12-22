package com.ff8recomp;

import android.graphics.Bitmap;

/**
 * The world as the game's own small map shows it, round, for the DS view (DsView): WorldMap8's flat
 * picture wrapped on a ball with the party in the middle. Painted on a thread of its own whenever the
 * party has moved (some 10 ms for 800 x 800 on three cores).
 */
final class DsGlobe {
    static final class Picture { Bitmap b; float up, x, z; int size; }   // up: the party's height above the middle, in radii
    volatile Picture now;
    private volatile boolean busy;
    private int[] px;                                // the flat map's pixels
    private int mw, mh;
    static final double SPAN = Math.toRadians(165);   // how much of pole to pole the map covers
    private static final float[] ASIN = new float[4097];
    static { for (int i = 0; i <= 4096; i++) ASIN[i] = (float) Math.asin(i / 2048.0 - 1); }

    /** x, z: the party's place on the map, 0 to 1. done runs when a new picture is in now. */
    void want(Bitmap map, float x, float z, int size, Runnable done) {
        Picture p = now;
        if (busy || size < 16 || p != null && p.size == size && Math.abs(p.x - x) < 0.0003f && Math.abs(p.z - z) < 0.0005f) return;
        busy = true;
        new Thread(() -> {
            try { now = paint(map, x, z, size); } catch (Throwable ignored) { } finally { busy = false; }
            done.run();
        }, "ds-globe").start();
    }

    private Picture paint(Bitmap map, float x, float z, int n) throws InterruptedException {
        if (px == null) {
            mw = map.getWidth(); mh = map.getHeight();
            int[] q = new int[mw * mh];
            map.getPixels(q, 0, mw, 0, 0, mw, mh);
            px = q;
        }
        double la = (0.5 - z) * SPAN, la0 = la * 0.62;         // seen a little from the middle, so land near the edges stays in view
        final float ca = (float) Math.cos(la0), sa = (float) Math.sin(la0);
        final int[] out = new int[n * n];
        Thread[] t = new Thread[3];
        for (int k = 0; k < t.length; k++) {
            final int from = n * k / t.length, to = n * (k + 1) / t.length;
            t[k] = new Thread(() -> rows(out, n, from, to, x, ca, sa));
            t[k].start();
        }
        for (Thread q : t) q.join();
        Picture p = new Picture();
        p.b = Bitmap.createBitmap(out, n, n, Bitmap.Config.ARGB_8888);
        p.up = (float) (Math.sin(la) * ca - Math.cos(la) * sa);
        p.x = x; p.z = z; p.size = n;
        return p;
    }

    private void rows(int[] out, int n, int from, int to, float x, float ca, float sa) {
        final float R = n / 2f - 1, toV = (float) (mh / SPAN), toU = (float) (mw / (2 * Math.PI));
        for (int j = from; j < to; j++) {
            float y = (j + 0.5f - n / 2f) / R;
            for (int i = 0; i < n; i++) {
                float qx = (i + 0.5f - n / 2f) / R, q = qx * qx + y * y;
                if (q >= 1) continue;
                float d = (float) Math.sqrt(1 - q), yw = -y * ca + d * sa, zw = d * ca + y * sa;
                float lat = ASIN[Math.max(0, Math.min(4096, (int) (yw * 2048 + 2048)))];
                int v = Math.max(0, Math.min(mh - 1, (int) (mh / 2f - lat * toV)));
                int u = (int) (x * mw + atan2(qx, zw) * toU) % mw;
                if (u < 0) u += mw;
                int col = px[v * mw + u];
                float li = Math.max(0.15f, Math.min(1.5f, (0.32f + 0.95f * (-0.35f * qx - 0.45f * y + 0.82f * d)) * 1.28f));
                float rim = Math.max(0, (q - 0.8f) * 5);
                rim *= rim * 0.55f;
                li *= 1 - rim;
                float a = Math.min(1, (1 - (float) Math.sqrt(q)) * R);       // a smooth edge
                int rr = (int) Math.min(255, (col >> 16 & 255) * li + 110 * rim), gg = (int) Math.min(255, (col >> 8 & 255) * li + 160 * rim),
                        bb = (int) Math.min(255, (col & 255) * li + 235 * rim);
                out[j * n + i] = (int) (255 * a) << 24 | rr << 16 | gg << 8 | bb;
            }
        }
    }

    /** Where map point (u, v), 0 to 1, shows on picture p: {x, y} in radii from its middle (y down), or null on the far side. */
    static float[] where(Picture p, float u, float v) {
        double la = (0.5 - p.z) * SPAN, la0 = la * 0.62, ca = Math.cos(la0), sa = Math.sin(la0);
        double lat = (0.5 - v) * SPAN, lon = (u - p.x) * 2 * Math.PI;
        lon -= 2 * Math.PI * Math.floor((lon + Math.PI) / (2 * Math.PI));
        double yw = Math.sin(lat), qx = Math.cos(lat) * Math.sin(lon), zw = Math.cos(lat) * Math.cos(lon);
        double y = -yw * ca + zw * sa, d = yw * sa + zw * ca;   // the picture's own turn, undone
        if (d <= 0.05) return null;
        return new float[] { (float) qx, (float) y };
    }

    private static float atan2(float y, float x) {           // within 0.0004 rad: a fifth of a pixel of the 2048 round
        float ax = Math.abs(x), ay = Math.abs(y), a = Math.min(ax, ay) / Math.max(1e-9f, Math.max(ax, ay)), q = a * a;
        float t = ((-0.0464964749f * q + 0.15931422f) * q - 0.327622764f) * q * a + a;
        if (ay > ax) t = 1.57079637f - t;
        if (x < 0) t = 3.14159274f - t;
        return y < 0 ? -t : t;
    }
}
