/*
  The game's glibc process can't load Android's libraries.
  With buffer swaps delayed, Factorio keeps its 60 updates a second and draws fewer frames. In a game it draws a frame
  an update, but menus, the map editor and a paused game draw as fast as they can (about 270 a second in the editor on
  a vivo X200 Ultra).

  Copyright (C) 2026 Pocket Foundry contributors. Released under the zlib licence, like SDL.
*/
#include "SDL_internal.h"

#ifdef SDL_POCKETFOUNDRY

#include "SDL_pocketfoundry.h"
#include "SDL_pocketfoundry_input.h"
#include "../audio/SDL_sysaudio.h"
#include "../joystick/SDL_joystick_c.h"

#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#define AUDIO_MAGIC "PFA1"
#define FRAMES_MAGIC "PFF3"
#define RECONNECT_MS 1000
#define GAME_UPS 60

/* SDL 3 drops its input and video categories' messages below errors unless SDL_LOGGING is set. */
static void POCKETFOUNDRY_Log(SDL_PRINTF_FORMAT_STRING const char *format, ...) SDL_PRINTF_VARARG_FUNC(1);
static void POCKETFOUNDRY_Log(SDL_PRINTF_FORMAT_STRING const char *format, ...)
{
    va_list args;

    va_start(args, format);
    flockfile(stderr);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
    funlockfile(stderr);
    va_end(args);
}

/* System.nanoTime's clock, which the app's FrameCounter compares the stamps with; SDL_GetTicksNS starts with SDL. */
static Uint64 POCKETFOUNDRY_Now(void)
{
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (Uint64)now.tv_sec * SDL_NS_PER_SECOND + (Uint64)now.tv_nsec;
}

static int POCKETFOUNDRY_Connect(const char *path)
{
    struct sockaddr_un addr;
    int fd;

    if (!path || SDL_strlen(path) >= sizeof(addr.sun_path)) {
        return -1;
    }
    SDL_zero(addr);
    addr.sun_family = AF_UNIX;
    SDL_strlcpy(addr.sun_path, path, sizeof(addr.sun_path));

    fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) {
        return -1;
    }
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static bool POCKETFOUNDRY_SendAll(int fd, const void *data, size_t len)
{
    const Uint8 *p = (const Uint8 *)data;
    while (len > 0) {
        const ssize_t n = send(fd, p, len, MSG_NOSIGNAL);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            return false;
        }
        p += n;
        len -= (size_t)n;
    }
    return true;
}

static bool POCKETFOUNDRY_RecvAll(int fd, void *data, size_t len)
{
    Uint8 *p = (Uint8 *)data;
    while (len > 0) {
        const ssize_t n = recv(fd, p, len, 0);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            return false;
        }
        p += n;
        len -= (size_t)n;
    }
    return true;
}

struct SDL_PrivateAudioData
{
    int fd;
    Uint8 *mixbuf;
};

static bool POCKETFOUNDRYAUDIO_WaitDevice(SDL_AudioDevice *device)
{
    return true;  // PlayDevice blocks until the app's AudioTrack has room
}

static bool POCKETFOUNDRYAUDIO_PlayDevice(SDL_AudioDevice *device, const Uint8 *buffer, int buffer_size)
{
    return POCKETFOUNDRY_SendAll(device->hidden->fd, buffer, (size_t)buffer_size);
}

static Uint8 *POCKETFOUNDRYAUDIO_GetDeviceBuf(SDL_AudioDevice *device, int *buffer_size)
{
    return device->hidden->mixbuf;
}

static void POCKETFOUNDRYAUDIO_CloseDevice(SDL_AudioDevice *device)
{
    if (device->hidden) {
        if (device->hidden->fd >= 0) {
            close(device->hidden->fd);
        }
        SDL_free(device->hidden->mixbuf);
        SDL_free(device->hidden);
        device->hidden = NULL;
    }
}

