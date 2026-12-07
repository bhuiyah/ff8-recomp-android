/*
 * chocobo_host.c - runs Chocobo World (FF8 2013's Chocobo_EN.exe, GitHub #28) in FF8Recomp's
 * x86 interpreter (src/interp/x86_interp.c) on pcrecomp's win32hle, with nothing lifted: every
 * instruction is interpreted (the program is ~20,000 instructions of integer code that draws
 * a 32 x 32 screen, so this is plenty fast), and its Windows calls are answered here.
 *
 * What the program does (read from its code, docs/NOTES.md "Chocobo World"):
 *   - one window; WinMain's loop peeks for messages and otherwise calls its tick (0x4051EC);
 *   - each paint: CreateBitmap(32, 32, 1, 1, bits) and StretchBlt(..., NOTSRCCOPY) into the
 *     window, so a set bit is a dark dot;
 *   - input: a DirectInput keyboard, read with GetDeviceState: arrows and Ctrl (the action);
 *   - sound: PlaySoundA(MAKEINTRESOURCE(0x73..0x78), hInst, SND_RESOURCE | SND_ASYNC) and a
 *     MIDI stream (midiStreamOpen/Out with a callback function);
 *   - its save: "<its folder>\SAVE\CHOCORPG", the file FF8 reads as save\chocorpg.
 */
#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#include "recomp_types.h"
#include "win32hle.h"
#include "pe_loader.h"
#include "guest_alloc.h"
#include "host.h"
#include "x86_interp.h"
#include "chocobo.h"

/* ---- what the interpreter expects of the lifted runtime: nothing is lifted here ------------ */
uint32_t ff7_callsite_bits[((0x0040F000u - 0x00401000u) >> 5) + 1];
uint32_t ff7_callsite_cur;
void ff7_run_callsite(void) {}
int ff7_override_install(uint32_t va, uint32_t target) { (void)va; (void)target; return -1; }
int ff7_override_active(uint32_t va) { (void)va; return 0; }
/* MSVC's _alloca probe (_chkstk): it moves esp down by eax and returns through a return address
 * it moved, which the interpreter would take for the end of the program. Done natively: the
 * caller continues after its call with esp lowered (the probing itself is not needed). */
static void chkstk_native(void) {
    uint32_t ret = MEM32(g_esp);
    g_esp = g_esp + 4u - g_eax;
    g_eax = ret;
}
/* 0x40208D(value, out, base): writes value's digits by the divisors at 0x40F1D0 (100, 10, 1, 0),
 * each found by subtracting the divisor until it no longer fits, as base + digit (the low byte of
 * the count). Each frame it is given the date and the time packed into 24 bits (0x4073C1), which
 * is some 150,000 subtractions: nothing on a PC, most of the time when interpreted. The same
 * result with a division (cdecl: the caller pops; its own arg slot holds the remainder after). */
static void digits_native(void) {
    uint32_t v = MEM32(g_esp + 4), out = MEM32(g_esp + 8);
    uint8_t base = MEM8(g_esp + 12);
    uint32_t a = 0x0040F1D0u, q = 0, d = 0;
    for (; (d = MEM32(a)) != 0; a += 4) {
        q = v / d;
        v -= q * d;
        MEM8(out++) = (uint8_t)(base + (uint8_t)q);
    }
    MEM8(out) = 0;
    MEM32(g_esp + 4) = v;
    g_eax = a;
    g_edx = q;
    g_esp += 4;                                 /* ret */
}
const recomp_dispatch_entry_t recomp_dispatch_table[] = {     /* sorted by address */
    { 0x0040208Du, digits_native },
    { 0x0040DC40u, chkstk_native },
};
const uint32_t recomp_dispatch_count = sizeof recomp_dispatch_table / sizeof recomp_dispatch_table[0];

static void interp_entry(uint32_t va) { ff7_interp_run(va); }

/* ---- state ------------------------------------------------------------------------------- */
static choco_frontend g_fe;
static char g_game[1024];
static atomic_uint g_buttons, g_latched;   /* latched: pressed since it last looked */
static atomic_int g_quit, g_paused;
static uint32_t g_image_base = 0x00400000u;

#define W32(p) (*(uint32_t *)(uintptr_t)(p))

static uint32_t now_ms(void) {
    static struct timespec t0;
    static uint64_t paused_ms, pause_at;
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    if (!t0.tv_sec && !t0.tv_nsec) t0 = t;
    uint64_t ms = (uint64_t)(t.tv_sec - t0.tv_sec) * 1000u + (uint64_t)((t.tv_nsec - t0.tv_nsec) / 1000000);
    /* the program's clock stands still while paused */
    if (atomic_load(&g_paused)) { if (!pause_at) pause_at = ms; return (uint32_t)(pause_at - paused_ms); }
    if (pause_at) { paused_ms += ms - pause_at; pause_at = 0; }
    return (uint32_t)(ms - paused_ms);
}

static void *guest_zalloc(uint32_t n) { return guest_calloc(1, n); }
static uint32_t gva(const void *p) { return (uint32_t)(uintptr_t)p; }

/* ---- paths: "C:\FF8\SAVE\CHOCORPG" -> <game>/save/user_0/chocorpg.ff8 --------------------------- */
/* The program is told it lives in C:\FF8 (GetModuleFileNameA). A file in SAVE\ goes where FFNx
 * puts FF8's own (ff8/file.cpp: "SAVE\x\y" -> <userdata>/x_y.ff8, lower case; FF8Recomp's
 * userdata is <game>/save/user_0, common.cpp get_userdata_path): so save\chocorpg, the file FF8
 * and Chocobo World share, is the same file for both. Anything else maps to the game folder, each
 * part matched without regard to case, as on Windows. */
