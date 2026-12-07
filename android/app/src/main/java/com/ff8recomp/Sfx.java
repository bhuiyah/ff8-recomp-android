package com.ff8recomp;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * FF8's own menu sounds in the launcher, the ones the game's menus play (GitHub #30): nothing of
 * the game ships in the APK. Like FFNx (audio.cpp), an enabled mod's sound wins: sfx/config.toml
 * may map a game sound ID to another file (shuffle / sequential: the first entry), then
 * sfx/<id>.ogg, found through the mod overlay (ModLibrary's profile, src/mods). Without one, the
 * original from audio.fmt + audio.dat, decoded once (MS-ADPCM) into a WAV in the app's cache.
 * Played through a SoundPool.
 *
 * Where they are: the 2013 release's Data/Sound/, the Remastered's other.zzz (data\sound\, the
 * same two files; u32 count, then {u32 name length, name, u64 offset, u32 size}).
 *
 * FF8's audio.fmt (not FF7's): a u16 count, then one entry per sound ID from 0: length and
 * offset in audio.dat, loop flag, count and two bytes, loop start and end (20 bytes), then a
 * WAVEFORMATEX (18 bytes) and its cbSize extra bytes (the ADPCM coefficients). An empty slot
 * (length 0) is 38 bytes with no extra. FFNx's ff8_audio_fmt, sfx.cpp sfx_load_original.
 */
final class Sfx {
    private static final String TAG = "FF8Sfx";
    /** The IDs FF8's menus play (its menu sound function 0x4B92A0): the cursor 1, Cross (confirm)
     *  2, Triangle (back) 3, the buzzer 5. */
    static final int CURSOR = 1, OK = 2, CANCEL = 3, ERROR = 5;
    private static final int[] USED = { CURSOR, ERROR, CANCEL, OK };

    private final SoundPool pool;
    private final int[] loaded = new int[16];
    private volatile boolean ready;
    volatile boolean enabled = true;
    private long lastCursor;

    static { System.loadLibrary("ff8launcher"); }

    private static native String[] nativeModFiles(String profile, String cacheDir, String[] rels);

    /** profile.xml's state when this set was made: a new one after the mods change. */
    final long profileStamp;

    Sfx(Context ctx, File gameDir, File profile) {
        profileStamp = profile.lastModified();
        pool = new SoundPool.Builder().setMaxStreams(4).setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build();
        File cache = new File(ctx.getCacheDir(), "sfx");
        new Thread(() -> {
            try {
                Source src = Source.find(gameDir);
                if (src == null) { Log.i(TAG, "no audio.fmt / audio.dat in " + gameDir); return; }
                cache.mkdirs();
                String[] modded = modSounds(profile, new File(ctx.getCacheDir(), "modfiles"));
                String stamp = src.stamp();
                for (int id : USED) {
                    if (loaded[id] != 0) continue;
                    if (modded[id] != null) {
                        loaded[id] = pool.load(modded[id], 1);
                        Log.i(TAG, "sound " + id + ": " + modded[id]);
                        continue;
                    }
                    File wav = new File(cache, id + "-" + stamp + ".wav");
                    if (!wav.isFile()) decodeTo(src, id, wav);
                    if (wav.isFile()) loaded[id] = pool.load(wav.getPath(), 1);
                    else Log.w(TAG, "sound " + id + " not decoded from " + src.fmt.getName());
                }
                ready = true;
                Log.i(TAG, "menu sounds from " + src.fmt.getName() + ": cursor " + (loaded[CURSOR] != 0) + ", ok " + (loaded[OK] != 0)
                        + ", cancel " + (loaded[CANCEL] != 0) + ", error " + (loaded[ERROR] != 0));
            } catch (Exception e) {
                Log.w(TAG, "menu sounds unavailable", e);
            }
        }, "sfx").start();
    }

    void play(int id) {
        if (!enabled || !ready || id <= 0 || id >= loaded.length || loaded[id] == 0) return;
        if (id == CURSOR) {                 // holding the D-pad: not a click per step
            long now = System.currentTimeMillis();
            if (now - lastCursor < 45) return;
            lastCursor = now;
        }
        pool.play(loaded[id], 0.8f, 0.8f, 1, 0, 1f);
    }

    boolean isReady() { return ready; }

    private static final java.util.regex.Pattern SECTION = java.util.regex.Pattern.compile("^\\s*\\[\\s*\"?(\\d+)\"?\\s*\\]");
    private static final java.util.regex.Pattern FIRST = java.util.regex.Pattern.compile("^\\s*(shuffle|sequential)\\s*=\\s*\\[\\s*(\\d+)");

    /** The enabled mods' file for each used ID (index = ID), or null: the game's choice. */
    private static String[] modSounds(File profile, File cache) {
        String[] out = new String[16];
        if (!profile.isFile()) return out;
        cache.mkdirs();
        String[] cfg = nativeModFiles(profile.getPath(), cache.getPath(), new String[] { "sfx/config.toml" });
        java.util.Map<Integer, String> mapped = new java.util.HashMap<>();
        if (cfg[0] != null) {
            int section = -1;
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(cfg[0]))) {
                for (String l; (l = r.readLine()) != null; ) {
                    java.util.regex.Matcher m = SECTION.matcher(l);
                    if (m.find()) { section = Integer.parseInt(m.group(1)); continue; }
                    if (l.trim().startsWith("[")) { section = -1; continue; }
                    m = FIRST.matcher(l);
                    if (section >= 0 && m.find() && !mapped.containsKey(section)) mapped.put(section, m.group(2));
                }
            } catch (IOException | NumberFormatException e) {
                Log.w(TAG, "sfx/config.toml: " + e);
            }
        }
        java.util.List<String> rels = new java.util.ArrayList<>();
        java.util.List<Integer> ids = new java.util.ArrayList<>();
        for (int id : USED) {
            if (mapped.containsKey(id)) { rels.add("sfx/" + mapped.get(id) + ".ogg"); ids.add(id); }
            rels.add("sfx/" + id + ".ogg");
            ids.add(id);
        }
        String[] hit = nativeModFiles(profile.getPath(), cache.getPath(), rels.toArray(new String[0]));
        for (int i = 0; i < hit.length; i++) {
            int id = ids.get(i);
            if (out[id] == null && hit[i] != null && new File(hit[i]).isFile()) out[id] = hit[i];
        }
        return out;
    }

    void release() { pool.release(); }

    // ------------------------------------------------------------------ decoding
    private static final int[] ADAPT = { 230, 230, 230, 230, 307, 409, 512, 614, 768, 614, 512, 409, 307, 230, 230, 230 };

    /** audio.fmt and audio.dat: loose files (2013) or two entries of other.zzz (Remastered). */
    static final class Source {
        final File fmt, dat;
        final long fmtOff, fmtLen, datOff, datLen;
        Source(File fmt, long fo, long fl, File dat, long dO, long dl) { this.fmt = fmt; fmtOff = fo; fmtLen = fl; this.dat = dat; datOff = dO; datLen = dl; }

        String stamp() { return "ff8-" + fmtLen + "-" + datLen + "-" + datOff + "-" + dat.lastModified(); }

        static Source find(File gameDir) throws IOException {
            for (String d : new String[] { "Data/Sound", "data/sound", "Data/sound", "data/Sound" }) {
                File fmt = new File(gameDir, d + "/audio.fmt"), dat = new File(gameDir, d + "/audio.dat");
                if (fmt.isFile() && dat.isFile()) return new Source(fmt, 0, fmt.length(), dat, 0, dat.length());
            }
            File zzz = new File(gameDir, "other.zzz");
            if (!zzz.isFile()) return null;
            long fo = -1, fl = 0, dO = -1, dl = 0;
            try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(zzz), 1 << 16))) {
                long n = Integer.reverseBytes(in.readInt()) & 0xFFFFFFFFL;
                for (long i = 0; i < n && i < 1 << 20; i++) {
                    int len = Integer.reverseBytes(in.readInt());
                    if (len <= 0 || len > 4096) return null;
                    byte[] nb = new byte[len];
                    in.readFully(nb);
                    long off = Long.reverseBytes(in.readLong()), size = Integer.reverseBytes(in.readInt()) & 0xFFFFFFFFL;
                    String name = new String(nb, java.nio.charset.StandardCharsets.ISO_8859_1).replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
                    if (name.equals("data/sound/audio.fmt")) { fo = off; fl = size; }
                    else if (name.equals("data/sound/audio.dat")) { dO = off; dl = size; }
                }
            }
            return fo < 0 || dO < 0 ? null : new Source(zzz, fo, fl, zzz, dO, dl);
        }
    }

    private static void decodeTo(Source src, int id, File out) throws IOException {
        if (src.fmtLen <= 0 || src.fmtLen > 8 << 20) return;
        byte[] f = new byte[(int) src.fmtLen];
        try (RandomAccessFile r = new RandomAccessFile(src.fmt, "r")) { r.seek(src.fmtOff); r.readFully(f); }
        ByteBuffer b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN);
        final int W = 20;                               // the WAVEFORMATEX within an entry
        int p = 2;                                      // after the u16 count
        for (int n = 0; n < id; n++) {                  // walk to the entry (IDs from 0)
            if (p + W + 18 > f.length) return;
            int len = b.getInt(p);
            p += W + 18 + (len == 0 ? 0 : (b.getShort(p + W + 16) & 0xFFFF));
        }
        if (p + W + 18 > f.length) return;
        int len = b.getInt(p), off = b.getInt(p + 4);
        int tag = b.getShort(p + W) & 0xFFFF, ch = b.getShort(p + W + 2) & 0xFFFF, rate = b.getInt(p + W + 4);
        int align = b.getShort(p + W + 12) & 0xFFFF, cb = b.getShort(p + W + 16) & 0xFFFF;
        if (len <= 0 || ch < 1 || ch > 2 || rate <= 0 || len > 8 << 20 || (off & 0xFFFFFFFFL) + len > src.datLen) return;
        byte[] data = new byte[len];
        try (RandomAccessFile r = new RandomAccessFile(src.dat, "r")) {
            r.seek(src.datOff + (off & 0xFFFFFFFFL));
            r.readFully(data);
        }
        short[] pcm;
        if (tag == 1) {
            pcm = new short[len / 2];
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        } else if (tag == 2 && cb >= 4 && align >= 7 * ch) {
            int x = p + W + 18;                         // the extra bytes: samples per block, coefficient count, pairs
            int ncoef = b.getShort(x + 2) & 0xFFFF;
            if (ncoef == 0 || x + 4 + 4 * ncoef > f.length) return;
            int[] c1 = new int[ncoef], c2 = new int[ncoef];
            for (int i = 0; i < ncoef; i++) { c1[i] = b.getShort(x + 4 + 4 * i); c2[i] = b.getShort(x + 6 + 4 * i); }
            pcm = adpcm(data, ch, align, c1, c2);
        } else return;
        writeWav(out, pcm, ch, rate);
    }

    /** Microsoft ADPCM, block by block (the same decoder vgmstream / FFmpeg use). */
    private static short[] adpcm(byte[] d, int ch, int align, int[] c1, int[] c2) {
        int blocks = d.length / align, tail = d.length % align;
        int perBlock = 2 + (align - 7 * ch) * 2 / ch;
        short[] out = new short[(blocks + 1) * perBlock * ch];
        int o = 0;
        int[] pred = new int[ch], delta = new int[ch], s1 = new int[ch], s2 = new int[ch];
        for (int base = 0; base + 7 * ch <= d.length; base += align) {
            int end = Math.min(d.length, base + align), q = base;
            for (int c = 0; c < ch; c++) pred[c] = Math.min(d[q++] & 0xFF, c1.length - 1);
            for (int c = 0; c < ch; c++) { delta[c] = (short) ((d[q] & 0xFF) | (d[q + 1] << 8)); q += 2; }
            for (int c = 0; c < ch; c++) { s1[c] = (short) ((d[q] & 0xFF) | (d[q + 1] << 8)); q += 2; }
            for (int c = 0; c < ch; c++) { s2[c] = (short) ((d[q] & 0xFF) | (d[q + 1] << 8)); q += 2; }
            for (int c = 0; c < ch; c++) out[o++] = (short) s2[c];
            for (int c = 0; c < ch; c++) out[o++] = (short) s1[c];
            int k = 0;
            for (; q < end; q++) {
                for (int half = 0; half < 2; half++) {
                    int n = half == 0 ? (d[q] >> 4) & 15 : d[q] & 15;
                    int c = k++ % ch;
                    int pr = (s1[c] * c1[pred[c]] + s2[c] * c2[pred[c]]) >> 8;
                    int v = pr + ((n & 8) != 0 ? n - 16 : n) * delta[c];
                    v = Math.max(-32768, Math.min(32767, v));
                    if (o < out.length) out[o++] = (short) v;
                    s2[c] = s1[c];
                    s1[c] = v;
                    delta[c] = Math.max(16, (ADAPT[n] * delta[c]) >> 8);
                }
            }
        }
        short[] r = new short[o];
        System.arraycopy(out, 0, r, 0, o);
        return r;
    }

    private static void writeWav(File out, short[] pcm, int ch, int rate) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(44 + pcm.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes()).putInt(36 + pcm.length * 2).put("WAVE".getBytes())
         .put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) ch).putInt(rate)
         .putInt(rate * ch * 2).putShort((short) (ch * 2)).putShort((short) 16)
         .put("data".getBytes()).putInt(pcm.length * 2);
        for (short s : pcm) h.putShort(s);
        File tmp = new File(out.getPath() + ".tmp");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(h.array()); }
        if (!tmp.renameTo(out)) throw new IOException("cannot write " + out);
    }
}
