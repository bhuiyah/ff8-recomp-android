package com.ff8recomp;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The game's saves, game/save/user_0/slotC_saveNN.ff8 (Slot 1 / Slot 2, saves 01-30 in the
 * game's Continue menu): a short description of each, moving one to another place (swapping
 * when that place is in use) and deleting one. A deleted save is kept as the last copy in
 * {@code trash} (save-trash/slotC_saveNN.ff8) rather than lost outright.
 *
 * <p>Each file is a u32 length and the PS1 LZSS of the save block; the block's header (FFNx
 * ff8/save_data.h savemap_ff8_header) is at 0x184. The Steam edition's metadata.xml keeps an
 * MD5 of each file followed by the user id; the moved and deleted ones are signed again here,
 * the same way FFNx's metadata.cpp signs a save.
 */
final class SaveFiles {
    static final int SLOTS = 2, SAVES = 30;
    private static final int HEADER = 0x184;

    private SaveFiles() {}

    static File file(File saveDir, int slot, int n) {
        return new File(saveDir, String.format(Locale.ROOT, "slot%d_save%02d.ff8", slot, n));
    }

    static String label(int slot, int n) {
        return String.format(Locale.ROOT, "Slot %d, save %02d", slot, n);
    }

    /** "Disc 1  ·  Squall Lv 7  ·  0:16 played  ·  5000 gil", or null when the save does not exist. */
    static String describe(File saveDir, int slot, int n) {
        File f = file(saveDir, slot, n);
        if (!f.isFile()) return null;
        byte[] b;
        try {
            byte[] raw = Files.readAllBytes(f.toPath());
            if (raw.length < 8) return "Not a save (" + raw.length + " bytes)";
            int clen = u32(raw, 0);
            if (clen != raw.length - 4) return "Not a save (" + raw.length + " bytes)";
            b = lzss(raw, 4, raw.length, HEADER + 0x50);
        } catch (IOException e) {
            return "Cannot be read";
        }
        if ((b[HEADER - 2] & 0xFF) != 0xFF || (b[HEADER - 1] & 0xFF) != 0x08) return "Not a save";   // checksum, then 0x08FF
        int h = HEADER;
        long secs = u32(b, h + 0x0C) & 0xFFFFFFFFL;
        int level = b[h + 0x10] & 0xFF;
        int lead = -1;
        for (int k : new int[] { 1, 0, 2 }) {   // the save list's three faces; the leader is the middle one
            int p = b[h + 0x11 + k] & 0xFF;
            if (p <= 10) { lead = p; break; }
        }
        int disc = u32(b, h + 0x44);
        StringBuilder sb = new StringBuilder();
        if (disc >= 0 && disc <= 3) sb.append("Disc ").append(disc + 1);
        String who = lead == 0 ? text(b, h + 0x14, 12) : lead == 4 ? text(b, h + 0x20, 12) : lead > 0 ? NAMES[lead] : "";
        if (lead == 0 && who.isEmpty()) who = NAMES[0];
        if (lead == 4 && who.isEmpty()) who = NAMES[4];
        if (!who.isEmpty() || level > 0) {
            if (sb.length() > 0) sb.append("  ·  ");
            sb.append(who).append(level > 0 ? (who.isEmpty() ? "" : " ") + "Lv " + level : "");
        }
        if (sb.length() > 0) sb.append("  ·  ");
        sb.append(String.format(Locale.ROOT, "%d:%02d played", secs / 3600, (secs / 60) % 60));
        sb.append("  ·  ").append(u32(b, h + 0x08) & 0xFFFFFFFFL).append(" gil");
        return sb.toString();
    }

    private static final String[] NAMES = { "Squall", "Zell", "Irvine", "Quistis", "Rinoa", "Selphie",
            "Seifer", "Edea", "Laguna", "Kiros", "Ward" };

    // FF8's text (FFNx ff8/engine.cpp ff8_table), from 0x20; the first 0x60 cover the Latin names.
    private static final String TABLE = " 0123456789%/:!?…+-=*&「」()·.,~”“‘#$'_ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
            + "ÀÁÂÄÇÈÉÊËÌÍÎÏÑÒÓÔÖÙÚÛÜŒßàáâäçèéêëìíîïñòóôöùúûüœ";