const char *hle_host_path(const char *guest, char *buf, unsigned n) {
    if (!guest) return NULL;
    const char *p = guest;
    if (isalpha((unsigned char)p[0]) && p[1] == ':') p += 2;
    while (*p == '\\' || *p == '/') p++;
    if (!strncasecmp(p, "FF8\\", 4) || !strncasecmp(p, "FF8/", 4)) p += 4;
    else if (!strcasecmp(p, "FF8")) p += 3;
    for (const char *s = p; *s; s++) {
        if (strncasecmp(s, "SAVE", 4) || (s[4] != '\\' && s[4] != '/') || !s[5]) continue;
        if (s != p && s[-1] != '\\' && s[-1] != '/') continue;
        char name[128];
        size_t k = 0;
        for (const char *q = s + 5; *q && k < sizeof name - 5; q++) name[k++] = *q == '\\' || *q == '/' ? '_' : (char)tolower((unsigned char)*q);
        name[k] = 0;
        snprintf(buf, n, "%s/save/user_0", g_game);
        mkdir(buf, 0775);
        snprintf(buf + strlen(buf), n - strlen(buf), "/%s.ff8", name);
        return buf;
    }
    snprintf(buf, n, "%s", g_game);
    size_t len = strlen(buf);
    while (*p) {
        while (*p == '\\' || *p == '/') p++;
        if (!*p) break;
        char part[256]; size_t k = 0;
        while (*p && *p != '\\' && *p != '/' && k < sizeof part - 1) part[k++] = *p++;
        part[k] = 0;
        if (!strcmp(part, ".")) continue;
        /* the folder's own spelling of this part, if it has one; a new one in lower case, as FF8
         * spells its own (save\chocorpg) -- custom storage folders are case-sensitive */
        char found[256];
        for (size_t i = 0; i <= k; i++) found[i] = (char)tolower((unsigned char)part[i]);
        const char *use = found;
        DIR *d = opendir(buf);
        struct dirent *e;
        if (d) {
            while ((e = readdir(d))) if (!strcasecmp(e->d_name, part)) { snprintf(found, sizeof found, "%s", e->d_name); break; }
            closedir(d);
        }
        snprintf(buf + len, n - len, "/%s", use);
        len = strlen(buf);
    }
    return buf;
}

/* ---- resources (.rsrc of the mapped image) ------------------------------------------------- */
static uint32_t rsrc_root(void) {
    uint32_t pe = g_image_base + W32(g_image_base + 0x3C);
    uint32_t rva = W32(pe + 24 + 96 + 2 * 8);     /* data directory 2: resources */
    return rva ? g_image_base + rva : 0;
}
/* The entry for `id` (or the name `name`, upper case) in a resource directory; 0 if none. */
static uint32_t rsrc_child(uint32_t root, uint32_t dir, const char *name, uint32_t id) {
    uint16_t named = *(uint16_t *)(uintptr_t)(dir + 12), ids = *(uint16_t *)(uintptr_t)(dir + 14);
    for (uint32_t i = 0; i < (uint32_t)named + ids; i++) {
        uint32_t e = dir + 16 + 8 * i, nm = W32(e), off = W32(e + 4);
        int match = 0;
        if (nm & 0x80000000u) {
            if (name) {
                uint32_t s = root + (nm & 0x7FFFFFFFu);
                uint16_t l = *(uint16_t *)(uintptr_t)s;
                if (l == strlen(name)) {
                    match = 1;
                    for (uint16_t k = 0; k < l; k++)
                        if (toupper(*(uint16_t *)(uintptr_t)(s + 2 + 2 * k)) != (unsigned char)name[k]) { match = 0; break; }
                }
            }
        } else if (!name && nm == id) match = 1;
        if (match) return (root + (off & 0x7FFFFFFFu)) | (off & 0x80000000u);   /* high bit: a subdirectory */
    }
    return 0;
}
/* A resource's bytes: type by name (or id when type_name is NULL), then the first language. */
static const uint8_t *rsrc_find(const char *type_name, uint32_t type_id, uint32_t id, uint32_t *size) {
    uint32_t root = rsrc_root();
    if (!root) return NULL;
    uint32_t t = rsrc_child(root, root, type_name, type_id);
    if (!(t & 0x80000000u)) return NULL;
    uint32_t r = rsrc_child(root, t & 0x7FFFFFFFu, NULL, id);
    if (!(r & 0x80000000u)) return NULL;
    uint32_t langs = r & 0x7FFFFFFFu;
    if (*(uint16_t *)(uintptr_t)(langs + 12) + *(uint16_t *)(uintptr_t)(langs + 14) == 0) return NULL;
    uint32_t leaf = root + (W32(langs + 16 + 4) & 0x7FFFFFFFu);
    if (size) *size = W32(leaf + 4);
    return (const uint8_t *)(uintptr_t)(g_image_base + W32(leaf));
}

/* ---- USER32 -------------------------------------------------------------------------------- */
#define WM_CREATE   0x0001u
#define WM_DESTROY  0x0002u
#define WM_SIZE     0x0005u
#define WM_ACTIVATE 0x0006u
#define WM_SETFOCUS 0x0007u
#define WM_PAINT    0x000Fu
#define WM_CLOSE    0x0010u
#define WM_QUIT     0x0012u

typedef struct { uint32_t hwnd, message, wParam, lParam; } msg_t;
#define QN 256
static msg_t g_q[QN];
static int g_qh, g_qt;
static pthread_mutex_t g_qlock = PTHREAD_MUTEX_INITIALIZER;
static void q_push(uint32_t hwnd, uint32_t m, uint32_t w, uint32_t l) {
    pthread_mutex_lock(&g_qlock);
    /* one WM_PAINT pending at a time, as Windows merges them */
    int dup = 0;
    if (m == WM_PAINT) for (int i = g_qh; i != g_qt; i = (i + 1) % QN) if (g_q[i].message == WM_PAINT && g_q[i].hwnd == hwnd) dup = 1;
    if (!dup) {
        g_q[g_qt] = (msg_t){ hwnd, m, w, l };
        g_qt = (g_qt + 1) % QN;
        if (g_qt == g_qh) g_qh = (g_qh + 1) % QN;
    }
    pthread_mutex_unlock(&g_qlock);
}
static int q_peek(msg_t *m, int remove) {
    pthread_mutex_lock(&g_qlock);
    int any = g_qh != g_qt;
    if (any) { *m = g_q[g_qh]; if (remove) g_qh = (g_qh + 1) % QN; }
    pthread_mutex_unlock(&g_qlock);
    return any;
}

static char g_cls_name[64];
static uint32_t g_cls_proc, g_hwnd, g_wndproc;
static int g_win_w = 256, g_win_h = 256;

static uint32_t call_wndproc(uint32_t hwnd, uint32_t m, uint32_t w, uint32_t l) {
    if (!g_wndproc) return 0;
    uint32_t args[4] = { hwnd, m, w, l };
    return hle_call_guest(g_wndproc, 4, args);
}

