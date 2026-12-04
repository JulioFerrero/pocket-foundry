// Factorio's trees take a pixel position from textureSize and turn it back into a place in the atlas with the size they
// know. The game's GPU compressor writes into the atlases itself.
#define _GNU_SOURCE
#define GL_GLEXT_PROTOTYPES
#include <GL/gl.h>
#include <GL/glext.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "gpu-memory.h"
#include "low-codec.h"
#include "low-shader.h"

#define MAX_UNITS 192

static void tell(const char* who, const char* format, va_list args) {
    char line[512];
    const int start = snprintf(line, sizeof line, "%s: ", who);
    vsnprintf(line + start, sizeof line - start - 1, format, args);
    strcat(line, "\n");
    fputs(line, stderr);
}

__attribute__((format(printf, 1, 2))) static void say(const char* format, ...) {
    va_list args;
    va_start(args, format);
    tell("Low sprites", format, args);
    va_end(args);
}

__attribute__((format(printf, 1, 2))) static void say_layer(const char* format, ...) {
    va_list args;
    va_start(args, format);
    tell("GL layer", format, args);
    va_end(args);
}

static int codec_of(GLenum format, enum codec* out) {
    switch (format) {
    case GL_COMPRESSED_RGB_S3TC_DXT1_EXT: case GL_COMPRESSED_SRGB_S3TC_DXT1_EXT: *out = BC1; return 1;
    case GL_COMPRESSED_RGBA_S3TC_DXT5_EXT: case GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT5_EXT: *out = BC3; return 1;
    case GL_COMPRESSED_RED_RGTC1: *out = BC4; return 1;
    case GL_COMPRESSED_RG_RGTC2: *out = BC5; return 1;
    default: return 0;
    }
}

static void* gl_library;
static void* egl_library;
static void* (*real_glXGetProcAddressARB)(const char*);
static void* (*real_eglGetProcAddress)(const char*);
static void* (*real_eglCreateContext)(void*, void*, void*, const int*);
static int through_egl;

#define EGL_FORWARDS(X) X(eglChooseConfig) X(eglCopyBuffers) X(eglCreatePbufferSurface) \
    X(eglCreatePixmapSurface) X(eglCreateWindowSurface) X(eglDestroyContext) X(eglDestroySurface) \
    X(eglGetConfigAttrib) X(eglGetConfigs) X(eglGetCurrentDisplay) X(eglGetCurrentSurface) X(eglGetDisplay) \
    X(eglGetError) X(eglInitialize) X(eglMakeCurrent) X(eglQueryContext) X(eglQueryString) X(eglQuerySurface) \
    X(eglSwapBuffers) X(eglTerminate) X(eglWaitGL) X(eglWaitNative) X(eglBindTexImage) X(eglReleaseTexImage) \
    X(eglSurfaceAttrib) X(eglSwapInterval) X(eglBindAPI) X(eglQueryAPI) X(eglCreatePbufferFromClientBuffer) \
    X(eglReleaseThread) X(eglWaitClient) X(eglGetCurrentContext) X(eglCreateSync) X(eglDestroySync) \
    X(eglClientWaitSync) X(eglGetSyncAttrib) X(eglCreateImage) X(eglDestroyImage) X(eglGetPlatformDisplay) \
    X(eglCreatePlatformWindowSurface) X(eglCreatePlatformPixmapSurface) X(eglWaitSync)

#define GLX_FORWARDS(X) X(glXChooseVisual) X(glXCreateContext) X(glXDestroyContext) X(glXMakeCurrent) \
    X(glXCopyContext) X(glXSwapBuffers) X(glXCreateGLXPixmap) X(glXDestroyGLXPixmap) X(glXQueryExtension) \
    X(glXQueryVersion) X(glXIsDirect) X(glXGetConfig) X(glXGetCurrentContext) X(glXGetCurrentDrawable) X(glXWaitGL) \
    X(glXWaitX) X(glXUseXFont) X(glXQueryExtensionsString) X(glXQueryServerString) X(glXGetClientString) \
    X(glXGetCurrentDisplay) X(glXChooseFBConfig) X(glXGetFBConfigAttrib) X(glXGetFBConfigs) \
    X(glXGetVisualFromFBConfig) X(glXCreateWindow) X(glXDestroyWindow) X(glXCreatePixmap) X(glXDestroyPixmap) \
    X(glXCreatePbuffer) X(glXDestroyPbuffer) X(glXQueryDrawable) X(glXCreateNewContext) X(glXMakeContextCurrent) \
    X(glXGetCurrentReadDrawable) X(glXQueryContext) X(glXSelectEvent) X(glXGetSelectedEvent)

// SDL loads this layer as its OpenGL and its EGL library and looks their functions up in it. On arm64 a tail jump hands
// any function its arguments.
#define FORWARD(name) \
    __attribute__((visibility("hidden"))) void* forward_##name; \
    __asm__(".text\n.globl " #name "\n.type " #name ", %function\n" #name ":\n" \
            "  adrp x16, forward_" #name "\n  ldr x16, [x16, #:lo12:forward_" #name "]\n  br x16\n" \
            ".size " #name ", .-" #name "\n");
EGL_FORWARDS(FORWARD)
GLX_FORWARDS(FORWARD)

// SDL looks in the OpenGL library first through EGL, and asks glXGetProcAddress first through GLX. MobileGlues' EGL
// shim gives Android's stubs for some of its names, which do nothing.
static void* real_gl(const char* name) {
    void* found = NULL;
    if (through_egl) {
        if (gl_library) found = dlsym(gl_library, name);
        if (!found && real_eglGetProcAddress) found = real_eglGetProcAddress(name);
    } else {
        if (real_glXGetProcAddressARB) found = real_glXGetProcAddressARB(name);
        if (!found && gl_library) found = dlsym(gl_library, name);
    }
    return found;
}

static int halving;
static const char* memory_file;

__attribute__((constructor)) static void open_real(void) {
    const char* gl = getenv("POCKETFOUNDRY_LOW_GL");
    const char* egl = getenv("POCKETFOUNDRY_LOW_EGL");
    gl_library = dlopen(gl && *gl ? gl : "libGL.so.1", RTLD_NOW | RTLD_LOCAL);
    egl_library = dlopen(egl && *egl ? egl : "libEGL.so.1", RTLD_NOW | RTLD_LOCAL);
    if (!gl_library) say_layer("no OpenGL library: %s", dlerror());
    if (gl_library) real_glXGetProcAddressARB = dlsym(gl_library, "glXGetProcAddressARB");
    if (egl_library) real_eglGetProcAddress = dlsym(egl_library, "eglGetProcAddress");
#define RESOLVE_EGL(name) forward_##name = egl_library ? dlsym(egl_library, #name) : NULL; \
    if (!forward_##name && real_eglGetProcAddress) forward_##name = real_eglGetProcAddress(#name);
#define RESOLVE_GLX(name) forward_##name = gl_library ? dlsym(gl_library, #name) : NULL; \
    if (!forward_##name && real_glXGetProcAddressARB) forward_##name = real_glXGetProcAddressARB(#name);
    EGL_FORWARDS(RESOLVE_EGL)
    real_eglCreateContext = egl_library ? dlsym(egl_library, "eglCreateContext") : NULL;
    if (!real_eglCreateContext && real_eglGetProcAddress)
        real_eglCreateContext = (__typeof__(real_eglCreateContext))real_eglGetProcAddress("eglCreateContext");
    GLX_FORWARDS(RESOLVE_GLX)
    const char* half = getenv("POCKETFOUNDRY_LOW_HALF");
    halving = half && !strcmp(half, "1");
    const char* file = getenv("POCKETFOUNDRY_GPU_MEMORY");
    memory_file = file && *file ? strdup(file) : NULL;
    say_layer("in front of %s and %s, GPU memory counted%s%s", gl && *gl ? gl : "libGL.so.1",
              egl && *egl ? egl : "libEGL.so.1", memory_file ? " into " : "", memory_file ? memory_file : "");
    if (halving) say("on");
}

#define HOOKS(X) \
    X(glActiveTexture) X(glBindTexture) X(glBindTextureUnit) X(glBindTextures) X(glCompressedTexSubImage2D) \
    X(glCompressedTextureSubImage2D) X(glGetTexLevelParameteriv) X(glGetTexLevelParameterfv) \
    X(glGetTextureLevelParameteriv) X(glGetTextureLevelParameterfv) X(glCopyImageSubData) X(glGetCompressedTexImage) \
    X(glGetCompressedTextureImage) X(glShaderSource) X(glAttachShader) X(glLinkProgram) X(glUseProgram) X(glUniform1i) \
    X(glUniform1iv) X(glProgramUniform1i) X(glProgramUniform1iv)
#define HALVED(X) X(glDeleteTextures) X(glTexStorage2D) X(glTextureStorage2D) X(glTexImage2D) X(glCompressedTexImage2D)
#define COUNTS(X) \
    X(glCreateTextures) X(glTexImage1D) X(glTexImage3D) X(glCompressedTexImage1D) X(glCompressedTexImage3D) \
    X(glCopyTexImage1D) X(glCopyTexImage2D) X(glTexImage2DMultisample) X(glTexImage3DMultisample) X(glTexStorage1D) \
    X(glTexStorage3D) X(glTexStorage2DMultisample) X(glTexStorage3DMultisample) X(glTextureStorage1D) \
    X(glTextureStorage3D) X(glTextureStorage2DMultisample) X(glTextureStorage3DMultisample) X(glGenerateMipmap) \
    X(glGenerateTextureMipmap) X(glBindBuffer) X(glBindBufferBase) X(glBindBufferRange) X(glBindVertexArray) \
    X(glBufferData) X(glBufferStorage) X(glNamedBufferData) X(glNamedBufferStorage) X(glDeleteBuffers) \
    X(glRenderbufferStorage) X(glRenderbufferStorageMultisample) X(glNamedRenderbufferStorage) \
    X(glNamedRenderbufferStorageMultisample) X(glDeleteRenderbuffers)
#define DRAWS(X) \
    X(glDrawArrays, (GLenum m, GLint f, GLsizei c), (m, f, c)) \
    X(glDrawArraysInstanced, (GLenum m, GLint f, GLsizei c, GLsizei n), (m, f, c, n)) \
    X(glDrawArraysInstancedBaseInstance, (GLenum m, GLint f, GLsizei c, GLsizei n, GLuint b), (m, f, c, n, b)) \
    X(glDrawArraysIndirect, (GLenum m, const void* i), (m, i)) \
    X(glMultiDrawArrays, (GLenum m, const GLint* f, const GLsizei* c, GLsizei n), (m, f, c, n)) \
    X(glMultiDrawArraysIndirect, (GLenum m, const void* i, GLsizei n, GLsizei s), (m, i, n, s)) \
    X(glDrawElements, (GLenum m, GLsizei c, GLenum t, const void* i), (m, c, t, i)) \
    X(glDrawElementsInstanced, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n), (m, c, t, i, n)) \
    X(glDrawElementsBaseVertex, (GLenum m, GLsizei c, GLenum t, const void* i, GLint v), (m, c, t, i, v)) \
    X(glDrawElementsInstancedBaseVertex, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLint v), \
      (m, c, t, i, n, v)) \
    X(glDrawElementsInstancedBaseInstance, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLuint b), \
      (m, c, t, i, n, b)) \
    X(glDrawElementsInstancedBaseVertexBaseInstance, \
      (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLint v, GLuint b), (m, c, t, i, n, v, b)) \
    X(glDrawRangeElements, (GLenum m, GLuint s, GLuint e, GLsizei c, GLenum t, const void* i), (m, s, e, c, t, i)) \
    X(glDrawRangeElementsBaseVertex, (GLenum m, GLuint s, GLuint e, GLsizei c, GLenum t, const void* i, GLint v), \
      (m, s, e, c, t, i, v)) \
    X(glDrawElementsIndirect, (GLenum m, GLenum t, const void* i), (m, t, i)) \
    X(glMultiDrawElements, (GLenum m, const GLsizei* c, GLenum t, const void* const* i, GLsizei n), (m, c, t, i, n)) \
    X(glMultiDrawElementsBaseVertex, \
      (GLenum m, const GLsizei* c, GLenum t, const void* const* i, GLsizei n, const GLint* v), (m, c, t, i, n, v)) \
    X(glMultiDrawElementsIndirect, (GLenum m, GLenum t, const void* i, GLsizei n, GLsizei s), (m, t, i, n, s))