static bool POCKETFOUNDRYAUDIO_OpenDevice(SDL_AudioDevice *device)
{
    const char *path = SDL_getenv("POCKETFOUNDRY_AUDIO");
    Uint8 header[12];
    int sndbuf;

    device->hidden = (struct SDL_PrivateAudioData *)SDL_calloc(1, sizeof(*device->hidden));
    if (!device->hidden) {
        return false;
    }
    device->hidden->fd = POCKETFOUNDRY_Connect(path);
    if (device->hidden->fd < 0) {
        return SDL_SetError("Pocket Foundry audio: can't connect to %s", path ? path : "(POCKETFOUNDRY_AUDIO unset)");
    }

    // Android's native mix format.
    device->spec.format = SDL_AUDIO_F32LE;
    device->spec.channels = 2;
    device->spec.freq = 48000;
    SDL_UpdatedAudioDeviceFormat(device);

    // A large socket buffer puts sound out of sync with the game.
    sndbuf = device->buffer_size * 2;
    setsockopt(device->hidden->fd, SOL_SOCKET, SO_SNDBUF, &sndbuf, sizeof(sndbuf));

    SDL_memcpy(header, AUDIO_MAGIC, 4);
    SDL_memcpy(header + 4, &device->spec.freq, 4);
    SDL_memcpy(header + 8, &device->spec.channels, 4);
    if (!POCKETFOUNDRY_SendAll(device->hidden->fd, header, sizeof(header))) {
        return SDL_SetError("Pocket Foundry audio: the app closed the connection");
    }

    device->hidden->mixbuf = (Uint8 *)SDL_malloc(device->buffer_size);
    if (!device->hidden->mixbuf) {
        return false;
    }
    SDL_memset(device->hidden->mixbuf, device->silence_value, device->buffer_size);
    return true;
}

static void POCKETFOUNDRYAUDIO_DetectDevices(SDL_AudioDevice **default_playback, SDL_AudioDevice **default_recording)
{
    *default_playback = SDL_AddAudioDevice(false, DEFAULT_PLAYBACK_DEVNAME, NULL, (void *)0x1);
}

static bool POCKETFOUNDRYAUDIO_Init(SDL_AudioDriverImpl *impl)
{
    impl->OpenDevice = POCKETFOUNDRYAUDIO_OpenDevice;
    impl->WaitDevice = POCKETFOUNDRYAUDIO_WaitDevice;
    impl->PlayDevice = POCKETFOUNDRYAUDIO_PlayDevice;
    impl->GetDeviceBuf = POCKETFOUNDRYAUDIO_GetDeviceBuf;
    impl->CloseDevice = POCKETFOUNDRYAUDIO_CloseDevice;
    impl->DetectDevices = POCKETFOUNDRYAUDIO_DetectDevices;
    return true;
}

AudioBootStrap POCKETFOUNDRYAUDIO_bootstrap = {
    .name = "pocketfoundry",
    .desc = "Pocket Foundry (Android app)",
    .init = POCKETFOUNDRYAUDIO_Init,
    .demand_only = true,
};

static SDL_Thread *input_thread;
static SDL_Semaphore *input_wakeup;
static SDL_AtomicInt input_quitting;
static SDL_AtomicInt input_fd;

static bool SDLCALL POCKETFOUNDRY_Rumble(void *userdata, Uint16 low_frequency_rumble, Uint16 high_frequency_rumble)
{
    // SDL calls Rumble with the joystick lock held.
    const int fd = SDL_GetAtomicInt(&input_fd);
    Uint8 message[POCKETFOUNDRY_MESSAGE_SIZE];

    POCKETFOUNDRY_Message(message, POCKETFOUNDRY_RUMBLE, 0, SDL_max(low_frequency_rumble, high_frequency_rumble) >> 1);
    if (fd < 0) {
        return SDL_SetError("Pocket Foundry gamepad is unplugged");
    }
    send(fd, message, sizeof(message), MSG_NOSIGNAL | MSG_DONTWAIT);
    return true;
}

void SDL_POCKETFOUNDRY_TextInput(bool on)
{
    Uint8 message[POCKETFOUNDRY_MESSAGE_SIZE];
    int fd;

    POCKETFOUNDRY_Message(message, POCKETFOUNDRY_TEXT_INPUT, on ? 1 : 0, 0);
    POCKETFOUNDRY_Log("text input %s", on ? "on" : "off");
    // The input thread closes the socket after clearing input_fd under this lock, and its number can be reused.
    SDL_LockJoysticks();
    fd = SDL_GetAtomicInt(&input_fd);
    if (fd >= 0) {
        send(fd, message, sizeof(message), MSG_NOSIGNAL | MSG_DONTWAIT);
    }
    SDL_UnlockJoysticks();
}

