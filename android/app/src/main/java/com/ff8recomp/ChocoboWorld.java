package com.ff8recomp;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Chocobo World (GitHub #28): the 2013 release's Chocobo_EN.exe, kept in the game folder beside
 * FF8's files (the Steam download and the folder import take it; an older install can add it
 * here). ChocoboActivity runs it. Never part of FF8Recomp.
 */
final class ChocoboWorld {
    static final String EXE = "Chocobo_EN.exe";

    private ChocoboWorld() {}

    /** The game folder's Chocobo_EN.exe in any spelling, or null. */
    static File exe(File game) {
        File[] fs = game.listFiles();
        if (fs != null) for (File f : fs) if (f.isFile() && f.getName().equalsIgnoreCase(EXE)) return f;
        return null;
    }

    /** null, or why this file is not Chocobo World. */
    static String check(File f) {
        if (f.length() < 64 << 10 || f.length() > 8 << 20) return "that is not Chocobo_EN.exe";
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            byte[] d = new byte[(int) f.length()];
            r.readFully(d);
            if (d[0] != 'M' || d[1] != 'Z') return "that is not Chocobo_EN.exe";
            int pe = (d[0x3C] & 0xFF) | (d[0x3D] & 0xFF) << 8 | (d[0x3E] & 0xFF) << 16;
            if (pe + 6 > d.length || d[pe] != 'P' || d[pe + 1] != 'E' || (d[pe + 4] & 0xFF) != 0x4C || (d[pe + 5] & 0xFF) != 0x01)
                return "that is not Chocobo_EN.exe";
            if (new String(d, StandardCharsets.ISO_8859_1).indexOf("ChocoboRPG") < 0)
                return "that is a Windows program, but not Chocobo World (Chocobo_EN.exe, from FINAL FANTASY VIII's 2013 release)";
            return null;
        } catch (IOException e) {
            return "it cannot be read (" + e.getMessage() + ")";
        }
    }

    /** Copies a picked file in, if it is Chocobo World. Returns what is wrong, or null. */
    static String install(InputStream in, File game) throws IOException {
        game.mkdirs();
        File tmp = new File(game, EXE + ".new");
        try (OutputStream o = new FileOutputStream(tmp)) {
            byte[] b = new byte[1 << 16];
            long total = 0;
            for (int n; (n = in.read(b)) > 0; ) {
                if ((total += n) > 8L << 20) { o.close(); tmp.delete(); return "that file is too big to be Chocobo_EN.exe"; }
                o.write(b, 0, n);
            }
        }
        String bad = check(tmp);
        if (bad != null) { tmp.delete(); return bad; }
        File old = exe(game);
        if (old != null) old.delete();
        if (!tmp.renameTo(new File(game, EXE))) throw new IOException("cannot write " + EXE);
        return null;
    }
}