#define OWN(X) X(glGetIntegerv) X(glMapBufferRange) X(glUnmapBuffer) X(glGetUniformLocation) X(glGetUniformiv) \
    X(glBufferSubData)

#define REAL(name) static __typeof__(name)* real_##name;
#define DRAW_REAL(name, params, args) REAL(name)
HOOKS(REAL)
HALVED(REAL)
COUNTS(REAL)
DRAWS(DRAW_REAL)
OWN(REAL)
#define HOOK(name) static __typeof__(name) hook_##name;
#define COUNT(name) static __typeof__(name) count_##name;
HOOKS(HOOK)
HALVED(HOOK)
HALVED(COUNT)
COUNTS(COUNT)

static pthread_once_t own_loaded = PTHREAD_ONCE_INIT;

static void resolve_own(void) {
#define RESOLVE(name) if (!real_##name) real_##name = real_gl(#name);
    OWN(RESOLVE)
    HOOKS(RESOLVE)
    HALVED(RESOLVE)
    COUNTS(RESOLVE)
}

static void load_own(void) { pthread_once(&own_loaded, resolve_own); }

#define HALF_FROM 1024

struct texture {
    int half;
    enum codec codec;
    GLenum format;
    GLsizei width, height;
    int levels;              // the game's last can be one too many at half
};

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct texture* textures;
static size_t texture_room;
static long full_bytes, half_bytes;
static int halved_count;

static void* grow(void* array, size_t* room, GLuint id, size_t size) {
    if (id < *room) return array;
    size_t next = *room ? *room : 256;
    while (next <= id) next *= 2;
    void* grown = realloc(array, size * next);
    if (!grown) return NULL;
    memset((char*)grown + size * *room, 0, size * (next - *room));
    *room = next;
    return grown;
}

static struct texture* texture_of(GLuint id, int make) {
    if (id >= texture_room) {
        struct texture* grown = make ? grow(textures, &texture_room, id, sizeof *textures) : NULL;
        if (!grown) return NULL;
        textures = grown;
    }
    return &textures[id];
}

static struct texture texture_copy(GLuint id) {
    pthread_mutex_lock(&lock);
    const struct texture* found = texture_of(id, 0);
    const struct texture t = found ? *found : (struct texture){0};
    pthread_mutex_unlock(&lock);
    return t;
}

static int is_half(GLuint id) { return texture_copy(id).half; }

static GLsizei blocks(GLsizei size) { return (size + 3) / 4; }

static GLenum texture_binding(GLenum target) {
    switch (texture_target(target)) {
    case GL_TEXTURE_1D: return GL_TEXTURE_BINDING_1D;
    case GL_TEXTURE_2D: return GL_TEXTURE_BINDING_2D;
    case GL_TEXTURE_3D: return GL_TEXTURE_BINDING_3D;
    case GL_TEXTURE_1D_ARRAY: return GL_TEXTURE_BINDING_1D_ARRAY;
    case GL_TEXTURE_2D_ARRAY: return GL_TEXTURE_BINDING_2D_ARRAY;
    case GL_TEXTURE_RECTANGLE: return GL_TEXTURE_BINDING_RECTANGLE;
    case GL_TEXTURE_CUBE_MAP: return GL_TEXTURE_BINDING_CUBE_MAP;
    case GL_TEXTURE_CUBE_MAP_ARRAY: return GL_TEXTURE_BINDING_CUBE_MAP_ARRAY;
    case GL_TEXTURE_2D_MULTISAMPLE: return GL_TEXTURE_BINDING_2D_MULTISAMPLE;
    case GL_TEXTURE_2D_MULTISAMPLE_ARRAY: return GL_TEXTURE_BINDING_2D_MULTISAMPLE_ARRAY;
    default: return 0;
    }
}

static GLuint bound_texture(GLenum target) {
    const GLenum binding = texture_binding(target);
    if (!binding) return 0;
    load_own();
    GLint id = 0;
    real_glGetIntegerv(binding, &id);
    return (GLuint)id;
}

static GLuint bound_2d(void) { return bound_texture(GL_TEXTURE_2D); }

struct group {
    GLuint texture;
    int level, x, y;
    uint8_t mask;
    uint8_t block[4][16];
    struct group* next;
};

#define GROUP_BUCKETS 65536
static struct group* groups[GROUP_BUCKETS];
static long uploads, halved_blocks, split_groups, buffer_uploads;
static double halving_seconds, buffer_seconds, write_seconds;

static unsigned group_hash(GLuint texture, int level, int x, int y) {
    return (texture * 2654435761u ^ (unsigned)level * 40503u ^ (unsigned)x * 73856093u ^ (unsigned)y * 19349663u) %
           GROUP_BUCKETS;
}

static void forget_groups(GLuint texture) {
    for (int b = 0; b < GROUP_BUCKETS; b++)
        for (struct group** g = &groups[b]; *g;) {
            if ((*g)->texture == texture) {
                struct group* gone = *g;
                *g = gone->next;
                free(gone);
                split_groups--;
            } else
                g = &(*g)->next;
        }
}

static void forget(GLuint id) {
    pthread_mutex_lock(&lock);
    struct texture* t = texture_of(id, 0);
    if (t && t->half) forget_groups(id);
    if (t) memset(t, 0, sizeof *t);
    pthread_mutex_unlock(&lock);
}

struct counted {
    int64_t bytes;
    int64_t level[MAX_LEVELS];
    uint8_t faces[MAX_LEVELS];
    GLenum target, format, type;
    GLsizei width, height, depth;
    int immutable;
};

struct tally {
    int64_t bytes;
    int objects;
};

