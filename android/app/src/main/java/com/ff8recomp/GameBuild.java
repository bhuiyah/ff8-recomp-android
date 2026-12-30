package com.ff8recomp;

import android.app.ActivityManager;
import android.content.Context;
import android.os.PowerManager;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Builds the game for this device from the player's own FF8_EN.exe, unwrapped at import as
 * ff8_en.exe (SteamStub.java; the APK carries no game
 * code; tools/make_device_kit.py has the kit's layout):
 *   1. unpack the kit (assets/kit.zip) into files/kit, once per APK version
 *   2. check the exe is the 1.02 US build
 *   3. lift it to C with the lifter on Python for Android (files/build/gen)
 *   4. compile the C with the device clang, several files at a time (files/build/obj)
 *   5. link the objects with the runtime's archives into files/game/libff8.so, the way the
 *      PC build links it (kit link.args), which GameActivity loads
 * Each step's results stay until the kit or the exe changes, so an interrupted build carries
 * on where it stopped: also the lift, file by file (run_lift.py --resume, GitHub #53), whether
 * the build was paused or the system stopped the app. State is static: BuildService runs it,
 * the launcher shows it.
 */
final class GameBuild {
    private static final String TAG = "FF8Build";
    /** SHA-1 of the 2013 Steam release's FF8_EN.exe (1.2 US NV, app 39150) without its SteamStub
     *  wrapper (SteamStub.unwrap): the program the game is built from. */
    static final String EXE_SHA1 = "d0f2ae94afb012070534bb13e2b10368e4f00184";
    /** SHA-1 of the same FF8_EN.exe as Steam ships it (wrapped). */
    static final String WRAPPED_SHA1 = "03230c11328f8a1f9635435096e1659d9bfd002d";
    /** SHA-1 of the Remastered's program (FFVIII_EN.exe.dat rebuilt as a PE, RemasterExe): the same
     *  1.2 US game code, calling Windows directly instead of through Dotemu's wrappers. */
    static final String REMASTER_SHA1 = "cebb705adb4b71f45616af4228e0da9f4224314c";

    // ---- shared state (read by the launcher)
    static volatile boolean running;
    static volatile String stage = "";      // what is happening, for people
    static volatile int percent;            // of the whole build
    static volatile String error;           // the last build's failure, or null
    /** Pause (#53): the build stops at the next check, keeping what it has done; Continue
     *  building goes on from there. */
    static volatile boolean pauseRequested, paused;

    private static final class Paused extends Exception {
        Paused() { super("paused"); }
    }
    private void checkPause() throws Paused {
        if (!pauseRequested) return;
        if (lw != null) lw.println("paused at " + percent + "%");
        throw new Paused();
    }

    final Context ctx;
    final File kit, work, gen, obj, lib, log;
    final String nativeDir;

    /** The edition this build is of: each has its own objects and library, so switching editions
     *  never builds again (GameInstall.activate). */
    final String edition;

    GameBuild(Context ctx) { this(ctx, new GameInstall(ctx).edition()); }

    GameBuild(Context ctx, String edition) {
        this.ctx = ctx.getApplicationContext();
        this.edition = edition;
        File files = this.ctx.getFilesDir();
        migrate(files);
        kit = new File(files, "kit");
        work = new File(files, "build-" + edition);
        gen = new File(work, "gen");
        obj = new File(work, "obj");
        lib = new File(files, "game/libff8-" + edition + ".so");
        log = new File(Storage.root(this.ctx), "build.log");
        nativeDir = this.ctx.getApplicationInfo().nativeLibraryDir;
    }

    /** Before both editions could be installed there was one build (files/build, game/libff8.so;
     *  0.1.x: libff7.so): it is the edition its stamp names, the program it was lifted from. */
    private static synchronized void migrate(File files) {
        File work = new File(files, "build"), lib = new File(files, "game/libff8.so"), stamp = new File(files, "game/libff8.stamp");
        File l7 = new File(files, "game/libff7.so");
        if (l7.isFile() && !lib.isFile()) {
            l7.renameTo(lib);
            new File(files, "game/libff7.stamp").renameTo(stamp);
        }
        if (!work.isDirectory() && !lib.isFile()) return;
        String[] o = readText(new File(work, "stamp")).trim().split(" ", 2);
        String ed = o.length < 2 ? null : REMASTER_SHA1.equals(o[1]) ? GameInstall.ED_REMASTERED
                : EXE_SHA1.equals(o[1]) ? GameInstall.ED_2013 : null;
        File to = ed == null ? null : new File(files, "build-" + ed);
        if (ed == null || to.exists()) {          // which program it was is not known: built again
            deleteTree(work);
            lib.delete();
            stamp.delete();
            return;
        }
        work.renameTo(to);
        lib.renameTo(new File(files, "game/libff8-" + ed + ".so"));
        stamp.renameTo(new File(files, "game/libff8-" + ed + ".stamp"));
    }

    /** An edition the player removed: its build goes too. */
    static void forget(Context ctx, String edition) {
        GameBuild b = new GameBuild(ctx, edition);
        deleteTree(b.work);
        b.lib.delete();
        b.stampFile().delete();
        b.tailFile().delete();
    }

    private File stampFile() { return new File(lib.getParentFile(), "libff8-" + edition + ".stamp"); }

    /** Where the linked library has the top of the game's memory (tailDelta, hex), next to it. */
    File tailFile() { return new File(lib.getParentFile(), "libff8-" + edition + ".tail"); }

    // ------------------------------------------------------------------ where the game's memory goes
    /* The program's memory from 0x01F9DC40 up (zero-filled .bss) lives tailDelta higher
     * (src/host/game_image.h, GitHub #2): usually at 0x6B11D000-0x6B9AB000. A Retroid Pocket
     * Classic (Android 14, #27) has ART's large object space over that, so the game stopped as it
     * started. The Java heap's spaces are mapped by the zygote, so this process's
     * /proc/self/maps shows them as the game's process will have them: where the usual place is
     * taken, the build picks a free one, lifts the game for it (tools/tail_reloc.py,
     * FF8_TAIL_DELTA) and the library learns it as it loads (GameActivity, ff8_tail.c). */
    static final int TAIL_USUAL = 0x69180000;
    private static final long TAIL_LO = 0x01F9D000L, TAIL_END = 0x0282B000L, TAIL_MARGIN = 0x100000L;

    /** Test: FF8_SIMULATE_TAIL_TAKEN=1 in files/env.txt: the usual place counts as taken (here,
     *  and in the game's process, ff8_tail.c). */
    static boolean simulateTailTaken(Context ctx) {
        for (String l : readText(new File(Storage.root(ctx), "env.txt")).split("\n"))
            if (l.trim().equals("FF8_SIMULATE_TAIL_TAKEN=1")) return true;
        return false;
    }

    /** The ranges mapped below 2 GB, in address order, or null. */
    private List<long[]> lowMappings() {
        List<long[]> t = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/self/maps")))) {
            for (String l; (l = r.readLine()) != null; ) {
                int dash = l.indexOf('-'), sp = l.indexOf(' ');
                if (dash <= 0 || sp <= dash) continue;
                long a = Long.parseLong(l.substring(0, dash), 16), b = Long.parseLong(l.substring(dash + 1, sp), 16);
                if (a < 0x80000000L) t.add(new long[] { a, b });
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        if (simulateTailTaken(ctx)) t.add(new long[] { TAIL_LO + TAIL_USUAL, TAIL_END + TAIL_USUAL });
        t.sort((x, y) -> Long.compare(x[0], y[0]));
        return t;
    }

    private static boolean tailFits(List<long[]> t, long d) {
        long lo = TAIL_LO + d - TAIL_MARGIN, hi = TAIL_END + d + TAIL_MARGIN;
        for (long[] m : t) if (m[0] < hi && m[1] > lo) return false;
        return true;
    }

    /** The tail's place for this device: the last build's while it is free, else the usual one,
     *  else the highest free place above the guest heap's usual range, then below it, then in it
     *  (ff8_boot.c moves the heap off it). Below 0x7EF00000: FFNx's moved block and win32hle's
     *  shims are above (ffnx_guest_static.cpp). */
    int chooseTailDelta(int prev) {
        List<long[]> t = lowMappings();
        if (t == null) return prev;
        if (tailFits(t, prev & 0xFFFFFFFFL)) return prev;
        if (tailFits(t, TAIL_USUAL)) return TAIL_USUAL;
        final long[][] ranges = { { 0x6B010000L, 0x7EF00000L }, { 0x03000000L, 0x33000000L }, { 0x33000000L, 0x6B010000L } };
        for (long[] r : ranges) {
            List<long[]> gaps = new ArrayList<>();   // the gaps in r, in address order
            long at = r[0];
            for (long[] m : t) {
                if (m[1] <= at) continue;
                if (m[0] >= r[1]) break;
                if (m[0] > at) gaps.add(new long[] { at, m[0] });
                at = Math.max(at, m[1]);
            }
            if (at < r[1]) gaps.add(new long[] { at, r[1] });
            for (int i = gaps.size() - 1; i >= 0; i--) {   // the highest first
                long d = (gaps.get(i)[1] - TAIL_MARGIN - TAIL_END) & ~0xFFFFL;
                if (d > 0 && TAIL_LO + d - TAIL_MARGIN >= gaps.get(i)[0] && tailFits(t, d)) return (int) d;
            }
        }
        return TAIL_USUAL;   // nowhere: the game says what is in the way (ff8_tail.c)
    }

    /** The tail delta a stamp's lift field names ("<lift>@<delta hex>"; none: the usual). */
    private static int stampedDelta(String liftField) {
        int at = liftField.indexOf('@');
        if (at < 0) return TAIL_USUAL;
        try { return (int) Long.parseLong(liftField.substring(at + 1), 16); } catch (NumberFormatException e) { return TAIL_USUAL; }
    }

    private static String liftBase(String liftField) {
        int at = liftField.indexOf('@');
        return at < 0 ? liftField : liftField.substring(0, at);
    }

    /** The place the build lifts and links for (run() picks it). */
    private int tailDelta = TAIL_USUAL;

    /**
     * Builds the edition Play starts, then the other one when it is here and not built (an app
     * update links both; "Download both" builds both). The second takes most of its objects from
     * the first. Returns null, or what went wrong with the edition Play starts.
     */
    String runAll() {
        GameInstall gi = new GameInstall(ctx);
        String err = run(gi.program(edition));
        if (err != null || paused) return err;
        String ed = GameInstall.other(edition);
        GameBuild b = new GameBuild(ctx, ed);
        if (!gi.has(ed) || b.built()) return null;
        running = true;
        String e2 = b.run(gi.program(ed));
        if (e2 != null) Log.w(TAG, "the other edition: " + e2);
        return e2;
    }

    /** The kit this APK carries (assets/kit.version). */
    String kitVersion() {
        try (InputStream in = ctx.getAssets().open("kit.version")) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** What the lifted, compiled game depends on in this APK's kit (assets/kit.liftversion): the
     *  kit without the engine. Same lift version, new kit: only the link runs again. */
    String liftVersion() {
        try (InputStream in = ctx.getAssets().open("kit.liftversion")) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return kitVersion();
        }
    }

    /** Builds from APKs before the lift version (their work stamp holds the whole kit's
     *  version): kit version -> its lift version. */
    private static final java.util.Map<String, String> LEGACY_LIFT = java.util.Map.of(
            "78bd54ab776e925f", "4fccebb48f648461",     // 0.1.0, 0.1.1
            "649a801537249bde", "3527d294d7b85123",            // 1.1.12: run_lift.py --resume, the same C
            "68cb73465600e7d3", "ceb2eb57fd6ff700");           // 0.4.7: tail_reloc.py takes FF8_TAIL_DELTA (#27), the same C at the usual place

    /** The game is built for this APK's kit (or a dev APK bundles libff8.so itself). */
    boolean built() {
        if (new File(nativeDir, "libff8.so").isFile()) return true;
        return lib.isFile() && kitVersion().equals(readText(stampFile()));
    }

    /** Not built for this kit, but the lifted game is still good: only the link runs (an app
     *  update that changed the engine). */
    boolean relinkOnly() {
        if (built() || !new File(work, "lifted").isFile() || gen.isDirectory()) return false;
        String[] o = readText(new File(work, "stamp")).split(" ", 2);
        String lift = liftVersion();
        return o.length == 2 && (lift.equals(liftBase(o[0])) || lift.equals(LEGACY_LIFT.get(o[0])))
                && o[1].trim().equals(GameInstall.ED_REMASTERED.equals(edition) ? REMASTER_SHA1 : EXE_SHA1);
    }

    private void set(String what, int pct) {
        stage = what;
        percent = pct;
    }

    /** Run the build (on the caller's thread). Returns null, or what went wrong. */
    String run(File exe) {
        running = true;
        error = null;
        paused = false;
        long t0 = System.currentTimeMillis();
        // the last run's log stays as build.prev.log (an interrupted build's log is the useful one)
        if (log.isFile()) { File prev = new File(log.getParentFile(), "build.prev.log"); prev.delete(); log.renameTo(prev); }
        try (PrintWriter lw = new PrintWriter(new FileOutputStream(log), true)) {
            this.lw = lw;
            String ver = kitVersion();
            if (ver.isEmpty()) throw new IOException("this APK has no build kit");
            lw.println("kit " + ver);

            lw.println("edition " + edition);
            set("Checking your FF8 (" + GameInstall.editionName(edition) + ")", 1);
            if (!exe.isFile()) throw new IOException("ff8_en.exe is missing: import your game files first");
            String sha = sha1(exe);
            lw.println("exe " + sha);
            if (!EXE_SHA1.equals(sha) && !REMASTER_SHA1.equals(sha))
                throw new IOException("this program is not the one the game is built from: import again. " + GameInstall.WHICH_FOLDER);

            unpackKit(ver);

            String old = readText(new File(work, "stamp"));
            String[] o = old.split(" ", 2);
            tailDelta = chooseTailDelta(stampedDelta(o[0]));
            if (tailDelta != TAIL_USUAL)
                lw.println(String.format("game memory top at 0x%08X: 0x%08X is taken on this device (#27)",
                        TAIL_LO + (tailDelta & 0xFFFFFFFFL), TAIL_LO + TAIL_USUAL));
            String lift = liftVersion() + (tailDelta == TAIL_USUAL ? "" : String.format("@%08x", tailDelta));
            String stamp = lift + " " + sha;
            boolean same = stamp.equals(old)
                    || (o.length == 2 && o[1].equals(sha) && lift.equals(LEGACY_LIFT.get(o[0])));
            lw.println("lift " + lift + (same ? " (lifted objects kept)" : " (lifting from the start)"));
            if (!same) {                     // the C anew; what it has in common with the last one is not compiled again
                keepObjects();
                deleteTree(gen);
                new File(work, "lifted").delete();
                new File(work, "stamp").delete();
                work.mkdirs();
            }
            if (!stamp.equals(old)) writeText(new File(work, "stamp"), stamp);
            if (!new File(work, "lifted").isFile() || gen.isDirectory()) {
                try {
                    liftAndCompile(exe);
                } catch (IOException e) {
                    // FF7Recomp #146: taskset or nice refused after all (they passed their test): without them
                    if (prefix.isEmpty() || !REFUSED.matcher(String.valueOf(e.getMessage())).find()) throw e;
                    lw.println(e.getMessage() + ": building without taskset and nice");
                    plain = true;
                    pendingRename.clear();
                    liftAndCompile(exe);
                }
            }
            checkPause();
            link(ver);
            deleteTree(oldObj());
            deleteTree(gen);                 // the C (~500 MB); the objects stay for relinks
            set("Ready", 100);
            lw.println("done in " + (System.currentTimeMillis() - t0) / 1000 + " s");
            return null;
        } catch (Paused p) {
            paused = true;
            set("Paused", percent);
            return null;
        } catch (Throwable e) {
            Log.e(TAG, "build failed", e);
            error = e.getMessage() != null ? e.getMessage() : e.toString();
            if (NOT_ARM.matcher(error).find()) {   // FF7Recomp #169 (build.log has the original)
                error = "this Android can't run ARM64 programs. BlueStacks and other Android emulators on a PC with an Intel or AMD "
                        + "processor only translate apps, not the programs that build the game. It needs a phone, tablet or handheld with an ARM64 processor.";
            }
            return error;
        } finally {
            pauseRequested = false;
            running = false;
            lw = null;
        }
    }

    /** An interrupted build to go on with (paused, or stopped by the system): the lift's
     *  progress files are there for this chunk size and shard count. */
    boolean resumable() {
        // (also with a game built before: Build again keeps it until the new one is linked)
        if (relinkOnly() || !new File(work, "stamp").isFile() || !gen.isDirectory()) return false;
        if (new File(work, "lifted").isFile()) return gen.isDirectory();
        int n = shardsOf(gen);
        for (int i = 0; i < n; i++) {
            String[] f = readText(new File(gen, "recomp_" + i + ".progress")).trim().split(" ");
            if (f.length != 4 || !f[2].equals(String.valueOf(CHUNK)) || !f[3].equals(String.valueOf(n))) return false;
        }
        return n > 0;
    }

    private PrintWriter lw;

    // ------------------------------------------------------------------ 1. the kit
    private void unpackKit(String ver) throws IOException {
        if (ver.equals(readText(new File(kit, "VERSION")))) return;
        set("Unpacking the build tools", 2);
        deleteTree(kit);
        File tmp = new File(kit.getPath() + ".tmp");
        deleteTree(tmp);
        tmp.mkdirs();
        byte[] buf = new byte[1 << 16];
        try (ZipInputStream z = new ZipInputStream(ctx.getAssets().open("kit.zip"))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String name = e.getName();
                if (name.contains("..") || name.startsWith("/")) throw new IOException("bad kit entry " + name);
                File f = new File(tmp, name);
                if (e.isDirectory()) { f.mkdirs(); continue; }
                f.getParentFile().mkdirs();
                try (OutputStream o = new FileOutputStream(f)) {
                    for (int n; (n = z.read(buf)) > 0; ) o.write(buf, 0, n);
                }
            }
        }
        if (!tmp.renameTo(kit)) throw new IOException("cannot install the build tools");
    }

    // ------------------------------------------------------------------ 3+4. lift and compile
    /*
     * One pipeline: the lift runs as SHARDS Python processes (run_lift.py --shard, every Nth
     * function each, files of about CHUNK bytes written whole), and every C file is compiled as
     * soon as it appears. How many processes run at once follows the device's thermal headroom
     * (PowerManager.getThermalHeadroom): all of them while the device is cool, fewer as it nears
     * throttling, so the build runs about as fast as the device can stay cool and the fan quiet.
     */
    /* One lift process: it writes C several times faster than the compiles use it, and each
       extra shard repeats the lifter's setup (~35 s on a Thor). */
    private int shards = 1;   // more when an update keeps most objects: then the lift is what takes time
    /** How many processes the lift in gen was started with (0: none). */
    private static int shardsOf(File gen) {
        String[] f = readText(new File(gen, "recomp_0.progress")).trim().split(" ");
        try { return f.length == 4 ? Integer.parseInt(f[3]) : 0; } catch (NumberFormatException e) { return 0; }
    }
    private static final int CHUNK = 4_000_000;
    private static final long EXPECTED_C = 640L << 20;   // the lift writes ~640 MB of C (FF8)
    private static final Pattern LIFTED = Pattern.compile("\\[\\*\\] (\\d+)/(\\d+) lifted");

    /** A running child process; its output goes to the log (whole, when it ends). */
    private final class Job {
        final String name;
        final long bytes;           // for compiles: the C file's size
        final Thread thread;
        volatile boolean done;
        volatile int rc = -1;
        volatile String tail = "";
        volatile Process proc;
        final PrintWriter log = lw;   // the build's log when the job was made (lw is cleared at the end)

        Job(String name, long bytes, ProcessBuilder pb, Lines lines) {
            this.name = name;
            this.bytes = bytes;
            pb.redirectErrorStream(true);
            thread = new Thread(() -> {
                StringBuilder out = new StringBuilder();
                try {
                    proc = pb.start();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        for (String l; (l = r.readLine()) != null; ) {
                            if (lines != null) lines.line(l);
                            out.append(l).append('\n');
                            if (out.length() > 20000) out.delete(0, out.length() - 10000);
                        }
                    }
                    rc = proc.waitFor();
                } catch (Exception e) {
                    out.append(e).append('\n');
                    rc = -2;
                }
                tail = out.toString().trim();
                // the build may have ended (lw null) while this killed job was winding down:
                // an exception here, on a plain thread, would take down the launcher (GitHub #14)
                PrintWriter w = log;
                if (w != null) {
                    synchronized (w) {
                        w.println("[" + name + "] exit " + rc);
                        if (rc != 0 || !name.startsWith("cc ")) w.println(tail);
                    }
                }
                done = true;
            }, name);
        }

        Job start() { thread.start(); return this; }

        void kill() { Process p = proc; if (p != null) p.destroyForcibly(); }
    }

    private ProcessBuilder pythonPb(String[] args, String[] env) {
        List<String> cmd = new ArrayList<>(prefix);
        cmd.add(new File(nativeDir, "libpyrun.so").getPath());
        cmd.add("-u");
        cmd.add("-B");
        cmd.addAll(Arrays.asList(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Map<String, String> e = pb.environment();
        e.put("PYTHONHOME", new File(kit, "py").getPath());
        e.put("PYTHONPATH", new File(kit, "lift/site").getPath());
        e.put("PCRECOMP", new File(kit, "lift/pcrecomp").getPath());
        e.put("LIBCAPSTONE_PATH", nativeDir);
        e.put("LD_LIBRARY_PATH", nativeDir);
        e.put("HOME", work.getPath());
        e.put("TMPDIR", ctx.getCacheDir().getPath());
        if (tailDelta != TAIL_USUAL) e.put("FF8_TAIL_DELTA", String.format("0x%08x", tailDelta));   // tools/tail_reloc.py
        if (env != null) for (String kv : env) { int i = kv.indexOf('='); e.put(kv.substring(0, i), kv.substring(i + 1)); }
        return pb;
    }

    private ProcessBuilder clangPb(List<String> flags, File c, File o) {
        List<String> cmd = new ArrayList<>(prefix);
        cmd.add(new File(nativeDir, "libllvm.so").getPath());
        cmd.add("clang");
        cmd.addAll(flags);
        cmd.add("-c");
        cmd.add(c.getPath());
        cmd.add("-o");
        cmd.add(o.getPath());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("LD_LIBRARY_PATH", nativeDir);
        return pb;
    }

    // ---- staying cool
    /** Before every build process: low priority (the launcher and anything else stay smooth)
     *  and only the middle cores. Measured on a Thor (8 Gen 2), compiles in 90 s / average CPU
     *  temperature: 4 on cores 0-6 30 / 84 °C, 6 on 0-6 33 / 88 °C, 4 on the four 2.8 GHz cores
     *  30 / 77 °C. The prime core does the least work per watt and the efficiency cores add
     *  little but heat (their slow compiles also hold up the end of the build). */
    private final List<String> prefix = new ArrayList<>();
    private int coreCount;
    private boolean plain;       // no prefix: the device refused it during the build (FF7Recomp #146)
    /** FF7Recomp #169 (BlueStacks): where the kernel can't run an ARM64 program, nice hands the file to
     *  the shell, which reads it as a script: "syntax error: unexpected ')'". Without nice: error=8. */
    private static final Pattern NOT_ARM = Pattern.compile("syntax error: unexpected|Exec format error");
    private static final Pattern REFUSED = Pattern.compile("\\b(taskset|nice): ");

    /** Whether a command can be started behind these words (FF7Recomp #146: a Redmi Note 13 Pro's
     *  build stopped at its first process with "Operation not permitted"; choosing cores is only
     *  for a cooler build, so a device that refuses it builds without). */
    private boolean allowed(String... words) {
        List<String> cmd = new ArrayList<>(Arrays.asList(words));
        cmd.add("/system/bin/true");
        Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                lw.println("not used, no answer: " + String.join(" ", words));
                return false;
            }
            if (p.exitValue() == 0) return true;
            lw.println("not used: " + String.join(" ", words) + ": " + new String(readAll(p.getInputStream()), StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            lw.println("not used: " + String.join(" ", words) + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (p != null) p.destroy();
        }
        return false;
    }
    private List<File> cpuZones;
    /** °C, the average CPU sensor: fewer at once above HOT, more again below COOL. */
    private static final float HOT = 86f, COOL = 80f;
    /** The player's "Quiet build": two at once and cooler limits, about twice as long. */
    static volatile boolean quiet;

    private void setupCooling() {
        prefix.clear();
        int n = Runtime.getRuntime().availableProcessors();
        long[] f = new long[n];
        long top = 0;
        for (int i = 0; i < n; i++) {
            try { f[i] = Long.parseLong(readText(new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq"))); }
            catch (NumberFormatException e) { f[i] = 0; }
            top = Math.max(top, f[i]);
        }
        long low = Long.MAX_VALUE;
        int atTop = 0;
        for (int i = 0; i < n; i++) { if (f[i] == top) atTop++; if (f[i] > 0) low = Math.min(low, f[i]); }
        long mask = 0;
        for (int i = 0; i < n; i++) if (f[i] > 0 && !(f[i] == top && atTop == 1) && f[i] != low) mask |= 1L << i;
        if (Long.bitCount(mask) < 4) {            // no middle cluster worth it: all but a lone prime
            mask = 0;
            for (int i = 0; i < n; i++) if (!(f[i] == top && atTop == 1)) mask |= 1L << i;
        }
        coreCount = n;
        if (top > 0 && Long.bitCount(mask) >= 2 && Long.bitCount(mask) < n && !plain && new File("/system/bin/taskset").exists()
                && allowed("/system/bin/taskset", Long.toHexString(mask))) {
            prefix.add("/system/bin/taskset");
            prefix.add(Long.toHexString(mask));
            coreCount = Long.bitCount(mask);
        }
        if (!plain && new File("/system/bin/nice").exists() && allowed("/system/bin/nice", "-n", "10")) {
            prefix.add("/system/bin/nice");
            prefix.add("-n");
            prefix.add("10");
        }
        cpuZones = new ArrayList<>();
        File[] zs = new File("/sys/class/thermal").listFiles((d, nm) -> nm.startsWith("thermal_zone"));
        if (zs != null) for (File z : zs) {
            String type = readText(new File(z, "type"));
            if (type.startsWith("cpu") && !readText(new File(z, "temp")).isEmpty()) cpuZones.add(new File(z, "temp"));
        }
        lw.println("cooling: " + (prefix.isEmpty() ? "none" : String.join(" ", prefix)) + ", " + cpuZones.size() + " CPU sensors");
    }

    /** The average CPU sensor in °C (single cores spike to 90+ under any full load), or NaN
     *  when the device shows none: then the system's thermal headroom decides. */
    private float cpuTemp() {
        float sum = 0;
        int n = 0;
        for (File z : cpuZones) {
            try {
                float v = Long.parseLong(readText(z)) / 1000f;
                if (v > 0 && v < 150) { sum += v; n++; }
            } catch (NumberFormatException ignored) { }
        }
        return n > 0 ? sum / n : Float.NaN;
    }

    private void liftAndCompile(File exe) throws Exception {
        setupCooling();
        boolean lifted = new File(work, "lifted").isFile();
        // an interrupted lift goes on where it was (#53); anything else starts the lift afresh
        boolean resume = !lifted && resumable();
        if (!lifted && !resume) { deleteTree(gen); keepObjects(); }
        reused = 0;
        findKnown();
        shards = resume ? shardsOf(gen) : known.isEmpty() ? 1 : Math.min(4, jobs());
        lw.println(lifted ? "lift done before: compiling what is left" : resume ? "lift: going on where it stopped" : "lift: from the start");
        gen.mkdirs();
        obj.mkdirs();
        List<String> flags = new ArrayList<>();
        for (String a : readText(new File(kit, "compile.args")).split("\n"))
            if (!a.isEmpty()) flags.add(a.replace("@KIT@", kit.getPath()).replace("@GEN@", gen.getPath()));
        List<String> manifests = new ArrayList<>();
        File[] ms = new File(kit, "lift/config/ffnx_manifests").listFiles();
        if (ms != null) {
            Arrays.sort(ms);
            for (File m : ms) if (m.getName().endsWith(".json")) manifests.add(m.getPath());
        }
        String catalog = new File(kit, "lift/config/catalog.json.gz").getPath();
        String liftPy = new File(kit, "lift/tools/run_lift.py").getPath();

        int maxJobs = jobs();
        int target = maxJobs;
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        lw.println("pipeline: " + shards + " lift process, up to " + maxJobs + " at once" + (quiet ? " (quiet)" : ""));

        List<Job> lifts = new ArrayList<>();
        List<Job> running = new ArrayList<>();
        java.util.Set<String> queued = new java.util.HashSet<>(), retried = new java.util.HashSet<>();
        List<File> queue = new ArrayList<>();
        final float[] shardFrac = new float[shards];
        Job extents = null;
        long compiledBytes = 0, seenBytes = 0;
        long lastThermal = 0, lastRaise = 0, lastLog = 0, tStart = System.currentTimeMillis();
        float headroom = Float.NaN;
        if (!lifted) {
            set("Translating the game's code", 4);
            for (int i = 0; i < shards; i++) {
                final int si = i;
                lifts.add(new Job("lift " + i, 0, pythonPb(new String[] { liftPy, "lift", exe.getPath(), catalog, gen.getPath(),
                        "--shard", i + "/" + shards, "--chunk-bytes", String.valueOf(CHUNK), "--resume",
                        "--manifests", String.join(",", manifests) }, null), line -> {
                    Matcher m = LIFTED.matcher(line);
                    if (m.find()) shardFrac[si] = (float) Integer.parseInt(m.group(1)) / Integer.parseInt(m.group(2));
                }));
            }
            lifts.add(new Job("retn", 0, pythonPb(new String[] { new File(kit, "lift/tools/gen_retn_table.py").getPath() },
                    new String[] { "FF7_CATALOG=" + catalog, "FF7_EXE=" + exe.getPath(),
                                   "FF7_RETN_OUT=" + new File(gen, "recomp_retn.c").getPath() }), null));
            for (Job j : lifts) running.add(j.start());
        }
        try {
            while (true) {
                checkPause();
                // finished processes
                for (java.util.Iterator<Job> it = running.iterator(); it.hasNext(); ) {
                    Job j = it.next();
                    if (!j.done) continue;
                    it.remove();
                    if (j.rc != 0 && j.name.startsWith("cc ") && pendingRename.containsKey(j) && retried.add(j.name)) {
                        // the compiler itself crashed (seen once) or was killed for memory: once more
                        pendingRename.remove(j);
                        queue.add(new File(gen, j.name.substring(3)));
                        continue;
                    }
                    if (j.rc != 0) {
                        String t = j.tail;
                        int cut = t.lastIndexOf('\n');
                        throw new IOException(j.name + " failed (" + j.rc + "): " + (cut >= 0 ? t.substring(cut + 1) : t));
                    }
                    if (j.name.startsWith("cc ")) compiledBytes += j.bytes;
                }
                boolean liftsDone = true;
                for (Job j : lifts) liftsDone &= j.done;
                if (liftsDone && !lifted && extents == null) {
                    extents = new Job("extents", 0, pythonPb(new String[] { new File(kit, "lift/tools/gen_extents.py").getPath(), gen.getPath() }, null), null);
                    running.add(extents.start());
                }
                if (extents != null && extents.done && !lifted) {
                    if (!new File(gen, "recomp_dispatch.c").isFile() || !new File(gen, "recomp_retn.c").isFile()
                            || !new File(gen, "recomp_extents.c").isFile())
                        throw new IOException("the translation wrote no code (see build.log)");
                    writeText(new File(work, "lifted"), "1");
                    lifted = true;
                }
                // new C files: complete ones only (the lift writes .tmp and renames); everything
                // includes recomp_funcs.h, which shard 0 writes first
                if (new File(gen, "recomp_funcs.h").isFile()) {
                    File[] cs = gen.listFiles((d, n) -> n.startsWith("recomp_") && n.endsWith(".c"));
                    if (cs != null) for (File c : cs) {
                        if (!queued.add(c.getName())) continue;
                        seenBytes += c.length();
                        File o = new File(obj, c.getName().replace(".c", ".o"));
                        if (o.isFile() && o.lastModified() >= c.lastModified()) { compiledBytes += c.length(); continue; }
                        if (reuse(c, o)) { compiledBytes += c.length(); reused += c.length(); continue; }
                        queue.add(c);
                    }
                    queue.sort((a, b) -> Long.compare(b.length(), a.length()));
                }
                // how many processes the device's temperature allows
                long now = System.currentTimeMillis();
                if (now - lastThermal >= 2000) {
                    lastThermal = now;
                    float t = cpuTemp();
                    boolean hot, cool;
                    if (!Float.isNaN(t)) { hot = t >= (quiet ? 74f : HOT); cool = t <= (quiet ? 68f : COOL); headroom = t; }
                    else if (android.os.Build.VERSION.SDK_INT >= 30 && !Float.isNaN(headroom = pm.getThermalHeadroom(10))) {
                        hot = headroom >= 0.85f; cool = headroom < 0.7f;
                    } else { hot = false; cool = true; }
                    if (hot && target > 2 && now - lastRaise >= 6000) { target--; lastRaise = now; }
                    else if (cool && target < maxJobs && now - lastRaise >= 10000) { target++; lastRaise = now; }
                    if (now - lastLog >= 10000) {
                        lastLog = now;
                        lw.println(String.format(java.util.Locale.ROOT, "t+%ds %.1f %s, %d at once", (now - tStart) / 1000,
                                headroom, Float.isNaN(t) ? "headroom" : "C", target));
                    }
                }
                while (running.size() < target && !queue.isEmpty()) {
                    File c = queue.remove(0);
                    File o = new File(obj, c.getName().replace(".c", ".o"));
                    File tmp = new File(o.getPath() + ".tmp");
                    Job j = new Job("cc " + c.getName(), c.length(), clangPb(flags, c, tmp), null);
                    running.add(j.start());
                    pendingRename.put(j, new File[] { tmp, o });
                }
                for (java.util.Iterator<Map.Entry<Job, File[]>> it = pendingRename.entrySet().iterator(); it.hasNext(); ) {
                    Map.Entry<Job, File[]> e = it.next();
                    if (e.getKey().done && e.getKey().rc == 0) {
                        File o = e.getValue()[1];
                        if (!e.getValue()[0].renameTo(o)) throw new IOException("cannot write " + o);
                        writeText(keyFile(o), objectKey(new File(gen, o.getName().replace(".o", ".c"))));
                        it.remove();
                    }
                }
                // progress: lift ~15%, compile ~85% of the time
                float lf = 0;
                for (float f : shardFrac) lf += f / shards;
                if (lifted) lf = 1;
                long total = lifted ? Math.max(seenBytes, 1) : Math.max(EXPECTED_C, seenBytes);
                float cf = Math.min(1f, (float) compiledBytes / total);
                set((lifted ? "Compiling for this device" : "Translating and compiling")
                        + (maxJobs == 1 ? " (slow: this device is low on memory, it can take many hours)" : ""), 4 + (int) (92 * (0.15f * lf + 0.85f * cf)));
                if (lifted && queue.isEmpty() && running.isEmpty() && pendingRename.isEmpty()) break;
                Thread.sleep(250);
            }
        } finally {
            for (Job j : running) j.kill();
            // wait for them, so their output reaches build.log before the build returns
            for (Job j : running) { try { j.thread.join(5000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }
        }
        lw.println("compiled " + (compiledBytes - reused >> 20) + " MB of C (" + (reused >> 20)
                + " MB more taken from earlier builds) in " + (System.currentTimeMillis() - tStart) / 1000 + " s");
    }

    private long reused;

    private static File keyFile(File o) { return new File(o.getPath() + ".key"); }

    /** What the compile step depends on besides the C (assets/kit.compileversion): the headers,
     *  the flags and the compiler. */
    private String compileVersion() {
        try (InputStream in = ctx.getAssets().open("kit.compileversion")) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return kitVersion();
        }
    }

    /** What an object is compiled from: its C (but the first line, a comment naming the exe) and
     *  the compile version. (recomp_funcs.h is a list of declarations: it does not change code.) */
    private String objectKey(File c) throws IOException {
        try (InputStream in = new java.io.BufferedInputStream(new FileInputStream(c), 1 << 16)) {
            for (int ch; (ch = in.read()) >= 0 && ch != '\n'; ) { }
            return sha1(in) + " " + compileVersion();
        }
    }

    /** Objects of earlier builds, kept while a new one is made: an update changes few of the files. */
    private File oldObj() { return new File(work, "obj.old"); }

    /** The objects here that say what they were made from go to obj.old, the rest away. */
    private void keepObjects() throws IOException {
        File old = oldObj();
        File[] os = obj.listFiles((d, n) -> n.endsWith(".o"));
        if (os != null) for (File o : os) {
            String key = readText(keyFile(o));
            if (key.isEmpty()) continue;
            old.mkdirs();
            File to = new File(old, sha1(new java.io.ByteArrayInputStream(key.getBytes(StandardCharsets.UTF_8))) + ".o");
            if (o.renameTo(to)) writeText(keyFile(to), key);
        }
        deleteTree(obj);
    }

    private Map<String, File> known;   // what it was compiled from -> the object
    private void findKnown() {
        known = new java.util.HashMap<>();
        for (File d : new File[] { new File(ctx.getFilesDir(), "build-" + GameInstall.other(edition) + "/obj"), oldObj() }) {
            File[] os = d.listFiles((x, n) -> n.endsWith(".o"));
            if (os != null) for (File o : os) { String k = readText(keyFile(o)); if (!k.isEmpty()) known.put(k, o); }
        }
    }

    /** An object compiled from the very same input (the version before this one's, or the other
     *  edition's) is this one's too. */
    private boolean reuse(File c, File o) throws IOException {
        if (known == null) findKnown();
        if (known.isEmpty()) return false;
        String key = objectKey(c);
        File from = known.get(key);
        if (from == null || !from.isFile()) return false;
        File tmp = new File(o.getPath() + ".tmp");
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        if (!tmp.renameTo(o)) throw new IOException("cannot write " + o);
        writeText(keyFile(o), key);
        return true;
    }

    private final Map<Job, File[]> pendingRename = new java.util.HashMap<>();

    private interface Lines { void line(String l); }

    private void run(ProcessBuilder pb, Lines lines) throws IOException, InterruptedException {
        pb.redirectErrorStream(true);
        lw.println("$ " + String.join(" ", pb.command()));
        Process p = pb.start();
        StringBuilder tail = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) {
                lw.println(l);
                if (lines != null) lines.line(l);
                tail.append(l).append('\n');
                if (tail.length() > 4000) tail.delete(0, tail.length() - 2000);
            }
        }
        int rc = p.waitFor();
        if (rc != 0) {
            String t = tail.toString().trim();
            int cut = t.lastIndexOf('\n', t.length() - 1);
            throw new IOException(pb.command().get(0).replaceAll(".*/lib(\\w+)\\.so", "$1") + " failed (" + rc + "): "
                    + (cut >= 0 ? t.substring(cut + 1) : t));
        }
    }

    /** Processes at once at most: one per core but two, fewer when memory is short (~1.5 GB
     *  each at worst: a lift shard holds the catalog and the decoded exe). */
    private int jobs() {
        int cores = Runtime.getRuntime().availableProcessors();
        ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        int byMem = (int) Math.max(2, (mi.availMem - (1L << 30)) / (3L << 29));
        if (mi.totalMem < 2600L << 20) return 1;   // a 2 GB phone swaps itself to a standstill with two (issue #5)
        if (quiet) return 2;
        return Math.max(2, Math.min(Math.min(coreCount < cores ? coreCount : cores - 2, 6), byMem));
    }

    private List<File> objects() {
        List<File> out = new ArrayList<>();
        File[] os = obj.listFiles((d, n) -> n.endsWith(".o"));
        if (os != null) { Arrays.sort(os); out.addAll(Arrays.asList(os)); }
        return out;
    }

    // ------------------------------------------------------------------ 5. link
    private void link(String ver) throws IOException, InterruptedException {
        set("Linking", 96);
        File out = new File(work, "libff8.so");
        StringBuilder rsp = new StringBuilder();
        for (String a : readText(new File(kit, "link.args")).split("\n")) {
            if (a.isEmpty()) continue;
            if (a.equals("@GUEST@")) {
                for (File o : objects()) rsp.append(quote(o.getPath())).append('\n');
                continue;
            }
            rsp.append(quote(a.replace("@KIT@", kit.getPath()).replace("@OUT@", out.getPath()))).append('\n');
        }
        File rf = new File(work, "link.rsp");
        writeText(rf, rsp.toString());
        // --threads=1: lld's parallel link crashes on Android now and then (it frees a pointer
        // whose heap tag is gone: "Pointer tag ... was truncated"), every time for some inputs;
        // single-threaded it takes under a second on a Thor and writes the same library.
        ProcessBuilder pb = new ProcessBuilder(new File(nativeDir, "libllvm.so").getPath(), "ld.lld", "--threads=1", "@" + rf.getPath());
        pb.environment().put("LD_LIBRARY_PATH", nativeDir);
        run(pb, null);
        lib.getParentFile().mkdirs();
        File stampF = stampFile();
        stampF.delete();
        lib.delete();
        writeText(tailFile(), String.format("0x%08x", tailDelta));   // GameActivity passes it to the library
        if (!out.renameTo(lib)) throw new IOException("cannot install libff8.so");
        lib.setWritable(false);
        writeText(stampF, ver);
    }

    private static String quote(String s) {
        return s.matches("[A-Za-z0-9_./=@,+:-]+") ? s : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // ------------------------------------------------------------------ helpers
    static String sha1(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return sha1(in); }
    }

    private static String sha1(InputStream in) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) md.update(b, 0, n);
            StringBuilder s = new StringBuilder();
            for (byte x : md.digest()) s.append(String.format("%02x", x));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[1 << 16];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    static String readText(File f) {
        try (InputStream in = new FileInputStream(f)) {
            return new String(readAll(in), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    static void writeText(File f, String s) throws IOException {
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