static void u_RegisterClassExA(void) {           /* WNDCLASSEXA: lpfnWndProc +8, lpszClassName +40 */
    uint32_t wc = A32(0);
    g_cls_proc = W32(wc + 8);
    const char *name = (const char *)(uintptr_t)W32(wc + 40);
    snprintf(g_cls_name, sizeof g_cls_name, "%s", name && (uintptr_t)name > 0xFFFF ? name : "");
    RET(0xC001u, 1);
}
static void u_CreateWindowExA(void) {            /* (ex, class, title, style, x, y, w, h, parent, menu, inst, param) */
    g_hwnd = 0x00010001u;
    g_wndproc = g_cls_proc;
    g_win_w = (int)A32(6); g_win_h = (int)A32(7);
    if (g_win_w <= 0 || g_win_w > 4096) g_win_w = 256;
    if (g_win_h <= 0 || g_win_h > 4096) g_win_h = 256;
    uint32_t cs = gva(guest_zalloc(48));            /* CREATESTRUCTA */
    W32(cs + 0) = A32(11); W32(cs + 4) = A32(10); W32(cs + 8) = A32(9); W32(cs + 12) = A32(8);
    W32(cs + 16) = (uint32_t)g_win_h; W32(cs + 20) = (uint32_t)g_win_w; W32(cs + 24) = A32(5); W32(cs + 28) = A32(4);
    W32(cs + 32) = A32(3); W32(cs + 36) = A32(2); W32(cs + 40) = A32(1); W32(cs + 44) = A32(0);
    uint32_t hwnd = g_hwnd;
    uint32_t sp = g_esp;                             /* the args: hle_call_guest keeps our frame */
    int32_t r = (int32_t)call_wndproc(hwnd, WM_CREATE, 0, cs);
    g_esp = sp;
    fprintf(stderr, "[choco] window \"%s\" %dx%d, WM_CREATE -> %d\n", g_cls_name, g_win_w, g_win_h, r);
    if (r == -1) RET(0, 12);
    RET(hwnd, 12);
}
static void u_DefWindowProcA(void) {             /* (hwnd, msg, w, l) */
    uint32_t m = A32(1);
    if (m == WM_CLOSE) { uint32_t sp = g_esp; call_wndproc(A32(0), WM_DESTROY, 0, 0); g_esp = sp; }
    RET(0, 4);
}
static void u_ShowWindow(void)   { q_push(A32(0), WM_ACTIVATE, 1, 0); q_push(A32(0), WM_SIZE, 0, (uint32_t)g_win_w | (uint32_t)g_win_h << 16); RET(1, 2); }
static void u_UpdateWindow(void) { q_push(A32(0), WM_PAINT, 0, 0); RET(1, 1); }
static void u_DestroyWindow(void){ uint32_t sp = g_esp; call_wndproc(A32(0), WM_DESTROY, 0, 0); g_esp = sp; RET(1, 1); }
static void u_PostMessageA(void) { q_push(A32(0), A32(1), A32(2), A32(3)); RET(1, 4); }
static void u_PostQuitMessage(void) { q_push(0, WM_QUIT, A32(0), 0); RETV(1); }
static void fill_msg(uint32_t lp, const msg_t *m) {
    W32(lp + 0) = m->hwnd; W32(lp + 4) = m->message; W32(lp + 8) = m->wParam; W32(lp + 12) = m->lParam;
    W32(lp + 16) = now_ms(); W32(lp + 20) = 0; W32(lp + 24) = 0;
}
static uint32_t g_idle_peeks;
static void u_PeekMessageA(void) {               /* (msg, hwnd, min, max, remove) */
    msg_t m;
    /* Asked to quit (choco_quit): it got WM_CLOSE, and closes itself (saving Boko, then
     * PostQuitMessage). A WM_QUIT of ours first would end its loop before that save; only if it
     * has not closed within 3 s does one follow. */
    static uint32_t quit_at;
    if (atomic_load(&g_quit)) {
        uint32_t t = now_ms() | 1u;
        if (!quit_at) quit_at = t;
        else if (t - quit_at > 3000u) { q_push(0, WM_QUIT, 0, 0); quit_at = t; }
    }
    while (atomic_load(&g_paused) && !atomic_load(&g_quit)) usleep(20000);
    if (!q_peek(&m, A32(4) & 1u)) {
        /* nothing waiting: the program runs its tick next; let the CPU breathe between ticks */
        if (++g_idle_peeks % 4 == 0) usleep(1000);
        RET(0, 5);
    }
    fill_msg(A32(0), &m);
    RET(1, 5);
}
static void u_GetMessageA(void) {                /* (msg, hwnd, min, max) */
    msg_t m;
    while (!q_peek(&m, 1)) {
        if (atomic_load(&g_quit)) { m = (msg_t){ 0, WM_QUIT, 0, 0 }; break; }
        usleep(2000);
    }
    fill_msg(A32(0), &m);
    RET(m.message == WM_QUIT ? 0u : 1u, 4);
}
static void u_TranslateMessage(void) { RET(0, 1); }
static void u_DispatchMessageA(void) {
    uint32_t lp = A32(0);
    uint32_t sp = g_esp;
    uint32_t r = call_wndproc(W32(lp), W32(lp + 4), W32(lp + 8), W32(lp + 12));
    g_esp = sp;
    RET(r, 1);
}
static void u_InvalidateRect(void) { q_push(A32(0), WM_PAINT, 0, 0); RET(1, 3); }
static void u_GetClientRect(void) {              /* (hwnd, rect) */
    uint32_t r = A32(1);
    if (r) { W32(r) = 0; W32(r + 4) = 0; W32(r + 8) = (uint32_t)g_win_w; W32(r + 12) = (uint32_t)g_win_h; }
    RET(1, 2);
}
static void u_GetWindowRect(void) {
    uint32_t r = A32(1);
    if (r) { W32(r) = 0; W32(r + 4) = 0; W32(r + 8) = (uint32_t)g_win_w; W32(r + 12) = (uint32_t)g_win_h; }
    RET(1, 2);
}
static void u_GetSystemMetrics(void) {
    switch (A32(0)) {
    case 0: RET(1920, 1);     /* SM_CXSCREEN */
    case 1: RET(1080, 1);     /* SM_CYSCREEN */
    default: RET(0, 1);       /* frames, captions, borders: none on the device */
    }
}
static void u_BeginPaint(void) {                 /* (hwnd, PAINTSTRUCT*) */
    uint32_t ps = A32(1);
    if (ps) { W32(ps) = 0x0DC00001u; W32(ps + 4) = 0; W32(ps + 8) = 0; W32(ps + 12) = 0; W32(ps + 16) = (uint32_t)g_win_w; W32(ps + 20) = (uint32_t)g_win_h; }
    RET(0x0DC00001u, 2);
}
static void u_EndPaint(void)    { RET(1, 2); }
static void u_LoadIconA(void)   { RET(0x1C010000u | (A32(1) & 0xFFFFu), 2); }
static void u_LoadCursorA(void) { RET(0x1C020000u | (A32(1) & 0xFFFFu), 2); }
static void u_SetFocus(void)    { RET(g_hwnd, 1); }
static void u_MessageBoxA(void) {
    const char *t = ASTR(1), *c = ASTR(2);
    fprintf(stderr, "[choco] MessageBox \"%s\": %s\n", c ? c : "", t ? t : "");
    uint32_t kind = A32(3) & 0xFu;
    RET(kind == 3 || kind == 4 ? 6u : 1u, 4);
}

