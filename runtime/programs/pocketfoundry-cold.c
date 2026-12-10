// What the game decodes once and then rarely reads, its sounds and their files and its fallback fonts, about 256 MB of
// the base game's 2.1 on a desktop test (2026-12-10), lives in unlinked files instead of anonymous memory. Every
// POCKETFOUNDRY_COLD_DROP seconds those pages leave the game's page tables, and Android counts neither them nor swap for
// them. They are a file's dirty pages: the kernel writes them to the storage, once a start, and can then drop them under
// pressure; a page the game reads again is a minor fault from the page cache, or a read from the storage. A minute of
// walking with sounds playing brought back 9 MB.
//
// Preloaded: the game asks for this memory long before any library of ours could be loaded.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <link.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

extern void* __libc_malloc(size_t);
extern void __libc_free(void*);
extern void* __libc_calloc(size_t, size_t);
extern void* __libc_realloc(void*, size_t);
extern void* __libc_memalign(size_t, size_t);

#define MAX_BLOCKS 65536
#define MAX_SITES 16
#define MAX_RANGES 64
// Pieces of the game's own function names: the binary keeps its symbol table, and names outlast a version's offsets.
#define SITES "SoundInterfaceSDL12createSample,SDLIOStreamToPackagePathAdapter,WrappedFont6reload," \
              "MIX_LoadAudioWithProperties"

struct block { uintptr_t start; size_t size, len; };
static struct block blocks[MAX_BLOCKS], dropping[MAX_BLOCKS];
static int nblocks;
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
// The game decodes its sounds on several threads in about two seconds, 275 MB on a vivo X200 Ultra: a drop every 2 s
// alone let them all into its RAM at once, the peak while loading.
#define DROP_BYTES (32u << 20)
static size_t since_drop;
static pthread_mutex_t drop_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t drop_now = PTHREAD_COND_INITIALIZER;
static char dir[400];
static char site[MAX_SITES][64];
static int nsites;
static struct { uintptr_t lo, hi; } ranges[MAX_RANGES];
static int nranges;
static volatile int on;
static long seq;
static time_t started;
static __thread int inside;
static __thread uintptr_t stack_hi;
static size_t page;

// Android 15 phones can run 16 KB pages, and the game's libraries ask for memory before this library's constructor.
static size_t page_size(void) {
    size_t size = __atomic_load_n(&page, __ATOMIC_RELAXED);
    if (!size) {
        size = (size_t)sysconf(_SC_PAGESIZE);
        __atomic_store_n(&page, size, __ATOMIC_RELAXED);
    }
    return size;
}

static int find(uintptr_t start) {
    int lo = 0, hi = nblocks - 1;
    while (lo <= hi) {
        const int mid = (lo + hi) / 2;
        if (blocks[mid].start == start) return mid;
        if (blocks[mid].start < start) lo = mid + 1; else hi = mid - 1;
    }
    return -lo - 1;
}

// A frame pointer read from code built without them can point anywhere above the stack.
static uintptr_t top_of_stack(void) {
    if (!stack_hi) {
        pthread_attr_t attr;
        void* base;
        size_t size;
        if (!pthread_getattr_np(pthread_self(), &attr)) {
            if (!pthread_attr_getstack(&attr, &base, &size)) stack_hi = (uintptr_t)base + size;
            pthread_attr_destroy(&attr);
        }
        if (!stack_hi) stack_hi = UINTPTR_MAX;
    }
    return stack_hi;
}

// A phone with pointer authentication signs return addresses into the bits above its address size, 39 on a vivo X200
// Ultra, where a mask for 48 bits left them on and the game's sounds, 132 MB, stayed in its RAM. XPACLRI strips them
// on any address size, and is a no-op on a CPU without it.
static uintptr_t unsigned_return(uintptr_t ret) {
#if defined(__aarch64__)
    register uintptr_t lr __asm__("x30") = ret;
    __asm__("hint #7" : "+r"(lr));
    return lr;
#else
    return ret;
#endif
}

