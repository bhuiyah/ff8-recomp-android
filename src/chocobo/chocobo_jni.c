/*
 * chocobo_jni.c - Chocobo World in the app (ChocoboActivity.java, its own process ":chocobo"):
 * the program runs on a thread of its own; the activity polls the screen each frame and sends
 * the buttons. Sound is all here, on one AAudio stream: the program's sound effects (16-bit
 * PCM WAVE resources at 11 or 22 kHz) and its MIDI music, played by a small synth (soft
 * square waves with an envelope, noise for the drum channel) -- the PocketStation's own sound
 * was a single beeper, so a simple voice suits it.
 */
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <stdio.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include "chocobo.h"

#define TAG "FF8Chocobo"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

/* ---- screen ------------------------------------------------------------------------------------ */
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t g_lcd[CHOCO_LCD * CHOCO_LCD];
static atomic_int g_frame_no, g_running, g_exit_code = -1;

static void on_frame(const uint8_t *lcd, void *u) {
    (void)u;
    pthread_mutex_lock(&g_lock);
    memcpy(g_lcd, lcd, sizeof g_lcd);
    pthread_mutex_unlock(&g_lock);
    atomic_fetch_add(&g_frame_no, 1);
}

/* ---- the mixer ---------------------------------------------------------------------------------- */
#define RATE 44100
#define NWAV 6
#define NVOICE 24
typedef struct { const int16_t *pcm; uint32_t n; double pos, step; float gain; } wav_voice;
typedef struct { int on, chan, note; float freq, phase, amp, env, vel; int releasing; uint32_t age; } synth_voice;
static wav_voice g_wav[NWAV];
static synth_voice g_voice[NVOICE];
static float g_chan_vol[16];
static uint32_t g_noise = 0x12345678u, g_age;
static pthread_mutex_t g_mix = PTHREAD_MUTEX_INITIALIZER;
static atomic_int g_muted;   /* paused */
static AAudioStream *g_stream;

static void on_sound(int id, const uint8_t *wav, uint32_t size, void *u) {
    (void)u; (void)id;
    /* RIFF: find "fmt " (rate at +4 of its data) and "data" */
    uint32_t rate = 22050, bits = 16, ch = 1;
    const uint8_t *data = NULL; uint32_t dlen = 0;
    for (uint32_t o = 12; o + 8 <= size; ) {
        uint32_t len = (uint32_t)wav[o + 4] | (uint32_t)wav[o + 5] << 8 | (uint32_t)wav[o + 6] << 16 | (uint32_t)wav[o + 7] << 24;
        if (!memcmp(wav + o, "fmt ", 4) && len >= 16) {
            ch = wav[o + 10] | wav[o + 11] << 8;
            rate = (uint32_t)wav[o + 12] | (uint32_t)wav[o + 13] << 8 | (uint32_t)wav[o + 14] << 16;
            bits = wav[o + 22] | wav[o + 23] << 8;
        } else if (!memcmp(wav + o, "data", 4)) { data = wav + o + 8; dlen = len; break; }
        o += 8 + len + (len & 1);
    }
    if (!data || bits != 16 || ch != 1 || !rate) return;
    pthread_mutex_lock(&g_mix);
    int slot = 0;
    for (int i = 0; i < NWAV; i++) if (!g_wav[i].pcm) { slot = i; break; } else if (g_wav[i].pos > g_wav[slot].pos) slot = i;
    g_wav[slot] = (wav_voice){ (const int16_t *)data, dlen / 2, 0, (double)rate / RATE, 0.9f };
    pthread_mutex_unlock(&g_mix);
}

