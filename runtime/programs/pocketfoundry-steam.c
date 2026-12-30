// Implements Factorio's SteamContextInterface::unlockAchievement at runtime via LD_PRELOAD, forwarding framed binary
// events to Pocket Foundry's JavaSteam bridge over a non-blocking Unix domain socket.
//
// Standalone Linux Factorio binaries have no Steam runtime or libsteam_api.so; GlobalContext::init() instantiates the
// base stub class SteamContextInterface in .data.rel.ro (GNU_RELRO) whose unlockAchievement method is a single-insn
// no-op (`ret`). All unlock sites (Achievement::onGainedLocal, Achievement::onGainedGlobal, AchievementPrototype::onGained)
// call vtable->unlockAchievement(this, name) directly without checking isSteamApiInitialized(), so replacing that slot
// is sufficient and avoids flipping isSteamApiInitialized().
//
// Modded-session detection uses Factorio's own decision instead of hardcoding official mod names: PlayerData::PlayerData()
// picks "achievements-modded.dat" if any enabled, valid non-base mod (loaded from write-data/mods rather than shipped
// read-data) is active, else "achievements.dat", and unconditionally calls std::filesystem::status() on that path during
// startup (even before the file exists). Mod syncs restart Factorio via execv(), resetting process state cleanly.
// Factorio's arm64 Linux binary is compiled against glibc >= 2.33, where std::filesystem::status() imports
// `stat@GLIBC_2.33` directly (legacy glibc < 2.33 `__xstat` and `_FILE_OFFSET_BITS=64` `stat64` wrappers are not
// needed for current builds; if a future build ever switches stat symbols, SESSION_UNKNOWN fails closed).
#define _GNU_SOURCE
#include "pocketfoundry-steam-protocol.h"

#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <link.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

#define VTABLE_SYM "_ZTV21SteamContextInterface"
#define UNLOCK_SYM "_ZN21SteamContextInterface17unlockAchievementEPKc"

enum session_mode {
    SESSION_UNKNOWN = 0,
    SESSION_VANILLA = 1,
    SESSION_MODDED = 2,
};

typedef int (*stat_fn)(const char*, struct stat*);

static union {
    struct sockaddr sa;
    struct sockaddr_un un;
} sock_addr;
static socklen_t sock_addrlen;
static int hook_active;
static int session_mode = SESSION_UNKNOWN;
static stat_fn real_stat_fn;

static stat_fn resolve_real_stat(void) {
    stat_fn next = __atomic_load_n(&real_stat_fn, __ATOMIC_ACQUIRE);
    if (!next) {
        void* sym = dlsym(RTLD_NEXT, "stat");
        if (!sym) return NULL;
        memcpy(&next, &sym, sizeof next);
        __atomic_store_n(&real_stat_fn, next, __ATOMIC_RELEASE);
    }
    return next;
}

static void write_stderr_literal(const char* msg, size_t len) {
    while (len > 0) {
        const ssize_t n = write(STDERR_FILENO, msg, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return;
        }
        if (n == 0) return;
        msg += (size_t)n;
        len -= (size_t)n;
    }
}

static void observe_stat_path(const char* path) {
    if (!path) return;
    const char* slash = strrchr(path, '/');
    const char* base = slash ? slash + 1 : path;
    if (base[0] != 'a') return;

    int detected = SESSION_UNKNOWN;
    if (strcmp(base, "achievements.dat") == 0) {
        detected = SESSION_VANILLA;
    } else if (strcmp(base, "achievements-modded.dat") == 0) {
        detected = SESSION_MODDED;
    } else {
        return;
    }

    int cur = __atomic_load_n(&session_mode, __ATOMIC_RELAXED);
    for (;;) {
        // Never downgrade MODDED -> VANILLA within one process; mod sync restarts Factorio via execv().
        if (cur == SESSION_MODDED || cur == detected) return;
        if (__atomic_compare_exchange_n(
                &session_mode,
                &cur,
                detected,
                0,
                __ATOMIC_RELEASE,
                __ATOMIC_RELAXED)) {
            static const char msg_vanilla[] = "Steam achievements: detected vanilla session (achievements.dat)\n";
            static const char msg_modded[] = "Steam achievements: detected modded session (achievements-modded.dat)\n";
            if (detected == SESSION_MODDED) {
                write_stderr_literal(msg_modded, sizeof(msg_modded) - 1);
            } else {
                write_stderr_literal(msg_vanilla, sizeof(msg_vanilla) - 1);
            }
            return;
        }
    }
}

