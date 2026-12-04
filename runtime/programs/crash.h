#ifndef _GNU_SOURCE
#error "crash.h needs _GNU_SOURCE, defined before any include"
#endif
#include <dlfcn.h>
#include <execinfo.h>
#include <fcntl.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#if defined(__aarch64__) && defined(__linux__)
#define CRASH_REGISTERS
#include <ucontext.h>
#endif

#define CRASH_GIVE_UP_S 5
#define CRASH_PATH_MOST 399

static const char *crash_program = "crash";

/* A crash inside malloc or stdio leaves their locks held, and printf and fopen would wait on them forever. */
static char crash_text[512];
static size_t crash_used;
static char crash_maps[1 << 20];
static size_t crash_maps_length;
static char crash_stack[64 * 1024];

__attribute__((format(printf, 1, 2))) static void crash_print(const char *format, ...)
{
    va_list args;
    va_start(args, format);
    const int length = vsnprintf(crash_text + crash_used, sizeof(crash_text) - crash_used, format, args);
    va_end(args);
    if (length > 0) crash_used += (size_t)length;
    if (crash_used > sizeof(crash_text) - 1) crash_used = sizeof(crash_text) - 1;
    if (crash_used < sizeof(crash_text) - 1 && (!crash_used || crash_text[crash_used - 1] != '\n')) return;
    for (const char *at = crash_text; crash_used > 0;) {
        const ssize_t written = write(STDOUT_FILENO, at, crash_used);
        if (written <= 0) break;
        at += written;
        crash_used -= (size_t)written;
    }
    crash_used = 0;
}

static void crash_read_maps(void)
{
    const int maps = open("/proc/self/maps", O_RDONLY | O_CLOEXEC);
    if (maps < 0) return;
    ssize_t got;
    while (crash_maps_length < sizeof(crash_maps) &&
           (got = read(maps, crash_maps + crash_maps_length, sizeof(crash_maps) - crash_maps_length)) > 0)
        crash_maps_length += (size_t)got;
    close(maps);
    if (crash_maps_length == sizeof(crash_maps))
        while (crash_maps_length && crash_maps[crash_maps_length - 1] != '\n') crash_maps_length--;
}

typedef struct {
    uintptr_t start, end, offset;
    char readable;
    const char *path;
    int path_length;
} CrashMapping;

static uintptr_t crash_hex(const char **at, const char *stop)
{
    uintptr_t value = 0;
    for (; *at < stop; (*at)++) {
        const char c = **at;
        const int digit = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;
        if (digit < 0) break;
        value = value << 4 | (uintptr_t)digit;
    }
    return value;
}

static const char *crash_next_field(const char *at, const char *stop)
{
    while (at < stop && *at != ' ') at++;
    while (at < stop && *at == ' ') at++;
    return at;
}

static int crash_mapping_of(uintptr_t address, CrashMapping *region)
{
    const char *line = crash_maps, *maps_end = crash_maps + crash_maps_length;
    while (line < maps_end) {
        const char *stop = memchr(line, '\n', (size_t)(maps_end - line));
        if (!stop) stop = maps_end;
        const char *at = line;
        region->start = crash_hex(&at, stop);
        if (at < stop && *at == '-') at++;
        region->end = crash_hex(&at, stop);
        if (address >= region->start && address < region->end) {
            at = crash_next_field(at, stop);
            region->readable = at < stop && *at == 'r';
            at = crash_next_field(at, stop);
            region->offset = crash_hex(&at, stop);
            at = crash_next_field(crash_next_field(crash_next_field(at, stop), stop), stop);
            region->path = at;
            while (at < stop && *at != ' ' && at - region->path < CRASH_PATH_MOST) at++;
            region->path_length = (int)(at - region->path);
            return 1;
        }
        line = stop + 1;
    }
    return 0;
}

/* glibc can't name Android's libraries, which libhybris loads. */
static void where(const char *what, uintptr_t address)
{
    CrashMapping region;
    if (!crash_mapping_of(address, &region)) {
        crash_print("%s: %s 0x%lx, mapped nowhere\n", crash_program, what, (unsigned long)address);
        return;
    }
    static const char anonymous[] = "(anonymous)";
    if (!region.path_length) region.path = anonymous, region.path_length = sizeof(anonymous) - 1;
    crash_print("%s: %s %.*s+0x%lx\n", crash_program, what, region.path_length, region.path,
                (unsigned long)(address - region.start + region.offset));
}

#ifdef CRASH_REGISTERS
/* A crashed driver's registers may hold anything. */
static int readable(uintptr_t address)
{
    CrashMapping region;
    return crash_mapping_of(address, &region) && region.readable && region.end - address >= 8;
}

