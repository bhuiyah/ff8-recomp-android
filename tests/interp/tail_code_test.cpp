/* tail_code_test.cpp - a mod's hext patch whose added code sits in the moved top of the game's
 * memory (GitHub #41). The real hext applier, x86 interpreter, moved memory and crash handler, on
 * a small stand-in program written here (no game bytes). tools/tail_code_test.sh builds and runs it.
 *   tail_code_test          the patch runs and does what it would on Windows
 *   tail_code_test crash    a patch that jumps out of memory: the crash report must be complete */
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include "game_image.h"
#include "game_tail.h"
extern "C" {
#include "recomp_types.h"
}
#include "mods.h"
#include "x86_interp.h"

#define FN     0x00470310u   /* the patched function: the game's enter_main has a patch at +3 */
#define NATIVE 0x00401800u   /* a "translated" function: f(p) { *(u32 *)p = 0x11223344; } */
#define CAVE   0x0279E100u   /* the mod's code, past GAME_TAIL_CUT */
#define VAR    0x0209D064u   /* a game variable up there */
#define STACK  0x00C10000u

extern "C" {
uint32_t g_eax, g_ecx, g_edx, g_esp, g_ebx, g_esi, g_edi, g_ebp;
double g_st[8]; int g_fp_top; uint16_t g_fpu_cw = 0x027F;
ptrdiff_t g_mem_base;
uint32_t g_fs_base, g_gs_base, g_cur_func;
uint16_t g_seg_cs, g_seg_ds, g_seg_es, g_seg_fs, g_seg_gs, g_seg_ss;
uint64_t g_mm[8];
uint32_t g_icall_trace[ICALL_TRACE_SIZE], g_icall_from[ICALL_TRACE_SIZE], g_icall_trace_idx, g_icall_count;
const char *g_cur_import;
const char *hle_name(uint32_t) { return nullptr; }
void ff7_trace_dump(int) { fprintf(stderr, "report complete\n"); }
uint32_t ff7_callsite_bits[(GAME_TEXT_HI - GAME_TEXT_LO + 31u) / 32u], ff7_callsite_cur;
void ff7_run_callsite(void) {}
int recomp_pe_reserve(void);
void ff7_install_crash_handler(void);

static void native_fn(void) { MEM32(MEM32(g_esp + 4)) = 0x11223344u; g_esp += 4; }
static void fn(void) { ff7_interp_run(FN); }
extern const recomp_dispatch_entry_t recomp_dispatch_table[] = { { NATIVE, native_fn }, { FN, fn } };
extern const uint32_t recomp_dispatch_count = 2;
recomp_func_t recomp_lookup(uint32_t va) { return va == NATIVE ? native_fn : va == FN ? fn : nullptr; }
recomp_func_t recomp_lookup_manual(uint32_t) { return nullptr; }
recomp_func_t recomp_lookup_import(uint32_t) { return nullptr; }
int ff7_override_install(uint32_t, uint32_t) { return 0; }
int ff7_override_active(uint32_t) { return 0; }
void mach_enter(void) {}
void mach_leave(void) {}
void guest_alloc_arena(uint32_t *lo, uint32_t *hi) { *lo = *hi = 0; }
void ff7_virtual_range(uint32_t *lo, uint32_t *hi) { *lo = *hi = 0; }
typedef struct { uint32_t start, end; const char *bytes, *mask; } ff7_code_variant_t;
extern const ff7_code_variant_t ff7_code_variants[] = { { 0, 0, "", "" } };
extern const uint32_t ff7_code_variant_count = 0;
typedef struct { uint32_t fn, start, end; } ff7_fn_extent_t;
extern const ff7_fn_extent_t ff7_fn_extents[] = { { FN, FN, FN + 0x20 } };
extern const uint32_t ff7_fn_extent_count = 1;
void ff7_hext_apply_mods(void);

static const char *g_hext;
void ff7_mods_hext(ff7_mods_hext_cb cb, void *ctx) { cb("test.iro", "tail.hext", g_hext, (unsigned)strlen(g_hext), ctx); }
}

/* 470313: jmp CAVE.   CAVE, one instruction after another: */
static const char *k_patch =
    "tail code\n"
    "470313 = E9 E8 DD 32 02\n"
    "279E100 = B9 E9 04 00 00\n"                    /* mov ecx, 4E9h (the instruction replaced) */
    "279E105 = C7 05 64 D0 09 02 02 01 00 00\n"     /* mov dword [VAR], 102h */
    "279E10F = 8B 15 64 D0 09 02\n"                 /* mov edx, [VAR] */
    "279E115 = 68 68 D0 09 02\n"                    /* push VAR+4 */
    "279E11A = E8 E1 36 C6 FD\n"                    /* call NATIVE */
    "279E11F = 83 C4 04\n"                          /* add esp, 4 */
    "279E122 = 8B 35 80 E1 79 02\n"                 /* mov esi, [table]: a pointer kept in the added data */
    "279E128 = 8B 1E\n"                             /* mov ebx, [esi] */
    "279E12A = E8 11 00 00 00\n"                    /* call 279E140 */
    "279E12F = D9 E8 D9 1D 6C D0 09 02\n"           /* fld1; fstp dword [VAR+8] */
    "279E137 = E9 DC 21 CD FD\n"                    /* jmp 470318 */
    "279E140 = 40 C3\n"                             /* inc eax; ret */
    "279E180 = 64 D0 09 02\n";                      /* table: VAR */
static const char *k_bad = "jump out of memory\n470313 = E9 E8 DD 32 7A\n";

#define CHECK(what, got, want) do { uint32_t g_ = (got), w_ = (want); if (g_ != w_) { bad++; \
    printf("FAIL %s: 0x%08X, want 0x%08X\n", what, g_, w_); } } while (0)

int main(int argc, char **argv) {
    const bool crash = argc > 1 && !strcmp(argv[1], "crash");
    if (recomp_pe_reserve()) return 2;
    ff7_install_crash_handler();
    /* push edi; xor eax,eax; mov ecx,4E9h; mov edx,edx (x2); add ecx,1; pop edi; ret */
    static const uint8_t prog[] = { 0x57, 0x33, 0xC0, 0xB9, 0xE9, 0x04, 0, 0, 0x83, 0xC1, 0x01, 0x5F, 0xC3 };
    memcpy((void *)(uintptr_t)FN, prog, sizeof prog);
    g_hext = crash ? k_bad : k_patch;
    ff7_hext_apply_mods();
    g_esp = STACK; g_edi = 0x77; g_ebx = 0;
    g_esp -= 4; MEM32(g_esp) = 0xDEAD0000u;
    ff7_interp_run(FN);
    int bad = 0;
    CHECK("esp", g_esp, STACK);
    CHECK("edi", g_edi, 0x77);
    CHECK("ecx", g_ecx, 0x4EA);
    CHECK("eax (call inside the added code)", g_eax, 1);
    CHECK("edx (read back)", g_edx, 0x102);
    CHECK("ebx (through a pointer in the added data)", g_ebx, 0x102);
    CHECK("the variable itself", MEM32(VAR + GAME_TAIL_DELTA), 0x102);
    CHECK("written by translated code", MEM32(VAR + 4 + GAME_TAIL_DELTA), 0x11223344);
    CHECK("x87 store", MEM32(VAR + 8 + GAME_TAIL_DELTA), 0x3F800000);
    puts(bad ? "FAILED" : "OK: code in the moved memory ran");
    return bad != 0;
}