    static String text(byte[] b, int at, int len) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < len && at + i < b.length; i++) {
            int c = b[at + i] & 0xFF;
            if (c == 0) break;
            if (c >= 0x20 && c - 0x20 < TABLE.length()) s.append(TABLE.charAt(c - 0x20));
        }
        return s.toString().trim();
    }

    /** Moves one save to another place; when that place is in use the two swap. */
    static void move(File saveDir, int fromSlot, int from, int toSlot, int to) throws IOException {
        if (fromSlot == toSlot && from == to) return;
        check(fromSlot, from); check(toSlot, to);
        File a = file(saveDir, fromSlot, from), b = file(saveDir, toSlot, to);
        if (!a.isFile()) throw new IOException(label(fromSlot, from) + " does not exist");
        if (b.exists()) {
            File tmp = new File(saveDir, "swap.tmp");
            tmp.delete();
            if (!b.renameTo(tmp)) throw new IOException("cannot move " + label(toSlot, to));
            if (!a.renameTo(b)) { tmp.renameTo(b); throw new IOException("cannot move " + label(fromSlot, from)); }
            if (!tmp.renameTo(a)) throw new IOException("cannot move " + label(toSlot, to) + " to " + label(fromSlot, from));
        } else if (!a.renameTo(b)) {
            throw new IOException("cannot move " + label(fromSlot, from));
        }
        long now = System.currentTimeMillis();
        a.setLastModified(now);
        b.setLastModified(now);
        sign(saveDir, new int[][] { { fromSlot, from }, { toSlot, to } });
    }

    /** Deletes a save, keeping it as trash/slotC_saveNN.ff8 (replacing an older deleted copy). */
    static void delete(File saveDir, int slot, int n, File trash) throws IOException {
        check(slot, n);
        File f = file(saveDir, slot, n);
        if (!f.isFile()) return;
        trash.mkdirs();
        File keep = new File(trash, f.getName());
        keep.delete();
        if (!f.renameTo(keep)) {
            Files.copy(f.toPath(), keep.toPath());
            if (!f.delete()) throw new IOException("cannot delete " + label(slot, n));
        }
        sign(saveDir, new int[][] { { slot, n } });
    }

    /** metadata.xml: each changed save's signature = MD5(file bytes + user id), "" + user id when missing. */
    static void sign(File saveDir, int[][] saves) {
        File meta = new File(saveDir, "metadata.xml");
        if (!meta.isFile()) return;
        try {
            String xml = new String(Files.readAllBytes(meta.toPath()), StandardCharsets.UTF_8);
            String dir = saveDir.getName();
            int us = dir.lastIndexOf('_');
            byte[] user = (us >= 0 ? dir.substring(us + 1) : "0").getBytes(StandardCharsets.UTF_8);
            String out = xml;
            for (int[] s : saves) {
                File f = file(saveDir, s[0], s[1]);
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
                if (f.isFile()) md.update(Files.readAllBytes(f.toPath()));
                md.update(user);
                StringBuilder hex = new StringBuilder();
                for (byte x : md.digest()) hex.append(String.format(Locale.ROOT, "%02x", x));
                Pattern p = Pattern.compile("(<savefile\\s+num=\"" + s[1] + "\"\\s+type=\"ff8\"\\s+slot=\"" + s[0]
                        + "\"\\s*>.*?<signature>)[0-9a-fA-F]*(</signature>)", Pattern.DOTALL);
                Matcher m = p.matcher(out);
                if (m.find()) out = out.substring(0, m.start()) + m.group(1) + hex + m.group(2) + out.substring(m.end());
            }
            if (!out.equals(xml)) {
                File tmp = new File(saveDir, "metadata.xml.tmp");
                Files.write(tmp.toPath(), out.getBytes(StandardCharsets.UTF_8));
                if (!tmp.renameTo(meta)) { Files.write(meta.toPath(), out.getBytes(StandardCharsets.UTF_8)); tmp.delete(); }
            }
        } catch (Exception e) {
            android.util.Log.w("FF8Saves", "metadata.xml not updated: " + e);
        }
    }

    private static void check(int slot, int n) throws IOException {
        if (slot < 1 || slot > SLOTS || n < 1 || n > SAVES) throw new IOException("no " + label(slot, n));
    }

    private static int u32(byte[] b, int at) {
        return (b[at] & 0xFF) | (b[at + 1] & 0xFF) << 8 | (b[at + 2] & 0xFF) << 16 | (b[at + 3] & 0xFF) << 24;
    }

    /** FF8's LZSS (the PS1 one: a 4 KB window starting at 0xFEE, flag bit 1 = a literal), up to outLen bytes. */
    static byte[] lzss(byte[] src, int i, int end, int outLen) {
        byte[] out = new byte[outLen];
        byte[] win = new byte[4096];
        int wp = 0xFEE, o = 0;
        while (i < end && o < outLen) {
            int flags = src[i++] & 0xFF;
            for (int b = 0; b < 8 && i < end && o < outLen; b++) {
                if ((flags & (1 << b)) != 0) {
                    byte c = src[i++];
                    out[o++] = c; win[wp] = c; wp = (wp + 1) & 0xFFF;
                } else {
                    if (i + 1 >= end) return out;
                    int lo = src[i] & 0xFF, hi = src[i + 1] & 0xFF;
                    i += 2;
                    int off = lo | ((hi & 0xF0) << 4), len = (hi & 0x0F) + 3;
                    for (int k = 0; k < len && o < outLen; k++) {
                        byte c = win[(off + k) & 0xFFF];
                        out[o++] = c; win[wp] = c; wp = (wp + 1) & 0xFFF;
                    }
                }
            }
        }
        return out;
    }
}
