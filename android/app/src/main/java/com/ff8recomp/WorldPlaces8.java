package com.ff8recomp;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/**
 * The towns and other places on FF8's world map, for both world map views (DsView, CompanionView), as
 * FF7Recomp 2.0.66's WorldPlaces. Where each is entered comes from the player's own world map data
 * (src/ffnx_port/fieldmap_ff8.cpp ff8_world_places: wmsetXX.obj section 9, the places field scripts
 * leave to), the names from those fields' own place names, in the game's language.
 */
final class WorldPlaces8 {
    /** TOWN: named first; PLACE; HIDDEN: off the road (the chocobo forests). */
    static final int TOWN = 0, PLACE = 1, HIDDEN = 2;

    static final class Place {
        final String name, key; final int x, z, kind;     // WorldMap8's units: x east, z south; key: its fields' (bg, do, cwwood3)
        Place(String name, String key, int x, int z, int kind) { this.name = name; this.key = key; this.x = x; this.z = z; this.kind = kind; }
    }

    /** The fields of a place: their first two letters (bg... Balamb Garden), the chocobo forests each by name. */
    static String keyOf(String field) { return field == null || field.length() < 2 ? "" : field.startsWith("cw") ? field : field.substring(0, 2); }
    // The story's progress (field var 256, the snapshot's "sc"): the stretches of values set in a place's fields,
    // in story order (an offline scan of the field scripts' POPM_W 256; places only), and the value only that place's
    // fields set first (been). docs/NOTES.md 0.4.32.
    private static final int[][] STORY = { { 7, 19 }, { 20, 30 }, { 33, 38 }, { 45, 45 }, { 65, 135 }, { 140, 205 }, { 222, 233 }, { 235, 290 }, { 320, 348 }, { 350, 392 }, { 454, 455 }, { 456, 483 }, { 490, 750 }, { 760, 760 }, { 765, 765 }, { 774, 800 }, { 850, 892 }, { 893, 900 }, { 910, 1350 }, { 1450, 1450 }, { 1545, 1550 }, { 1650, 1650 }, { 2100, 2145 }, { 2500, 2500 }, { 2502, 2502 }, { 3150, 3150 }, { 3200, 3300 }, { 4000, 4000 } };
    private static final String[] STORY_AT = { "bg", "bd", "bg", "bc", "do", "bg", "gl", "ti", "gg", "gl", "gd", "gm", "bg", "bc", "bg", "tg", "bg", "gg", "bg", "se", "bg", "et", "es", "ec", "ef", "ea", "ef", "gl" };
    private static final String[] BEEN_KEY = { "do", "es", "se", "ti", "bd", "ef", "gl", "et", "ea", "gd", "tg", "gg", "bc", "bg", "gm" };
    private static final int[] BEEN_AT = { 65, 2100, 1450, 235, 20, 2502, 222, 1650, 3150, 454, 774, 320, 45, 7, 456 };

    /** Whether this game has been to p (FF7Recomp 2.0.67): the story past a value only its fields set, or entered while
     *  the app looked on in a save with at least that much play time (prefs "been8.<key>"). */
    static boolean been(Place p, int story, int time, android.content.SharedPreferences prefs) {
        for (int i = 0; i < BEEN_KEY.length; i++) if (BEEN_KEY[i].equals(p.key) && story >= BEEN_AT[i]) return true;
        int at = prefs == null ? -1 : prefs.getInt("been8." + p.key, -1);
        return at >= 0 && time >= at;
    }

    /** The party is in a field (its name) at play time `time`: remember the place, the earliest time it was seen. */
    static void entered(String field, int time, android.content.SharedPreferences prefs) {
        if (prefs == null || field == null) return;
        String k = keyOf(field);
        for (Place p : all()) if (p.key.equals(k)) {
            int at = prefs.getInt("been8." + k, -1);
            if (at < 0 || time < at) prefs.edit().putInt("been8." + k, time).apply();
            return;
        }
    }

    /** The place the story leads to next: the first stretch of story values past this one, as a place; -1 none. */
    static int next(Place[] ps, int story) {
        if (story <= 0) return -1;
        for (int i = 0; i < STORY.length; i++) {
            if (STORY[i][1] <= story) continue;
            for (int k = 0; k < ps.length; k++) if (ps[k].key.equals(STORY_AT[i])) return k;
            return -1;
        }
        return -1;
    }