static const win32hle_shim choco_user32[] = {
    { "RegisterClassExA", u_RegisterClassExA }, { "CreateWindowExA", u_CreateWindowExA },
    { "DefWindowProcA", u_DefWindowProcA }, { "ShowWindow", u_ShowWindow }, { "UpdateWindow", u_UpdateWindow },
    { "DestroyWindow", u_DestroyWindow }, { "PostMessageA", u_PostMessageA }, { "PostQuitMessage", u_PostQuitMessage },
    { "PeekMessageA", u_PeekMessageA }, { "GetMessageA", u_GetMessageA }, { "TranslateMessage", u_TranslateMessage },
    { "DispatchMessageA", u_DispatchMessageA }, { "InvalidateRect", u_InvalidateRect }, { "GetClientRect", u_GetClientRect },
    { "GetWindowRect", u_GetWindowRect }, { "GetSystemMetrics", u_GetSystemMetrics }, { "BeginPaint", u_BeginPaint },
    { "EndPaint", u_EndPaint }, { "LoadIconA", u_LoadIconA }, { "LoadCursorA", u_LoadCursorA }, { "SetFocus", u_SetFocus },
    { "MessageBoxA", u_MessageBoxA }, { NULL, NULL }
};

/* ---- GDI32: 1-bit bitmaps and StretchBlt into the 32 x 32 screen ------------------------------ */
#define MAXB 64
static struct { uint32_t h; int w, hgt, bpp; uint8_t *bits; } g_bmp[MAXB];
static struct { uint32_t h, bmp; } g_dc[16];
static uint32_t g_next_obj = 0x0B000001u;
static uint8_t g_lcd[CHOCO_LCD * CHOCO_LCD], g_lcd_shown[CHOCO_LCD * CHOCO_LCD];
static int g_lcd_any;

static void g_CreateBitmap(void) {               /* (w, h, planes, bpp, bits) */
    int w = (int)A32(0), h = (int)A32(1), bpp = (int)(A32(2) * A32(3));
    for (int i = 0; i < MAXB; i++) if (!g_bmp[i].h) {
        int stride = ((w * bpp + 15) / 16) * 2;  /* CreateBitmap rows are WORD aligned */
        g_bmp[i].h = g_next_obj++; g_bmp[i].w = w; g_bmp[i].hgt = h; g_bmp[i].bpp = bpp;
        g_bmp[i].bits = calloc(1, (size_t)stride * (size_t)(h > 0 ? h : 1));
        if (A32(4) && w > 0 && h > 0) memcpy(g_bmp[i].bits, APTR(4), (size_t)stride * (size_t)h);
        RET(g_bmp[i].h, 5);
    }
    RET(0, 5);
}
static void g_CreateCompatibleDC(void) {
    for (int i = 0; i < 16; i++) if (!g_dc[i].h) { g_dc[i].h = 0x0DC10000u + (uint32_t)i; g_dc[i].bmp = 0; RET(g_dc[i].h, 1); }
    RET(0, 1);
}
static void g_SelectObject(void) {               /* (dc, obj) */
    uint32_t dc = A32(0), obj = A32(1), prev = 0;
    for (int i = 0; i < 16; i++) if (g_dc[i].h == dc) { prev = g_dc[i].bmp; g_dc[i].bmp = obj; }
    RET(prev ? prev : 0x0B0F0001u, 2);
}
static void g_DeleteDC(void) {
    for (int i = 0; i < 16; i++) if (g_dc[i].h == A32(0)) g_dc[i].h = 0;
    RET(1, 1);
}
static void g_DeleteObject(void) {
    for (int i = 0; i < MAXB; i++) if (g_bmp[i].h && g_bmp[i].h == A32(0)) { free(g_bmp[i].bits); g_bmp[i].h = 0; g_bmp[i].bits = NULL; }
    RET(1, 1);
}
/* StretchBlt(dst, x, y, w, h, src, sx, sy, sw, sh, rop): the source DC's 1-bit bitmap is the
 * screen. With NOTSRCCOPY (0x330008) a set bit is dark; SRCCOPY the other way round. */
static void g_StretchBlt(void) {
    uint32_t src = A32(5), rop = A32(10);
    int sx = (int)A32(6), sy = (int)A32(7), sw = (int)A32(8), sh = (int)A32(9);
    uint32_t bmp = 0;
    for (int i = 0; i < 16; i++) if (g_dc[i].h == src) bmp = g_dc[i].bmp;
    for (int i = 0; i < MAXB; i++) if (bmp && g_bmp[i].h == bmp && g_bmp[i].bpp == 1) {
        int stride = ((g_bmp[i].w + 15) / 16) * 2;
        for (int y = 0; y < CHOCO_LCD; y++) for (int x = 0; x < CHOCO_LCD; x++) {
            int bx = sx + x * sw / CHOCO_LCD, by = sy + y * sh / CHOCO_LCD;
            int bit = 0;
            if (bx >= 0 && by >= 0 && bx < g_bmp[i].w && by < g_bmp[i].hgt)
                bit = g_bmp[i].bits[by * stride + bx / 8] >> (7 - bx % 8) & 1;
            g_lcd[y * CHOCO_LCD + x] = (uint8_t)(rop == 0x00330008u ? bit : !bit);
        }
        if (!g_lcd_any || memcmp(g_lcd, g_lcd_shown, sizeof g_lcd)) {
            memcpy(g_lcd_shown, g_lcd, sizeof g_lcd);
            g_lcd_any = 1;
            if (g_fe.frame) g_fe.frame(g_lcd, g_fe.user);
        }
        break;
    }
    RET(1, 11);
}
static const win32hle_shim choco_gdi32[] = {
    { "CreateBitmap", g_CreateBitmap }, { "CreateCompatibleDC", g_CreateCompatibleDC }, { "SelectObject", g_SelectObject },
    { "DeleteDC", g_DeleteDC }, { "DeleteObject", g_DeleteObject }, { "StretchBlt", g_StretchBlt }, { NULL, NULL }
};

