// Factorio's trees take a pixel position from textureSize and turn it back into a place in the atlas with the size they
// know. The game's GPU compressor writes into the atlases itself.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "low-codec.h"
#include "low-shader.h"

typedef unsigned int GLenum, GLuint, GLbitfield;
typedef int GLint, GLsizei;
typedef unsigned char GLboolean;
typedef float GLfloat;
typedef long GLintptr, GLsizeiptr;
typedef char GLchar;

#define GL_TEXTURE_2D 0x0DE1
#define GL_TEXTURE_WIDTH 0x1000
#define GL_TEXTURE_HEIGHT 0x1001
#define GL_TEXTURE_BINDING_2D 0x8069
#define GL_TEXTURE_COMPRESSED_IMAGE_SIZE 0x86A0
#define GL_TEXTURE0 0x84C0
#define GL_PIXEL_UNPACK_BUFFER 0x88EC
#define GL_PIXEL_UNPACK_BUFFER_BINDING 0x88EF
#define GL_MAP_READ_BIT 0x0001
#define GL_PIXEL_PACK_BUFFER 0x88EB
#define GL_PIXEL_PACK_BUFFER_BINDING 0x88ED
#define GL_COMPRESSED_RGB_S3TC_DXT1_EXT 0x83F0
#define GL_COMPRESSED_RGBA_S3TC_DXT5_EXT 0x83F3
#define GL_COMPRESSED_SRGB_S3TC_DXT1_EXT 0x8C4C
#define GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT5_EXT 0x8C4F
#define GL_COMPRESSED_RED_RGTC1 0x8DBB
#define GL_COMPRESSED_RG_RGTC2 0x8DBD
#define MAX_UNITS 192