static pthread_mutex_t count_lock = PTHREAD_MUTEX_INITIALIZER;
static struct counted** counted_textures;
static size_t counted_room;
static int64_t* buffer_sizes;
static size_t buffer_room;
static int64_t* renderbuffer_sizes;
static size_t renderbuffer_room;
static struct tally texture_tally, buffer_tally, renderbuffer_tally;

static void retally(struct tally* t, int64_t was, int64_t now) {
    t->bytes += now - was;
    t->objects += (now > 0) - (was > 0);
}

static int publish(int64_t bytes) {
    char temp[PATH_MAX], text[32];
    if (snprintf(temp, sizeof temp, "%s.new", memory_file) >= (int)sizeof temp) return 0;
    const int length = snprintf(text, sizeof text, "%lld\n", (long long)bytes);
    const int fd = open(temp, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return 0;
    const int whole = write(fd, text, length) == length;
    close(fd);
    return whole && !rename(temp, memory_file);
}

static void* write_memory(void* unused) {
    (void)unused;
    int64_t written = -1, logged = -1;
    int failed = 0;
    for (unsigned second = 1;; second++) {
        struct timespec one = {1, 0};
        nanosleep(&one, NULL);
        pthread_mutex_lock(&count_lock);
        const struct tally t = texture_tally, b = buffer_tally, r = renderbuffer_tally;
        pthread_mutex_unlock(&count_lock);
        const int64_t total = t.bytes + b.bytes + r.bytes;
        if (memory_file && total != written) {
            if (publish(total)) written = total;
            else if (!failed++) say_layer("%s can't be written: %s", memory_file, strerror(errno));
        }
        if (second % 10 == 0 && total >> 20 != logged >> 20) {
            say_layer("GPU memory counted: %lld MB, textures %lld MB in %d, buffers %lld MB in %d, renderbuffers %lld MB "
                      "in %d", (long long)total >> 20, (long long)t.bytes >> 20, t.objects, (long long)b.bytes >> 20,
                      b.objects, (long long)r.bytes >> 20, r.objects);
            logged = total;
        }
    }
    return NULL;
}

static pthread_once_t writer_started = PTHREAD_ONCE_INIT;

static void start_writer(void) {
    pthread_t writer;
    if (!pthread_create(&writer, NULL, write_memory, NULL)) pthread_detach(writer);
}

static void counted_now(void) { pthread_once(&writer_started, start_writer); }

static struct counted* counted_texture(GLuint id) {
    struct counted** grown = grow(counted_textures, &counted_room, id, sizeof *counted_textures);
    if (!grown) return NULL;
    counted_textures = grown;
    if (!grown[id]) grown[id] = calloc(1, sizeof **grown);
    return grown[id];
}

static int64_t level_bytes(const struct counted* t, int level) {
    return t->level[level] * __builtin_popcount(t->faces[level]);
}

static void count_level(GLuint id, GLenum target, GLint level, GLenum format, GLenum type, GLsizei width,
                        GLsizei height, GLsizei depth, int64_t bytes) {
    if (!id || level < 0 || level >= MAX_LEVELS) return;
    const int face = cube_face(target);
    pthread_mutex_lock(&count_lock);
    struct counted* t = counted_texture(id);
    if (t && !t->immutable) {
        const int64_t was = t->bytes;
        if (level == 0)
            t->target = texture_target(target), t->format = format, t->type = type, t->width = width,
            t->height = height, t->depth = depth;
        t->bytes -= level_bytes(t, level);
        t->level[level] = bytes;
        t->faces[level] |= 1 << (face > 0 ? face : 0);
        t->bytes += level_bytes(t, level);
        retally(&texture_tally, was, t->bytes);
    }
    pthread_mutex_unlock(&count_lock);
    counted_now();
}

static void count_image(GLuint id, GLenum target, GLint level, GLenum format, GLenum type, GLsizei width,
                        GLsizei height, GLsizei depth) {
    count_level(id, target, level, format, type, width, height, depth, image_bytes(format, type, width, height, depth));
}

static void count_storage(GLuint id, GLenum target, GLsizei levels, GLenum format, GLsizei width, GLsizei height,
                          GLsizei depth, GLsizei samples) {
    if (!id) return;
    const int64_t bytes = storage_bytes(target, levels, format, width, height, depth, samples);
    pthread_mutex_lock(&count_lock);
    struct counted* t = counted_texture(id);
    if (t && !t->immutable) {
        retally(&texture_tally, t->bytes, bytes);
        memset(t, 0, sizeof *t);
        t->bytes = bytes, t->immutable = 1, t->target = target, t->format = format, t->width = width,
        t->height = height, t->depth = depth;
    }
    pthread_mutex_unlock(&count_lock);
    counted_now();
}

// From level 0 to the last, as glGenerateMipmap makes them unless the game moved GL_TEXTURE_BASE_LEVEL or
// GL_TEXTURE_MAX_LEVEL: asking would wait for the driver under Mesa's glthread.
static void count_mipmaps(GLuint id) {
    pthread_mutex_lock(&count_lock);
    struct counted* t = id && id < counted_room ? counted_textures[id] : NULL;
    if (t && !t->immutable && t->faces[0] && t->target != GL_TEXTURE_2D_MULTISAMPLE &&
        t->target != GL_TEXTURE_2D_MULTISAMPLE_ARRAY) {
        const int64_t was = t->bytes;
        const int levels = full_levels(t->target, t->width, t->height, t->depth);
        for (int level = 1; level < levels; level++) {
            GLsizei w = t->width, h = t->height, d = t->depth;
            level_dims(t->target, level, &w, &h, &d);
            t->bytes -= level_bytes(t, level);
            t->level[level] = image_bytes(t->format, t->type, w, h, d);
            t->faces[level] = t->faces[0];
            t->bytes += level_bytes(t, level);
        }
        retally(&texture_tally, was, t->bytes);
    }
    pthread_mutex_unlock(&count_lock);
}

static GLenum created_target(GLuint id, GLenum guess) {
    pthread_mutex_lock(&count_lock);
    const struct counted* t = id < counted_room ? counted_textures[id] : NULL;
    const GLenum target = t && t->target ? t->target : guess;
    pthread_mutex_unlock(&count_lock);
    return target;
}

static void uncount_textures(GLsizei count, const GLuint* list) {
    pthread_mutex_lock(&count_lock);
    for (GLsizei i = 0; i < count; i++) {
        const GLuint id = list[i];
        if (!id || id >= counted_room || !counted_textures[id]) continue;
        retally(&texture_tally, counted_textures[id]->bytes, 0);
        free(counted_textures[id]);
        counted_textures[id] = NULL;
    }
    pthread_mutex_unlock(&count_lock);
}

static void count_sized(int64_t** sizes, size_t* room, struct tally* tally, GLuint id, int64_t bytes) {
    if (!id) return;
    pthread_mutex_lock(&count_lock);
    int64_t* grown = grow(*sizes, room, id, sizeof **sizes);
    if (grown) {
        *sizes = grown;
        retally(tally, grown[id], bytes);
        grown[id] = bytes;
    }
    pthread_mutex_unlock(&count_lock);
    counted_now();
}

// Read under the lock: another thread's count_sized can move the table.
static void uncount_sized(int64_t** table, const size_t* room, struct tally* tally, GLsizei count, const GLuint* list) {
    pthread_mutex_lock(&count_lock);
    int64_t* sizes = *table;
    for (GLsizei i = 0; i < count; i++)
        if (list[i] < *room && sizes[list[i]]) {
            retally(tally, sizes[list[i]], 0);
            sizes[list[i]] = 0;
        }
    pthread_mutex_unlock(&count_lock);
}

static void count_buffer(GLuint id, GLsizeiptr size) {
    count_sized(&buffer_sizes, &buffer_room, &buffer_tally, id, size > 0 ? size : 0);
}

static void count_renderbuffer(GLuint id, GLenum format, GLsizei samples, GLsizei width, GLsizei height) {
    const int64_t bytes = image_bytes(format, 0, width, height, 1) * (samples > 1 ? samples : 1);
    count_sized(&renderbuffer_sizes, &renderbuffer_room, &renderbuffer_tally, id, bytes);
}

#define BUFFER_TARGETS 14
#define ELEMENTS 0

static __thread GLuint bound_buffers[BUFFER_TARGETS];
static __thread unsigned buffers_known;

static int buffer_slot(GLenum target, GLenum* binding) {
    switch (target) {
    case GL_ELEMENT_ARRAY_BUFFER: *binding = GL_ELEMENT_ARRAY_BUFFER_BINDING; return ELEMENTS;
    case GL_ARRAY_BUFFER: *binding = GL_ARRAY_BUFFER_BINDING; return 1;
    case GL_PIXEL_PACK_BUFFER: *binding = GL_PIXEL_PACK_BUFFER_BINDING; return 2;
    case GL_PIXEL_UNPACK_BUFFER: *binding = GL_PIXEL_UNPACK_BUFFER_BINDING; return 3;
    case GL_UNIFORM_BUFFER: *binding = GL_UNIFORM_BUFFER_BINDING; return 4;
    case GL_TEXTURE_BUFFER: *binding = GL_TEXTURE_BUFFER_BINDING; return 5;
    case GL_TRANSFORM_FEEDBACK_BUFFER: *binding = GL_TRANSFORM_FEEDBACK_BUFFER_BINDING; return 6;
    case GL_COPY_READ_BUFFER: *binding = GL_COPY_READ_BUFFER_BINDING; return 7;
    case GL_COPY_WRITE_BUFFER: *binding = GL_COPY_WRITE_BUFFER_BINDING; return 8;
    case GL_DRAW_INDIRECT_BUFFER: *binding = GL_DRAW_INDIRECT_BUFFER_BINDING; return 9;
    case GL_SHADER_STORAGE_BUFFER: *binding = GL_SHADER_STORAGE_BUFFER_BINDING; return 10;
    case GL_DISPATCH_INDIRECT_BUFFER: *binding = GL_DISPATCH_INDIRECT_BUFFER_BINDING; return 11;
    case GL_QUERY_BUFFER: *binding = GL_QUERY_BUFFER_BINDING; return 12;
    case GL_ATOMIC_COUNTER_BUFFER: *binding = GL_ATOMIC_COUNTER_BUFFER_BINDING; return 13;
    default: return -1;
    }
}

static void bind_buffer(GLenum target, GLuint buffer) {
    GLenum binding;
    const int slot = buffer_slot(target, &binding);
    if (slot < 0) return;
    bound_buffers[slot] = buffer;
    buffers_known |= 1u << slot;
}

// A binding the thread hasn't seen made, from before its context was made current or a vertex array's element buffer,
// is asked once: Mesa's glthread waits for the driver to answer most glGetIntegerv.
static GLuint bound_buffer(GLenum target) {
    GLenum binding;
    const int slot = buffer_slot(target, &binding);
    if (slot < 0) return 0;
    if (!(buffers_known >> slot & 1)) {
        load_own();
        GLint id = 0;
        real_glGetIntegerv(binding, &id);
        bound_buffers[slot] = (GLuint)id;
        buffers_known |= 1u << slot;
    }
    return bound_buffers[slot];
}

static GLuint bound_renderbuffer(void) {
    load_own();
    GLint id = 0;
    real_glGetIntegerv(GL_RENDERBUFFER_BINDING, &id);
    return (GLuint)id;
}

static void* report(void* unused) {
    (void)unused;
    long last = -1;
    int still = 0;
    for (;;) {
        struct timespec ten = {10, 0};
        nanosleep(&ten, NULL);
        pthread_mutex_lock(&lock);
        // After 30 s without an upload the atlases are loaded, and 2x2s still waiting for the rest won't get it.
        still = uploads == last ? still + 1 : 0;
        if (still == 3)
            say("%d atlases kept at half: %ld MB of the game's -> %ld MB", halved_count, full_bytes >> 20,
                half_bytes >> 20);
        if (still == 3 && split_groups) {
            say("loading done: %ld 2x2s with nothing more to come let go", split_groups);
            for (int b = 0; b < GROUP_BUCKETS; b++)
                while (groups[b]) {
                    struct group* gone = groups[b];
                    groups[b] = gone->next;
                    free(gone);
                }
            split_groups = 0;
        }
        if (uploads != last)
            say("%ld uploads (%ld from a buffer, %.1f s reading them), %ld MB written at half; %.1f s halving, "
                "%.1f s of it writing; %ld 2x2s waiting for the rest", uploads, buffer_uploads, buffer_seconds,
                halved_blocks * 16 >> 20, halving_seconds, write_seconds, split_groups);
        last = uploads;
        pthread_mutex_unlock(&lock);
    }
    return NULL;
}

static int start_texture(GLuint id, GLenum format, GLsizei width, GLsizei height, int levels) {
    enum codec codec;
    const int half = id && codec_of(format, &codec) && width >= HALF_FROM && height >= 8;
    pthread_mutex_lock(&lock);
    struct texture* t = texture_of(id, 1);
    if (!t) {
        pthread_mutex_unlock(&lock);
        return 0;
    }
    if (t->half) forget_groups(id);
    memset(t, 0, sizeof *t);
    if (half) {
        t->half = 1, t->codec = codec, t->format = format, t->width = width, t->height = height;
        int most = 1;
        while ((width / 2) >> most || (height / 2) >> most) most++;
        t->levels = levels < most ? levels : most;
        long full = 0;
        for (int l = 0; l < levels && l < MAX_LEVELS; l++)
            full += (long)blocks(level_size(width, l)) * blocks(level_size(height, l)) * block_bytes(codec);
        full_bytes += full;
        half_bytes += full / 4;
        if (!halved_count++) {
            say("atlases from %d wide kept at half their width and height", HALF_FROM);
            pthread_t reporter;
            if (!pthread_create(&reporter, NULL, report, NULL)) pthread_detach(reporter);
        }
    }
    const int kept = half ? t->levels : 0;
    pthread_mutex_unlock(&lock);
    return kept;
}

static void write_blocks(const struct texture* t, int level, int x, int y, int width, int height, const uint8_t* data) {
    const GLsizei w = level_size(t->width / 2, level), h = level_size(t->height / 2, level);
    const GLsizei px = x * 4, py = y * 4;
    const GLsizei pw = (x + width) * 4 > w ? w - px : width * 4, ph = (y + height) * 4 > h ? h - py : height * 4;
    if (pw <= 0 || ph <= 0) return;
    real_glCompressedTexSubImage2D(GL_TEXTURE_2D, level, px, py, pw, ph, t->format,
                                   width * height * block_bytes(t->codec), data);
}

struct upload {
    const uint8_t* src;
    int x, y, width, height, size;
};

static const uint8_t* game_block(const struct upload* u, int bx, int by) {
    return u->src + ((size_t)(by - u->y) * u->width + (bx - u->x)) * u->size;
}

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

// The game uploads some 2x2s in parts: each part is halved with what came before, which is kept until the rest comes.
static int merge_group(GLuint id, int level, int gx, int gy, uint8_t here, uint8_t whole, const struct upload* u,
                       struct group* kept) {
    pthread_mutex_lock(&lock);
    const unsigned hash = group_hash(id, level, gx, gy);
    struct group** link = &groups[hash];
    while (*link && ((*link)->texture != id || (*link)->level != level || (*link)->x != gx || (*link)->y != gy))
        link = &(*link)->next;
    struct group* g = *link;
    if (!g) {
        g = calloc(1, sizeof *g);
        if (!g) {
            pthread_mutex_unlock(&lock);
            return 0;
        }
        g->texture = id, g->level = level, g->x = gx, g->y = gy;
        g->next = groups[hash];
        groups[hash] = g;
        link = &groups[hash];
        split_groups++;
    }
    for (int q = 0; q < 4; q++)
        if (here >> q & 1) memcpy(g->block[q], game_block(u, 2 * gx + (q & 1), 2 * gy + (q >> 1)), u->size);
    g->mask |= here;
    *kept = *g;
    if ((g->mask & whole) == whole) {
        *link = g->next;
        free(g);
        split_groups--;
    }
    pthread_mutex_unlock(&lock);
    return 1;
}

static int upload_half(GLuint id, const struct texture* t, int level, const struct upload* u) {
    if (level >= t->levels) return 1;
    const double started = now();
    const int game_w = blocks(level_size(t->width, level)), game_h = blocks(level_size(t->height, level));
    const int half_w = blocks(level_size(t->width / 2, level)), half_h = blocks(level_size(t->height / 2, level));
    int gx0 = u->x / 2, gy0 = u->y / 2, gx1 = (u->x + u->width + 1) / 2, gy1 = (u->y + u->height + 1) / 2;
    if (gx1 > half_w) gx1 = half_w;
    if (gy1 > half_h) gy1 = half_h;
    if (gx1 <= gx0 || gy1 <= gy0) return 1;
    const int w = gx1 - gx0, h = gy1 - gy0;
    uint8_t* out = malloc((size_t)w * h * u->size);
    if (!out) return 0;
    static const uint8_t clear[16] = {0};
    for (int gy = gy0; gy < gy1; gy++)
        for (int gx = gx0; gx < gx1; gx++) {
            uint8_t whole = 0, here = 0;
            for (int q = 0; q < 4; q++) {
                const int bx = 2 * gx + (q & 1), by = 2 * gy + (q >> 1);
                if (bx >= game_w || by >= game_h) continue;
                whole |= 1 << q;
                if (bx >= u->x && bx < u->x + u->width && by >= u->y && by < u->y + u->height) here |= 1 << q;
            }
            struct group kept;
            kept.mask = 0;
            if (here != whole && !merge_group(id, level, gx, gy, here, whole, u, &kept)) {
                free(out);
                return 0;
            }
            const uint8_t* four[4];
            for (int q = 0; q < 4; q++) {
                const int cx = 2 * gx + (q & 1) < game_w ? q & 1 : 0, cy = 2 * gy + (q >> 1) < game_h ? q >> 1 : 0;
                const int c = cy * 2 + cx;
                if (here >> c & 1) four[q] = game_block(u, 2 * gx + cx, 2 * gy + cy);
                else if (kept.mask >> c & 1) four[q] = kept.block[c];
                else four[q] = clear;
            }
            halve_blocks(t->codec, four, out + ((size_t)(gy - gy0) * w + (gx - gx0)) * u->size);
        }
    const double written = now();
    write_blocks(t, level, gx0, gy0, w, h, out);
    free(out);
    pthread_mutex_lock(&lock);
    write_seconds += now() - written;
    uploads++;
    halved_blocks += (long)w * h;
    halving_seconds += now() - started;
    pthread_mutex_unlock(&lock);
    return 1;
}

static int sub_image(GLuint id, GLint level, GLint x, GLint y, GLsizei width, GLsizei height, GLenum format,
                     GLsizei size, const void* data) {
    const struct texture t = texture_copy(id);
    if (!t.half) return 0;
    if (format != t.format || (x & 3) || (y & 3)) {
        say("an upload to atlas %u at %d,%d in format 0x%x left out", id, x, y, format);
        return 1;
    }
    struct upload u = {data, x / 4, y / 4, blocks(width), blocks(height), block_bytes(t.codec)};
    if (size < u.width * u.height * u.size) {
        static int told;
        if (!told++) say("an upload to atlas %u at %d,%d left out: %d bytes for %dx%d", id, x, y, size, width, height);
        return 1;
    }
    load_own();
    GLint unpack = 0;
    real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
    if (!unpack) return upload_half(id, &t, level, &u);
    const double started = now();
    const uint8_t* mapped = real_glMapBufferRange(GL_PIXEL_UNPACK_BUFFER, (GLintptr)data, size, GL_MAP_READ_BIT);
    if (!mapped) {
        say("atlas %u: its unpack buffer can't be read", id);
        return 1;
    }
    // The layer's own uploads read client memory, not the unpack buffer.
    uint8_t* copy = malloc(size);
    if (!copy) {
        real_glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
        return 0;
    }
    memcpy(copy, mapped, size);
    real_glUnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
    real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    pthread_mutex_lock(&lock);
    buffer_uploads++;
    buffer_seconds += now() - started;
    pthread_mutex_unlock(&lock);
    u.src = copy;
    const int done = upload_half(id, &t, level, &u);
    real_glBindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)unpack);
    free(copy);
    return done;
}

