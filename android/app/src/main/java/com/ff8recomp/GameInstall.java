package com.ff8recomp;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The game's files in app storage (files/game): the 2013 Steam release's FF8_EN.exe, without its
 * SteamStub wrapper, as ff8_en.exe (SteamStub.java), and its Data folder, imported once from a
 * folder the player picks or downloaded from Steam; FFNx's run-time files from the APK;
 * FFNx.toml written from the launcher's settings.
 */
final class GameInstall {
    interface Progress { void update(String what); }

    final Context ctx;
    final File files, game;

    GameInstall(Context ctx) {
        this.ctx = ctx;
        files = Storage.root(ctx);   // internal storage or the SD card (Settings > Storage)
        game = new File(files, "game");
        finishSwitch();
    }

    // ---------------------------------------------------------------- both editions side by side
    /*
     * The 2013 release's data (Data/) and the Remastered's (main.zzz, other.zzz) share no name, so
     * both stay in the game folder. Only the program (ff8_en.exe) and the marker FFNx looks for
     * tell them apart: the edition not being played has its program parked as
     * ff8_en.<edition>.exe, and switching is a few renames. The saves (game/save) are one folder
     * for both; save states are one build's memory, so each edition has its own.
     */
    static final String ED_2013 = SteamFiles.EDITION_2013, ED_REMASTERED = SteamFiles.EDITION_REMASTERED;

    static String editionName(String ed) { return ED_REMASTERED.equals(ed) ? "Remastered" : "2013 release"; }
    static String other(String ed) { return ED_REMASTERED.equals(ed) ? ED_2013 : ED_REMASTERED; }

    /** The edition Play starts. */
    String edition() { return remastered() ? ED_REMASTERED : ED_2013; }

    private File program() { return new File(game, "ff8_en.exe"); }
    private File parked(String ed) { return new File(game, "ff8_en." + ed + ".exe"); }
    private File states(String ed) { return new File(files, "savestates-" + ed); }

    /** The edition's program, wherever it is now. */
    File program(String ed) { return ed.equals(edition()) ? program() : parked(ed); }

    /** This edition is on the device, whole. */
    boolean has(String ed) {
        return program(ed).isFile() && !steamDownloading(ed).exists() && missingFiles(ed).isEmpty();
    }

    /** Play this edition from now on (it is here, and the game is not running). */
    synchronized void activate(String ed) throws IOException {
        String cur = edition();
        if (ed.equals(cur)) return;
        if (!parked(ed).isFile()) throw new IOException("the " + editionName(ed) + " is not on this device");
        File st = new File(files, "savestates");
        if (st.isDirectory()) mustRename(st, states(cur));
        if (states(ed).isDirectory()) mustRename(states(ed), st);
        if (program().isFile()) mustRename(program(), parked(cur));
        mustRename(parked(ed), program());
        mark(ed);
    }

    private static final long PROGRAM_2013_SIZE = 22_124_216L, REMASTER_PROGRAM_SIZE = 37_355_520L;

    /** A switch stopped half way: the marker follows the program that is in place. */
    private void finishSwitch() {
        File p = program();
        try {
            if (!p.isFile()) {
                File back = parked(edition());
                if (!back.isFile() || !back.renameTo(p)) return;
            }
            if (p.length() == REMASTER_PROGRAM_SIZE && !remastered()) mark(ED_REMASTERED);
            else if (p.length() == PROGRAM_2013_SIZE && remastered()) mark(ED_2013);
        } catch (IOException e) {
            android.util.Log.w("FF8Install", "edition marker", e);
        }
    }

    private void mark(String ed) throws IOException {
        File m = new File(game, REMASTER_MARKER);
        if (ED_REMASTERED.equals(ed)) new FileOutputStream(m).close();
        else if (m.exists() && !m.delete()) throw new IOException("cannot remove " + m);
    }

    private static void mustRename(File from, File to) throws IOException {
        if (to.isDirectory()) GameBuild.deleteTree(to);
        else if (to.exists() && !to.delete()) throw new IOException("cannot replace " + to);
        if (!from.renameTo(to)) throw new IOException("cannot move " + from.getName());
    }

    /** Puts an edition's program (checked by the caller) in: the first edition on the device is
     *  the one Play starts; a second one lands beside it, and Game files switches. */
    private void installProgram(String ed, byte[] pe) throws IOException {
        File tmp = new File(game, "ff8_en.exe.new");
        try (OutputStream o = new FileOutputStream(tmp)) { o.write(pe); }
        if (program().isFile() && !ed.equals(edition())) { mustRename(tmp, parked(ed)); return; }
        mustRename(tmp, program());
        mark(ed);
    }

    /** Deletes the edition not being played: its data, program, build and save states. Saves stay. */
    void remove(String ed) throws IOException {
        if (ed.equals(edition())) throw new IOException("the " + editionName(ed) + " is the one Play starts");
        parked(ed).delete();
        if (ED_REMASTERED.equals(ed)) {
            for (String f : REMASTER_FILES) new File(game, f).delete();
            new File(game, "FFVIII_EN.exe.dat").delete();
        } else {
            GameBuild.deleteTree(new File(game, "Data"));
            new File(game, SteamFiles.WRAPPED_EXE).delete();
        }
        steamDownloading(ed).delete();
        GameBuild.deleteTree(states(ed));
        GameBuild.forget(ctx, ed);
    }