static bool POCKETFOUNDRY_RunGamepad(int fd)
{
    SDL_VirtualJoystickDesc desc;
    SDL_JoystickID id;
    SDL_Joystick *joystick;
    Uint8 message[POCKETFOUNDRY_MESSAGE_SIZE];

    SDL_INIT_INTERFACE(&desc);
    desc.type = SDL_JOYSTICK_TYPE_GAMEPAD;
    desc.vendor_id = 0x045e;  // games show Xbox button glyphs for an Xbox Series controller
    desc.product_id = 0x0b12;
    desc.naxes = SDL_GAMEPAD_AXIS_COUNT;
    desc.nbuttons = SDL_GAMEPAD_BUTTON_DPAD_RIGHT + 1;
    desc.axis_mask = (1u << desc.naxes) - 1;
    desc.button_mask = (1u << desc.nbuttons) - 1;
    desc.name = "Pocket Foundry controller";
    desc.Rumble = POCKETFOUNDRY_Rumble;

    id = SDL_AttachVirtualJoystick(&desc);
    if (!id) {
        POCKETFOUNDRY_Log("Pocket Foundry gamepad: attach failed: %s", SDL_GetError());
        return false;
    }
    joystick = SDL_OpenJoystick(id);
    if (!joystick) {
        POCKETFOUNDRY_Log("Pocket Foundry gamepad: open failed: %s", SDL_GetError());
    } else {
        POCKETFOUNDRY_Log("Pocket Foundry gamepad plugged in");
        SDL_LockJoysticks();
        SDL_SetAtomicInt(&input_fd, fd);
        SDL_UnlockJoysticks();

        // StopInput may run before input_fd is set.
        while (!SDL_GetAtomicInt(&input_quitting) && POCKETFOUNDRY_RecvAll(fd, message, sizeof(message))) {
            const Sint16 value = POCKETFOUNDRY_MessageValue(message);
            if (message[0] == POCKETFOUNDRY_BUTTON) {
                SDL_SetJoystickVirtualButton(joystick, message[1], value != 0);
            } else if (message[0] == POCKETFOUNDRY_AXIS) {
                SDL_SetJoystickVirtualAxis(joystick, message[1], value);
            }
        }

        SDL_LockJoysticks();
        SDL_SetAtomicInt(&input_fd, -1);
        SDL_UnlockJoysticks();
        SDL_CloseJoystick(joystick);
        POCKETFOUNDRY_Log("Pocket Foundry gamepad unplugged");
    }
    SDL_DetachVirtualJoystick(id);
    return joystick != NULL;
}

static int SDLCALL POCKETFOUNDRY_InputThread(void *data)
{
    const char *path = (const char *)data;

    while (!SDL_GetAtomicInt(&input_quitting)) {
        const int fd = POCKETFOUNDRY_Connect(path);
        const bool ran = fd >= 0 && POCKETFOUNDRY_RunGamepad(fd);
        if (fd >= 0) {
            close(fd);
        }
        if (!ran) {
            SDL_WaitSemaphoreTimeout(input_wakeup, RECONNECT_MS);
        }
    }
    SDL_free(data);
    return 0;
}

void SDL_POCKETFOUNDRY_StartInput(void)
{
    const char *path = SDL_getenv("POCKETFOUNDRY_INPUT");

    if (!path || input_thread) {
        return;
    }
    SDL_SetAtomicInt(&input_quitting, 0);
    SDL_SetAtomicInt(&input_fd, -1);
    input_wakeup = SDL_CreateSemaphore(0);
    input_thread = SDL_CreateThread(POCKETFOUNDRY_InputThread, "PocketFoundryInput", SDL_strdup(path));
}

void SDL_POCKETFOUNDRY_StopInput(void)
{
    int fd;

    if (!input_thread) {
        return;
    }
    SDL_SetAtomicInt(&input_quitting, 1);
    SDL_SignalSemaphore(input_wakeup);
    SDL_LockJoysticks();
    fd = SDL_GetAtomicInt(&input_fd);
    if (fd >= 0) {
        shutdown(fd, SHUT_RDWR);
    }
    SDL_UnlockJoysticks();
    SDL_WaitThread(input_thread, NULL);
    input_thread = NULL;
    SDL_DestroySemaphore(input_wakeup);
    input_wakeup = NULL;
}

static int POCKETFOUNDRY_ReadFrameRate(const char *path)
{
    char text[8];
    ssize_t n;
    int fps;
    int fd = open(path, O_RDONLY | O_CLOEXEC);

    if (fd < 0) {
        return 0;
    }
    n = read(fd, text, sizeof(text) - 1);
    close(fd);
    if (n <= 0) {
        return 0;
    }
    text[n] = '\0';
    fps = SDL_atoi(text);
    return fps > 0 ? fps : 0;
}

