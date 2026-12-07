/*
 * game_image.h for Chocobo World (src/chocobo): the program the x86 interpreter runs is
 * Chocobo_EN.exe of FF8's 2013 release (GitHub #28), unwrapped by tools/unwrap_steamstub.py:
 *   image base 0x00400000, entry 0x00409105
 *   .text   0x00401000-0x0040F000
 *   .rdata  0x0040F000-0x0041A000
 *   .data   0x0041A000-0x0043D000
 *   .rsrc   0x0043D000-0x00548000
 * Only TEXT_LO/HI matter here (x86_interp.c's call-site hook bitmap, which is empty).
 */
#ifndef GAME_IMAGE_H
#define GAME_IMAGE_H

#define GAME_EXE_NAME   "Chocobo_EN.exe"
#define GAME_TEXT_LO    0x00401000u
#define GAME_TEXT_HI    0x0040F000u

#endif
