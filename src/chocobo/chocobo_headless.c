/*
 * chocobo_headless.c - Chocobo World with no display (bring-up and tests): each new screen
 * is printed as 32 lines of text, sounds and MIDI are logged, and the buttons follow a
 * script.
 *   chocobo_headless <game dir> <Chocobo_EN.exe> [seconds] [script]
 * script: "ms:buttons,ms:buttons,..." where buttons are letters u d l r a (or - for none),
 * e.g. "3000:a,3200:-,5000:r,5100:-".
 */
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "chocobo.h"

extern uint64_t ff7_interp_steps;   /* src/interp/x86_interp.c */
void ff7_interp_dump(void);
extern uint32_t g_cur_func;          /* the function running now (sampled: where the time goes) */
static uint32_t g_samples[64][2];
static int g_frames, g_sounds, g_notes;
static void on_frame(const uint8_t *lcd, void *u) {
    (void)u;
    g_frames++;
    if (g_frames > 400) return;
    printf("--- screen %d\n", g_frames);
    for (int y = 0; y < CHOCO_LCD; y++) {
        char line[CHOCO_LCD + 1];
        for (int x = 0; x < CHOCO_LCD; x++) line[x] = lcd[y * CHOCO_LCD + x] ? '#' : '.';
        line[CHOCO_LCD] = 0;
        puts(line);
    }
    fflush(stdout);
}
static void on_sound(int id, const uint8_t *wav, uint32_t size, void *u) {
    (void)u;
    g_sounds++;
    fprintf(stderr, "[headless] sound 0x%X: %u bytes, %.4s\n", id, size, (const char *)wav);
}
static void on_midi(uint8_t st, uint8_t a, uint8_t b, void *u) {
    (void)u;
    if ((st & 0xF0) == 0x90 && b) g_notes++;
    if (g_notes < 20 && (st & 0xF0) != 0x80) fprintf(stderr, "[headless] midi %02X %02X %02X\n", st, a, b);
}

static void summary(void) {
    for (int i = 0; i < 64 && g_samples[i][0]; i++) if (g_samples[i][1] > 5) fprintf(stderr, "[profile] 0x%08X %u\n", g_samples[i][0], g_samples[i][1]);
    fprintf(stderr, "[headless] ended: %d screens, %d sounds, %d notes, %llu instructions\n", g_frames, g_sounds, g_notes,
            (unsigned long long)ff7_interp_steps);
}

static const char *g_script;
static int g_seconds = 20;
static void *driver(void *arg) {
    (void)arg;
    struct timespec t0, t;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    const char *p = g_script;
    for (;;) {
        clock_gettime(CLOCK_MONOTONIC, &t);
        long ms = (t.tv_sec - t0.tv_sec) * 1000 + (t.tv_nsec - t0.tv_nsec) / 1000000;
        while (p && *p) {
            const char *entry = p;
            long at = strtol(p, (char **)&p, 10);
            if (at > ms) { p = entry; break; }
            uint32_t b = 0;
            if (*p == ':') p++;
            for (; *p && *p != ','; p++)
                b |= *p == 'u' ? CHOCO_UP : *p == 'd' ? CHOCO_DOWN : *p == 'l' ? CHOCO_LEFT : *p == 'r' ? CHOCO_RIGHT : *p == 'a' ? CHOCO_ACTION : 0;
            if (*p == ',') p++;
            choco_set_buttons(b);
            fprintf(stderr, "[headless] %ld ms: buttons 0x%X\n", ms, b);
        }
        if (getenv("CHOCO_PROFILE")) {
            uint32_t f = g_cur_func;
            for (int i = 0; i < 64; i++) if (g_samples[i][0] == f || !g_samples[i][0]) { g_samples[i][0] = f; g_samples[i][1]++; break; }
        }
        static int dumped;
        if (getenv("CHOCO_PROFILE") && ms > 4000 && dumped < 3) { dumped++; ff7_interp_dump(); }
        static long next_report = 2000;
        if (ms >= next_report) { next_report += 2000; summary(); }
        if (ms > g_seconds * 1000L) { fprintf(stderr, "[headless] %d s: quitting\n", g_seconds); choco_quit(); return NULL; }
        usleep(10000);
    }
}


int main(int argc, char **argv) {
    if (argc < 3) { fprintf(stderr, "usage: %s <game dir> <Chocobo_EN.exe> [seconds] [script]\n", argv[0]); return 64; }
    if (argc > 3) g_seconds = atoi(argv[3]);
    g_script = argc > 4 ? argv[4] : NULL;
    atexit(summary);   /* it leaves through its own ExitProcess */
    choco_frontend fe = { on_frame, on_sound, on_midi, NULL };
    int rc = choco_boot(argv[1], argv[2], &fe);
    if (rc) return rc;
    pthread_t th;
    pthread_create(&th, NULL, driver, NULL);
    rc = choco_run();
    fprintf(stderr, "[headless] exit %d: %d screens, %d sounds, %d notes, %llu instructions\n", rc, g_frames, g_sounds, g_notes,
            (unsigned long long)ff7_interp_steps);
    return rc;
}