/* ---- WINMM ----------------------------------------------------------------------------------- */
static void ms_deliver(void);
static void w_PlaySoundA(void) {                 /* (name or id, hmod, flags) */
    uint32_t name = A32(0), flags = A32(2);
    if (name && (flags & 0x40004u) == 0x40004u && name < 0x10000u) {          /* SND_RESOURCE */
        uint32_t size = 0;
        const uint8_t *wav = rsrc_find("WAVE", 0, name, &size);
        if (wav && g_fe.sound) g_fe.sound((int)name, wav, size, g_fe.user);
        else if (!wav) fprintf(stderr, "[choco] PlaySound: no WAVE resource %u\n", name);
    }
    RET(1, 3);
}
/* MIDI stream: midiStreamOpen(phms, puDev, cMidi, dwCallback, dwInstance, fdwOpen). The buffers
 * (MIDIHDR: lpData +0, dwBufferLength +4, dwBytesRecorded +8, dwUser +12, dwFlags +16) hold
 * MIDIEVENTs {delta ticks, stream id, event}; they play on a thread of ours at the stream's
 * tempo, and each finished buffer goes back through the callback (MOM_DONE 0x3C9), which is how
 * the program queues the next. */
static uint32_t g_ms_cb, g_ms_inst;
static pthread_t g_ms_thread;
static int g_ms_running;
static pthread_mutex_t g_ms_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_ms_cond = PTHREAD_COND_INITIALIZER;
#define MS_Q 64
static uint32_t g_ms_buf[MS_Q];
static int g_ms_h, g_ms_t, g_ms_stopped = 1, g_ms_gen;
static uint32_t g_ms_tempo = 500000, g_ms_div = 96;   /* microseconds per quarter, ticks per quarter */
static uint32_t g_done[MS_Q]; static int g_done_h, g_done_t;   /* finished buffers for the program's thread */

static void *ms_play(void *arg) {
    (void)arg;
    for (;;) {
        pthread_mutex_lock(&g_ms_lock);
        while ((g_ms_stopped || g_ms_h == g_ms_t) && !atomic_load(&g_quit)) pthread_cond_wait(&g_ms_cond, &g_ms_lock);
        if (atomic_load(&g_quit)) { pthread_mutex_unlock(&g_ms_lock); return NULL; }
        uint32_t hdr = g_ms_buf[g_ms_h];
        int gen = g_ms_gen;
        pthread_mutex_unlock(&g_ms_lock);
        uint32_t data = W32(hdr), len = W32(hdr + 8);
        for (uint32_t o = 0; o + 12 <= len; ) {
            uint32_t delta = W32(data + o), ev = W32(data + o + 8);
            if (delta) {
                uint64_t us = (uint64_t)delta * g_ms_tempo / (g_ms_div ? g_ms_div : 96);
                while (us > 0) {
                    uint64_t step = us > 20000 ? 20000 : us;
                    usleep((useconds_t)step); us -= step;
                    while (atomic_load(&g_paused) && !atomic_load(&g_quit)) usleep(20000);
                    if (gen != g_ms_gen || atomic_load(&g_quit)) break;
                }
            }
            if (gen != g_ms_gen || atomic_load(&g_quit)) break;
            uint8_t type = (uint8_t)(ev >> 24);
            if (type == 0x01) g_ms_tempo = ev & 0xFFFFFFu;                    /* MEVT_TEMPO */
            else if (type == 0x00 && g_fe.midi) g_fe.midi((uint8_t)ev, (uint8_t)(ev >> 8), (uint8_t)(ev >> 16), g_fe.user);
            o += 12;
            if (ev & 0x80000000u) o += ((ev & 0xFFFFFFu) + 3u) & ~3u;            /* MEVT_F_LONG: parameters follow */
        }
        pthread_mutex_lock(&g_ms_lock);
        if (gen == g_ms_gen && g_ms_h != g_ms_t) {
            g_ms_h = (g_ms_h + 1) % MS_Q;
            W32(hdr + 16) = (W32(hdr + 16) & ~0x2u) | 0x1u;                  /* MHDR_DONE, not INQUEUE */
            g_done[g_done_t] = hdr; g_done_t = (g_done_t + 1) % MS_Q;
        }
        pthread_mutex_unlock(&g_ms_lock);
    }
}
/* On the program's thread (its tick, via timeGetTime / PeekMessage): the MOM_DONE callbacks. */
static void ms_deliver(void) {
    static int inside;                           /* the callback may call timeGetTime itself */
    if (inside) return;
    inside = 1;
    for (;;) {
        pthread_mutex_lock(&g_ms_lock);
        if (g_done_h == g_done_t) { pthread_mutex_unlock(&g_ms_lock); inside = 0; return; }
        uint32_t hdr = g_done[g_done_h]; g_done_h = (g_done_h + 1) % MS_Q;
        pthread_mutex_unlock(&g_ms_lock);
        if (g_ms_cb) {
            uint32_t args[5] = { 0x0A1D0001u, 0x3C9u, g_ms_inst, hdr, 0 };
            uint32_t sp = g_esp;
            hle_call_guest(g_ms_cb, 5, args);
            g_esp = sp;
        }
    }
}
/* The program waits for the next millisecond by calling timeGetTime in a loop (over 100,000 times a
 * second): after a run of calls with no change, the thread sleeps a little. Its MIDI buffers come
 * back here too, as on Windows they would while it waits. */