static int paced_fps;

void SDL_POCKETFOUNDRY_PaceFrame(void)
{
    static const char *path;
    static bool looked;
    int fps = paced_fps;
    static Uint64 checked, next;
    Uint64 now, interval;

    if (!looked) {
        path = SDL_getenv("POCKETFOUNDRY_FRAME_RATE");
        looked = true;
    }
    if (!path) {
        return;
    }
    now = POCKETFOUNDRY_Now();
    if (!checked || now - checked >= SDL_NS_PER_SECOND) {
        int wanted = POCKETFOUNDRY_ReadFrameRate(path);
        if (wanted != fps) {
            POCKETFOUNDRY_Log("Pocket Foundry frame rate: %s", wanted ? "capped" : "free");
            fps = paced_fps = wanted;
        }
        checked = now;
    }
    if (!fps) {
        next = 0;
        return;
    }
    interval = SDL_NS_PER_SECOND / fps;
    if (next > now) {
        SDL_DelayPrecise(next - now);
        now = POCKETFOUNDRY_Now();
    }
    next = (next && now < next + interval) ? next + interval : now + interval;
}

// The app's FrameCounter reads it at these offsets.
struct FrameStamp
{
    char magic[4];
    Uint32 frames;
    Sint64 swapped_ns;
    Uint32 sequence;
    Uint32 phone_boosts;
    Uint32 longest_frame_us;
    Uint32 unused;
};

SDL_COMPILE_TIME_ASSERT(frame_stamp, sizeof(struct FrameStamp) == 32);

#define FPSGO_UNOPENED (-1)
#define FPSGO_NONE (-2)
static int fpsgo = FPSGO_UNOPENED;

void SDL_POCKETFOUNDRY_CountFrame(void)
{
    static bool looked;
    static struct FrameStamp *stamp;
    static Sint64 last_ns, second_ns, longest_ns;
    Sint64 now_ns;
    Uint32 longest_us = 0;
    bool second;

    if (!looked) {
        const char *path = SDL_getenv("POCKETFOUNDRY_FRAMES");
        looked = true;
        if (path) {
            int fd = open(path, O_RDWR | O_CREAT | O_CLOEXEC, 0600);
            if (fd >= 0) {
                void *map = ftruncate(fd, sizeof(*stamp)) == 0 ?
                    mmap(NULL, sizeof(*stamp), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0) : MAP_FAILED;
                close(fd);
                if (map != MAP_FAILED) {
                    stamp = (struct FrameStamp *)map;
                    SDL_memset(stamp, 0, sizeof(*stamp));
                    SDL_memcpy(stamp->magic, FRAMES_MAGIC, 4);
                }
            }
        }
    }
    if (stamp) {
        now_ns = (Sint64)POCKETFOUNDRY_Now();
        if (last_ns && now_ns - last_ns > longest_ns) {
            longest_ns = now_ns - last_ns;
        }
        last_ns = now_ns;
        if (!second_ns) {
            second_ns = now_ns;
        }
        second = now_ns - second_ns >= SDL_NS_PER_SECOND;
        if (second) {
            longest_us = (Uint32)SDL_min(SDL_NS_TO_US(longest_ns), (Sint64)0xFFFFFFFF);
            longest_ns = 0;
            second_ns = now_ns;
        }
        // The app could pair one frame's count with another's time.
        __atomic_add_fetch(&stamp->sequence, 1, __ATOMIC_ACQ_REL);
        __atomic_store_n(&stamp->swapped_ns, now_ns, __ATOMIC_RELAXED);
        __atomic_add_fetch(&stamp->frames, 1, __ATOMIC_RELAXED);
        __atomic_store_n(&stamp->phone_boosts, fpsgo >= 0 ? 1 : 0, __ATOMIC_RELAXED);
        if (second) {
            __atomic_store_n(&stamp->longest_frame_us, longest_us, __ATOMIC_RELAXED);
        }
        __atomic_add_fetch(&stamp->sequence, 1, __ATOMIC_RELEASE);
    }
}

/*
 * The game's glibc process can't link Android's libraries, but libhybris loads them as Mesa's Turnip patch does for
 * hardware buffers.
 */
typedef struct APerformanceHintManager APerformanceHintManager;
typedef struct APerformanceHintSession APerformanceHintSession;

#define HINT_THREADS_MAX 256
#define HINT_THREADS_EVERY 300

