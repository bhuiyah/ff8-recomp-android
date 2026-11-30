package com.ff8recomp;

/**
 * Missable warnings (as FF9Recomp 1.0): what can only be done while the story is in a stretch it never
 * comes back to. Keyed on the game's own story clock, field variable 256 (savemap field.game_moment,
 * "Main Story quest progress"), sent by companion_ff8.cpp as "sc". A stretch runs from the value the
 * game sets on reaching a place to the one it sets on leaving it (from <= sc < to); the values are the
 * game's own field-script writes to var 256 (read from field.fs, matched with brofar/ff8-memory's
 * storyId table), the things from missable lists (Jegged and others) checked against the scripts.
 *
 * Only the stretch the player is in is shown, named after the place they're in; no bosses are named
 * and no reasons given, so nothing ahead is spoiled. The lists are our own words.
 */
final class Missables {
    static final class Stretch {
        final int from, to;          // from <= sc < to
        final String place;          // "Before ..." is the list's heading itself
        final String[] things;
        String heading() { return place.startsWith("Before ") ? place + ":" : "Before you leave " + place + ":"; }
        Stretch(int from, int to, String place, String... things) { this.from = from; this.to = to; this.place = place; this.things = things; }
    }

    private static final String LATER = " (there's a much later second chance, but it's harder)";

    static final Stretch[] ALL = {
        new Stretch(110, 120, "Dollet's Communication Tower",
            "Draw the GF Siren from the boss at the top of the tower" + LATER + "."),
        new Stretch(205, 235, "the train to Timber",
            "Pet Pals Vol.1, a magazine on the train."),
        new Stretch(245, 290, "Timber",
            "Pet Pals Vol.2, a magazine in Timber.",
            "The Angelo card: Watts plays cards while you're with the Forest Owls (one later chance)."),
        new Stretch(382, 392, "Deling City",
            "Draw the GF Carbuncle from the boss you meet during the mission" + LATER + ".",
            "Weapons Monthly May, in the sewers."),
        new Stretch(420, 450, "the prison",
            "Combat King 001 and a Pet Nametag, inside the prison.",
            "The prison's draw points, and the card players inside it."),
        new Stretch(454, 482, "the desert and the base",
            "The draw points in the desert and inside the base."),
        new Stretch(600, 611, "the Garden's lower levels",
            "Draw the GF Leviathan from the boss here" + LATER + "."),
        new Stretch(640, 656, "Fisherman's Horizon",
            "Occult Fan III, on this first visit."),
        new Stretch(750, 760, "Before you finish in Balamb",   // 750 is set before the party lands there
            "Draw the GF Pandemona from the boss here" + LATER + "."),
        new Stretch(893, 900, "Galbadia Garden",
            "Draw the GF Cerberus from the boss in the Garden" + LATER + ".",
            "Draw the GF Alexander from the last boss here" + LATER + ".",
            "Galbadia Garden's draw points and card players."),
        new Stretch(1350, 1545, "the White SeeD Ship",
            "Give Zone the Girl Next Door magazine: he gives you the Shiva card.",
            "The Angelo card: last chance to win it from Watts.",
            "The Timber Maniacs issue aboard the ship, and the ship's card player."),
        new Stretch(2504, 2554, "the Lunar Base",
            "Card games on the base: Ellone has the Laguna card, Piet the Alexander card.",
            "The base's other card players."),
        new Stretch(3600, 3604, "the Esthar palace",
            "Occult Fan IV, in the palace.",
            "The card game in the palace."),
        new Stretch(3700, 3800, "Before the end of Disc 3",
            "The world closes on Disc 4: finish the side quests you want now.",
            "The GF Odin, at the Centra Ruins, has no later second chance.",
            "Finish the Card Club quest: only then do lost rare cards come back on Disc 4.",
            "The GFs found on the world map (Doomtrain, Bahamut, Eden) and the towns' magazines."),
        new Stretch(3802, 3856, "the Lunatic Pandora",
            "Combat King 005, and the draw points inside."),
    };

    /** The stretch the story is in, or null. */
    static Stretch at(int sc) {
        if (sc <= 0) return null;
        for (Stretch s : ALL) if (sc >= s.from && sc < s.to) return s;
        return null;
    }

    private Missables() { }
}