static void say(const char* format, ...) {
    va_list args;
    va_start(args, format);
    fputs("Low sprites: ", stderr);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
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
static int through_egl;

#define EGL_FORWARDS(X) X(eglChooseConfig) X(eglCopyBuffers) X(eglCreateContext) X(eglCreatePbufferSurface) \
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

__attribute__((constructor)) static void open_real(void) {
    const char* gl = getenv("POCKETFOUNDRY_LOW_GL");
    const char* egl = getenv("POCKETFOUNDRY_LOW_EGL");
    gl_library = dlopen(gl && *gl ? gl : "libGL.so.1", RTLD_NOW | RTLD_LOCAL);
    egl_library = dlopen(egl && *egl ? egl : "libEGL.so.1", RTLD_NOW | RTLD_LOCAL);
    if (!gl_library) say("no OpenGL library: %s", dlerror());
    if (gl_library) real_glXGetProcAddressARB = dlsym(gl_library, "glXGetProcAddressARB");
    if (egl_library) real_eglGetProcAddress = dlsym(egl_library, "eglGetProcAddress");
#define RESOLVE_EGL(name) forward_##name = egl_library ? dlsym(egl_library, #name) : NULL; \
    if (!forward_##name && real_eglGetProcAddress) forward_##name = real_eglGetProcAddress(#name);
#define RESOLVE_GLX(name) forward_##name = gl_library ? dlsym(gl_library, #name) : NULL; \
    if (!forward_##name && real_glXGetProcAddressARB) forward_##name = real_glXGetProcAddressARB(#name);
    EGL_FORWARDS(RESOLVE_EGL)
    GLX_FORWARDS(RESOLVE_GLX)
    say("in front of %s and %s", gl && *gl ? gl : "libGL.so.1", egl && *egl ? egl : "libEGL.so.1");
}

#define REAL(ret, name, params) static ret(*real_##name) params;
#define HOOKS(X) \
    X(void, glActiveTexture, (GLenum)) \
    X(void, glBindTexture, (GLenum, GLuint)) \
    X(void, glBindTextureUnit, (GLuint, GLuint)) \
    X(void, glBindTextures, (GLuint, GLsizei, const GLuint*)) \
    X(void, glDeleteTextures, (GLsizei, const GLuint*)) \
    X(void, glTexStorage2D, (GLenum, GLsizei, GLenum, GLsizei, GLsizei)) \
    X(void, glTextureStorage2D, (GLuint, GLsizei, GLenum, GLsizei, GLsizei)) \
    X(void, glTexImage2D, (GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void*)) \
    X(void, glCompressedTexImage2D, (GLenum, GLint, GLenum, GLsizei, GLsizei, GLint, GLsizei, const void*)) \
    X(void, glCompressedTexSubImage2D, (GLenum, GLint, GLint, GLint, GLsizei, GLsizei, GLenum, GLsizei, const void*)) \
    X(void, glCompressedTextureSubImage2D, (GLuint, GLint, GLint, GLint, GLsizei, GLsizei, GLenum, GLsizei, \
                                            const void*)) \
    X(void, glGetTexLevelParameteriv, (GLenum, GLint, GLenum, GLint*)) \
    X(void, glGetTexLevelParameterfv, (GLenum, GLint, GLenum, GLfloat*)) \
    X(void, glGetTextureLevelParameteriv, (GLuint, GLint, GLenum, GLint*)) \
    X(void, glGetTextureLevelParameterfv, (GLuint, GLint, GLenum, GLfloat*)) \
    X(void, glCopyImageSubData, (GLuint, GLenum, GLint, GLint, GLint, GLint, GLuint, GLenum, GLint, GLint, GLint, \
                                 GLint, GLsizei, GLsizei, GLsizei)) \
    X(void, glGetCompressedTexImage, (GLenum, GLint, void*)) \
    X(void, glGetCompressedTextureImage, (GLuint, GLint, GLsizei, void*)) \
    X(void, glShaderSource, (GLuint, GLsizei, const GLchar* const*, const GLint*)) \
    X(void, glAttachShader, (GLuint, GLuint)) \
    X(void, glLinkProgram, (GLuint)) \
    X(void, glUseProgram, (GLuint)) \
    X(void, glUniform1i, (GLint, GLint)) \
    X(void, glUniform1iv, (GLint, GLsizei, const GLint*)) \
    X(void, glProgramUniform1i, (GLuint, GLint, GLint)) \
    X(void, glProgramUniform1iv, (GLuint, GLint, GLsizei, const GLint*)) \
    X(void, glDrawArrays, (GLenum, GLint, GLsizei)) \
    X(void, glDrawArraysInstanced, (GLenum, GLint, GLsizei, GLsizei)) \
    X(void, glDrawArraysInstancedBaseInstance, (GLenum, GLint, GLsizei, GLsizei, GLuint)) \
    X(void, glDrawArraysIndirect, (GLenum, const void*)) \
    X(void, glMultiDrawArrays, (GLenum, const GLint*, const GLsizei*, GLsizei)) \
    X(void, glMultiDrawArraysIndirect, (GLenum, const void*, GLsizei, GLsizei)) \
    X(void, glDrawElements, (GLenum, GLsizei, GLenum, const void*)) \
    X(void, glDrawElementsInstanced, (GLenum, GLsizei, GLenum, const void*, GLsizei)) \
    X(void, glDrawElementsBaseVertex, (GLenum, GLsizei, GLenum, const void*, GLint)) \
    X(void, glDrawElementsInstancedBaseVertex, (GLenum, GLsizei, GLenum, const void*, GLsizei, GLint)) \
    X(void, glDrawElementsInstancedBaseInstance, (GLenum, GLsizei, GLenum, const void*, GLsizei, GLuint)) \
    X(void, glDrawElementsInstancedBaseVertexBaseInstance, (GLenum, GLsizei, GLenum, const void*, GLsizei, GLint, \
                                                            GLuint)) \
    X(void, glDrawRangeElements, (GLenum, GLuint, GLuint, GLsizei, GLenum, const void*)) \
    X(void, glDrawRangeElementsBaseVertex, (GLenum, GLuint, GLuint, GLsizei, GLenum, const void*, GLint)) \
    X(void, glDrawElementsIndirect, (GLenum, GLenum, const void*)) \
    X(void, glMultiDrawElements, (GLenum, const GLsizei*, GLenum, const void* const*, GLsizei)) \
    X(void, glMultiDrawElementsBaseVertex, (GLenum, const GLsizei*, GLenum, const void* const*, GLsizei, \
                                            const GLint*)) \
    X(void, glMultiDrawElementsIndirect, (GLenum, GLenum, const void*, GLsizei, GLsizei))
HOOKS(REAL)

static void (*gl_GetIntegerv)(GLenum, GLint*);
static void (*gl_BindBuffer)(GLenum, GLuint);
static void* (*gl_MapBufferRange)(GLenum, GLintptr, GLsizeiptr, GLbitfield);
static GLboolean (*gl_UnmapBuffer)(GLenum);
static GLint (*gl_GetUniformLocation)(GLuint, const GLchar*);
static void (*gl_GetUniformiv)(GLuint, GLint, GLint*);
static void (*gl_BufferSubData)(GLenum, GLintptr, GLsizeiptr, const void*);

static pthread_once_t own_loaded = PTHREAD_ONCE_INIT;

static void resolve_own(void) {
    gl_GetIntegerv = real_gl("glGetIntegerv");
    gl_BindBuffer = real_gl("glBindBuffer");
    gl_MapBufferRange = real_gl("glMapBufferRange");
    gl_UnmapBuffer = real_gl("glUnmapBuffer");
    gl_GetUniformLocation = real_gl("glGetUniformLocation");
    gl_GetUniformiv = real_gl("glGetUniformiv");
    gl_BufferSubData = real_gl("glBufferSubData");
    if (!real_glGetCompressedTexImage) real_glGetCompressedTexImage = real_gl("glGetCompressedTexImage");
    if (!real_glGetCompressedTextureImage) real_glGetCompressedTextureImage = real_gl("glGetCompressedTextureImage");
    if (!real_glCompressedTexSubImage2D) real_glCompressedTexSubImage2D = real_gl("glCompressedTexSubImage2D");
    if (!real_glBindTexture) real_glBindTexture = real_gl("glBindTexture");
}

static void load_own(void) { pthread_once(&own_loaded, resolve_own); }

#define HALF_FROM 1024
#define MAX_LEVELS 16

struct texture {
    int half;
    enum codec codec;
    GLenum format;
    GLsizei width, height;
    int levels;              // the game's last can be one too many at half
};

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct texture* textures;
static GLuint texture_room;
static long full_bytes, half_bytes;
static int halved_count;

static struct texture* texture_of(GLuint id, int make) {
    if (id >= texture_room) {
        if (!make) return NULL;
        GLuint room = texture_room ? texture_room : 1024;
        while (room <= id) room *= 2;
        struct texture* grown = realloc(textures, sizeof *textures * room);
        if (!grown) return NULL;
        textures = grown;
        memset(textures + texture_room, 0, sizeof *textures * (room - texture_room));
        texture_room = room;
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

static GLsizei level_size(GLsizei size, int level) { return size >> level ? size >> level : 1; }
static GLsizei blocks(GLsizei size) { return (size + 3) / 4; }

static GLuint bound_2d(void) {
    load_own();
    GLint id = 0;
    gl_GetIntegerv(GL_TEXTURE_BINDING_2D, &id);
    return (GLuint)id;
}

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

static const uint8_t* game_block(const uint8_t* src, int sx, int sy, int sw, int bx, int by, int size) {
    return src + ((size_t)(by - sy) * sw + (bx - sx)) * size;
}

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

static int upload_half(GLuint id, const struct texture* t, int level, int sx, int sy, int sw, int sh,
                       const uint8_t* src) {
    if (level >= t->levels) return 1;
    const double started = now();
    const int size = block_bytes(t->codec);
    const int game_w = blocks(level_size(t->width, level)), game_h = blocks(level_size(t->height, level));
    const int half_w = blocks(level_size(t->width / 2, level)), half_h = blocks(level_size(t->height / 2, level));
    int gx0 = sx / 2, gy0 = sy / 2, gx1 = (sx + sw + 1) / 2, gy1 = (sy + sh + 1) / 2;
    if (gx1 > half_w) gx1 = half_w;
    if (gy1 > half_h) gy1 = half_h;
    if (gx1 <= gx0 || gy1 <= gy0) return 1;
    const int w = gx1 - gx0, h = gy1 - gy0;
    uint8_t* out = malloc((size_t)w * h * size);
    if (!out) return 0;
    static const uint8_t clear[16] = {0};
    for (int gy = gy0; gy < gy1; gy++)
        for (int gx = gx0; gx < gx1; gx++) {
            const uint8_t* four[4];
            uint8_t whole = 0, here = 0;
            for (int q = 0; q < 4; q++) {
                const int bx = 2 * gx + (q & 1), by = 2 * gy + (q >> 1);
                if (bx >= game_w || by >= game_h) continue;
                whole |= 1 << q;
                if (bx >= sx && bx < sx + sw && by >= sy && by < sy + sh) here |= 1 << q;
            }
            struct group kept;
            if (here != whole) {
                pthread_mutex_lock(&lock);
                const unsigned hash = group_hash(id, level, gx, gy);
                struct group** link = &groups[hash];
                while (*link && ((*link)->texture != id || (*link)->level != level || (*link)->x != gx ||
                                 (*link)->y != gy))
                    link = &(*link)->next;
                struct group* g = *link;
                if (!g) {
                    g = calloc(1, sizeof *g);
                    if (!g) {
                        pthread_mutex_unlock(&lock);
                        free(out);
                        return 0;
                    }
                    g->texture = id, g->level = level, g->x = gx, g->y = gy;
                    g->next = groups[hash];
                    groups[hash] = g;
                    link = &groups[hash];
                    split_groups++;
                }
                for (int q = 0; q < 4; q++)
                    if (here >> q & 1)
                        memcpy(g->block[q], game_block(src, sx, sy, sw, 2 * gx + (q & 1), 2 * gy + (q >> 1), size), size);
                g->mask |= here;
                kept = *g;
                if ((g->mask & whole) == whole) {
                    *link = g->next;
                    free(g);
                    split_groups--;
                }
                pthread_mutex_unlock(&lock);
            }
            for (int q = 0; q < 4; q++) {
                const int cx = 2 * gx + (q & 1) < game_w ? q & 1 : 0, cy = 2 * gy + (q >> 1) < game_h ? q >> 1 : 0;
                const int c = cy * 2 + cx, bx = 2 * gx + cx, by = 2 * gy + cy;
                if (here >> c & 1) four[q] = game_block(src, sx, sy, sw, bx, by, size);
                else if (here != whole && kept.mask >> c & 1) four[q] = kept.block[c];
                else four[q] = clear;
            }
            halve_blocks(t->codec, four, out + ((size_t)(gy - gy0) * w + (gx - gx0)) * size);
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
    const int sw = blocks(width), sh = blocks(height);
    if (size < sw * sh * block_bytes(t.codec)) {
        static int told;
        if (!told++) say("an upload to atlas %u at %d,%d left out: %d bytes for %dx%d", id, x, y, size, width, height);
        return 1;
    }
    load_own();
    GLint unpack = 0;
    gl_GetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
    const uint8_t* src = data;
    if (unpack) {
        const double started = now();
        src = gl_MapBufferRange(GL_PIXEL_UNPACK_BUFFER, (GLintptr)data, size, GL_MAP_READ_BIT);
        if (!src) {
            say("atlas %u: its unpack buffer can't be read", id);
            return 1;
        }
        // The layer's own uploads read client memory, not the unpack buffer.
        uint8_t* copy = malloc(size);
        if (!copy) {
            gl_UnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
            return 0;
        }
        memcpy(copy, src, size);
        gl_UnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
        gl_BindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        pthread_mutex_lock(&lock);
        buffer_uploads++;
        buffer_seconds += now() - started;
        pthread_mutex_unlock(&lock);
        const int done = upload_half(id, &t, level, x / 4, y / 4, sw, sh, copy);
        gl_BindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)unpack);
        free(copy);
        return done;
    }
    return upload_half(id, &t, level, x / 4, y / 4, sw, sh, src);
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

static void hook_glDeleteTextures(GLsizei count, const GLuint* list) {
    for (GLsizei i = 0; i < count; i++) forget(list[i]);
    real_glDeleteTextures(count, list);
}

static void hook_glTexStorage2D(GLenum target, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    const int kept = target == GL_TEXTURE_2D ? start_texture(bound_2d(), format, width, height, levels) : 0;
    if (kept) {
        real_glTexStorage2D(target, kept, format, width / 2, height / 2);
        return;
    }
    real_glTexStorage2D(target, levels, format, width, height);
}

static void hook_glTextureStorage2D(GLuint id, GLsizei levels, GLenum format, GLsizei width, GLsizei height) {
    const int kept = start_texture(id, format, width, height, levels);
    if (kept) {
        real_glTextureStorage2D(id, kept, format, width / 2, height / 2);
        return;
    }
    real_glTextureStorage2D(id, levels, format, width, height);
}

static void hook_glTexImage2D(GLenum target, GLint level, GLint format, GLsizei width, GLsizei height, GLint border,
                              GLenum data_format, GLenum type, const void* data) {
    if (target == GL_TEXTURE_2D) {
        const GLuint id = bound_2d();
        enum codec codec;
        if (level == 0) {
            // The game makes an atlas in a BC format with no data and fills it later.
            const int bc = !data && codec_of((GLenum)format, &codec);
            if (start_texture(id, bc ? (GLenum)format : 0, width, height, MAX_LEVELS)) {
                real_glTexImage2D(target, 0, format, width / 2, height / 2, border, data_format, type, NULL);
                return;
            }
        } else {
            const struct texture t = texture_copy(id);
            if (t.half) {
                if (level < t.levels)
                    real_glTexImage2D(target, level, format, level_size(t.width / 2, level),
                                      level_size(t.height / 2, level), border, data_format, type, NULL);
                return;
            }
        }
    }
    real_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
}

static void hook_glCompressedTexImage2D(GLenum target, GLint level, GLenum format, GLsizei width, GLsizei height,
                                        GLint border, GLsizei size, const void* data) {
    if (target == GL_TEXTURE_2D) {
        const GLuint id = bound_2d();
        if (level == 0) start_texture(id, format, width, height, MAX_LEVELS);
        const struct texture t = texture_copy(id);
        if (t.half) {
            if (level >= t.levels) return;
            const GLsizei w = level_size(t.width / 2, level), h = level_size(t.height / 2, level);
            real_glCompressedTexImage2D(target, level, format, w, h, border,
                                        blocks(w) * blocks(h) * block_bytes(t.codec), NULL);
            load_own();
            GLint unpack = 0;
            gl_GetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &unpack);
            if (data || unpack) sub_image(id, level, 0, 0, width, height, format, size, data);
            return;
        }
    }
    real_glCompressedTexImage2D(target, level, format, width, height, border, size, data);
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
    if (!t.half) return 0;
    load_own();
    const int size = block_bytes(t.codec);
    const int game_w = blocks(level_size(t.width, level)), game_h = blocks(level_size(t.height, level));
    const GLint kept = level < t.levels ? level : t.levels - 1;   // the game's last level can be one too many
    const int half_w = blocks(level_size(t.width / 2, kept)), half_h = blocks(level_size(t.height / 2, kept));
    const size_t want = (size_t)game_w * game_h * size;
    if (room >= 0 && (size_t)room < want) return 1;
    GLint pack = 0;
    gl_GetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack);
    uint8_t* half = malloc((size_t)half_w * half_h * size);
    uint8_t* full = pack && half ? malloc(want) : out;
    if (!half || (pack && !full)) {
        free(half);
        return 0;
    }
    if (pack) gl_BindBuffer(GL_PIXEL_PACK_BUFFER, 0);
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
        gl_BindBuffer(GL_PIXEL_PACK_BUFFER, (GLuint)pack);
        gl_BufferSubData(GL_PIXEL_PACK_BUFFER, (GLintptr)out, want, full);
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
    if (read_back(id, level, out, size)) return;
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
static GLuint shader_room;
static struct program* programs;
static GLuint program_room;

static void* grow(void* array, GLuint* room, GLuint id, size_t size) {
    if (id < *room) return array;
    GLuint next = *room ? *room : 256;
    while (next <= id) next *= 2;
    void* grown = realloc(array, size * next);
    if (!grown) return NULL;
    memset((char*)grown + size * *room, 0, size * (next - *room));
    *room = next;
    return grown;
}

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
            const GLint sampler = gl_GetUniformLocation(program, p->samplers.name[i]);
            const GLint location = gl_GetUniformLocation(program, shift);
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
            for (int i = 0; i < p->count; i++) gl_GetUniformiv(program, p->uniforms[i].sampler, &p->uniforms[i].unit);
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
    static void hook_##name params { \
        before_draw(); \
        real_##name args; \
    }
DRAW(glDrawArrays, (GLenum m, GLint f, GLsizei c), (m, f, c))
DRAW(glDrawArraysInstanced, (GLenum m, GLint f, GLsizei c, GLsizei n), (m, f, c, n))
DRAW(glDrawArraysInstancedBaseInstance, (GLenum m, GLint f, GLsizei c, GLsizei n, GLuint b), (m, f, c, n, b))
DRAW(glDrawArraysIndirect, (GLenum m, const void* i), (m, i))
DRAW(glMultiDrawArrays, (GLenum m, const GLint* f, const GLsizei* c, GLsizei n), (m, f, c, n))
DRAW(glMultiDrawArraysIndirect, (GLenum m, const void* i, GLsizei n, GLsizei s), (m, i, n, s))
DRAW(glDrawElements, (GLenum m, GLsizei c, GLenum t, const void* i), (m, c, t, i))
DRAW(glDrawElementsInstanced, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n), (m, c, t, i, n))
DRAW(glDrawElementsBaseVertex, (GLenum m, GLsizei c, GLenum t, const void* i, GLint v), (m, c, t, i, v))
DRAW(glDrawElementsInstancedBaseVertex, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLint v),
     (m, c, t, i, n, v))
DRAW(glDrawElementsInstancedBaseInstance, (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLuint b),
     (m, c, t, i, n, b))
DRAW(glDrawElementsInstancedBaseVertexBaseInstance,
     (GLenum m, GLsizei c, GLenum t, const void* i, GLsizei n, GLint v, GLuint b), (m, c, t, i, n, v, b))
DRAW(glDrawRangeElements, (GLenum m, GLuint s, GLuint e, GLsizei c, GLenum t, const void* i), (m, s, e, c, t, i))
DRAW(glDrawRangeElementsBaseVertex, (GLenum m, GLuint s, GLuint e, GLsizei c, GLenum t, const void* i, GLint v),
     (m, s, e, c, t, i, v))
DRAW(glDrawElementsIndirect, (GLenum m, GLenum t, const void* i), (m, t, i))
DRAW(glMultiDrawElements, (GLenum m, const GLsizei* c, GLenum t, const void* const* i, GLsizei n), (m, c, t, i, n))
DRAW(glMultiDrawElementsBaseVertex,
     (GLenum m, const GLsizei* c, GLenum t, const void* const* i, GLsizei n, const GLint* v), (m, c, t, i, n, v))
DRAW(glMultiDrawElementsIndirect, (GLenum m, GLenum t, const void* i, GLsizei n, GLsizei s), (m, t, i, n, s))

struct hook {
    const char* name;
    void* hook;
    void** real;
};

#define ENTRY(ret, name, params) {#name, (void*)hook_##name, (void**)&real_##name},
static struct hook hooks[] = {HOOKS(ENTRY)};

static void* lookup(const char* name) {
    if (!name) return NULL;
    for (size_t i = 0; i < sizeof hooks / sizeof *hooks; i++)
        if (!strcmp(hooks[i].name, name)) {
            if (!*hooks[i].real) *hooks[i].real = real_gl(name);
            return *hooks[i].real ? hooks[i].hook : NULL;
        }
    return real_gl(name);
}

void* eglGetProcAddress(const char* name) {
    through_egl = 1;
    if (name && !strncmp(name, "egl", 3)) return real_eglGetProcAddress ? real_eglGetProcAddress(name) : NULL;
    return lookup(name);
}

void* glXGetProcAddressARB(const char* name) {
    if (name && !strncmp(name, "glX", 3))
        return real_glXGetProcAddressARB ? real_glXGetProcAddressARB(name) : dlsym(gl_library, name);
    return lookup(name);
}

void* glXGetProcAddress(const char* name) { return glXGetProcAddressARB(name); }