static void w_timeGetTime(void) {
    static uint32_t last, same;
    uint32_t t = now_ms();
    if (t == last) { if (++same >= 4) { usleep(800); same = 0; } }
    else { last = t; same = 0; ms_deliver(); }
    RET(t, 0);
}
static void w_midiStreamOpen(void) {
    uint32_t ph = A32(0);
    g_ms_cb = A32(3); g_ms_inst = A32(4);
    if (ph) W32(ph) = 0x0A1D0001u;
    if (!g_ms_running) { g_ms_running = 1; pthread_create(&g_ms_thread, NULL, ms_play, NULL); }
    fprintf(stderr, "[choco] midiStreamOpen: callback 0x%08X, flags 0x%X\n", g_ms_cb, A32(5));
    RET(0, 6);
}
static void w_midiStreamClose(void) { RET(0, 1); }
static void w_midiStreamProperty(void) {         /* (hms, lppropdata, dwProperty) */
    uint32_t p = A32(1), prop = A32(2);
    if (p && (prop & 0x80000000u)) {             /* MIDIPROP_SET */
        if (prop & 1u) g_ms_div = W32(p + 4);    /* TIMEDIV: cbStruct, dwTimeDiv */
        if (prop & 2u) g_ms_tempo = W32(p + 4);  /* TEMPO */
    } else if (p) {
        if (prop & 1u) W32(p + 4) = g_ms_div;
        if (prop & 2u) W32(p + 4) = g_ms_tempo;
    }
    RET(0, 3);
}
static void w_midiOutPrepareHeader(void)   { uint32_t h = A32(1); if (h) W32(h + 16) |= 0x2u; RET(0, 3); }    /* MHDR_PREPARED */
static void w_midiOutUnprepareHeader(void) { uint32_t h = A32(1); if (h) W32(h + 16) &= ~0x2u; RET(0, 3); }
static void w_midiStreamOut(void) {              /* (hms, hdr, size) */
    uint32_t h = A32(1);
    pthread_mutex_lock(&g_ms_lock);
    W32(h + 16) = (W32(h + 16) & ~0x1u) | 0x4u;                                 /* MHDR_INQUEUE */
    g_ms_buf[g_ms_t] = h; g_ms_t = (g_ms_t + 1) % MS_Q;
    pthread_cond_broadcast(&g_ms_cond);
    pthread_mutex_unlock(&g_ms_lock);
    RET(0, 3);
}
static void w_midiStreamRestart(void) {
    pthread_mutex_lock(&g_ms_lock); g_ms_stopped = 0; pthread_cond_broadcast(&g_ms_cond); pthread_mutex_unlock(&g_ms_lock);
    RET(0, 1);
}
static void w_midiStreamStop(void) {
    pthread_mutex_lock(&g_ms_lock);
    g_ms_stopped = 1; g_ms_gen++;
    while (g_ms_h != g_ms_t) {                   /* every queued buffer comes back done */
        uint32_t hdr = g_ms_buf[g_ms_h]; g_ms_h = (g_ms_h + 1) % MS_Q;
        W32(hdr + 16) = (W32(hdr + 16) & ~0x4u) | 0x1u;
        g_done[g_done_t] = hdr; g_done_t = (g_done_t + 1) % MS_Q;
    }
    pthread_mutex_unlock(&g_ms_lock);
    if (g_fe.midi) g_fe.midi(0, 0, 0, g_fe.user);
    uint32_t sp = g_esp;
    ms_deliver();                                /* the buffers' MOM_DONE, which it waits for */
    g_esp = sp;
    RET(0, 1);
}
static const win32hle_shim choco_winmm[] = {
    { "timeGetTime", w_timeGetTime }, { "PlaySoundA", w_PlaySoundA }, { "midiStreamOpen", w_midiStreamOpen },
    { "midiStreamClose", w_midiStreamClose }, { "midiStreamProperty", w_midiStreamProperty },
    { "midiOutPrepareHeader", w_midiOutPrepareHeader }, { "midiOutUnprepareHeader", w_midiOutUnprepareHeader },
    { "midiStreamOut", w_midiStreamOut }, { "midiStreamRestart", w_midiStreamRestart }, { "midiStreamStop", w_midiStreamStop },
    { NULL, NULL }
};

/* ---- DINPUT: a keyboard whose keys are the buttons --------------------------------------------- */
static uint32_t g_di, g_did;                       /* the IDirectInputA and IDirectInputDeviceA objects */
static void di_ok1(void) { RET(0, 1); }            /* (this) */
static void di_ok2(void) { RET(0, 2); }
static void di_ok3(void) { RET(0, 3); }
static void di_ok4(void) { RET(0, 4); }
static void di_ok5(void) { RET(0, 5); }
static void di_addref(void)  { RET(1, 1); }
static void di_CreateDevice(void) {              /* (this, guid, &device, outer) */
    uint32_t pp = A32(2);
    if (pp) W32(pp) = g_did;
    RET(0, 4);
}
static void did_GetDeviceState(void) {           /* (this, size, data) */
    uint32_t n = A32(1);
    uint8_t *k = (uint8_t *)APTR(2);
    ms_deliver();                                /* the program's thread: MIDI buffers it can refill */
    if (k && n) {
        memset(k, 0, n);
        /* a press shorter than a frame still counts once */
        uint32_t b = atomic_load(&g_buttons) | atomic_exchange(&g_latched, 0);
        if (n >= 256) {
            if (b & CHOCO_UP)     k[0xC8] = 0x80;
            if (b & CHOCO_DOWN)   k[0xD0] = 0x80;
            if (b & CHOCO_LEFT)   k[0xCB] = 0x80;
            if (b & CHOCO_RIGHT)  k[0xCD] = 0x80;
            if (b & CHOCO_ACTION) k[0x1D] = 0x80;
        }
    }
    RET(0, 3);
}
/* vtable slots (IUnknown, then IDirectInputA / IDirectInputDeviceA) */
static uint32_t make_vtable(const char *const *names, int n) {
    uint32_t vt = gva(guest_zalloc((uint32_t)n * 4u));
    for (int i = 0; i < n; i++) W32(vt + 4u * (uint32_t)i) = hle_resolve(names[i]);
    uint32_t obj = gva(guest_zalloc(16));
    W32(obj) = vt;
    return obj;
}
static void di_DirectInputCreateA(void) {        /* (hinst, version, &di, outer) */
    if (!g_di) {
        static const char *const di[] = { "di.QI", "di.AddRef", "di.Release", "di.CreateDevice", "di.EnumDevices",
                                          "di.GetDeviceStatus", "di.RunControlPanel", "di.Initialize" };
        static const char *const dd[] = { "did.QI", "did.AddRef", "did.Release", "did.GetCapabilities", "did.EnumObjects",
                                          "did.GetProperty", "did.SetProperty", "did.Acquire", "did.Unacquire",
                                          "did.GetDeviceState", "did.GetDeviceData", "did.SetDataFormat",
                                          "did.SetEventNotification", "did.SetCooperativeLevel", "did.GetObjectInfo",
                                          "did.GetDeviceInfo", "did.RunControlPanel", "did.Initialize" };
        g_di = make_vtable(di, 8);
        g_did = make_vtable(dd, 18);
    }
    uint32_t pp = A32(2);
    if (pp) W32(pp) = g_di;
    RET(0, 4);
}
static const win32hle_shim choco_dinput[] = {
    { "DirectInputCreateA", di_DirectInputCreateA },
    { "di.QI", di_ok3 }, { "di.AddRef", di_addref }, { "di.Release", di_ok1 }, { "di.CreateDevice", di_CreateDevice },
    { "di.EnumDevices", di_ok5 }, { "di.GetDeviceStatus", di_ok2 }, { "di.RunControlPanel", di_ok3 }, { "di.Initialize", di_ok3 },
    { "did.QI", di_ok3 }, { "did.AddRef", di_addref }, { "did.Release", di_ok1 }, { "did.GetCapabilities", di_ok2 },
    { "did.EnumObjects", di_ok4 }, { "did.GetProperty", di_ok3 }, { "did.SetProperty", di_ok3 }, { "did.Acquire", di_ok1 },
    { "did.Unacquire", di_ok1 }, { "did.GetDeviceState", did_GetDeviceState }, { "did.GetDeviceData", di_ok5 },
    { "did.SetDataFormat", di_ok2 }, { "did.SetEventNotification", di_ok2 }, { "did.SetCooperativeLevel", di_ok3 },
    { "did.GetObjectInfo", di_ok4 }, { "did.GetDeviceInfo", di_ok2 }, { "did.RunControlPanel", di_ok3 }, { "did.Initialize", di_ok4 },
    { NULL, NULL }
};