// Factorio's arm64 binary is built against glibc >= 2.33, where std::filesystem::status() calls `stat@GLIBC_2.33`
// directly (no legacy glibc < 2.33 `__xstat` or `stat64` wrappers needed).
int stat(const char* path, struct stat* buf) {
    const int saved_errno = errno;
    stat_fn next = resolve_real_stat();
    if (!next) {
        errno = ENOSYS;
        return -1;
    }
    if (__atomic_load_n(&hook_active, __ATOMIC_ACQUIRE)) {
        // Volatile copy prevents GCC from using <sys/stat.h>'s nonnull attribute to delete the NULL check.
        const char* volatile safe_path = path;
        observe_stat_path(safe_path);
    }
    errno = saved_errno;
    return next(path, buf);
}

static int send_event(const uint8_t* frame, size_t len) {
    if (sock_addrlen == 0) {
        errno = EINVAL;
        return 0;
    }
    const int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return 0;

    int rc;
    do {
        rc = connect(fd, &sock_addr.sa, sock_addrlen);
    } while (rc < 0 && errno == EINTR);

    int ok = 0;
    int err = 0;
    if (rc == 0) {
        size_t sent = 0;
        while (sent < len) {
            const ssize_t n = send(fd, frame + sent, len - sent, MSG_NOSIGNAL | MSG_DONTWAIT);
            if (n < 0) {
                if (errno == EINTR) continue;
                err = errno;
                break;
            }
            if (n == 0) {
                err = EPIPE;
                break;
            }
            sent += (size_t)n;
        }
        ok = sent == len;
    } else {
        err = errno;
    }
    close(fd);
    if (!ok) errno = err;
    return ok;
}

static void hook_unlock_achievement(void* self, const char* name) {
    (void)self;
    const int saved_errno = errno;
    if (name && name[0]) {
        const size_t id_len = strnlen(name, PF_STEAM_MAX_ID_LEN + 1);
        if (id_len > 0 && id_len <= PF_STEAM_MAX_ID_LEN) {
            const int mode = __atomic_load_n(&session_mode, __ATOMIC_ACQUIRE);
            if (mode != SESSION_VANILLA) {
                fprintf(
                    stderr,
                    "Steam achievements: skipped %s (%s)\n",
                    name,
                    mode == SESSION_MODDED ? "modded session" : "session mode unknown"
                );
                errno = saved_errno;
                return;
            }
            uint8_t frame[PF_STEAM_MAX_FRAME_SIZE];
            const size_t frame_len = pf_steam_encode_unlock(frame, sizeof frame, name, id_len);
            if (frame_len > 0) {
                if (send_event(frame, frame_len)) {
                    fprintf(stderr, "Steam achievements: unlock %s\n", name);
                } else {
                    const int send_err = errno;
                    char errbuf[128];
#if defined(__GLIBC__) && defined(_GNU_SOURCE)
                    const char* err = strerror_r(send_err, errbuf, sizeof errbuf);
#else
                    const char* err = strerror_r(send_err, errbuf, sizeof errbuf) == 0 ? errbuf : "unknown error";
#endif
                    fprintf(stderr, "Steam achievements: unlock %s failed to send: %s\n", name, err);
                }
            }
        }
    }
    errno = saved_errno;
}

struct main_obj {
    uintptr_t base;
    uintptr_t load_lo;
    uintptr_t load_off;
    int ok;
};