    boolean hasGame() {
        return program().isFile() && (remastered() ? new File(game, "main.zzz").isFile() : new File(game, "Data/lang-en").isDirectory())
                && !steamDownloading().exists() && !steamDownloading(edition()).exists();
    }

    /** The Remastered edition: FFNx runs the game with main.zzz / other.zzz when FFVIII.exe is
     *  beside them (an empty marker here; FFNx only looks for it). */
    boolean remastered() { return new File(game, REMASTER_MARKER).isFile(); }

    static final String REMASTER_MARKER = "FFVIII.exe";
    static final String[] REMASTER_FILES = { "main.zzz", "other.zzz" };

    /**
     * FF7Recomp 2.0.31 (#127 there): game files copied by hand (over USB) into the app's own folder,
     * Android/data/com.ff8recomp/files (on this device or its SD card), which Android's folder picker
     * will not open. Returns the folder to import from as a file:// URI, or null: for the 2013 release
     * the app folder (importGame searches it), for the Remastered the folder holding main.zzz.
     */
    String copiedIntoAppFolder() {
        if (hasGame() || downloadBegun()) return null;
        List<File> roots = new ArrayList<>();
        roots.add(files);
        File[] ext = ctx.getExternalFilesDirs(null);
        if (ext != null) for (File f : ext) if (f != null && !roots.contains(f)) roots.add(f);
        for (File r : roots) {
            File[] found = new File[3];   // FF8_EN.exe, a Data folder with lang-en, the Remastered's folder
            int[] budget = { 20000 };
            look(r, 0, found, budget);
            if (found[0] != null && found[1] != null) return Uri.fromFile(r).toString();
            if (found[2] != null) return Uri.fromFile(found[2]).toString();
        }
        return null;
    }