/* ---- KERNEL32 beyond win32hle, and AF4DN.P (the 2013 release's file wrapper) ------------------ */
static void call_shim(const char *name) {        /* tail-call another shim with the same args */
    recomp_func_t f = recomp_lookup_import(hle_resolve(name));
    if (f) f(); else hle_fatal("chocobo: no %s", name);
}
static void k_dotemuCreateFileA(void)  { call_shim("CreateFileA"); }
static void k_dotemuCreateMutexA(void) { RET(0x0A7E0001u, 3); }
static void k_CreateMutexA(void)       { RET(0x0A7E0001u, 3); }
static void k_ReleaseMutex(void)       { RET(1, 1); }
static void k_GetModuleFileNameA(void) {         /* (hModule, buf, size) */
    char *buf = ASTR(1); uint32_t size = A32(2);
    const char *path = "C:\\FF8\\Chocobo_EN.exe";
    if (buf && size) { strncpy(buf, path, size - 1); buf[size - 1] = 0; }
    RET(buf ? (uint32_t)strlen(buf) : 0u, 3);
}
static void k_GetCurrentDirectoryA(void) {
    uint32_t size = A32(0); char *buf = ASTR(1);
    if (buf && size) { strncpy(buf, "C:\\FF8", size - 1); buf[size - 1] = 0; }
    RET(buf ? (uint32_t)strlen(buf) : 0u, 2);
}
static void k_GetFullPathNameA(void) {           /* (name, size, buf, &filepart) */
    const char *n = ASTR(0); uint32_t size = A32(1); char *buf = ASTR(2); uint32_t fp = A32(3);
    char tmp[512];
    if (n && (n[1] == ':' || n[0] == '\\')) snprintf(tmp, sizeof tmp, "%s", n);
    else snprintf(tmp, sizeof tmp, "C:\\FF8\\%s", n ? n : "");
    uint32_t len = (uint32_t)strlen(tmp);
    if (!buf || size <= len) RET(len + 1, 4);
    memcpy(buf, tmp, len + 1);
    if (fp) { char *s = strrchr(buf, '\\'); W32(fp) = s ? gva(s + 1) : gva(buf); }
    RET(len, 4);
}
static void k_CreateDirectoryA(void) {
    char hp[1024];
    const char *h = hle_host_path(ASTR(0), hp, sizeof hp);
    int ok = h && (mkdir(h, 0775) == 0 || errno == EEXIST);
    RET(ok ? 1u : 0u, 2);
}
static void fill_systime(uint32_t st, int local) {
    time_t t = time(NULL);
    struct tm tm;
    if (local) localtime_r(&t, &tm); else gmtime_r(&t, &tm);
    uint16_t *s = (uint16_t *)(uintptr_t)st;
    s[0] = (uint16_t)(tm.tm_year + 1900); s[1] = (uint16_t)(tm.tm_mon + 1); s[2] = (uint16_t)tm.tm_wday;
    s[3] = (uint16_t)tm.tm_mday; s[4] = (uint16_t)tm.tm_hour; s[5] = (uint16_t)tm.tm_min; s[6] = (uint16_t)tm.tm_sec; s[7] = 0;
}
static void k_GetLocalTime(void)  { if (A32(0)) fill_systime(A32(0), 1); RETV(1); }
static void k_GetSystemTime(void) { if (A32(0)) fill_systime(A32(0), 0); RETV(1); }
static void k_SetEnvironmentVariableA(void) { RET(1, 2); }
static void k_TerminateProcess(void) { atomic_store(&g_quit, 1); q_push(0, WM_QUIT, 0, 0); RET(1, 2); }
static void k_HeapCreate(void)  { RET(0x00480000u, 3); }
static void k_HeapDestroy(void) { RET(1, 1); }
/* CompareString / LCMapString: the C runtime's locale paths. Plain byte compare / copy. */
static void k_CompareStringA(void) {             /* (lcid, flags, s1, n1, s2, n2) -> 1 < 2 = 3 > */
    const char *a = ASTR(2), *b = ASTR(4); int na = (int)A32(3), nb = (int)A32(5);
    if (na < 0) na = (int)strlen(a); if (nb < 0) nb = (int)strlen(b);
    int c = memcmp(a, b, (size_t)(na < nb ? na : nb));
    if (!c) c = na - nb;
    RET(c < 0 ? 1u : c > 0 ? 3u : 2u, 6);
}
static void k_CompareStringW(void) {
    const uint16_t *a = (const uint16_t *)APTR(2), *b = (const uint16_t *)APTR(4); int na = (int)A32(3), nb = (int)A32(5);
    if (na < 0) { na = 0; while (a[na]) na++; } if (nb < 0) { nb = 0; while (b[nb]) nb++; }
    int c = 0;
    for (int i = 0; i < na && i < nb && !c; i++) c = (int)a[i] - (int)b[i];
    if (!c) c = na - nb;
    RET(c < 0 ? 1u : c > 0 ? 3u : 2u, 6);
}
static void k_LCMapStringA(void) {               /* (lcid, flags, src, n, dst, dn) */
    const char *s = ASTR(2); int n = (int)A32(3); char *d = ASTR(4); int dn = (int)A32(5);
    if (n < 0) n = (int)strlen(s) + 1;
    if (!dn) RET((uint32_t)n, 6);
    if (dn < n) RET(0, 6);
    for (int i = 0; i < n; i++) d[i] = (A32(1) & 0x200u) ? (char)toupper((unsigned char)s[i]) : (A32(1) & 0x100u) ? (char)tolower((unsigned char)s[i]) : s[i];
    RET((uint32_t)n, 6);
}
static void k_LCMapStringW(void) {
    const uint16_t *s = (const uint16_t *)APTR(2); int n = (int)A32(3); uint16_t *d = (uint16_t *)APTR(4); int dn = (int)A32(5);
    if (n < 0) { n = 0; while (s[n]) n++; n++; }
    if (!dn) RET((uint32_t)n, 6);
    if (dn < n) RET(0, 6);
    for (int i = 0; i < n; i++) d[i] = s[i] < 128 ? (uint16_t)((A32(1) & 0x200u) ? toupper(s[i]) : (A32(1) & 0x100u) ? tolower(s[i]) : s[i]) : s[i];
    RET((uint32_t)n, 6);
}
/* Strings the program keeps pointers to: in guest memory (win32hle's own are host statics, out of
 * the program's 32-bit reach). */