static int first_object(struct dl_phdr_info* info, size_t size, void* out) {
    (void)size;
    struct main_obj* obj = (struct main_obj*)out;
    if (!info->dlpi_phdr) return 1;
    obj->base = info->dlpi_addr;
    for (ElfW(Half) i = 0; i < info->dlpi_phnum; i++) {
        if (info->dlpi_phdr[i].p_type == PT_LOAD && info->dlpi_phdr[i].p_filesz > 0) {
            obj->load_lo = info->dlpi_addr + info->dlpi_phdr[i].p_vaddr;
            obj->load_off = info->dlpi_phdr[i].p_offset;
            obj->ok = 1;
            break;
        }
    }
    return 1;
}

// The game is started through the dynamic loader, so /proc/self/exe is the loader.
static int find_program_path(uintptr_t target_lo, uintptr_t target_off, char* out, size_t room) {
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    char line[PATH_MAX + 256];
    int found = 0;
    while (!found && fgets(line, sizeof line, f)) {
        unsigned long lo = 0, hi = 0, off = 0;
        int path_pos = 0;
        if (sscanf(line, "%lx-%lx %*s %lx %*s %*s %n", &lo, &hi, &off, &path_pos) == 3 &&
            path_pos > 0 && target_lo >= lo && target_lo < hi &&
            off + (target_lo - lo) == target_off && line[path_pos] == '/') {
            char* nl = strchr(line + path_pos, '\n');
            if (nl) *nl = '\0';
            if (strlen(line + path_pos) < room) {
                strcpy(out, line + path_pos);
                found = 1;
            }
        }
    }
    fclose(f);
    return found;
}

static int vma_readable_nonexec(uintptr_t addr, int* writable_out) {
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) return 0;
    char line[PATH_MAX + 256];
    int ok = 0;
    while (fgets(line, sizeof line, f)) {
        unsigned long lo = 0, hi = 0;
        char perms[8] = "";
        if (sscanf(line, "%lx-%lx %7s", &lo, &hi, perms) == 3 && addr >= lo && addr < hi) {
            ok = perms[0] == 'r' && perms[2] != 'x';
            if (writable_out) *writable_out = perms[1] == 'w';
            break;
        }
    }
    fclose(f);
    return ok;
}

static int find_symbols(const char* path, uintptr_t* vtable_va, size_t* vtable_size, uintptr_t* unlock_va) {
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size < (off_t)sizeof(Elf64_Ehdr)) {
        close(fd);
        return 0;
    }
    const size_t file_size = (size_t)st.st_size;
    const uint8_t* file = (const uint8_t*)mmap(NULL, file_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (file == MAP_FAILED) return 0;

    int has_vtable = 0, has_unlock = 0;
    const Elf64_Ehdr* eh = (const Elf64_Ehdr*)file;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) == 0 && eh->e_ident[EI_CLASS] == ELFCLASS64 && eh->e_shoff > 0) {
        const Elf64_Shdr* sh = (const Elf64_Shdr*)(file + eh->e_shoff);
        for (size_t s = 0; s < eh->e_shnum && !(has_vtable && has_unlock); s++) {
            if (sh[s].sh_type != SHT_SYMTAB || sh[s].sh_link >= eh->e_shnum) continue;
            const Elf64_Sym* syms = (const Elf64_Sym*)(file + sh[s].sh_offset);
            const char* names = (const char*)(file + sh[sh[s].sh_link].sh_offset);
            const size_t count = sh[s].sh_size / sizeof *syms;
            for (size_t i = 0; i < count && !(has_vtable && has_unlock); i++) {
                if (syms[i].st_shndx == SHN_UNDEF || syms[i].st_value == 0) continue;
                const unsigned char type = ELF64_ST_TYPE(syms[i].st_info);
                const char* name = names + syms[i].st_name;
                if (!has_vtable && type == STT_OBJECT && syms[i].st_size >= 3 * sizeof(uintptr_t) &&
                    strcmp(name, VTABLE_SYM) == 0) {
                    *vtable_va = (uintptr_t)syms[i].st_value;
                    *vtable_size = (size_t)syms[i].st_size;
                    has_vtable = 1;
                } else if (!has_unlock && type == STT_FUNC && strcmp(name, UNLOCK_SYM) == 0) {
                    *unlock_va = (uintptr_t)syms[i].st_value;
                    has_unlock = 1;
                }
            }
        }
    }
    munmap((void*)file, file_size);
    return has_vtable && has_unlock;
}