/* libhybris knows the Android libraries it loaded, glibc the rest. */
static void name(const char *what, uintptr_t address)
{
    Dl_info info = { 0 };
    void *hybris = dlopen("libhybris-common.so.1", RTLD_LAZY | RTLD_NOLOAD);
    int (*android_dladdr)(const void *, void *) =
        hybris ? (int (*)(const void *, void *))dlsym(hybris, "android_dladdr") : NULL;
    if ((android_dladdr && android_dladdr((const void *)address, &info) && info.dli_sname) ||
        (dladdr((const void *)address, &info) && info.dli_sname))
        crash_print("%s: %s %s+0x%lx\n", crash_program, what, info.dli_sname,
                    (unsigned long)(address - (uintptr_t)info.dli_saddr));
}

static void last_call(const mcontext_t *state)
{
    uintptr_t back = state->regs[30];
    if (!readable(back - 4)) return;
    uint32_t call = *(const uint32_t *)(back - 4);
    uintptr_t target;
    if ((call & 0xFC000000) == 0x94000000) target = back - 4 + (uintptr_t)((int64_t)((int32_t)(call << 6) >> 6) * 4);
    else if ((call & 0xFFFFFC1F) == 0xD63F0000 && ((call >> 5) & 31) < 31) target = state->regs[(call >> 5) & 31];
    else return;
    where("which called", target);
    name("which is", target);
    if (!readable(target)) return;
    uint32_t adrp = ((const uint32_t *)target)[0], ldr = ((const uint32_t *)target)[1];
    if ((adrp & 0x9F00001F) != 0x90000010 || (ldr & 0xFFC003FF) != 0xF9400211) return;
    uint64_t page = ((adrp >> 5) & 0x7FFFF) << 2 | ((adrp >> 29) & 3);
    uintptr_t slot = (target & ~(uintptr_t)0xFFF) + (uintptr_t)((int64_t)(page << 43) >> 31) + ((ldr >> 10) & 0xFFF) * 8;
    if (!readable(slot)) return;
    uintptr_t real = *(const uintptr_t *)slot;
    where("through its PLT, to", real);
    name("which is", real);
}

static void registers_and_code(const mcontext_t *state)
{
    for (int first = 0; first < 31; first += 4) {
        crash_print("%s:", crash_program);
        for (int r = first; r < first + 4 && r < 31; r++) crash_print(" x%d=%lx", r, (unsigned long)state->regs[r]);
        crash_print("\n");
    }
    crash_print("%s: sp=%lx\n", crash_program, (unsigned long)state->sp);
    CrashMapping code;
    if (!crash_mapping_of(state->pc, &code) || !code.readable || state->pc + 8 > code.end) return;
    uintptr_t from = state->pc - 0x40 < code.start ? code.start : state->pc - 0x40;
    where("code from", from);
    crash_print("%s: code", crash_program);
    for (uintptr_t at = from; at <= state->pc + 4; at += 4) crash_print(" %08x", *(const uint32_t *)at);
    crash_print("\n");
}
#endif

static void crashed(int signal, siginfo_t *info, void *context)
{
    // A driver's threads can crash at once: the later ones wait here, where a reset handler would end the program
    // before the first one's report.
    static int reporting;
    if (__atomic_exchange_n(&reporting, 1, __ATOMIC_ACQ_REL)) for (;;) pause();
    // dladdr and backtrace take the loader's lock, which the crashed thread may hold.
    struct sigaction ending = { .sa_handler = SIG_DFL };
    sigaction(SIGALRM, &ending, NULL);
    sigset_t alarm_only;
    sigemptyset(&alarm_only);
    sigaddset(&alarm_only, SIGALRM);
    pthread_sigmask(SIG_UNBLOCK, &alarm_only, NULL);
    alarm(CRASH_GIVE_UP_S);
    crash_print("%s: crashed with signal %d, touching 0x%lx\n", crash_program, signal, (unsigned long)info->si_addr);
    crash_read_maps();
#ifdef CRASH_REGISTERS
    const ucontext_t *state = context;
    where("in", state->uc_mcontext.pc);
    name("which is", state->uc_mcontext.pc);
    where("called from", state->uc_mcontext.regs[30]);
    last_call(&state->uc_mcontext);
    registers_and_code(&state->uc_mcontext);
#else
    (void)context;
#endif
    void *frames[32];
    backtrace_symbols_fd(frames, backtrace(frames, 32), STDOUT_FILENO);
    _exit(128 + signal);
}

static void on_crash(const char *program)
{
    crash_program = program;
    // A driver may crash or hang partway through, and the lines before it still belong in the log.
    setvbuf(stdout, NULL, _IOLBF, 0);
    // backtrace() loads its unwinder on first use.
    void *first[1];
    backtrace(first, 1);
    // A stack overflow leaves no stack to report it on.
    stack_t stack = { .ss_sp = crash_stack, .ss_size = sizeof(crash_stack) };
    sigaltstack(&stack, NULL);
    static const int fatal[] = { SIGSEGV, SIGBUS, SIGILL, SIGABRT, SIGFPE };
    struct sigaction handler = { .sa_sigaction = crashed, .sa_flags = SA_SIGINFO | SA_ONSTACK };
    sigfillset(&handler.sa_mask);
    for (size_t i = 0; i < sizeof(fatal) / sizeof(fatal[0]); i++) sigaction(fatal[i], &handler, NULL);
}