static uint32_t g_cmdline, g_env, g_envw;
static void k_GetCommandLineA(void) {
    if (!g_cmdline) { char *c = guest_zalloc(64); strcpy(c, "\"C:\\FF8\\Chocobo_EN.exe\""); g_cmdline = gva(c); }
    RET(g_cmdline, 0);
}
static void k_GetEnvironmentStrings(void)  { if (!g_env) g_env = gva(guest_zalloc(16)); RET(g_env, 0); }
static void k_GetEnvironmentStringsW(void) { if (!g_envw) g_envw = gva(guest_zalloc(16)); RET(g_envw, 0); }
static void k_FreeEnvironmentStrings(void) { RET(1, 1); }

static const win32hle_shim choco_kernel32[] = {
    { "GetCommandLineA", k_GetCommandLineA }, { "GetEnvironmentStrings", k_GetEnvironmentStrings },
    { "GetEnvironmentStringsA", k_GetEnvironmentStrings }, { "GetEnvironmentStringsW", k_GetEnvironmentStringsW },
    { "FreeEnvironmentStringsA", k_FreeEnvironmentStrings }, { "FreeEnvironmentStringsW", k_FreeEnvironmentStrings },
    { "dotemuCreateFileA", k_dotemuCreateFileA }, { "dotemuCreateMutexA", k_dotemuCreateMutexA },
    { "CreateMutexA", k_CreateMutexA }, { "ReleaseMutex", k_ReleaseMutex }, { "GetModuleFileNameA", k_GetModuleFileNameA },
    { "GetCurrentDirectoryA", k_GetCurrentDirectoryA }, { "GetFullPathNameA", k_GetFullPathNameA },
    { "CreateDirectoryA", k_CreateDirectoryA }, { "GetLocalTime", k_GetLocalTime }, { "GetSystemTime", k_GetSystemTime },
    { "SetEnvironmentVariableA", k_SetEnvironmentVariableA }, { "TerminateProcess", k_TerminateProcess },
    { "HeapCreate", k_HeapCreate }, { "HeapDestroy", k_HeapDestroy }, { "CompareStringA", k_CompareStringA },
    { "CompareStringW", k_CompareStringW }, { "LCMapStringA", k_LCMapStringA }, { "LCMapStringW", k_LCMapStringW },
    { NULL, NULL }
};

/* ---- boot and run -------------------------------------------------------------------------------- */
static uint32_t g_entry;

/* SteamStub 3.x (the 2013 release wraps its exes): the original entry point, from the header
 * just before the wrapper's entry (XOR-chained dwords, tools/unwrap_steamstub.py). The code of
 * Chocobo_EN.exe is not encrypted (flag 0x04), so nothing else changes. 0 if it is not wrapped. */
static uint32_t steamstub_entry(uint32_t entry_va) {
    for (uint32_t hsize = 0xD0; hsize <= 0xF0; hsize += 0x20) {
        uint32_t h = entry_va - hsize, key = W32(h), d[0x40];
        for (uint32_t i = 1; i < hsize / 4 && i < 0x40; i++) { uint32_t v = W32(h + 4 * i); d[i] = v ^ key; key = v; }
        if (d[1] != 0xC0DEC0DEu && d[1] != 0xC0DEC0DFu) continue;
        uint32_t stub_ep = d[4], oep = d[7], flags = d[13];
        if (stub_ep + g_image_base != entry_va) continue;
        if (!(flags & 0x04u)) { fprintf(stderr, "[choco] the exe's code is encrypted (SteamStub flags 0x%X)\n", flags); return 0; }
        return g_image_base + oep;
    }
    return 0;
}

int choco_boot(const char *game_dir, const char *exe, const choco_frontend *fe) {
    if (fe) g_fe = *fe;
    snprintf(g_game, sizeof g_game, "%s", game_dir);
    if (chdir(game_dir) != 0) { perror("[choco] chdir"); return 66; }
    /* the guest's heap and stacks: 64 MB in the first free gap from 0x10000000 */
    int ok = 0;
    for (uint32_t lo = 0x10000000u; lo < 0x70000000u && !ok; lo += 0x04000000u)
        ok = guest_alloc_init(lo, lo + 0x04000000u) == 0;
    if (!ok) { fprintf(stderr, "[choco] no room for its memory\n"); return 70; }
    win32hle_register(choco_kernel32);    /* ours first: a name here wins over win32hle's */
    win32hle_register(choco_user32);
    win32hle_register(choco_gdi32);
    win32hle_register(choco_winmm);
    win32hle_register(choco_dinput);
    recomp_host_init();
    if (getenv("CHOCO_TRACE_IMPORTS") || access("../chocobo_trace", F_OK) == 0) win32hle_trace = 1;   /* testing: files/chocobo_trace */
    hle_guest_interp = interp_entry;
    if (recomp_host_boot_permissive(exe) != 0) { fprintf(stderr, "[choco] cannot map %s\n", exe); return 71; }
    uint32_t e = recomp_host_entry();
    uint32_t oep = steamstub_entry(e);
    g_entry = oep ? oep : e;
    fprintf(stderr, "[choco] %s mapped, entry 0x%08X%s\n", exe, g_entry, oep ? " (SteamStub unwrapped)" : "");
    return 0;
}

int choco_run(void) {
    uint32_t args[1];
    uint32_t rc = hle_call_guest(g_entry, 0, args);
    fprintf(stderr, "[choco] it returned %u\n", rc);
    atomic_store(&g_quit, 1);
    pthread_mutex_lock(&g_ms_lock); pthread_cond_broadcast(&g_ms_cond); pthread_mutex_unlock(&g_ms_lock);
    return (int)rc;
}

void choco_set_buttons(uint32_t b) { atomic_store(&g_buttons, b); atomic_fetch_or(&g_latched, b); }
void choco_quit(void) {
    q_push(g_hwnd, WM_CLOSE, 0, 0);              /* first: its own close (and save) comes before any WM_QUIT */
    atomic_store(&g_quit, 1);
    pthread_mutex_lock(&g_ms_lock); pthread_cond_broadcast(&g_ms_cond); pthread_mutex_unlock(&g_ms_lock);
}
void choco_pause(int p) { atomic_store(&g_paused, p ? 1 : 0); }