static __thread GLenum active_unit;
static __thread GLuint bound_units[MAX_UNITS];
static __thread GLuint current_program;

static void hook_glActiveTexture(GLenum unit) {
    active_unit = unit - GL_TEXTURE0;
    real_glActiveTexture(unit);
}

static void hook_glBindTexture(GLenum target, GLuint texture) {
    if (target == GL_TEXTURE_2D && active_unit < MAX_UNITS) bound_units[active_unit] = texture;
    real_glBindTexture(target, texture);
}

static void hook_glBindTextureUnit(GLuint unit, GLuint texture) {
    if (unit < MAX_UNITS) bound_units[unit] = texture;
    real_glBindTextureUnit(unit, texture);
}

static void hook_glBindTextures(GLuint first, GLsizei count, const GLuint* list) {
    for (GLsizei i = 0; i < count && first + i < MAX_UNITS; i++) bound_units[first + i] = list ? list[i] : 0;
    real_glBindTextures(first, count, list);
}

static void count_glDeleteTextures(GLsizei count, const GLuint* list) {
    uncount_textures(count, list);
    real_glDeleteTextures(count, list);
}

static void hook_glDeleteTextures(GLsizei count, const GLuint* list) {
    for (GLsizei i = 0; i < count; i++) forget(list[i]);
    count_glDeleteTextures(count, list);
}