static struct
{
    APerformanceHintManager *(*get_manager)(void);
    APerformanceHintSession *(*create)(APerformanceHintManager *, const int32_t *, size_t, int64_t);
    int (*report)(APerformanceHintSession *, int64_t);
    int (*update_target)(APerformanceHintSession *, int64_t);
    int (*set_threads)(APerformanceHintSession *, const pid_t *, size_t); // Android 14
    APerformanceHintSession *session;
    int64_t target_ns;
    Uint64 work_started_ns;
    unsigned frames;
    size_t thread_count;
    pid_t threads[HINT_THREADS_MAX];
} hints;

static size_t POCKETFOUNDRY_Threads(pid_t *tids, size_t most)
{
    size_t count = 0;
    struct dirent *entry;
    DIR *dir = opendir("/proc/self/task");

    if (!dir) {
        return 0;
    }
    while (count < most && (entry = readdir(dir))) {
        if (entry->d_name[0] != '.') {
            tids[count++] = (pid_t)SDL_atoi(entry->d_name);
        }
    }
    closedir(dir);
    return count;
}

static int64_t POCKETFOUNDRY_Target(void)
{
    return (int64_t)(SDL_NS_PER_SECOND / (paced_fps ? paced_fps : GAME_UPS));
}

/* Android refuses a list of threads with one that has just ended. */
static void POCKETFOUNDRY_JoinThreads(void)
{
    pid_t tids[HINT_THREADS_MAX];
    size_t count;

    if (!hints.set_threads) {
        return;
    }
    count = POCKETFOUNDRY_Threads(tids, HINT_THREADS_MAX);
    if (count == hints.thread_count && SDL_memcmp(tids, hints.threads, count * sizeof(pid_t)) == 0) {
        return;
    }
    if (hints.set_threads(hints.session, tids, count) == 0) {
        hints.thread_count = count;
        SDL_memcpy(hints.threads, tids, count * sizeof(pid_t));
    }
}

static void POCKETFOUNDRY_OpenHints(void)
{
    const char *path = SDL_getenv("POCKETFOUNDRY_HINTS");
    void *common, *android = NULL;
    void *(*android_open)(const char *, int) = NULL;
    void *(*android_sym)(void *, const char *) = NULL;
    APerformanceHintManager *manager;
    int32_t self;

    if (!path || !*path) {
        return;
    }
    common = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
    if (common) {
        *(void **)&android_open = dlsym(common, "android_dlopen");
        *(void **)&android_sym = dlsym(common, "android_dlsym");
    }
    if (android_open && android_sym) {
        android = android_open("libandroid.so", RTLD_NOW);
    }
    if (!android) {
        POCKETFOUNDRY_Log("Pocket Foundry performance hints: no libandroid through %s", path);
        return;
    }
    *(void **)&hints.get_manager = android_sym(android, "APerformanceHint_getManager");
    *(void **)&hints.create = android_sym(android, "APerformanceHint_createSession");
    *(void **)&hints.report = android_sym(android, "APerformanceHint_reportActualWorkDuration");
    *(void **)&hints.update_target = android_sym(android, "APerformanceHint_updateTargetWorkDuration");
    *(void **)&hints.set_threads = android_sym(android, "APerformanceHint_setThreads");
    manager = hints.get_manager ? hints.get_manager() : NULL;
    if (!manager || !hints.create || !hints.report || !hints.update_target) {
        POCKETFOUNDRY_Log("Pocket Foundry performance hints: Android has none here");
        return;
    }
    // Factorio starts and ends threads as it loads, so a list of them made now may already be refused.
    self = (int32_t)syscall(SYS_gettid);
    hints.target_ns = POCKETFOUNDRY_Target();
    hints.session = hints.create(manager, &self, 1, hints.target_ns);
    if (!hints.session) {
        POCKETFOUNDRY_Log("Pocket Foundry performance hints: Android refused a session");
        return;
    }
    hints.thread_count = 1;
    hints.threads[0] = self;
    POCKETFOUNDRY_JoinThreads();
    POCKETFOUNDRY_Log("Pocket Foundry performance hints: on, %d threads, a frame every %lld us",
                      (int)hints.thread_count, (long long)SDL_NS_TO_US(hints.target_ns));
}