static void install_hook(void) {
    const long sc_page = sysconf(_SC_PAGESIZE);
    if (sc_page <= 0) return;
    const uintptr_t page = (uintptr_t)sc_page;

    struct main_obj obj = {0};
    dl_iterate_phdr(first_object, &obj);
    if (!obj.ok) return;

    char path[PATH_MAX];
    if (!find_program_path(obj.load_lo & ~(page - 1), obj.load_off & ~(page - 1), path, sizeof path)) {
        fprintf(stderr, "Steam achievements: failed to locate main binary in /proc/self/maps\n");
        return;
    }

    uintptr_t vtable_va = 0, unlock_va = 0;
    size_t vtable_size = 0;
    if (!find_symbols(path, &vtable_va, &vtable_size, &unlock_va)) {
        fprintf(stderr, "Steam achievements: symbols not found in %s\n", path);
        return;
    }

    const uintptr_t vtable_addr = obj.base + vtable_va;
    const uintptr_t unlock_target = obj.base + unlock_va;
    if ((vtable_addr & (sizeof(uintptr_t) - 1)) != 0 ||
        !vma_readable_nonexec(vtable_addr, NULL) ||
        !vma_readable_nonexec(vtable_addr + vtable_size - 1, NULL)) {
        fprintf(stderr, "Steam achievements: vtable VMA not readable non-exec\n");
        return;
    }

    uintptr_t* slots = (uintptr_t*)vtable_addr;
    const size_t nslots = vtable_size / sizeof(uintptr_t);
    // Skip Itanium ABI offset-to-top (slot 0) and typeinfo pointer (slot 1); require a unique slot match for ICF safety.
    size_t hit = nslots, matches = 0;
    for (size_t i = 2; i < nslots; i++) {
        if (slots[i] == unlock_target) {
            hit = i;
            matches++;
        }
    }
    if (matches != 1) {
        fprintf(stderr, "Steam achievements: unlockAchievement slot not found in vtable\n");
        return;
    }

    const uintptr_t slot_addr = (uintptr_t)&slots[hit];
    int writable = 0;
    if (!vma_readable_nonexec(slot_addr, &writable)) {
        fprintf(stderr, "Steam achievements: unexpected vtable slot permissions\n");
        return;
    }

    // Only toggle permissions when mapped read-only, keeping partial-page RELRO tail pages (e.g. 16 KB pages) writable.
    const uintptr_t page_lo = slot_addr & ~(page - 1);
    if (!writable && mprotect((void*)page_lo, (size_t)page, PROT_READ | PROT_WRITE) != 0) {
        fprintf(stderr, "Steam achievements: mprotect RW failed: %s\n", strerror(errno));
        return;
    }
    __atomic_store_n(&slots[hit], (uintptr_t)&hook_unlock_achievement, __ATOMIC_RELEASE);
    if (!writable && mprotect((void*)page_lo, (size_t)page, PROT_READ) != 0) {
        fprintf(stderr, "Steam achievements: mprotect RO failed: %s\n", strerror(errno));
    }

    __atomic_store_n(&hook_active, 1, __ATOMIC_RELEASE);
    fprintf(stderr, "Steam achievements: hooked SteamContextInterface::unlockAchievement (slot %zu)\n", hit);
}

__attribute__((constructor)) static void start(void) {
    (void)resolve_real_stat();
    const char* path = getenv(PF_STEAM_SOCKET_ENV);
    if (!path || !*path) return;
    const size_t len = strlen(path);
    if (len >= sizeof sock_addr.un.sun_path) {
        fprintf(stderr, "Steam achievements: socket path too long\n");
        return;
    }
    sock_addr.un.sun_family = AF_UNIX;
    memcpy(sock_addr.un.sun_path, path, len + 1);
    sock_addrlen = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + len + 1);
    install_hook();
}