static void count_glCreateTextures(GLenum target, GLsizei count, GLuint* list) {
    real_glCreateTextures(target, count, list);
    pthread_mutex_lock(&count_lock);
    for (GLsizei i = 0; i < count; i++) {
        struct counted* t = list[i] ? counted_texture(list[i]) : NULL;
        if (t) t->target = target;
    }
    pthread_mutex_unlock(&count_lock);
}

static void count_glTexStorage1D(GLenum target, GLsizei levels, GLenum format, GLsizei width) {
    count_storage(bound_texture(target), target, levels, format, width, 1, 1, 1);
    real_glTexStorage1D(target, levels, format, width);
}

static void count_glTexStorage2D(GLenum target, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    count_storage(bound_texture(target), target, levels, format, width, height, 1, 1);
    real_glTexStorage2D(target, levels, format, width, height);
}

static void hook_glTexStorage2D(GLenum target, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    const GLuint id = bound_texture(target);
    const int kept = target == GL_TEXTURE_2D && id ? start_texture(id, format, width, height, levels) : 0;
    if (kept) levels = kept, width /= 2, height /= 2;
    count_storage(id, target, levels, format, width, height, 1, 1);
    real_glTexStorage2D(target, levels, format, width, height);
}

static void count_glTexStorage3D(GLenum target, GLsizei levels, GLenum format, GLsizei width, GLsizei height,
                                 GLsizei depth) {
    count_storage(bound_texture(target), target, levels, format, width, height, depth, 1);
    real_glTexStorage3D(target, levels, format, width, height, depth);
}

static void count_glTexStorage2DMultisample(GLenum target, GLsizei samples, GLenum format, GLsizei width,
                                            GLsizei height, GLboolean fixed) {
    count_storage(bound_texture(target), target, 1, format, width, height, 1, samples);
    real_glTexStorage2DMultisample(target, samples, format, width, height, fixed);
}

static void count_glTexStorage3DMultisample(GLenum target, GLsizei samples, GLenum format, GLsizei width,
                                            GLsizei height, GLsizei depth, GLboolean fixed) {
    count_storage(bound_texture(target), target, 1, format, width, height, depth, samples);
    real_glTexStorage3DMultisample(target, samples, format, width, height, depth, fixed);
}

static void count_glTextureStorage1D(GLuint id, GLsizei levels, GLenum format, GLsizei width) {
    count_storage(id, created_target(id, GL_TEXTURE_1D), levels, format, width, 1, 1, 1);
    real_glTextureStorage1D(id, levels, format, width);
}

static void count_glTextureStorage2D(GLuint id, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    count_storage(id, created_target(id, GL_TEXTURE_2D), levels, format, width, height, 1, 1);
    real_glTextureStorage2D(id, levels, format, width, height);
}

static void hook_glTextureStorage2D(GLuint id, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    const GLenum target = created_target(id, GL_TEXTURE_2D);
    const int kept = target == GL_TEXTURE_2D ? start_texture(id, format, width, height, levels) : 0;
    if (kept) levels = kept, width /= 2, height /= 2;
    count_storage(id, target, levels, format, width, height, 1, 1);
    real_glTextureStorage2D(id, levels, format, width, height);
}

static void count_glTextureStorage3D(GLuint id, GLsizei levels, GLenum format, GLsizei width, GLsizei height,
                                     GLsizei depth) {
    count_storage(id, created_target(id, GL_TEXTURE_2D_ARRAY), levels, format, width, height, depth, 1);
    real_glTextureStorage3D(id, levels, format, width, height, depth);
}

static void count_glTextureStorage2DMultisample(GLuint id, GLsizei samples, GLenum format, GLsizei width,
                                                GLsizei height, GLboolean fixed) {
    count_storage(id, created_target(id, GL_TEXTURE_2D_MULTISAMPLE), 1, format, width, height, 1, samples);
    real_glTextureStorage2DMultisample(id, samples, format, width, height, fixed);
}

static void count_glTextureStorage3DMultisample(GLuint id, GLsizei samples, GLenum format, GLsizei width,
                                                GLsizei height, GLsizei depth, GLboolean fixed) {
    count_storage(id, created_target(id, GL_TEXTURE_2D_MULTISAMPLE_ARRAY), 1, format, width, height, depth, samples);
    real_glTextureStorage3DMultisample(id, samples, format, width, height, depth, fixed);
}

static void count_glTexImage1D(GLenum target, GLint level, GLint format, GLsizei width, GLint border,
                               GLenum data_format, GLenum type, const void* data) {
    count_image(bound_texture(target), target, level, (GLenum)format, type, width, 1, 1);
    real_glTexImage1D(target, level, format, width, border, data_format, type, data);
}

static void count_glTexImage2D(GLenum target, GLint level, GLint format, GLsizei width, GLsizei height, GLint border,
                               GLenum data_format, GLenum type, const void* data) {
    count_image(bound_texture(target), target, level, (GLenum)format, type, width, height, 1);
    real_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
}