void SDL_POCKETFOUNDRY_FrameWorked(void)
{
    static bool opened;
    Uint64 now;
    int64_t target;

    if (!opened) {
        opened = true;
        POCKETFOUNDRY_OpenHints();
    }
    if (!hints.session || !hints.work_started_ns) {
        return;
    }
    now = POCKETFOUNDRY_Now();
    target = POCKETFOUNDRY_Target();
    if (target != hints.target_ns) {
        hints.target_ns = target;
        hints.update_target(hints.session, target);
    }
    // A frame longer than a second is a load or a pause.
    if (now - hints.work_started_ns < SDL_NS_PER_SECOND) {
        hints.report(hints.session, (int64_t)(now - hints.work_started_ns));
    }
    if (++hints.frames >= HINT_THREADS_EVERY) {
        hints.frames = 0;
        POCKETFOUNDRY_JoinThreads();
    }
}

/*
 * The game's frames reach the screen through the app's view, in the app's process, and MediaTek's FPSGO doesn't
 * follow a renderer's waits into another process. Android's libgui tells it of each buffer's queue and dequeue on these
 * phones (MediaTek's perfctl.cpp), and every app may (MediaTek's sepolicy, for appdomain). On a Xiaomi 12T, whose phone
 * ignores performance hints, a heavy map went from 18 to 57-59 FPS with its fast cores at 1.9 GHz. The kernel's layout
 * (drivers/misc/mediatek/performance/perf_ioctl).
 */
struct FpsgoPackage
{
    Uint32 tid;
    Uint32 start;
    Uint64 buffer_queue;
    Uint64 frame;
    Sint32 to_compositor;
    Uint64 identifier;
};

SDL_COMPILE_TIME_ASSERT(fpsgo_package, sizeof(struct FpsgoPackage) == 40);

#define FPSGO_QUEUE _IOW('g', 1, struct FpsgoPackage)
#define FPSGO_DEQUEUE _IOW('g', 3, struct FpsgoPackage)
#define FPSGO_QUEUE_CONNECT _IOW('g', 15, struct FpsgoPackage)
#define FPSGO_BQID _IOW('g', 16, struct FpsgoPackage)
#define FPSGO_FILE "/proc/perfmgr/perf_ioctl"
#define FPSGO_API_EGL 1

static bool POCKETFOUNDRY_Fpsgo(unsigned long request, Uint32 start)
{
    struct FpsgoPackage package;

    SDL_zero(package);
    package.tid = (Uint32)syscall(SYS_gettid);
    package.start = start;
    // Factorio draws to one window.
    package.identifier = 0x5046000000000000ULL | (Uint64)getpid();
    if (request == FPSGO_BQID) {
        package.buffer_queue = package.identifier;
        package.to_compositor = 1;
    }
    return ioctl(fpsgo, request, &package) == 0;
}

static void POCKETFOUNDRY_OpenFpsgo(void)
{
    const char *off = SDL_getenv("POCKETFOUNDRY_FPSGO");

    fpsgo = (off && SDL_strcmp(off, "0") == 0) ? FPSGO_NONE : open(FPSGO_FILE, O_RDONLY | O_CLOEXEC);
    if (fpsgo < 0) {
        fpsgo = FPSGO_NONE;
        return;
    }
    if (POCKETFOUNDRY_Fpsgo(FPSGO_BQID, 1) && POCKETFOUNDRY_Fpsgo(FPSGO_QUEUE_CONNECT, FPSGO_API_EGL)) {
        POCKETFOUNDRY_Log("Pocket Foundry FPSGO: on");
        return;
    }
    POCKETFOUNDRY_Log("Pocket Foundry FPSGO: refused (%s)", strerror(errno));
    close(fpsgo);
    fpsgo = FPSGO_NONE;
}

void SDL_POCKETFOUNDRY_FrameSwapping(void)
{
    if (fpsgo == FPSGO_UNOPENED) {
        POCKETFOUNDRY_OpenFpsgo();
    }
    if (fpsgo >= 0) {
        POCKETFOUNDRY_Fpsgo(FPSGO_QUEUE, 1);
    }
}

void SDL_POCKETFOUNDRY_FrameSwapped(void)
{
    if (fpsgo >= 0) {
        POCKETFOUNDRY_Fpsgo(FPSGO_QUEUE, 0);
        POCKETFOUNDRY_Fpsgo(FPSGO_DEQUEUE, 1);
        POCKETFOUNDRY_Fpsgo(FPSGO_DEQUEUE, 0);
    }
    if (hints.session) {
        hints.work_started_ns = POCKETFOUNDRY_Now();
    }
}

#endif
