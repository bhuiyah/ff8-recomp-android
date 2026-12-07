/*
 * chocobo.h - Chocobo World (FF8 2013's Chocobo_EN.exe, GitHub #28) run by FF8Recomp's x86
 * interpreter on pcrecomp's win32hle, with nothing lifted. The host (chocobo_host.c) answers
 * its Windows calls; a front end (chocobo_headless.c, or the app's JNI in chocobo_jni.c)
 * shows its screen, plays its sounds and feeds it the buttons.
 */
#ifndef CHOCOBO_H
#define CHOCOBO_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

/* The PocketStation's screen: 32 x 32, one byte per pixel (1 = a dark dot). */
#define CHOCO_LCD 32

/* The buttons (choco_set_buttons): the PocketStation's d-pad and its one button. */
#define CHOCO_UP     0x01u
#define CHOCO_DOWN   0x02u
#define CHOCO_LEFT   0x04u
#define CHOCO_RIGHT  0x08u
#define CHOCO_ACTION 0x10u

typedef struct {
    /* a new screen (called on the program's thread, after each paint that changed it) */
    void (*frame)(const uint8_t lcd[CHOCO_LCD * CHOCO_LCD], void *user);
    /* a sound effect: a whole RIFF WAVE file from the program's resources (id 0x73-0x78) */
    void (*sound)(int id, const uint8_t *wav, uint32_t size, void *user);
    /* the music: a short MIDI event (status, data1, data2), or all notes off (status 0) */
    void (*midi)(uint8_t status, uint8_t d1, uint8_t d2, void *user);
    void *user;
} choco_frontend;

/* Map the program and set its memory up. game_dir: FF8's folder (its save\chocorpg is the
 * file FF8 and Chocobo World share); exe: Chocobo_EN.exe as installed (SteamStub-wrapped or not).
 * 0 on success, else a reason code (printed). */
int  choco_boot(const char *game_dir, const char *exe, const choco_frontend *fe);
/* Run it until it quits (or choco_quit). Returns its exit code. */
int  choco_run(void);
/* From any thread. */
void choco_set_buttons(uint32_t buttons);
void choco_quit(void);
/* Pause / resume (the app going to the background): the program's clock stops too. */
void choco_pause(int paused);

#ifdef __cplusplus
}
#endif
#endif