static void hook_glTexImage2D(GLenum target, GLint level, GLint format, GLsizei width, GLsizei height, GLint border,
                              GLenum data_format, GLenum type, const void* data) {
    if (target != GL_TEXTURE_2D) {
        count_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
        return;
    }
    const GLuint id = bound_2d();
    enum codec codec;
    if (level == 0) {
        // The game makes an atlas in a BC format with no data and fills it later.
        const int bc = !data && codec_of((GLenum)format, &codec);
        if (start_texture(id, bc ? (GLenum)format : 0, width, height, MAX_LEVELS)) {
            count_image(id, target, 0, (GLenum)format, type, width / 2, height / 2, 1);
            real_glTexImage2D(target, 0, format, width / 2, height / 2, border, data_format, type, NULL);
            return;
        }
    } else {
        const struct texture t = texture_copy(id);
        if (t.half) {
            if (level < t.levels) {
                const GLsizei w = level_size(t.width / 2, level), h = level_size(t.height / 2, level);
                count_image(id, target, level, (GLenum)format, type, w, h, 1);
                real_glTexImage2D(target, level, format, w, h, border, data_format, type, NULL);
            }
            return;
        }
    }
    count_image(id, target, level, (GLenum)format, type, width, height, 1);
    real_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
}

static void count_glTexImage3D(GLenum target, GLint level, GLint format, GLsizei width, GLsizei height, GLsizei depth,
                               GLint border, GLenum data_format, GLenum type, const void* data) {
    count_image(bound_texture(target), target, level, (GLenum)format, type, width, height, depth);
    real_glTexImage3D(target, level, format, width, height, depth, border, data_format, type, data);
}

static void count_glTexImage2DMultisample(GLenum target, GLsizei samples, GLenum format, GLsizei width,
                                          GLsizei height, GLboolean fixed) {
    count_level(bound_texture(target), target, 0, format, 0, width, height, 1,
                image_bytes(format, 0, width, height, 1) * (samples > 1 ? samples : 1));
    real_glTexImage2DMultisample(target, samples, format, width, height, fixed);
}

static void count_glTexImage3DMultisample(GLenum target, GLsizei samples, GLenum format, GLsizei width,
                                          GLsizei height, GLsizei depth, GLboolean fixed) {
    count_level(bound_texture(target), target, 0, format, 0, width, height, depth,
                image_bytes(format, 0, width, height, depth) * (samples > 1 ? samples : 1));
    real_glTexImage3DMultisample(target, samples, format, width, height, depth, fixed);
}

static void count_glCompressedTexImage1D(GLenum target, GLint level, GLenum format, GLsizei width, GLint border,
                                         GLsizei size, const void* data) {
    count_level(bound_texture(target), target, level, format, 0, width, 1, 1, size);
    real_glCompressedTexImage1D(target, level, format, width, border, size, data);
}

static void count_glCompressedTexImage2D(GLenum target, GLint level, GLenum format, GLsizei width, GLsizei height,
                                         GLint border, GLsizei size, const void* data) {
    count_level(bound_texture(target), target, level, format, 0, width, height, 1, size);
    real_glCompressedTexImage2D(target, level, format, width, height, border, size, data);
}

static void hook_glCompressedTexImage2D(GLenum target, GLint level, GLenum format, GLsizei width, GLsizei height,
                                        GLint border, GLsizei size, const void* data) {
    if (target != GL_TEXTURE_2D) {
        count_glCompressedTexImage2D(target, level, format, width, height, border, size, data);
        return;
    }
    const GLuint id = bound_2d();
    if (level == 0) start_texture(id, format, width, height, MAX_LEVELS);
    const struct texture t = texture_copy(id);
    if (t.half) {
        if (level >= t.levels) return;
        const GLsizei w = level_size(t.width / 2, level), h = level_size(t.height / 2, level);
        const GLsizei kept = blocks(w) * blocks(h) * block_bytes(t.codec);
        count_level(id, target, level, format, 0, w, h, 1, kept);
        real_glCompressedTexImage2D(target, level, format, w, h, border, kept, NULL);
        load_own();
        GLint unpack = 0;
        real_glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
        // With an unpack buffer bound, data is an offset into it, and NULL is offset 0.
        if (data || unpack) sub_image(id, level, 0, 0, width, height, format, size, data);
        return;
    }
    count_level(id, target, level, format, 0, width, height, 1, size);
    real_glCompressedTexImage2D(target, level, format, width, height, border, size, data);
}

static void count_glCompressedTexImage3D(GLenum target, GLint level, GLenum format, GLsizei width, GLsizei height,
                                         GLsizei depth, GLint border, GLsizei size, const void* data) {
    count_level(bound_texture(target), target, level, format, 0, width, height, depth, size);
    real_glCompressedTexImage3D(target, level, format, width, height, depth, border, size, data);
}

static void count_glCopyTexImage1D(GLenum target, GLint level, GLenum format, GLint x, GLint y, GLsizei width,
                                   GLint border) {
    count_image(bound_texture(target), target, level, format, 0, width, 1, 1);
    real_glCopyTexImage1D(target, level, format, x, y, width, border);
}

static void count_glCopyTexImage2D(GLenum target, GLint level, GLenum format, GLint x, GLint y, GLsizei width,
                                   GLsizei height, GLint border) {
    count_image(bound_texture(target), target, level, format, 0, width, height, 1);
    real_glCopyTexImage2D(target, level, format, x, y, width, height, border);
}

static void count_glGenerateMipmap(GLenum target) {
    count_mipmaps(bound_texture(target));
    real_glGenerateMipmap(target);
}

static void count_glGenerateTextureMipmap(GLuint id) {
    count_mipmaps(id);
    real_glGenerateTextureMipmap(id);
}

static void count_glBindBuffer(GLenum target, GLuint buffer) {
    bind_buffer(target, buffer);
    real_glBindBuffer(target, buffer);
}

static void count_glBindBufferBase(GLenum target, GLuint index, GLuint buffer) {
    bind_buffer(target, buffer);
    real_glBindBufferBase(target, index, buffer);
}

static void count_glBindBufferRange(GLenum target, GLuint index, GLuint buffer, GLintptr offset, GLsizeiptr size) {
    bind_buffer(target, buffer);
    real_glBindBufferRange(target, index, buffer, offset, size);
}

static void count_glBindVertexArray(GLuint array) {
    buffers_known &= ~(1u << ELEMENTS);
    real_glBindVertexArray(array);
}

static void count_glBufferData(GLenum target, GLsizeiptr size, const void* data, GLenum usage) {
    count_buffer(bound_buffer(target), size);
    real_glBufferData(target, size, data, usage);
}

static void count_glBufferStorage(GLenum target, GLsizeiptr size, const void* data, GLbitfield flags) {
    count_buffer(bound_buffer(target), size);
    real_glBufferStorage(target, size, data, flags);
}

static void count_glNamedBufferData(GLuint buffer, GLsizeiptr size, const void* data, GLenum usage) {
    count_buffer(buffer, size);
    real_glNamedBufferData(buffer, size, data, usage);
}

static void count_glNamedBufferStorage(GLuint buffer, GLsizeiptr size, const void* data, GLbitfield flags) {
    count_buffer(buffer, size);
    real_glNamedBufferStorage(buffer, size, data, flags);
}

static void count_glDeleteBuffers(GLsizei count, const GLuint* list) {
    uncount_sized(&buffer_sizes, &buffer_room, &buffer_tally, count, list);
    for (GLsizei i = 0; i < count; i++)
        for (int slot = 0; slot < BUFFER_TARGETS; slot++)
            if (list[i] && bound_buffers[slot] == list[i]) bound_buffers[slot] = 0;
    real_glDeleteBuffers(count, list);
}

static void count_glRenderbufferStorage(GLenum target, GLenum format, GLsizei width, GLsizei height) {
    count_renderbuffer(bound_renderbuffer(), format, 1, width, height);
    real_glRenderbufferStorage(target, format, width, height);
}

static void count_glRenderbufferStorageMultisample(GLenum target, GLsizei samples, GLenum format, GLsizei width,
                                                   GLsizei height) {
    count_renderbuffer(bound_renderbuffer(), format, samples, width, height);
    real_glRenderbufferStorageMultisample(target, samples, format, width, height);
}

static void count_glNamedRenderbufferStorage(GLuint id, GLenum format, GLsizei width, GLsizei height) {
    count_renderbuffer(id, format, 1, width, height);
    real_glNamedRenderbufferStorage(id, format, width, height);
}

static void count_glNamedRenderbufferStorageMultisample(GLuint id, GLsizei samples, GLenum format, GLsizei width,
                                                        GLsizei height) {
    count_renderbuffer(id, format, samples, width, height);
    real_glNamedRenderbufferStorageMultisample(id, samples, format, width, height);
}

static void count_glDeleteRenderbuffers(GLsizei count, const GLuint* list) {
    uncount_sized(&renderbuffer_sizes, &renderbuffer_room, &renderbuffer_tally, count, list);
    real_glDeleteRenderbuffers(count, list);
}

static void hook_glCompressedTexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei width,
                                           GLsizei height, GLenum format, GLsizei size, const void* data) {
    if (target == GL_TEXTURE_2D && sub_image(bound_2d(), level, x, y, width, height, format, size, data)) return;
    real_glCompressedTexSubImage2D(target, level, x, y, width, height, format, size, data);
}