static void on_midi(uint8_t st, uint8_t d1, uint8_t d2, void *u) {
    (void)u;
    pthread_mutex_lock(&g_mix);
    int chan = st & 0x0F, kind = st & 0xF0;
    if (st == 0) {                                            /* all off */
        for (int i = 0; i < NVOICE; i++) g_voice[i].releasing = 1;
    } else if (kind == 0x90 && d2) {
        int v = -1;
        for (int i = 0; i < NVOICE; i++) if (!g_voice[i].on) { v = i; break; }
        if (v < 0) { v = 0; for (int i = 1; i < NVOICE; i++) if (g_voice[i].age < g_voice[v].age) v = i; }
        g_voice[v] = (synth_voice){ 1, chan, d1, 440.0f * powf(2.0f, (d1 - 69) / 12.0f), 0, 0, 0, d2 / 127.0f, 0, ++g_age };
    } else if (kind == 0x80 || (kind == 0x90 && !d2)) {
        for (int i = 0; i < NVOICE; i++) if (g_voice[i].on && g_voice[i].chan == chan && g_voice[i].note == d1) g_voice[i].releasing = 1;
    } else if (kind == 0xB0) {
        if (d1 == 7) g_chan_vol[chan] = d2 / 127.0f;
        if (d1 == 123 || d1 == 120) for (int i = 0; i < NVOICE; i++) if (g_voice[i].chan == chan) g_voice[i].releasing = 1;
    }
    pthread_mutex_unlock(&g_mix);
}