    private static void look(File dir, int depth, File[] found, int[] budget) {
        if (depth > 6 || (found[0] != null && found[1] != null) || found[2] != null) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (--budget[0] < 0) return;
            String lower = k.getName().toLowerCase(Locale.ROOT);
            if (!k.isDirectory()) {
                if (lower.equals("ff8_en.exe") && k.length() > 0) found[0] = k;
                else if (lower.equals("ffviii_en.exe.dat") && new File(dir, "main.zzz").isFile() && new File(dir, "other.zzz").isFile())
                    found[2] = dir;
                continue;
            }
            if (lower.equals("data")) {
                if (new File(k, "lang-en").isDirectory()) found[1] = k;
                continue;
            }
            if (SKIP.contains(lower) || lower.equals("savestates") || lower.equals("build") || lower.equals("saves")) continue;
            look(k, depth + 1, found, budget);
        }
    }

    /** Present while a download from Steam is unfinished (SteamFiles): the game is not complete. */
    File steamDownloading() { return new File(game, ".steam-download"); }
    /** The same for one edition: the other one stays playable meanwhile. */
    File steamDownloading(String ed) { return new File(game, ".steam-download-" + ed); }
    /** A download of the first edition(s) was begun and not finished. */
    boolean downloadBegun() {
        return steamDownloading().exists() || steamDownloading(ED_2013).exists() || steamDownloading(ED_REMASTERED).exists();
    }

    /** Files under data/ the game opens at start-up and cannot run without: one missing (a copy
     *  cut short, another release's layout) stopped it on a black screen (GitHub #18, #22). */
    static final String[] REQUIRED = {
        // FF8 (Steam 2013): the per-language archives and the sound banks
        "lang-en/battle.fs", "lang-en/field.fs", "lang-en/magic.fs", "lang-en/main.fs", "lang-en/menu.fs",
        "lang-en/world.fs", "Sound/audio.fmt", "Sound/audio.dat",
    };

    /** The REQUIRED files missing or empty in the imported data folder (names matched ignoring
     *  case, as the game does), or an empty list. */
    List<String> missingFiles() { return missingFiles(edition()); }

    List<String> missingFiles(String ed) {
        List<String> out = new ArrayList<>();
        if (ED_REMASTERED.equals(ed)) {
            for (String f : REMASTER_FILES) { File x = new File(game, f); if (!x.isFile() || x.length() == 0) out.add(f); }
            return out;
        }
        for (String rel : REQUIRED) {
            File f = new File(game, "Data");
            for (String part : rel.split("/")) {
                File next = new File(f, part);
                if (!next.exists()) {
                    String[] names = f.list();
                    if (names != null) for (String n : names) if (n.equalsIgnoreCase(part)) { next = new File(f, n); break; }
                }
                f = next;
            }
            if (!f.isFile() || f.length() == 0) out.add("Data/" + rel);
        }
        return out;
    }

    /** What to tell the player when files are missing, or null. */
    String missingMessage() {
        List<String> m = missingFiles();
        if (m.isEmpty()) return null;
        return "Some of the game's files are missing from the imported copy, so it can't start: "
                + String.join(", ", m) + ".\n\nThe copy may have been cut short, or the folder picked holds an incomplete "
                + "install. Check that the game is fully installed (in Steam or GameNative: verify the game files), then "
                + "import it again: Game files → Import again from another folder.";
    }

    // ---------------------------------------------------------------- import from a folder
    /** A document in the picked tree. */
    private static final class Doc { String id, name; boolean dir; long size = -1; }

    /** An import continued after a pause or a stop (JobService): files already copied whole
     *  (same size) are kept. A new import copies everything, so it also repairs damaged files. */
    boolean skipCopied;

    /** A folder inside the app's own storage (FF7Recomp 2.0.31), given as a file:// URI: Android's
     *  folder picker refuses Android/data, but the app reads its own folder directly. Doc ids are paths. */
    private static boolean local(Uri tree) { return "file".equals(tree.getScheme()); }

    /** A file of a local import already where it goes, or moved there (same storage): nothing to copy. */
    private static boolean placed(Uri tree, String id, File dst) throws IOException {
        if (!local(tree)) return false;
        File src = new File(id);
        if (src.getCanonicalPath().equals(dst.getCanonicalPath())) return true;
        return !dst.exists() && src.renameTo(dst);
    }

    private List<Doc> children(Uri tree, String parentId) {
        List<Doc> out = new ArrayList<>();
        if (local(tree)) {
            File[] kids = new File(parentId).listFiles();
            if (kids == null) return out;
            java.util.Arrays.sort(kids);
            for (File k : kids) {
                Doc d = new Doc();
                d.id = k.getPath();
                d.name = k.getName();
                d.dir = k.isDirectory();
                if (!d.dir) d.size = k.length();
                out.add(d);
            }
            return out;
        }
        Uri u = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        String[] cols = { DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                          DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE };
        try (Cursor c = ctx.getContentResolver().query(u, cols, null, null, null)) {
            while (c != null && c.moveToNext()) {
                Doc d = new Doc();
                d.id = c.getString(0);
                d.name = c.getString(1);
                d.dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2));
                if (!c.isNull(3)) d.size = c.getLong(3);
                out.add(d);
            }
        }
        return out;
    }

    private Doc child(Uri tree, String parentId, String name) {
        for (Doc d : children(tree, parentId)) if (d.name.equalsIgnoreCase(name)) return d;
        return null;
    }

    private Doc path(Uri tree, String rootId, String... names) {
        String id = rootId;
        Doc d = null;
        for (String n : names) {
            d = child(tree, id, n);
            if (d == null) return null;
            id = d.id;
        }
        return d;
    }

    /** Chocobo World (GitHub #28): Chocobo_EN.exe from beside FF8_EN.exe, when it is there. Optional:
     *  a folder without it imports as before. */
    private void chocoboWorld(Uri tree, String root, List<String> exeWhere) {
        for (String where : exeWhere) {
            int slash = where.lastIndexOf('/');
            String[] dirs = slash < 0 ? new String[0] : where.substring(0, slash).split("/");
            String[] names = java.util.Arrays.copyOf(dirs, dirs.length + 1);
            names[dirs.length] = ChocoboWorld.EXE;
            Doc d = path(tree, root, names);
            if (d == null) continue;
            File tmp = new File(game, ChocoboWorld.EXE + ".copy");
            try {
                copyDoc(tree, d.id, tmp);
                if (ChocoboWorld.check(tmp) == null) {
                    File old = ChocoboWorld.exe(game);
                    if (old != null) old.delete();
                    if (tmp.renameTo(new File(game, ChocoboWorld.EXE))) return;
                }
            } catch (IOException e) {
                android.util.Log.w("FF8Import", "Chocobo_EN.exe not copied: " + e);
            } finally {
                tmp.delete();
            }
        }
    }

    /** What to pick, said when the exe found is not the one the game is built from. */
    static final String WHICH_FOLDER = "FF8Recomp needs FINAL FANTASY VIII from Steam, English, unpatched: pick the "
            + "game's main folder in Steam's steamapps/common: \"FINAL FANTASY VIII\" (the 2013 release, with FF8_EN.exe "
            + "and Data) or \"FINAL FANTASY VIII Remastered\" (with FFVIII_EN.exe.dat, main.zzz and other.zzz)";

    /** The Remastered's folder holds this instead of FF8_EN.exe. */
    static final String FROM_REMASTERED = "this looks like FINAL FANTASY VIII - REMASTERED, but FFVIII_EN.exe.dat, main.zzz "
            + "or other.zzz is missing from it. Pick the game's main folder (\"FINAL FANTASY VIII Remastered\"), fully "
            + "installed";

    /**
     * The exe as Steam or the player's copy has it, checked and unwrapped into game/ff8_en.exe.
     * Returns null, or what is wrong (seen: where it came from, for the message).
     */
    private String installExe(File copied, String seen) throws IOException {
        byte[] d = readAll(new java.io.FileInputStream(copied));
        String sha = sha1(d);
        byte[] plain;
        if (GameBuild.WRAPPED_SHA1.equals(sha)) plain = SteamStub.unwrap(d);
        else if (GameBuild.EXE_SHA1.equals(sha)) plain = d;               // unwrapped already (tools/import_game.py)
        else return seen + " (SHA-1 " + sha.substring(0, 12) + "…) is not the FF8_EN.exe the game is built from. "
                + WHICH_FOLDER + " (If your copy is from Steam and unpatched, please report this number.)";
        if (!GameBuild.EXE_SHA1.equals(sha1(plain))) return "FF8_EN.exe did not unwrap as expected. Please report this";
        installProgram(ED_2013, plain);
        return null;
    }

    private static String sha1(byte[] d) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte b : java.security.MessageDigest.getInstance("SHA-1").digest(d)) s.append(String.format(Locale.ROOT, "%02x", b));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /**
     * Import from the folder the player picked: Steam's "FINAL FANTASY VIII" folder, or any folder
     * holding FF8_EN.exe and Data (with lang-en). The exe is checked before anything is copied.
     * Returns null on success, else what is wrong.
     */
    String importGame(Uri tree, Progress p) throws IOException {
        String root = local(tree) ? tree.getPath() : DocumentsContract.getTreeDocumentId(tree);
        List<Doc> exes = new ArrayList<>();
        List<String> exeWhere = new ArrayList<>();
        Doc atRoot = path(tree, root, "FF8_EN.exe");
        if (atRoot != null) { exes.add(atRoot); exeWhere.add("FF8_EN.exe"); }
        List<Doc> datas = new ArrayList<>();
        Doc dataRoot = path(tree, root, "Data");
        if (dataRoot != null && path(tree, dataRoot.id, "lang-en") != null) datas.add(dataRoot);
        p.update("Looking for the game files");
        scan(tree, root, "", 0, exes, exeWhere, datas);
        if (exes.isEmpty()) {
            if (path(tree, root, "FFVIII_EFIGS.dll") != null || path(tree, root, "FFVIII.exe") != null || path(tree, root, "main.zzz") != null)
                return importRemastered(tree, root, p);
            return "no FF8_EN.exe was found in this folder. " + WHICH_FOLDER;
        }
        if (datas.isEmpty()) return "the game's Data folder (with lang-en) was not found in this folder. " + WHICH_FOLDER;
        game.mkdirs();
        p.update("Checking FF8_EN.exe");
        File tmp = new File(game, "FF8_EN.exe.copy");
        String err = null;
        java.util.Set<String> tried = new java.util.HashSet<>();
        for (int i = 0; i < exes.size(); i++) {
            if (!tried.add(exes.get(i).id)) continue;
            copyDoc(tree, exes.get(i).id, tmp);
            err = installExe(tmp, exeWhere.get(i));
            if (err == null) break;
        }
        tmp.delete();
        if (err != null) return err;
        chocoboWorld(tree, root, exeWhere);
        // (the Remastered, when it is here too, stays: Game files switches between them)
        File dataOut = new File(game, "Data");
        if (placed(tree, datas.get(0).id, dataOut)) p.update("Moved the Data folder");   // same storage: no second copy
        else copyTree(tree, datas.get(0).id, dataOut, p, "Data");
        List<String> missing = missingFiles(ED_2013);
        if (!missing.isEmpty())
            return "the game's Data folder here is incomplete, these files are missing: " + String.join(", ", missing)
                    + ". Check that the game is fully installed (in Steam or GameNative: verify the game files), then import again";
        return null;
    }

    /**
     * FINAL FANTASY VIII - REMASTERED: its program (FFVIII_EN.exe.dat, rebuilt as ff8_en.exe,
     * RemasterExe) and its two archives. Returns null on success, else what is wrong.
     */
    private String importRemastered(Uri tree, String root, Progress p) throws IOException {
        Doc dat = path(tree, root, "FFVIII_EN.exe.dat");
        Doc[] zzz = { path(tree, root, REMASTER_FILES[0]), path(tree, root, REMASTER_FILES[1]) };
        if (dat == null || zzz[0] == null || zzz[1] == null) return FROM_REMASTERED;
        game.mkdirs();
        p.update("Checking FFVIII_EN.exe.dat");
        File tmp = new File(game, "FFVIII_EN.exe.dat");
        if (!placed(tree, dat.id, tmp)) copyDoc(tree, dat.id, tmp);
        byte[] pe = RemasterExe.decode(readAll(new java.io.FileInputStream(tmp)));
        if (!GameBuild.REMASTER_SHA1.equals(sha1(pe)))
            return "this FFVIII_EN.exe.dat (the Remastered's English program) is not the one the game is built from: SHA-1 "
                    + sha1(pe).substring(0, 12) + "\u2026 of its program. Please report this number";
        for (int i = 0; i < zzz.length; i++) {
            File f = new File(game, REMASTER_FILES[i]);
            JobService.checkPause();
            if (skipCopied && zzz[i].size > 0 && f.isFile() && f.length() == zzz[i].size) continue;
            if (placed(tree, zzz[i].id, f)) { p.update("Moved " + REMASTER_FILES[i]); continue; }
            p.update("Copying " + REMASTER_FILES[i] + " (" + (zzz[i].size >> 20) + " MB)");
            copyDoc(tree, zzz[i].id, f);
        }
        installProgram(ED_REMASTERED, pe);
        List<String> missing = missingFiles(ED_REMASTERED);
        if (!missing.isEmpty()) return "these files did not copy whole: " + String.join(", ", missing) + ". Import again";
        return null;
    }

    /**
     * Downloads the game from Steam (SteamFiles) into the game folder, as importGame would copy it.
     * Returns null on success, else what is wrong. exeChanged[0]: ff8_en.exe is new (build again).
     */
    String downloadFromSteam(SteamLink link, Progress p, java.util.concurrent.atomic.AtomicBoolean cancel, boolean[] exeChanged) throws Exception {
        return downloadFromSteam(link, p, cancel, exeChanged, null);
    }

    /** edition: SteamFiles.EDITION_* (the player's choice), or null for the one the account has. */
    String downloadFromSteam(SteamLink link, Progress p, java.util.concurrent.atomic.AtomicBoolean cancel, boolean[] exeChanged,
                             String edition) throws Exception {
        game.mkdirs();
        // this edition is incomplete until the download ends; the other one stays playable
        File mark = edition == null ? steamDownloading() : steamDownloading(edition);
        if (!mark.isFile()) new FileOutputStream(mark).close();
        SteamFiles sf = new SteamFiles(link);
        String err = sf.downloadGame(game, p::update, cancel, edition);
        if (err != null) return err;
        String ed = sf.lastWasRemaster ? ED_REMASTERED : ED_2013;
        File exe = program(ed);
        String before = exe.isFile() ? GameBuild.sha1(exe) : null;
        if (sf.lastWasRemaster) {
            byte[] pe = RemasterExe.decode(readAll(new java.io.FileInputStream(new File(game, "FFVIII_EN.exe.dat"))));
            if (!GameBuild.REMASTER_SHA1.equals(sha1(pe))) return "Steam's FFVIII_EN.exe.dat is not the one the game is built from. Please report this";
            installProgram(ED_REMASTERED, pe);
        } else {
            err = installExe(new File(game, SteamFiles.WRAPPED_EXE), "Steam's FF8_EN.exe");
            if (err != null) return err;
        }
        exeChanged[0] |= !GameBuild.sha1(program(ed)).equals(before);
        List<String> missing = missingFiles(ed);
        if (!missing.isEmpty()) return "these files did not come with the download: " + String.join(", ", missing) + ". Please report this";
        mark.delete();
        steamDownloading().delete();
        return null;
    }

    /** Folders the search skips: the game's own data (searched as a whole), and big unrelated ones. */
    private static final java.util.Set<String> SKIP = new java.util.HashSet<>(java.util.Arrays.asList(
            "data", "movies", "music", "sound", "shaders", "mods", "textures", "plugins", "licenses",
            "redist", "__support", "_commonredist", "lang-en", "lang-fr", "lang-de", "lang-es", "lang-it", "lang-jp"));

    /**
     * Search the picked folder, 5 levels deep, for FF8_EN.exe files and the game's Data folder (a
     * "Data" folder holding "lang-en"), appended after the known places.
     */
    private void scan(Uri tree, String id, String rel, int depth, List<Doc> exes, List<String> exeWhere, List<Doc> datas) {
        if (depth > 5) return;
        for (Doc d : children(tree, id)) {
            String lower = d.name.toLowerCase(Locale.ROOT);
            String here = rel.isEmpty() ? d.name : rel + "/" + d.name;
            if (!d.dir) {
                if (lower.equals("ff8_en.exe")) { exes.add(d); exeWhere.add(here); }
                continue;
            }
            if (lower.equals("data")) {
                for (Doc k : children(tree, d.id)) {
                    String kl = k.name.toLowerCase(Locale.ROOT);
                    if (k.dir && kl.equals("lang-en")) { if (!datas.contains(d)) datas.add(d); break; }
                }
                continue;
            }
            if (SKIP.contains(lower)) continue;
            scan(tree, d.id, here, depth + 1, exes, exeWhere, datas);
        }
    }

    private void copyTree(Uri tree, String id, File dst, Progress p, String rel) throws IOException {
        dst.mkdirs();
        for (Doc d : children(tree, id)) {
            String lower = d.name.toLowerCase(Locale.ROOT);
            // English only: each language of the 2013 release is its own exe (FF8_EN.exe is English)
            if (rel.equals("Data") && d.dir && lower.startsWith("lang-") && !lower.equals("lang-en")) continue;
            File out = new File(dst, d.name);
            if (d.dir) copyTree(tree, d.id, out, p, rel + "/" + d.name);
            else {
                JobService.checkPause();       // Pause (#53): what is copied stays
                // copied whole before a pause or a stop (copy() writes .part, then renames)
                if (skipCopied && d.size > 0 && out.isFile() && out.length() == d.size) continue;
                p.update("Copying " + rel + "/" + d.name);
                copyDoc(tree, d.id, out);
            }
        }
    }

    private void copyDoc(Uri tree, String id, File dst) throws IOException {
        if (local(tree)) {
            try (InputStream in = new java.io.FileInputStream(id)) { copy(in, dst); }
            return;
        }
        Uri u = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        try (InputStream in = ctx.getContentResolver().openInputStream(u)) {
            if (in == null) throw new IOException("cannot read " + id);
            copy(in, dst);
        }
    }

    /** Copy a picked file (a mod archive) into dir, keeping its display name. */
    File importFile(Uri uri, File dir) throws IOException {
        String name = "mod.iro";
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(uri, new String[] { android.provider.OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        }
        File out = new File(dir, new File(name).getName());
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("cannot read " + uri);
            copy(in, out);
        }
        return out;
    }

    /** Copy a picked folder (a mod folder) into dir. */
    File importFolder(Uri tree, File dir, Progress p) throws IOException {
        String root = DocumentsContract.getTreeDocumentId(tree);
        String name = "mod";
        try (Cursor c = ctx.getContentResolver().query(DocumentsContract.buildDocumentUriUsingTree(tree, root),
                new String[] { DocumentsContract.Document.COLUMN_DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
        }
        File out = new File(dir, name);
        copyTree(tree, root, out, p, name);
        return out;
    }

    private static void copy(InputStream in, File dst) throws IOException {
        File tmp = new File(dst.getPath() + ".part");
        dst.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (dst.exists() && !dst.delete()) throw new IOException("cannot replace " + dst);
        if (!tmp.renameTo(dst)) throw new IOException("cannot write " + dst);
    }

    // ------------------------------------------------------------ FFNx run-time files
    /** FFNx's shaders and data tables from the APK (assets/ffnx), once per app version. */
    void installRuntime() throws IOException {
        long version;
        try {
            version = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).lastUpdateTime;
        } catch (Exception e) {
            version = 0;
        }
        File marker = new File(game, ".ffnx-runtime");
        String want = Long.toString(version);
        if (marker.isFile() && want.equals(new String(readAll(new java.io.FileInputStream(marker)), StandardCharsets.UTF_8))) return;
        game.mkdirs();
        copyAssets(ctx.getAssets(), "ffnx", game);
        // 7th Heaven's variable aliases for mods' run-time conditions, next to the profile.
        File mods = new File(Storage.modsRoot(ctx), "mods");   // maybe its own folder (Mods folder)
        mods.mkdirs();
        try (InputStream in = ctx.getAssets().open("modsdata/7thHeaven.var")) { copy(in, new File(mods, "7thHeaven.var")); }
        try (OutputStream o = new FileOutputStream(marker)) { o.write(want.getBytes(StandardCharsets.UTF_8)); }
    }

    private static void copyAssets(AssetManager am, String path, File dst) throws IOException {
        String[] kids = am.list(path);
        if (kids == null || kids.length == 0) {                 // a file
            if (path.endsWith("FFNx.toml")) {                    // the template; the real one is written by writeFfnxToml
                try (InputStream in = am.open(path)) { copy(in, new File(dst.getParentFile(), "FFNx.template.toml")); }
                return;
            }
            try (InputStream in = am.open(path)) { copy(in, dst); }
            return;
        }
        dst.mkdirs();
        for (String k : kids) copyAssets(am, path + "/" + k, new File(dst, k));
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream i = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = i.read(buf)) > 0) b.write(buf, 0, n);
            return b.toByteArray();
        }
    }

    /**
     * FFNx.toml from FFNx's own defaults (the template in the APK) with the Android settings,
     * the launcher's choices, then each enabled mod's FFNxConfig (later mods first, so the
     * highest-priority mod's values win, as files do).
     */
    /** FFNx's Steam achievement code on (signed in to Steam: SteamLink.java). */
    boolean steamAchievements;
    boolean openGl;             // Settings > Display > Renderer: OpenGL ES instead of Vulkan
    boolean fillHeight;         // Settings > Display > "4:3, battles at full height" (#14)
    boolean crtFilter;          // Settings > Display > CRT filter (FFNx crt_filter, an FF7Recomp edit)
    int sharpen;                // Settings > Display > Sharpen (FF7Recomp 2.0.37): 0 off .. 10 (FFNx sharpen, an FF7Recomp edit)
    int crtStyle;               // its style (FF7Recomp #114): 0 classic, 1 curved TV, 2 sharp monitor, 3 soft TV (FFNx crt_style)
    boolean analogControls;     // Settings > Controller > Analog stick (FFNx's analogue controls and auto run)
    int resolutionScale;        // Settings > Display > Resolution: 1-4 times the original, 0 automatic
    /** Settings > Sound and Game options (FfnxOptions): changed FFNx.toml keys, over the mods' values. */
    java.util.Map<String, String> ffnxOptions = new java.util.HashMap<>();

    /** The game's languages: FFNx's game_language, the launcher's name, the data/lang-* folder.
     *  FF8's 2013 exes are one per language and FF8Recomp runs FF8_EN.exe: English. The
     *  Remastered's main.zzz has every language's data, and FFNx's Remastered mode runs the
     *  English program in any of them (ff8_language_paths); Japanese needs its own program. */
    static final String[][] LANGUAGES = {
        { "1", "English", "en" }, { "2", "Fran\u00e7ais", "fr" }, { "3", "Deutsch", "de" },
        { "4", "Espa\u00f1ol", "es" }, { "5", "Italiano", "it" },
    };

    /** FFNx game_language (1 English). */
    int gameLanguage = 1;

    /** The Data/lang-xx code of a game_language (en when unknown). */
    static String languageCode(int language) {
        for (String[] l : LANGUAGES) if (Integer.parseInt(l[0]) == language) return l[2];
        return "en";
    }

    /** Whether this edition can run in that language: the Remastered in all of LANGUAGES (its
     *  main.zzz has them), the 2013 release in English. */
    boolean hasLanguage(int language) {
        if (language == 1) return true;
        if (!remastered()) return false;
        for (String[] l : LANGUAGES) if (Integer.parseInt(l[0]) == language) return true;
        return false;
    }

    void writeFfnxToml(int fpsLimiter, boolean turbo, int aspectRatio, boolean showFps, List<ModLibrary.Mod> mods, int scaleCap) throws IOException {
        File template = new File(game, "FFNx.template.toml");
        String toml = new String(readAll(new java.io.FileInputStream(template)), StandardCharsets.UTF_8);
        toml = set(toml, "renderer_backend", openGl ? "1" : "5");   // 1: OpenGL ES on Android (an FF7Recomp edit), 5: Vulkan
        toml = set(toml, "fullscreen", "true");
        // 2x speed: FFNx's speedhack at 2x from the start (L3 then L2/R2 toggles it). With 60 or 120
        // FPS chosen the game keeps its 60 FPS timing, which at 2x is shown at 120 FPS.
        if (turbo && fpsLimiter > 3) fpsLimiter = 3;
        toml = set(toml, "ff7_fps_limiter", Integer.toString(fpsLimiter));
        // FF8 reads its own key (FFNx cfg.cpp): 0 original, 1 default, 2 30 FPS battles, 3 60 FPS;
        // FFNx clamps it at 3 (no 120 FPS for FF8)
        toml = set(toml, "ff8_fps_limiter", Integer.toString(Math.min(fpsLimiter, 3)));
        toml = set(toml, "speedhack_min", turbo ? "2.0" : "1.0");
        toml = set(toml, "show_fps", showFps ? "true" : "false");
        toml = set(toml, "crt_filter", crtFilter ? "true" : "false");
        toml = set(toml, "crt_style", Integer.toString(crtStyle));
        toml = set(toml, "sharpen", Integer.toString(sharpen));
        // FFNx's version and renderer lines: debug text drawn every frame, not worth the work
        toml = set(toml, "show_version", "false");
        toml = set(toml, "show_renderer_backend", "false");
        toml = set(toml, "enable_steam_achievements", steamAchievements ? "true" : "false");
        toml = set(toml, "trace_achievement", steamAchievements ? "true" : "false");
        // the re-release's English exe in French, German or Spanish (FFNx's multilanguage patches)
        toml = set(toml, "game_language", Integer.toString(hasLanguage(gameLanguage) ? gameLanguage : 1));
        // 1: the 4:3 picture stretched to the window (issue #9).
        // 16:9 (FFNx aspect_ratio 2) also uncrops: the Thor's screen is 16:9 top to bottom.
        toml = set(toml, "aspect_ratio", Integer.toString(aspectRatio));
        toml = set(toml, "enable_uncrop", aspectRatio > 1 ? "true" : "false");
        // 4:3 with battles and the world map at full height (GitHub #14; tools/ffnx_edit_ff8.py)
        toml = set(toml, "ff8_fill_height", fillHeight && aspectRatio == 0 ? "true" : "false");
        // FFNx's analogue controls: the left stick walks when tilted a little and runs when tilted
        // all the way; the right stick and L2/R2 move the camera in battles (GitHub #25). Off: as
        // the template or a mod sets them.
        if (analogControls) {
            toml = set(toml, "enable_analogue_controls", "true");
            toml = set(toml, "enable_auto_run", "true");
        }
        // Junction VIII's music folder (its FFNxConfigManager): music mods carry music/<name>.ogg, read as
        // data/music/<name>.ogg; FFNx's own default is data/music/dmusic/ogg (GitHub #17)
        toml = set(toml, "external_music_path", "\"data/music\"");
        for (int i = mods.size() - 1; i >= 0; i--) {
            ModLibrary.Mod m = mods.get(i);
            if (!m.enabled || m.error != null) continue;
            for (String[] kv : m.ffnx)
                if (m.optionsMatch(kv.length > 2 ? kv[2] : null)) toml = set(toml, kv[0], tomlValue(kv[1]));
        }
        for (java.util.Map.Entry<String, String> o : ffnxOptions.entrySet()) toml = set(toml, o.getKey(), o.getValue());
        // Settings > Display > Resolution: a chosen multiple of the original resolution, whatever
        // the mods or Performance would pick (0 = automatic, below)
        if (resolutionScale > 0) {
            toml = set(toml, "internal_resolution_scale", Integer.toString(resolutionScale));
        } else
        // Performance: the internal resolution at most scaleCap times 640x480 (mods ask for 4x,
        // which on a 1080p screen renders 2.4 times the pixels shown; 0 = as the mods set it)
        if (scaleCap > 0) {
            java.util.regex.Matcher sm = java.util.regex.Pattern.compile("(?m)^internal_resolution_scale\\s*=\\s*(\\d+)").matcher(toml);
            int cur = sm.find() ? Integer.parseInt(sm.group(1)) : 0;
            if (cur == 0 || cur > scaleCap) toml = set(toml, "internal_resolution_scale", Integer.toString(scaleCap));
        }
        // Testing: files/ffnx_debug.toml (key = value lines, e.g. trace_files = true) over all of the above
        File debug = new File(files, "ffnx_debug.toml");
        if (debug.isFile()) {
            for (String line : new String(readAll(new java.io.FileInputStream(debug)), StandardCharsets.UTF_8).split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0 && !line.trim().startsWith("#")) toml = set(toml, line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        File out = new File(game, "FFNx.toml");
        try (OutputStream o = new FileOutputStream(out)) { o.write(toml.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/companion.txt for src/ffnx_port/companion_render.cpp: the bottom screen's battle windows. */
    void writeCompanion(String battleWindows) throws IOException {
        String s = "battlewindows=" + battleWindows + "\n";
        try (OutputStream o = new FileOutputStream(new File(files, "companion.txt"))) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/boosters.txt for src/ffnx_port/boosters.cpp: the game boosters a game starts with. */
    void writeBoosters(int speed, boolean noEncounters, boolean battlePlus, boolean frameSkip, boolean saveAnywhere, int gil,
                       int exp, int ap, boolean autofire, int rumble, int draw, int speedSteps, boolean catchUp) throws IOException {
        String s = "speed=" + speed + "\nencounters=" + (noEncounters ? "off" : "on") + "\nbattle=" + (battlePlus ? "on" : "off")
                + "\nframeskip=" + (frameSkip ? "on" : "off") + "\n"
                + "saveanywhere=" + (saveAnywhere ? "on" : "off") + "\n"   // src/host/ff8_hext.cpp, at boot
                + "gil=" + gil + "\n"                                       // gil from battles times this
                + "exp=" + exp + "\n" + "ap=" + ap + "\n"               // EXP and AP too (src/ffnx_port/boosters.cpp)
                + "autofire=" + (autofire ? "on" : "off") + "\n"          // battles: confirm held repeats (#33)
                + "rumble=" + rumble + "\n"                               // 0 off, 1 light, 2 strong (rumble.cpp)
                + "draw=" + draw + "\n"                                   // FF8: Draw > Stock times this (#21)
                + "speedsteps=" + speedSteps + "\n"                       // FF8: the Speed button's steps (#18)
                + "catchup=" + (catchUp ? "on" : "off") + "\n";           // normal speed: skip frames to keep it (FF7Recomp #124)
        try (OutputStream o = new FileOutputStream(new File(files, "boosters.txt"))) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/modcache.txt for src/mods/mods.cpp: the mod cache's size limit in MB, 0 = none (#34). */
    void writeModCacheLimit(int mb) throws IOException {
        String s = "limit_mb=" + Math.max(0, mb) + "\n";
        try (OutputStream o = new FileOutputStream(new File(files, "modcache.txt"))) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    /** files/quickboot.txt for src/ffnx_port/quickboot.cpp: "newgame", "continue", or none. */
    void writeQuickboot(String mode) throws IOException {
        File f = new File(files, "quickboot.txt");
        if (mode == null || mode.isEmpty()) { if (f.exists() && !f.delete()) throw new IOException("cannot remove " + f); return; }
        try (OutputStream o = new FileOutputStream(f)) { o.write(mode.getBytes(StandardCharsets.UTF_8)); }
    }

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

    private static String tomlValue(String v) {
        String t = v.trim();
        if (NUMBER.matcher(t).matches() || t.equalsIgnoreCase("true") || t.equalsIgnoreCase("false")) return t.toLowerCase(Locale.ROOT);
        if (t.startsWith("[") || t.startsWith("\"")) return t;
        if (t.contains(",")) {                                   // a list from <key><item/>...</key>
            StringBuilder b = new StringBuilder("[");
            for (String s : t.split(",")) b.append(b.length() > 1 ? ", " : "").append(tomlValue(s));
            return b.append("]").toString();
        }
        return "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** Replace `key = ...` (uncommented, at line start) or append it. */
    private static String set(String toml, String key, String value) {
        Pattern p = Pattern.compile("(?m)^" + Pattern.quote(key) + "\\s*=.*$");
        Matcher m = p.matcher(toml);
        if (m.find()) return m.replaceFirst(Matcher.quoteReplacement(key + " = " + value));
        return toml + "\n" + key + " = " + value + "\n";
    }
}