static void hook_glCompressedTextureSubImage2D(GLuint id, GLint level, GLint x, GLint y, GLsizei width,
                                               GLsizei height, GLenum format, GLsizei size, const void* data) {
    if (is_half(id)) {
        const GLuint was = bound_2d();
        real_glBindTexture(GL_TEXTURE_2D, id);
        const int done = sub_image(id, level, x, y, width, height, format, size, data);
        real_glBindTexture(GL_TEXTURE_2D, was);
        if (done) return;
    }
    real_glCompressedTextureSubImage2D(id, level, x, y, width, height, format, size, data);
}

static int game_size(GLuint id, GLint level, GLenum name, GLint* out) {
    const struct texture t = texture_copy(id);
    if (!t.half) return 0;
    const GLsizei w = level_size(t.width, level), h = level_size(t.height, level);
    switch (name) {
    case GL_TEXTURE_WIDTH: *out = w; return 1;
    case GL_TEXTURE_HEIGHT: *out = h; return 1;
    case GL_TEXTURE_COMPRESSED_IMAGE_SIZE: *out = blocks(w) * blocks(h) * block_bytes(t.codec); return 1;
    default: return 0;
    }
}

static void hook_glGetTexLevelParameteriv(GLenum target, GLint level, GLenum name, GLint* out) {
    if (target == GL_TEXTURE_2D && game_size(bound_2d(), level, name, out)) return;
    real_glGetTexLevelParameteriv(target, level, name, out);
}

static void hook_glGetTexLevelParameterfv(GLenum target, GLint level, GLenum name, GLfloat* out) {
    GLint size;
    if (target == GL_TEXTURE_2D && game_size(bound_2d(), level, name, &size)) {
        *out = (GLfloat)size;
        return;
    }
    real_glGetTexLevelParameterfv(target, level, name, out);
}

static void hook_glGetTextureLevelParameteriv(GLuint id, GLint level, GLenum name, GLint* out) {
    if (game_size(id, level, name, out)) return;
    real_glGetTextureLevelParameteriv(id, level, name, out);
}

static void hook_glGetTextureLevelParameterfv(GLuint id, GLint level, GLenum name, GLfloat* out) {
    GLint size;
    if (game_size(id, level, name, &size)) {
        *out = (GLfloat)size;
        return;
    }
    real_glGetTextureLevelParameterfv(id, level, name, out);
}

static void hook_glCopyImageSubData(GLuint src, GLenum src_target, GLint src_level, GLint sx, GLint sy, GLint sz,
                                    GLuint dst, GLenum dst_target, GLint dst_level, GLint dx, GLint dy, GLint dz,
                                    GLsizei width, GLsizei height, GLsizei depth) {
    if (is_half(src) || is_half(dst)) {
        static int told;
        if (!told++) say("a copy to or from an atlas kept at half left out (the game's GPU compressor is on?)");
        return;
    }
    real_glCopyImageSubData(src, src_target, src_level, sx, sy, sz, dst, dst_target, dst_level, dx, dy, dz, width,
                            height, depth);
}

// Factorio's fast start keeps the atlases on disk.
static int read_back(GLuint id, GLint level, void* out, GLsizei room) {
    const struct texture t = texture_copy(id);
    if (!t.half || level < 0 || t.levels < 1) return 0;
    load_own();
    const int size = block_bytes(t.codec);
    const int game_w = blocks(level_size(t.width, level)), game_h = blocks(level_size(t.height, level));
    const GLint kept = level < t.levels ? level : t.levels - 1;
    const int half_w = blocks(level_size(t.width / 2, kept)), half_h = blocks(level_size(t.height / 2, kept));
    const size_t want = (size_t)game_w * game_h * size;
    if (room >= 0 && (size_t)room < want) return 1;
    GLint pack = 0;
    real_glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack);
    // The driver's read fails without a word, and the game would keep what was in the buffer as its atlas.
    uint8_t* half = calloc((size_t)half_w * half_h, size);
    uint8_t* full = pack && half ? malloc(want) : out;
    if (!half || (pack && !full)) {
        free(half);
        return 0;
    }
    if (pack) real_glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    // MobileGlues has no DSA one, and the app's driver check finds this call right.
    if (real_glGetCompressedTexImage) {
        const GLuint was = bound_2d();
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, id);
        real_glGetCompressedTexImage(GL_TEXTURE_2D, kept, half);
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, was);
    } else
        real_glGetCompressedTextureImage(id, kept, half_w * half_h * size, half);
    for (int by = 0; by < game_h; by++)
        for (int bx = 0; bx < game_w; bx++) {
            int hx = bx / 2, hy = by / 2;
            if (hx >= half_w) hx = half_w - 1;
            if (hy >= half_h) hy = half_h - 1;
            double_block(t.codec, half + ((size_t)hy * half_w + hx) * size, (bx & 1) + 2 * (by & 1),
                         full + ((size_t)by * game_w + bx) * size);
        }
    free(half);
    if (pack) {
        real_glBindBuffer(GL_PIXEL_PACK_BUFFER, (GLuint)pack);
        real_glBufferSubData(GL_PIXEL_PACK_BUFFER, (GLintptr)out, want, full);
        free(full);
    }
    static int told;
    if (!told++) say("the game reads its atlases back (fast start): given at its own size");
    return 1;
}

static void hook_glGetCompressedTexImage(GLenum target, GLint level, void* out) {
    if (target == GL_TEXTURE_2D && read_back(bound_2d(), level, out, -1)) return;
    real_glGetCompressedTexImage(target, level, out);
}

static void hook_glGetCompressedTextureImage(GLuint id, GLint level, GLsizei size, void* out) {
    if (size >= 0 && read_back(id, level, out, size)) return;
    real_glGetCompressedTextureImage(id, level, size, out);
}

struct uniform {
    GLint sampler, shift, unit, last;
};

struct program {
    struct names samplers;
    int count;
    struct uniform* uniforms;
    int dirty;
};

static struct names* shader_samplers;
static size_t shader_room;
static struct program* programs;
static size_t program_room;

static void hook_glShaderSource(GLuint shader, GLsizei count, const GLchar* const* strings, const GLint* lengths) {
    struct text src = {0};
    for (GLsizei i = 0; i < count; i++)
        text_add(&src, strings[i], lengths && lengths[i] >= 0 ? (size_t)lengths[i] : strlen(strings[i]));
    struct names used = {0};
    char* changed = src.s && !src.failed ? rewrite_shader(src.s, &used) : NULL;
    pthread_mutex_lock(&lock);
    struct names* grown = grow(shader_samplers, &shader_room, shader, sizeof *shader_samplers);
    if (grown) {
        shader_samplers = grown;
        names_free(&shader_samplers[shader]);
        shader_samplers[shader] = used;
    } else {
        names_free(&used);
        free(changed);
        changed = NULL;
    }
    pthread_mutex_unlock(&lock);
    if (changed) {
        const GLchar* one[1] = {changed};
        real_glShaderSource(shader, 1, one, NULL);
        free(changed);
    } else
        real_glShaderSource(shader, count, strings, lengths);
    free(src.s);
}

static void hook_glAttachShader(GLuint program, GLuint shader) {
    pthread_mutex_lock(&lock);
    struct program* grown = grow(programs, &program_room, program, sizeof *programs);
    if (grown) programs = grown;
    if (grown && shader < shader_room)
        for (int i = 0; i < shader_samplers[shader].count; i++)
            names_add(&programs[program].samplers, shader_samplers[shader].name[i],
                      strlen(shader_samplers[shader].name[i]));
    pthread_mutex_unlock(&lock);
    real_glAttachShader(program, shader);
}

static void hook_glLinkProgram(GLuint program) {
    real_glLinkProgram(program);
    pthread_mutex_lock(&lock);
    if (program < program_room && programs[program].samplers.count) {
        load_own();
        struct program* p = &programs[program];
        free(p->uniforms);
        p->uniforms = calloc(p->samplers.count, sizeof *p->uniforms);
        p->count = 0;
        for (int i = 0; p->uniforms && i < p->samplers.count; i++) {
            char shift[160];
            snprintf(shift, sizeof shift, HALF_PREFIX "%s", p->samplers.name[i]);
            const GLint sampler = real_glGetUniformLocation(program, p->samplers.name[i]);
            const GLint location = real_glGetUniformLocation(program, shift);
            if (sampler >= 0 && location >= 0) p->uniforms[p->count++] = (struct uniform){sampler, location, -1, -1};
        }
        p->dirty = 1;
    }
    pthread_mutex_unlock(&lock);
}

static void hook_glUseProgram(GLuint program) {
    current_program = program;
    real_glUseProgram(program);
}

static void mark_units(GLuint program) {
    pthread_mutex_lock(&lock);
    if (program < program_room) programs[program].dirty = 1;
    pthread_mutex_unlock(&lock);
}

static void hook_glUniform1i(GLint location, GLint value) {
    mark_units(current_program);
    real_glUniform1i(location, value);
}

static void hook_glUniform1iv(GLint location, GLsizei count, const GLint* values) {
    mark_units(current_program);
    real_glUniform1iv(location, count, values);
}

