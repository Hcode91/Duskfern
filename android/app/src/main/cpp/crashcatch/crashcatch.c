// SPDX-License-Identifier: GPL-2.0-only
// Crash catcher for the PS4 core. The core installs its own crash handlers only once the GPU is
// up, so anything that kills it earlier leaves no trace. The glibc loader preloads this library
// into the core before anything else runs; the core's own handlers replace it later.
//
// It is built with the NDK but runs in a glibc process, so it uses no C library at all: only
// system calls, and no other library is needed to load it.
#include <stddef.h>
#include <stdint.h>
#include <linux/fcntl.h>
#include <linux/prctl.h>
#include <linux/signal.h>
#include <asm/sigcontext.h>
#include <asm/ucontext.h>
#include <asm/unistd.h>

#define STACK_BYTES 65536
#define MAX_RANGES 256

// The kernel's own layout for rt_sigaction, which the NDK headers leave out on purpose.
struct kernel_sigaction {
    void (*handler)(int, siginfo_t*, void*);
    unsigned long flags;
    void (*restorer)(void);
    uint64_t mask;
};

static uint8_t alt_stack[STACK_BYTES] __attribute__((aligned(16)));
static char maps_chunk[4096];
static struct { uint64_t start, end; } code[MAX_RANGES];
static int code_count;
static int entered;

static long sys(long n, long a, long b, long c, long d) {
    register long x8 __asm__("x8") = n;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory", "cc");
    return x0;
}

static void put(const char* text, long length) {
    while (length > 0) {
        long n = sys(__NR_write, 1, (long)text, length, 0);
        if (n <= 0) return;
        text += n;
        length -= n;
    }
}

static void text(const char* s) {
    long n = 0;
    while (s[n]) n++;
    put(s, n);
}

static void hex(uint64_t v) {
    char out[18];
    int at = 18;
    do {
        out[--at] = "0123456789abcdef"[v & 15];
        v >>= 4;
    } while (v);
    out[--at] = 'x';
    out[--at] = '0';
    put(out + at, 18 - at);
}

static void field(const char* name, uint64_t v) {
    text(name);
    hex(v);
}

static int is_code(uint64_t v) {
    for (int i = 0; i < code_count; i++) {
        if (v >= code[i].start && v < code[i].end) return 1;
    }
    return 0;
}

// One line of /proc/self/maps: remembers and prints the executable ranges.
static void maps_line(const char* line, int length) {
    uint64_t value[2] = {0, 0};
    int which = 0, i = 0;
    for (; i < length && line[i] != ' '; i++) {
        char c = line[i];
        if (c == '-') which = 1;
        else value[which] = value[which] * 16 + (uint64_t)(c <= '9' ? c - '0' : c - 'a' + 10);
    }
    if (i + 4 >= length || line[i + 3] != 'x') return;
    if (code_count < MAX_RANGES) {
        code[code_count].start = value[0];
        code[code_count].end = value[1];
        code_count++;
    }
    text("[Duskfern.Crash] map ");
    put(line, length);
    text("\n");
}

static void read_maps(void) {
    static char line[512];
    int used = 0;
    long fd = sys(__NR_openat, AT_FDCWD, (long)"/proc/self/maps", O_RDONLY | O_CLOEXEC, 0);
    if (fd < 0) return;
    for (;;) {
        long n = sys(__NR_read, fd, (long)maps_chunk, sizeof(maps_chunk), 0);
        if (n <= 0) break;
        for (long i = 0; i < n; i++) {
            if (maps_chunk[i] == '\n') {
                maps_line(line, used);
                used = 0;
            } else if (used < (int)sizeof(line)) {
                line[used++] = maps_chunk[i];
            }
        }
    }
    sys(__NR_close, fd, 0, 0, 0);
}

static void restore_default(int signal) {
    struct kernel_sigaction action = {0};
    sys(__NR_rt_sigaction, signal, (long)&action, 0, 8);
}

static void report(int signal, const siginfo_t* info, const void* context) {
    if (__atomic_exchange_n(&entered, 1, __ATOMIC_SEQ_CST)) return;
    const struct ucontext* uc = context;
    const struct sigcontext* mc = &uc->uc_mcontext;

    char name[17] = {0};
    sys(__NR_prctl, PR_GET_NAME, (long)name, 0, 0);
    field("\n[Duskfern.Crash] signal=", (uint64_t)signal);
    field(" code=", (uint64_t)(uint32_t)info->si_code);
    field(" address=", (uint64_t)info->si_addr);
    field(" tid=", (uint64_t)sys(__NR_gettid, 0, 0, 0, 0));
    text(" thread=");
    text(name);
    field("\n[Duskfern.Crash] pc=", mc->pc);
    field(" sp=", mc->sp);
    for (int i = 0; i < 31; i++) {
        if (i % 6 == 0) text("\n[Duskfern.Crash]");
        char label[6] = {' ', 'x', 0, 0, 0, 0};
        int at = 2;
        if (i >= 10) label[at++] = (char)('0' + i / 10);
        label[at++] = (char)('0' + i % 10);
        label[at] = '=';
        field(label, mc->regs[i]);
    }
    text("\n");
    read_maps();

    // Return addresses still on the stack. Reading past its end faults, which ends the process.
    text("[Duskfern.Crash] code addresses on the stack:");
    const uint64_t* stack = (const uint64_t*)(mc->sp & ~7ull);
    for (int i = 0, shown = 0; i < 2048 && shown < 64; i++) {
        uint64_t v = stack[i];
        if (is_code(v)) {
            text(" ");
            hex(v);
            shown++;
        }
    }
    text("\n");
}

static void on_crash(int signal, siginfo_t* info, void* context) {
    // Returning runs the faulting instruction again, which then ends the process as usual.
    restore_default(signal);
    if (signal == SIGSYS) {
        // A blocked system call is not run again, so end the process by hand after the report.
        report(signal, info, context);
        sys(__NR_tgkill, sys(__NR_getpid, 0, 0, 0, 0), sys(__NR_gettid, 0, 0, 0, 0), signal, 0);
        return;
    }
    report(signal, info, context);
}

__attribute__((constructor)) static void install(void) {
    stack_t stack = {0};
    stack.ss_sp = alt_stack;
    stack.ss_size = sizeof(alt_stack);
    sys(__NR_sigaltstack, (long)&stack, 0, 0, 0);
    static const int signals[] = {SIGSEGV, SIGBUS, SIGILL, SIGABRT, SIGFPE, SIGTRAP, SIGSYS};
    for (unsigned i = 0; i < sizeof(signals) / sizeof(signals[0]); i++) {
        struct kernel_sigaction action = {0};
        action.handler = on_crash;
        action.flags = SA_SIGINFO | SA_ONSTACK;
        sys(__NR_rt_sigaction, signals[i], (long)&action, 0, 8);
    }
}
