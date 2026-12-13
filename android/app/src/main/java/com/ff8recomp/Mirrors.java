package com.ff8recomp;

/**
 * The PS1 RAM that src/ffnx_port/achievements.cpp (ff8_achievements_frame) fills from the running
 * game: {start, end} pairs of PS1 addresses. RetroAchievements' FF8 set reads PS1 RAM; an
 * achievement runs here only when every address it reads is inside one of these.
 */
final class Mirrors {
    static final long[][] LIST = {
        { 0x077378, 0x077378 + 0x13A0 },   // the savemap (the PC's savemap_ff8, the same layout)
        { 0x05F14E, 0x05F14E + 2 },        // the current field (maplist index, as the PC)
        { 0x082C08, 0x082C08 + 2 },        // the battle encounter (scene.out numbering, as the PC)
        { 0x0704A8, 0x0704A8 + 2 },        // the game's mode: 0 field, 3 battle, 8 Triple Triad
        { 0x000000, 0x000004 },            // zeros: the set compares against 0xH000000 as a constant
    };

    /** Values of the mirrored mode (0x0704A8) whose meaning is not known: an achievement that tests
     *  for one of them could unlock where it should not (its reset would never happen), so it does
     *  not run here. */
    static boolean testsUnknownMode(String mem) {
        return java.util.regex.Pattern.compile("0x[hH]?0*704a8!?=(?!0(?![0-9])|3(?![0-9])|8(?![0-9]))[0-9]",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(mem).find();
    }
}