    private static Place[] all;

    /** The places, by importance (towns first), or an empty list while the game reads them. */
    static synchronized Place[] all() {
        if (all != null) return all;
        String s;
        try { s = CompanionView.worldPlacesJson(); } catch (Throwable e) { s = ""; }
        if (s == null || s.isEmpty()) return new Place[0];
        List<Place> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(s);
            for (int k = TOWN; k <= HIDDEN; k++)
                for (int i = 0; i < a.length(); i++) {
                    JSONArray p = a.optJSONArray(i);
                    if (p != null && p.optInt(2) == k) out.add(new Place(p.optString(3), keyOf(p.optString(4)), p.optInt(0), p.optInt(1), k));
                }
        } catch (Exception ignored) { }
        all = out.toArray(new Place[0]);
        return all;
    }

    private WorldPlaces8() {}

    /** The places as this save should see them: no name where it hasn't been. */
    static Place[] seen(Place[] ps, int story, int time, android.content.SharedPreferences prefs) {
        Place[] out = new Place[ps.length];
        for (int i = 0; i < ps.length; i++)
            out[i] = been(ps[i], story, time, prefs) ? ps[i] : new Place("", ps[i].key, ps[i].x, ps[i].z, ps[i].kind);
        return out;
    }

    /** A mark's colour by kind, as FF7's: towns orange, places pale, off the road blue. */
    static int colour(int kind) { return kind == TOWN ? 0xFFFF8A3C : kind == PLACE ? 0xFFF0E6C8 : 0xFF9CD8FF; }

    /**
     * Where each name goes: {left, top} beside its mark (right, left, above, below, then the corners), null for no mark in
     * view, no name, or no room. sx, sy: the marks on the screen (NaN: not in view); w: the names' widths; h: their height;
     * r: a mark's radius; box: what may be drawn in; busy: what must stay free. (FF7Recomp's WorldPlaces.names.)
     */
    static float[][] names(Place[] ps, float[] sx, float[] sy, float[] w, float h, float r, float[] box, List<float[]> busy) {
        int n = ps.length;
        float[][] at = new float[n][];
        List<float[]> taken = new ArrayList<>(busy);
        for (int i = 0; i < n; i++) if (in(sx[i], sy[i], box)) taken.add(new float[] { sx[i] - r, sy[i] - r, sx[i] + r, sy[i] + r, i });
        for (int i = 0; i < n; i++) {
            if (!in(sx[i], sy[i], box) || ps[i].name.isEmpty()) continue;
            for (int k = 0; k < 12 && at[i] == null; k++) {
                float x, y;
                if (k < 2) { x = k == 0 ? sx[i] + r * 1.6f : sx[i] - r * 1.6f - w[i]; y = sy[i] - h / 2; }
                else if (k < 4) { x = sx[i] - w[i] / 2; y = k == 2 ? sy[i] - r * 1.4f - h : sy[i] + r * 1.4f; }
                else if (k < 8) { x = k < 6 ? sx[i] + r * 1.1f : sx[i] - r * 1.1f - w[i]; y = k % 2 == 0 ? sy[i] + r * 0.3f : sy[i] - r * 0.3f - h; }
                else { x = k < 10 ? sx[i] - r * 2 : sx[i] + r * 2 - w[i]; y = k % 2 == 0 ? sy[i] + r * 1.4f : sy[i] - r * 1.4f - h; }
                if (x < box[0] || y < box[1] || x + w[i] > box[2] || y + h > box[3]) continue;
                boolean free = true;
                for (float[] t : taken) if ((t.length < 5 || t[4] != i) && x < t[2] && x + w[i] > t[0] && y < t[3] && y + h > t[1]) { free = false; break; }
                if (!free) continue;
                at[i] = new float[] { x, y };
                taken.add(new float[] { x - r / 2, y, x + w[i] + r / 2, y + h });
            }
        }
        return at;
    }
    static boolean in(float x, float y, float[] b) { return !Float.isNaN(x) && x >= b[0] && y >= b[1] && x <= b[2] && y <= b[3]; }
}