static aaudio_data_callback_result_t mix(AAudioStream *s, void *u, void *audio, int32_t frames) {
    (void)s; (void)u;
    float *out = (float *)audio;
    memset(out, 0, sizeof(float) * (size_t)frames);
    if (atomic_load(&g_muted)) return AAUDIO_CALLBACK_RESULT_CONTINUE;
    pthread_mutex_lock(&g_mix);
    for (int i = 0; i < NWAV; i++) {
        wav_voice *w = &g_wav[i];
        if (!w->pcm) continue;
        for (int f = 0; f < frames; f++) {
            uint32_t k = (uint32_t)w->pos;
            if (k + 1 >= w->n) { w->pcm = NULL; break; }
            float a = w->pcm[k] / 32768.0f, b = w->pcm[k + 1] / 32768.0f, t = (float)(w->pos - k);
            out[f] += (a + (b - a) * t) * w->gain;
            w->pos += w->step;
        }
    }
    for (int i = 0; i < NVOICE; i++) {
        synth_voice *v = &g_voice[i];
        if (!v->on) continue;
        float vol = v->vel * g_chan_vol[v->chan] * 0.12f;
        int drum = v->chan == 9;
        for (int f = 0; f < frames; f++) {
            /* envelope: 5 ms attack, gentle decay to 60 %, 80 ms release */
            if (v->releasing) { v->env -= 1.0f / (0.08f * RATE); if (v->env <= 0) { v->on = 0; break; } }
            else if (v->env < 1.0f && !v->amp) { v->env += 1.0f / (0.005f * RATE); if (v->env >= 1.0f) { v->env = 1.0f; v->amp = 1; } }
            else if (v->env > 0.6f) v->env -= 0.4f / (0.4f * RATE);
            float sample;
            if (drum) {
                g_noise = g_noise * 1664525u + 1013904223u;
                sample = ((int32_t)g_noise >> 8) / 8388608.0f;
                v->env -= 1.0f / (0.12f * RATE);              /* drums die away by themselves */
                if (v->env <= 0) { v->on = 0; break; }
            } else {
                v->phase += v->freq / RATE;
                if (v->phase >= 1.0f) v->phase -= 1.0f;
                /* a square softened with a little triangle */
                float sq = v->phase < 0.5f ? 1.0f : -1.0f, tri = 4.0f * fabsf(v->phase - 0.5f) - 1.0f;
                sample = 0.6f * sq + 0.4f * tri;
            }
            out[f] += sample * v->env * vol;
        }
    }
    pthread_mutex_unlock(&g_mix);
    for (int f = 0; f < frames; f++) out[f] = out[f] > 1.0f ? 1.0f : out[f] < -1.0f ? -1.0f : out[f];
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void audio_start(void) {
    for (int c = 0; c < 16; c++) g_chan_vol[c] = 100 / 127.0f;
    AAudioStreamBuilder *b;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return;
    AAudioStreamBuilder_setSampleRate(b, RATE);
    AAudioStreamBuilder_setChannelCount(b, 1);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setDataCallback(b, mix, NULL);
    if (AAudioStreamBuilder_openStream(b, &g_stream) == AAUDIO_OK) AAudioStream_requestStart(g_stream);
    else g_stream = NULL;
    AAudioStreamBuilder_delete(b);
}

/* ---- the program's thread -------------------------------------------------------------------------- */
static char g_dir[1024], g_exe[1024];
static void *run(void *arg) {
    (void)arg;
    /* its log beside the game's (files/chocobo.log, in problem reports): <game>/../chocobo.log */
    {
        char log[1100];
        snprintf(log, sizeof log, "%s/../chocobo.log", g_dir);
        if (freopen(log, "w", stderr)) setvbuf(stderr, NULL, _IOLBF, 0);
    }
    choco_frontend fe = { on_frame, on_sound, on_midi, NULL };
    int rc = choco_boot(g_dir, g_exe, &fe);
    if (rc == 0) rc = choco_run();
    LOGI("Chocobo World ended: %d", rc);
    atomic_store(&g_exit_code, rc);
    atomic_store(&g_running, 0);
    return NULL;
}

JNIEXPORT jboolean JNICALL Java_com_ff8recomp_ChocoboActivity_nativeStart(JNIEnv *env, jclass c, jstring dir, jstring exe) {
    (void)c;
    if (atomic_load(&g_running)) return JNI_TRUE;
    const char *d = (*env)->GetStringUTFChars(env, dir, NULL), *e = (*env)->GetStringUTFChars(env, exe, NULL);
    strncpy(g_dir, d, sizeof g_dir - 1); strncpy(g_exe, e, sizeof g_exe - 1);
    (*env)->ReleaseStringUTFChars(env, dir, d); (*env)->ReleaseStringUTFChars(env, exe, e);
    audio_start();
    atomic_store(&g_running, 1);
    pthread_t t;
    pthread_attr_t a;
    pthread_attr_init(&a);
    pthread_attr_setstacksize(&a, 8 << 20);       /* the interpreter nests a C frame per guest callback */
    if (pthread_create(&t, &a, run, NULL) != 0) { atomic_store(&g_running, 0); return JNI_FALSE; }
    pthread_detach(t);
    return JNI_TRUE;
}

/* The screen into `out` (32 * 32 bytes, 1 = dark); returns the frame number (0: none yet). */
JNIEXPORT jint JNICALL Java_com_ff8recomp_ChocoboActivity_nativeFrame(JNIEnv *env, jclass c, jbyteArray out) {
    (void)c;
    pthread_mutex_lock(&g_lock);
    (*env)->SetByteArrayRegion(env, out, 0, CHOCO_LCD * CHOCO_LCD, (const jbyte *)g_lcd);
    pthread_mutex_unlock(&g_lock);
    return atomic_load(&g_frame_no);
}
JNIEXPORT void JNICALL Java_com_ff8recomp_ChocoboActivity_nativeButtons(JNIEnv *env, jclass c, jint b) { (void)env; (void)c; choco_set_buttons((uint32_t)b); }
JNIEXPORT void JNICALL Java_com_ff8recomp_ChocoboActivity_nativePause(JNIEnv *env, jclass c, jboolean p) {
    (void)env; (void)c;
    choco_pause(p);
    atomic_store(&g_muted, p ? 1 : 0);
}
JNIEXPORT void JNICALL Java_com_ff8recomp_ChocoboActivity_nativeQuit(JNIEnv *env, jclass c) { (void)env; (void)c; choco_quit(); }
/* -1 while it runs, else how it ended */
JNIEXPORT jint JNICALL Java_com_ff8recomp_ChocoboActivity_nativeExit(JNIEnv *env, jclass c) {
    (void)env; (void)c;
    return atomic_load(&g_running) ? -1 : atomic_load(&g_exit_code);
}