static void hook_glProgramUniform1i(GLuint program, GLint location, GLint value) {
    mark_units(program);
    real_glProgramUniform1i(program, location, value);
}

static void hook_glProgramUniform1iv(GLuint program, GLint location, GLsizei count, const GLint* values) {
    mark_units(program);
    real_glProgramUniform1iv(program, location, count, values);
}

static void before_draw(void) {
    const GLuint program = current_program;
    pthread_mutex_lock(&lock);
    if (program < program_room && programs[program].count) {
        struct program* p = &programs[program];
        if (p->dirty) {
            load_own();
            for (int i = 0; i < p->count; i++)
                real_glGetUniformiv(program, p->uniforms[i].sampler, &p->uniforms[i].unit);
            p->dirty = 0;
        }
        for (int i = 0; i < p->count; i++) {
            struct uniform* u = &p->uniforms[i];
            const struct texture* t = u->unit >= 0 && u->unit < MAX_UNITS ? texture_of(bound_units[u->unit], 0) : NULL;
            const GLint shift = t && t->half ? 1 : 0;
            if (shift != u->last) {
                real_glUniform1i(u->shift, shift);
                u->last = shift;
            }
        }
    }
    pthread_mutex_unlock(&lock);
}

#define DRAW(name, params, args) \
    static __typeof__(name) hook_##name; \
    static void hook_##name params { \
        before_draw(); \
        real_##name args; \
    }
DRAWS(DRAW)

struct hook {
    const char* name;
    void* hook;
    void** real;
};

#define ENTRY(name) {#name, (void*)hook_##name, (void**)&real_##name},
#define DRAW_ENTRY(name, params, args) ENTRY(name)
#define COUNT_ENTRY(name) {#name, (void*)count_##name, (void**)&real_##name},
static struct hook halving_hooks[] = {HOOKS(ENTRY) HALVED(ENTRY) DRAWS(DRAW_ENTRY)};
static struct hook counting_hooks[] = {HALVED(COUNT_ENTRY) COUNTS(COUNT_ENTRY)};

static struct hook* hook_named(struct hook* hooks, size_t count, const char* name) {
    for (size_t i = 0; i < count; i++)
        if (!strcmp(hooks[i].name, name)) return &hooks[i];
    return NULL;
}

// at_most_33 asks for less than the game did, and the demo reads the version back and stops below 4.1 (#112). A game
// that asked for no more than the driver has, as the full game does with 3.3, sees the driver's own.
static int game_asked;

static void told_version(int major, int minor) {
    static int told;
    if (!__atomic_fetch_add(&told, 1, __ATOMIC_RELAXED))
        say_layer("the game reads OpenGL %d.%d back, as it asked; the driver has %d.%d", game_asked / 10,
                  game_asked % 10, major, minor);
}

static void hook_glGetIntegerv(GLenum name, GLint* out) {
    real_glGetIntegerv(name, out);
    const int game = __atomic_load_n(&game_asked, __ATOMIC_RELAXED);
    if (!game || (name != GL_MAJOR_VERSION && name != GL_MINOR_VERSION)) return;
    GLint major = 0, minor = 0;
    real_glGetIntegerv(GL_MAJOR_VERSION, &major);
    real_glGetIntegerv(GL_MINOR_VERSION, &minor);
    if (major * 10 + minor >= game) return;
    *out = name == GL_MAJOR_VERSION ? game / 10 : game % 10;
    told_version(major, minor);
}

static __typeof__(glGetString)* real_glGetString;

static const GLubyte* hook_glGetString(GLenum name) {
    const GLubyte* driver = real_glGetString(name);
    const int game = __atomic_load_n(&game_asked, __ATOMIC_RELAXED);
    int major, minor, length = 0;
    if (!game || name != GL_VERSION || !driver ||
        sscanf((const char*)driver, "%d.%d%n", &major, &minor, &length) != 2 || major * 10 + minor >= game)
        return driver;
    static pthread_mutex_t writing = PTHREAD_MUTEX_INITIALIZER;
    static char version[256];
    pthread_mutex_lock(&writing);
    if (!version[0]) snprintf(version, sizeof version, "%d.%d%s", game / 10, game % 10, (const char*)driver + length);
    pthread_mutex_unlock(&writing);
    told_version(major, minor);
    return (const GLubyte*)version;
}

static struct hook version_hooks[] = {{"glGetString", (void*)hook_glGetString, (void**)&real_glGetString},
                                      {"glGetIntegerv", (void*)hook_glGetIntegerv, (void**)&real_glGetIntegerv}};

static void* lookup(const char* name) {
    if (!name) return NULL;
    struct hook* hook = hook_named(version_hooks, sizeof version_hooks / sizeof *version_hooks, name);
    if (!hook && halving) hook = hook_named(halving_hooks, sizeof halving_hooks / sizeof *halving_hooks, name);
    if (!hook) hook = hook_named(counting_hooks, sizeof counting_hooks / sizeof *counting_hooks, name);
    if (!hook) return real_gl(name);
    if (!*hook->real) *hook->real = real_gl(name);
    return *hook->real ? hook->hook : NULL;
}

// Factorio's demo asks for OpenGL 4.1 and loads nothing past 3.3. Zink on a phone's Vulkan has 3.3 at most, so Mesa
// refuses the context (GLXBadFBConfig, #112), and so did MobileGlues at 4.0; asked for 3.3, a driver still gives the
// newest version it has.
#define GLX_CONTEXT_MAJOR_VERSION_ARB 0x2091
#define GLX_CONTEXT_MINOR_VERSION_ARB 0x2092
#define GLX_NONE 0
#define EGL_CONTEXT_MAJOR_VERSION 0x3098
#define EGL_CONTEXT_MINOR_VERSION 0x30FB
#define EGL_NONE 0x3038
#define MAX_CONTEXT_ATTRIBUTES 32

static const int* at_most_33(const int* asked, int major_key, int minor_key, int end, int* attributes) {
    int count = 0, major = 0, minor = 0;
    for (; asked && asked[count * 2] != end && count < MAX_CONTEXT_ATTRIBUTES; count++) {
        if (asked[count * 2] == major_key) major = asked[count * 2 + 1];
        if (asked[count * 2] == minor_key) minor = asked[count * 2 + 1];
    }
    if (major * 10 + minor <= 33 || asked[count * 2] != end) return asked;
    if (major * 10 + minor > __atomic_load_n(&game_asked, __ATOMIC_RELAXED))
        __atomic_store_n(&game_asked, major * 10 + minor, __ATOMIC_RELAXED);
    for (int i = 0; i < count * 2; i += 2) {
        attributes[i] = asked[i];
        attributes[i + 1] = asked[i] == major_key || asked[i] == minor_key ? 3 : asked[i + 1];
    }
    attributes[count * 2] = end;
    static int told;
    if (!told++) say_layer("the game asks for OpenGL %d.%d, the driver for 3.3", major, minor);
    return attributes;
}

static void* (*real_glXCreateContextAttribsARB)(void*, void*, void*, int, const int*);

static void* hook_glXCreateContextAttribsARB(void* display, void* config, void* share, int direct, const int* asked) {
    int attributes[MAX_CONTEXT_ATTRIBUTES * 2 + 1];
    return real_glXCreateContextAttribsARB(display, config, share, direct,
        at_most_33(asked, GLX_CONTEXT_MAJOR_VERSION_ARB, GLX_CONTEXT_MINOR_VERSION_ARB, GLX_NONE, attributes));
}

void* eglCreateContext(void* display, void* config, void* share, const int* asked) {
    if (!real_eglCreateContext) return NULL;
    int attributes[MAX_CONTEXT_ATTRIBUTES * 2 + 1];
    return real_eglCreateContext(display, config, share,
        at_most_33(asked, EGL_CONTEXT_MAJOR_VERSION, EGL_CONTEXT_MINOR_VERSION, EGL_NONE, attributes));
}

void* eglGetProcAddress(const char* name) {
    through_egl = 1;
    if (name && !strcmp(name, "eglCreateContext")) return real_eglCreateContext ? (void*)eglCreateContext : NULL;
    if (name && !strncmp(name, "egl", 3)) return real_eglGetProcAddress ? real_eglGetProcAddress(name) : NULL;
    return lookup(name);
}

void* glXGetProcAddressARB(const char* name) {
    if (name && !strcmp(name, "glXCreateContextAttribsARB")) {
        if (!real_glXCreateContextAttribsARB && real_glXGetProcAddressARB)
            real_glXCreateContextAttribsARB =
                (__typeof__(real_glXCreateContextAttribsARB))real_glXGetProcAddressARB(name);
        return real_glXCreateContextAttribsARB ? (void*)hook_glXCreateContextAttribsARB : NULL;
    }
    if (name && !strncmp(name, "glX", 3)) {
        if (real_glXGetProcAddressARB) return real_glXGetProcAddressARB(name);
        return gl_library ? dlsym(gl_library, name) : NULL;
    }
    return lookup(name);
}

void* glXGetProcAddress(const char* name) { return glXGetProcAddressARB(name); }
