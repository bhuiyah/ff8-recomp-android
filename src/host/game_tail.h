/*
 * game_tail.h - where the top of the game's memory is on this device (the runtime's view).
 *
 * game_image.h has GAME_TAIL_DELTA as the usual place (0x6B11D000), and the generated code
 * includes it unchanged. Where that is taken (a Retroid Pocket Classic's Java large object space,
 * GitHub #27) the launcher picks another place for this device and lifts the game with it
 * (GameBuild.tailDelta, tools/tail_reloc.py); the library learns it from FF8_TAIL_DELTA as it
 * loads (ff8_tail.c). The runtime includes this after game_image.h: GAME_TAIL_LO/HI/DATA_HI
 * follow GAME_TAIL_DELTA.
 */
#ifndef GAME_TAIL_H
#define GAME_TAIL_H

#include <stdint.h>
#include "game_image.h"

#define GAME_TAIL_DELTA_USUAL 0x69180000u
#ifdef __cplusplus
extern "C" uint32_t ff8_tail_delta;   /* ff8_tail.c */
#else
extern uint32_t ff8_tail_delta;
#endif
#undef GAME_TAIL_DELTA
#define GAME_TAIL_DELTA ff8_tail_delta

#endif