static int from_a_site(void) {
    const uintptr_t hi = top_of_stack();
    uintptr_t* fp = __builtin_frame_address(0);
    for (int n = 0; fp && n < 24 && (uintptr_t)(fp + 2) <= hi; n++) {
        const uintptr_t ret = unsigned_return(fp[1]);
        for (int r = 0; r < nranges; r++)
            if (ret >= ranges[r].lo && ret < ranges[r].hi) return 1;
        uintptr_t* next = (uintptr_t*)fp[0];
        if (next <= fp || (uintptr_t)next - (uintptr_t)fp > (1u << 24)) break;
        fp = next;
    }
    return 0;
}

static void* cold(size_t size) {
    if (!on || inside || size < page_size()) return NULL;
    inside = 1;
    void* p = NULL;
    if (!from_a_site()) goto out;
    const size_t len = (size + page_size() - 1) & ~(page_size() - 1);
    char path[480];
    // The game runs itself again after a mod change, and a game that died between open and unlink leaves its file.
    snprintf(path, sizeof path, "%s/%d-%ld", dir, getpid(), __atomic_add_fetch(&seq, 1, __ATOMIC_RELAXED));
    const int fd = open(path, O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
    if (fd < 0) goto out;
    unlink(path);
    // A sparse file's page with no room left on the storage is a SIGBUS when first written.
    if (!fallocate(fd, 0, 0, (off_t)len)) {
        p = mmap(NULL, len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (p == MAP_FAILED) p = NULL;
    }
    close(fd);
    if (!p) goto out;
    pthread_mutex_lock(&lock);
    int at = find((uintptr_t)p);
    if (at >= 0 || nblocks == MAX_BLOCKS) {
        pthread_mutex_unlock(&lock);
        munmap(p, len);
        p = NULL;
        goto out;
    }
    at = -at - 1;
    memmove(&blocks[at + 1], &blocks[at], sizeof blocks[0] * (size_t)(nblocks - at));
    blocks[at] = (struct block){(uintptr_t)p, size, len};
    nblocks++;
    pthread_mutex_unlock(&lock);
    if (__atomic_add_fetch(&since_drop, len, __ATOMIC_RELAXED) >= DROP_BYTES) {
        pthread_mutex_lock(&drop_lock);
        pthread_cond_signal(&drop_now);
        pthread_mutex_unlock(&drop_lock);
    }
out:
    inside = 0;
    return p;
}

static size_t ours(void* p, int take, size_t* len) {
    if (!p || ((uintptr_t)p & (page_size() - 1)) || !nblocks) return 0;
    pthread_mutex_lock(&lock);
    const int at = find((uintptr_t)p);
    size_t size = 0;
    if (at >= 0) {
        size = blocks[at].size;
        if (len) *len = blocks[at].len;
        if (take) memmove(&blocks[at], &blocks[at + 1], sizeof blocks[0] * (size_t)(--nblocks - at));
    }
    pthread_mutex_unlock(&lock);
    return size;
}

void* malloc(size_t n) {
    void* p = cold(n);
    return p ? p : __libc_malloc(n);
}
void* calloc(size_t a, size_t b) {
    size_t n;
    if (__builtin_mul_overflow(a, b, &n)) { errno = ENOMEM; return NULL; }
    void* p = cold(n);
    return p ? p : __libc_calloc(a, b);
}
void free(void* p) {
    size_t len = 0;
    if (ours(p, 1, &len)) munmap(p, len);
    else __libc_free(p);
}
// glibc's own versions of these call its free and realloc directly, which would be handed our blocks.
void free_sized(void* p, size_t size) { (void)size; free(p); }
void free_aligned_sized(void* p, size_t align, size_t size) { (void)align, (void)size; free(p); }
void* realloc(void* p, size_t n) {
    const size_t old = ours(p, 0, NULL);
    if (!old) return __libc_realloc(p, n);
    if (!n) { free(p); return NULL; }
    void* q = malloc(n);
    if (!q) return NULL;
    memcpy(q, p, old < n ? old : n);
    free(p);
    return q;
}
void* reallocarray(void* p, size_t a, size_t b) {
    size_t n;
    if (__builtin_mul_overflow(a, b, &n)) { errno = ENOMEM; return NULL; }
    return realloc(p, n);
}
static void* aligned(size_t align, size_t n) {
    void* p = align <= page_size() ? cold(n) : NULL;
    return p ? p : __libc_memalign(align, n);
}
void* memalign(size_t a, size_t n) { return aligned(a, n); }
void* aligned_alloc(size_t a, size_t n) { return aligned(a, n); }
int posix_memalign(void** out, size_t a, size_t n) {
    void* p = aligned(a, n);
    if (!p) return ENOMEM;
    *out = p;
    return 0;
}
void* valloc(size_t n) { return aligned(page_size(), n); }
void* pvalloc(size_t n) { return aligned(page_size(), (n + page_size() - 1) & ~(page_size() - 1)); }
size_t malloc_usable_size(void* p) {
    static size_t (*real)(void*);
    const size_t size = ours(p, 0, NULL);
    if (size) return size;
    if (!real) *(void**)&real = dlsym(RTLD_NEXT, "malloc_usable_size");
    return real ? real(p) : 0;
}

static long rss_mb(void) {
    char line[256];
    long kb = -1;
    FILE* f = fopen("/proc/self/status", "r");
    while (f && fgets(line, sizeof line, f)) if (!strncmp(line, "VmRSS:", 6)) { kb = strtol(line + 6, NULL, 10); break; }
    if (f) fclose(f);
    return kb >> 10;
}

// Shared file pages keep their data when they leave the page tables, so this is safe while the game writes them.
// A block freed after the copy is unmapped and its addresses can go to the game's anonymous memory, which a madvise
// would empty: each block is looked up again and dropped under the lock, which free takes before it unmaps.
static void drop(void) {
    pthread_mutex_lock(&lock);
    const int n = nblocks;
    memcpy(dropping, blocks, sizeof blocks[0] * (size_t)n);
    pthread_mutex_unlock(&lock);
    const long before = rss_mb();
    long bytes = 0;
    for (int i = 0; i < n; i++) {
        pthread_mutex_lock(&lock);
        const int at = find(dropping[i].start);
        if (at >= 0 && !madvise((void*)blocks[at].start, blocks[at].len, MADV_DONTNEED)) bytes += (long)blocks[at].len;
        pthread_mutex_unlock(&lock);
    }
    static long next_log = 30;
    const long elapsed = (long)(time(NULL) - started);
    if (elapsed >= next_log) {
        next_log = elapsed < 600 ? 600 : elapsed + 600;
        fprintf(stderr, "Cold memory: %d blocks, %ld MB, out of the game's RAM at %ld s: RSS %ld -> %ld MB\n", n,
                bytes >> 20, elapsed, before, rss_mb());
    }
}

static void* dropper(void* unused) {
    (void)unused;
    const char* every = getenv("POCKETFOUNDRY_COLD_DROP");
    // The game decodes its sounds in its first seconds, while its sprites load: dropped every 30 s, they held 350 MB
    // more until the first drop and the peak while loading was 1175 MB, not 873, on a vivo X200 Ultra.
    const int gap = every ? atoi(every) : 2;
    if (gap <= 0) return NULL;
    const int longest = gap > 64 ? gap : 64;
    int wait = gap;
    for (;;) {
        struct timespec until;
        clock_gettime(CLOCK_REALTIME, &until);
        until.tv_sec += wait;
        pthread_mutex_lock(&drop_lock);
        while (__atomic_load_n(&since_drop, __ATOMIC_RELAXED) < DROP_BYTES &&
               pthread_cond_timedwait(&drop_now, &drop_lock, &until) != ETIMEDOUT) {}
        pthread_mutex_unlock(&drop_lock);
        // Loaded, the game makes no new blocks, and a drop every 2 s for the rest of the game only woke the CPU: with
        // nothing new the wait doubles up to a minute, still dropping what the game reads again.
        if (__atomic_exchange_n(&since_drop, 0, __ATOMIC_RELAXED)) wait = gap;
        else wait = wait * 2 < longest ? wait * 2 : longest;
        drop();
    }
    return NULL;
}

static int first_object(struct dl_phdr_info* info, size_t size, void* out) {
    (void)size;
    *(uintptr_t*)out = info->dlpi_addr;
    return 1;
}

// The game is started through the dynamic loader, so /proc/self/exe is the loader.
static int program_path(uintptr_t base, char* out, size_t room) {
    FILE* f = fopen("/proc/self/maps", "r");
    char line[700];
    int found = 0;
    while (f && !found && fgets(line, sizeof line, f)) {
        unsigned long lo, offset;
        char path[600] = "";
        if (sscanf(line, "%lx-%*x %*s %lx %*s %*s %599s", &lo, &offset, path) == 3 && lo == base && !offset) {
            snprintf(out, room, "%s", path);
            found = 1;
        }
    }
    if (f) fclose(f);
    return found;
}

static void find_sites(void) {
    uintptr_t base = 0;
    char path[600];
    dl_iterate_phdr(first_object, &base);
    if (!program_path(base, path, sizeof path)) return;
    const int fd = open(path, O_RDONLY | O_CLOEXEC);
    struct stat st;
    if (fd < 0 || fstat(fd, &st)) { if (fd >= 0) close(fd); return; }
    const uint8_t* file = mmap(NULL, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (file == MAP_FAILED) return;
    const Elf64_Ehdr* eh = (const Elf64_Ehdr*)file;
    const Elf64_Shdr* sh = (const Elf64_Shdr*)(file + eh->e_shoff);
    for (int s = 0; s < eh->e_shnum; s++) {
        if (sh[s].sh_type != SHT_SYMTAB) continue;
        const Elf64_Sym* sym = (const Elf64_Sym*)(file + sh[s].sh_offset);
        const char* names = (const char*)(file + sh[sh[s].sh_link].sh_offset);
        const size_t count = sh[s].sh_size / sizeof *sym;
        for (size_t i = 0; i < count && nranges < MAX_RANGES; i++) {
            if (ELF64_ST_TYPE(sym[i].st_info) != STT_FUNC || !sym[i].st_size) continue;
            for (int k = 0; k < nsites; k++)
                if (strstr(names + sym[i].st_name, site[k])) {
                    ranges[nranges].lo = base + sym[i].st_value;
                    ranges[nranges++].hi = base + sym[i].st_value + sym[i].st_size;
                    break;
                }
        }
    }
    munmap((void*)file, (size_t)st.st_size);
}

static void before_fork(void) {
    pthread_mutex_lock(&drop_lock);
    pthread_mutex_lock(&lock);
}
static void after_fork(void) {
    pthread_mutex_unlock(&lock);
    pthread_mutex_unlock(&drop_lock);
}

__attribute__((constructor)) static void start(void) {
    const char* d = getenv("POCKETFOUNDRY_COLD");
    if (!d || !*d) return;
    snprintf(dir, sizeof dir, "%s", d);
    const char* list = getenv("POCKETFOUNDRY_COLD_SITES");
    char all[600];
    snprintf(all, sizeof all, "%s", list ? list : SITES);
    for (char *save = NULL, *t = strtok_r(all, ",", &save); t && nsites < MAX_SITES; t = strtok_r(NULL, ",", &save))
        snprintf(site[nsites++], sizeof site[0], "%s", t);
    find_sites();
    fprintf(stderr, "Cold memory: %d of the game's functions send what they keep to %s\n", nranges, dir);
    if (!nranges) return;
    started = time(NULL);
    pthread_atfork(before_fork, after_fork, after_fork);
    on = 1;
    pthread_t thread;
    if (!pthread_create(&thread, NULL, dropper, NULL)) pthread_detach(thread);
}
