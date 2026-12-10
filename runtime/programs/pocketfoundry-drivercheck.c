#define _GNU_SOURCE
#define GL_GLEXT_PROTOTYPES
#define VK_NO_PROTOTYPES
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>

#include "gl-common.h"

#define CELL 32
#define WIDTH (5 * CELL)
#define HEIGHT (3 * CELL)

typedef unsigned char Rgb[3];
typedef Rgb Texels[16];

static const Rgb RED = { 255, 0, 0 }, GREEN = { 0, 255, 0 }, BLUE = { 0, 0, 255 }, YELLOW = { 255, 255, 0 },
                 MAGENTA = { 255, 0, 255 }, CYAN = { 0, 255, 255 }, WHITE = { 255, 255, 255 }, BLACK = { 0 };
static const int GREY = 64;

static const char *VERTEX_SHADER =
    "#version 330 core\n"
    "layout(location = 0) in vec2 position;\n"
    "out vec2 uv;\n"
    "void main() { uv = position * 0.5 + 0.5; gl_Position = vec4(position, 0.0, 1.0); }\n";

static const char *INSTANCED_VERTEX_SHADER =
    "#version 330 core\n"
    "layout(location = 0) in vec2 position;\n"
    "layout(location = 1) in float offset;\n"
    "layout(location = 2) in vec3 tint;\n"
    "out vec3 colour;\n"
    "void main() { colour = tint; gl_Position = vec4(position.x * 0.5 + offset, position.y, 0.0, 1.0); }\n";

static const char *INSTANCED_FRAGMENT_SHADER =
    "#version 330 core\n"
    "in vec3 colour;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = vec4(colour, 1.0); }\n";

static const char *FRAGMENT_SHADER =
    "#version 330 core\n"
    "uniform vec4 color;\n"
    "uniform sampler2D sprite;\n"
    "uniform float textured;\n"
    "in vec2 uv;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = mix(color, texture(sprite, uv), textured); }\n";

static unsigned char picture[HEIGHT][WIDTH][4];

static GLuint square(const float *corners, int count, int stride)
{
    GLuint vao, vbo;
    glGenVertexArrays(1, &vao);
    glBindVertexArray(vao);
    glGenBuffers(1, &vbo);
    glBindBuffer(GL_ARRAY_BUFFER, vbo);
    glBufferData(GL_ARRAY_BUFFER, count * stride * sizeof(float), corners, GL_STATIC_DRAW);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, stride * sizeof(float), NULL);
    glEnableVertexAttribArray(0);
    return vao;
}

static GLuint texture(void)
{
    GLuint t;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    return t;
}

static int pattern(int x, int y) { return (x + 3 * y) % 4; }
static int reversed(int x, int y) { return 3 - pattern(x, y); }
/* The transcoder can't keep values between the two ends exactly (BC3's alpha). */
static int checkered(int x, int y) { return (x + y) % 2; }

static int on_line(int a, int b, int index, int parts)
{
    int part = index == 0 ? 0 : index == 1 ? parts : index - 1;
    return (a * (parts - part) + b * part + parts / 2) / parts;
}

static void indices(unsigned char *out, int bits, int (*index)(int, int))
{
    uint64_t packed = 0;
    for (int t = 0; t < 16; t++) packed |= (uint64_t)index(t % 4, t / 4) << (bits * t);
    for (int i = 0; i < 2 * bits; i++) out[i] = packed >> (8 * i);
}

static unsigned rgb565(const Rgb c) { return (c[0] >> 3) << 11 | (c[1] >> 2) << 5 | c[2] >> 3; }

/* 565 keeps pure colours, and a BC1 block has four colours only with its greater end first. */
static void bc1_block(unsigned char *block, const Rgb a, const Rgb b, int (*index)(int, int))
{
    unsigned first = rgb565(a), second = rgb565(b);
    block[0] = first;
    block[1] = first >> 8;
    block[2] = second;
    block[3] = second >> 8;
    indices(block + 4, 2, index);
}

static void bc4_block(unsigned char *block, int a, int b, int (*index)(int, int))
{
    block[0] = a;
    block[1] = b;
    indices(block + 2, 3, index);
}

static void channel(Texels out, int c, int a, int b, int parts, int (*index)(int, int))
{
    for (int t = 0; t < 16; t++) out[t][c] = on_line(a, b, index(t % 4, t / 4), parts);
}

static Rgb *plain(Texels out, const Rgb colour)
{
    for (int t = 0; t < 16; t++) memcpy(out[t], colour, 3);
    return out;
}

static Rgb *bc1_texels(Texels out, const Rgb a, const Rgb b, int (*index)(int, int))
{
    for (int c = 0; c < 3; c++) channel(out, c, a[c], b[c], 3, index);
    return out;
}

/* The game makes its atlases empty first, then fills them in. */
static GLuint compressed(GLenum format, const unsigned char *block, GLsizei size)
{
    GLuint t = texture();
    glTexImage2D(GL_TEXTURE_2D, 0, format, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 4, 4, format, size, block);
    return t;
}

static GLuint mipmapped(const unsigned char *corner, const unsigned char *opposite, const unsigned char *small)
{
    GLuint t = texture();
    GLenum bc1 = GL_COMPRESSED_RGB_S3TC_DXT1_EXT;
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, bc1, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glTexImage2D(GL_TEXTURE_2D, 1, bc1, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 4, 4, bc1, 8, corner);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 0, 4, 4, 4, 4, bc1, 8, opposite);
    glCompressedTexSubImage2D(GL_TEXTURE_2D, 1, 0, 0, 4, 4, bc1, 8, small);
    return t;
}

static void viewport(int column, int row)
{
    glViewport(column * CELL, row * CELL, CELL, CELL);
}

#define CLOSE_ENOUGH 8

static int wrong_texel(const unsigned char *const got[16], const Texels want)
{
    for (int t = 0; t < 16; t++)
        for (int c = 0; c < 3; c++)
            if (abs(got[t][c] - want[t][c]) > CLOSE_ENOUGH) return t;
    return -1;
}

static int expect(const char *name, int x, int y, int size, Rgb *want)
{
    const unsigned char *got[16];
    for (int t = 0; t < 16; t++) got[t] = picture[y + t / 4 * size + size / 2][x + t % 4 * size + size / 2];
    const int t = wrong_texel(got, want);
    if (t < 0) return 1;
    say("%s square is %d,%d,%d instead of %d,%d,%d at texel %d,%d", name, got[t][0], got[t][1],
           got[t][2], want[t][0], want[t][1], want[t][2], t % 4, t / 4);
    return 0;
}

static int expect_cell(const char *name, int column, int row, Rgb *want)
{
    return expect(name, column * CELL, row * CELL, CELL / 4, want);
}

#define GPU_MEMORY_TOTAL 0x9048
#define GPU_MEMORY_AVAILABLE 0x9049

static long available_kb(void)
{
    if (!has_extension("GL_NVX_gpu_memory_info")) return -1;
    GLint available = 0;
    glGetIntegerv(GPU_MEMORY_AVAILABLE, &available);
    return available > 0 ? available : -1;
}

static void memory(void)
{
    if (!has_extension("GL_NVX_gpu_memory_info")) {
        say("memory unknown: no GL_NVX_gpu_memory_info");
        return;
    }
    GLint total = 0, available = 0;
    glGetIntegerv(GPU_MEMORY_TOTAL, &total);
    glGetIntegerv(GPU_MEMORY_AVAILABLE, &available);
    // An Adreno 830's driver gives a budget above its heap: 26 GB of 15.
    if (available > total) available = total;
    if (total > 0 && available > 0)
        say("memory %d MB, %d MB available", total / 1024, available / 1024);
    else
        say("memory unknown: %d KB, %d KB available", total, available);
}

#define ATLAS 8192
#define PIECE 1024
#define MIPMAPPED 2048

static const Rgb *const PALETTE[] = { &RED, &GREEN, &BLUE, &YELLOW, &MAGENTA, &CYAN, &WHITE, &BLACK };

typedef struct { const Rgb *a, *b; int (*index)(int, int); } Block;

static Block atlas_block(int bx, int by, int level)
{
    int p = (bx * 7 + by * 13 + level * 5) % 8;
    Block block = { PALETTE[p], PALETTE[(p + 3) % 8], (bx + by) % 2 ? reversed : pattern };
    if (rgb565(*block.a) < rgb565(*block.b)) {
        const Rgb *greater = block.b;
        block.b = block.a;
        block.a = greater;
    }
    return block;
}

static void encode(unsigned char *out, int bytes, int bx, int by, int level)
{
    Block block = atlas_block(bx, by, level);
    if (bytes == 16) bc4_block(out, 255, 96, checkered);
    bc1_block(out + bytes - 8, *block.a, *block.b, block.index);
}

static Rgb *atlas_texels(Texels out, int bx, int by, int level)
{
    Block block = atlas_block(bx, by, level);
    return bc1_texels(out, *block.a, *block.b, block.index);
}

static long taken_mb(long before, long after)
{
    return before > 0 && after > 0 && before > after ? (before - after) / 1024 : -1;
}

/* Filled piece by piece, as the game fills it, an atlas can leave the driver's upload buffers behind. */
static GLuint atlas(GLenum format, int bytes, int size, int levels, long *made, long *filled)
{
    glFinish();
    long before = available_kb();
    GLuint t = texture();
    if (levels > 1) glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, levels - 1);
    for (int level = 0; level < levels; level++)
        glTexImage2D(GL_TEXTURE_2D, level, format, size >> level, size >> level, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glFinish();
    *made = taken_mb(before, available_kb());
    int piece = PIECE < size ? PIECE : size;
    unsigned char *data = must_alloc((size_t)(piece / 4) * (piece / 4) * bytes);
    for (int level = 0; level < levels; level++) {
        int edge = size >> level, part = piece < edge ? piece : edge;
        for (int py = 0; py < edge; py += part)
            for (int px = 0; px < edge; px += part) {
                for (int by = 0; by < part / 4; by++)
                    for (int bx = 0; bx < part / 4; bx++)
                        encode(data + ((size_t)by * (part / 4) + bx) * bytes, bytes, px / 4 + bx, py / 4 + by, level);
                glCompressedTexSubImage2D(GL_TEXTURE_2D, level, px, py, part, part, format,
                                          (part / 4) * (part / 4) * bytes, data);
            }
    }
    free(data);
    glFinish();
    *filled = taken_mb(before, available_kb());
    return t;
}

static const char *FETCH_SHADER =
    "#version 330 core\n"
    "uniform sampler2D sprite;\n"
    "uniform ivec2 at;\n"
    "uniform int level;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = vec4(texelFetch(sprite, at + ivec2(gl_FragCoord.xy), level).rgb, 1.0); }\n";

#define ATLASES "atlases draws=%d comesBack=%d copies=%d takes=%ld of=%ld"

static const int SPOTS[][2] = { { 0, 0 }, { 1, 0 }, { 0, 1 }, { 1023, 1023 }, { 2047, 0 }, { 0, 2047 },
                                { 2047, 2047 }, { 512, 1536 }, { 1789, 333 } };
#define SPOT_COUNT (int)(sizeof(SPOTS) / sizeof(SPOTS[0]))

static int same(const char *name, const char *how, const unsigned char *texels, int stride, Texels want, int bx,
                int by, int level)
{
    const unsigned char *got[16];
    for (int t = 0; t < 16; t++) got[t] = texels + t * stride;
    const int t = wrong_texel(got, want);
    if (t < 0) return 1;
    say("the %s atlas %s %d,%d,%d instead of %d,%d,%d at block %d,%d of level %d", name, how,
           got[t][0], got[t][1], got[t][2], want[t][0], want[t][1], want[t][2], bx, by, level);
    return 0;
}

static int read_block(GLint at, GLint level_uniform, const char *name, int bx, int by, int level)
{
    unsigned char got[16][4];
    glUniform2i(at, bx * 4, by * 4);
    glUniform1i(level_uniform, level);
    glViewport(0, 0, 4, 4);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glReadPixels(0, 0, 4, 4, GL_RGBA, GL_UNSIGNED_BYTE, got);
    Texels want;
    return same(name, "reads", got[0], 4, atlas_texels(want, bx, by, level), bx, by, level);
}

static void decode_bc1(const unsigned char *block, Texels out)
{
    unsigned ends[2] = { block[0] | block[1] << 8, block[2] | block[3] << 8 };
    int colour[4][3];
    for (int e = 0; e < 2; e++) {
        colour[e][0] = (ends[e] >> 11 & 31) * 255 / 31;
        colour[e][1] = (ends[e] >> 5 & 63) * 255 / 63;
        colour[e][2] = (ends[e] & 31) * 255 / 31;
    }
    for (int c = 0; c < 3; c++) {
        colour[2][c] = (2 * colour[0][c] + colour[1][c] + 1) / 3;
        colour[3][c] = (colour[0][c] + 2 * colour[1][c] + 1) / 3;
    }
    uint32_t indices = block[4] | block[5] << 8 | block[6] << 16 | (uint32_t)block[7] << 24;
    for (int t = 0; t < 16; t++)
        for (int c = 0; c < 3; c++) out[t][c] = colour[indices >> (2 * t) & 3][c];
}

static int read_back(const char *name, int bytes, int size, int level)
{
    int edge = size >> level, blocks = edge / 4;
    GLint length = 0;
    glGetTexLevelParameteriv(GL_TEXTURE_2D, level, GL_TEXTURE_COMPRESSED_IMAGE_SIZE, &length);
    if (length != blocks * blocks * bytes) {
        say("the %s atlas comes back as %d bytes, not %d", name, length, blocks * blocks * bytes);
        return 0;
    }
    unsigned char *data = must_alloc(length);
    glGetCompressedTexImage(GL_TEXTURE_2D, level, data);
    int right = glGetError() == GL_NO_ERROR;
    if (!right) say("the %s atlas couldn't be read back", name);
    for (int s = 0; right && s < SPOT_COUNT; s++) {
        int bx = SPOTS[s][0] % blocks, by = SPOTS[s][1] % blocks;
        Texels got, want;
        decode_bc1(data + ((size_t)by * blocks + bx) * bytes + bytes - 8, got);
        right = same(name, "comes back", got[0], 3, atlas_texels(want, bx, by, level), bx, by, level);
    }
    free(data);
    return right;
}

#define FORMATS "formats Vulkan %u.%u (%s): BC %s, ETC2 %s, EAC %s, ASTC %s"

static const char *samples(PFN_vkGetPhysicalDeviceFormatProperties get, VkPhysicalDevice physical,
                           const VkFormat *formats, int count)
{
    int sampled = 0;
    for (int i = 0; i < count; i++) {
        VkFormatProperties properties = { 0 };
        get(physical, formats[i], &properties);
        sampled += (properties.optimalTilingFeatures & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT) != 0;
    }
    return sampled == count ? "yes" : sampled ? "some" : "no";
}

static void formats(void)
{
    void *loader = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr proc = loader ? (PFN_vkGetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr") : NULL;
    PFN_vkCreateInstance create = proc ? (PFN_vkCreateInstance)proc(NULL, "vkCreateInstance") : NULL;
    const VkApplicationInfo application = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
                                            .pApplicationName = "pocketfoundry-drivercheck", .applicationVersion = 1,
                                            .apiVersion = VK_API_VERSION_1_1 };
    const VkInstanceCreateInfo info = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
                                        .pApplicationInfo = &application };
    VkInstance instance = NULL;
    VkPhysicalDevice physical = NULL;
    uint32_t count = 1;
    if (!create || create(&info, NULL, &instance) != VK_SUCCESS || !instance) {
        say("formats unknown: no Vulkan instance");
        return;
    }
    PFN_vkEnumeratePhysicalDevices enumerate =
        (PFN_vkEnumeratePhysicalDevices)proc(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties properties =
        (PFN_vkGetPhysicalDeviceProperties)proc(instance, "vkGetPhysicalDeviceProperties");
    PFN_vkGetPhysicalDeviceFormatProperties format =
        (PFN_vkGetPhysicalDeviceFormatProperties)proc(instance, "vkGetPhysicalDeviceFormatProperties");
    PFN_vkDestroyInstance destroy = (PFN_vkDestroyInstance)proc(instance, "vkDestroyInstance");
    VkResult result = enumerate ? enumerate(instance, &count, &physical) : VK_ERROR_INITIALIZATION_FAILED;
    if ((result != VK_SUCCESS && result != VK_INCOMPLETE) || !physical || !properties || !format) {
        say("formats unknown: no Vulkan device");
    } else {
        VkPhysicalDeviceProperties device;
        properties(physical, &device);
        static const VkFormat bc[] = { VK_FORMAT_BC1_RGBA_UNORM_BLOCK, VK_FORMAT_BC3_UNORM_BLOCK,
                                       VK_FORMAT_BC4_UNORM_BLOCK, VK_FORMAT_BC5_UNORM_BLOCK },
                              etc2[] = { VK_FORMAT_ETC2_R8G8B8A8_UNORM_BLOCK },
                              eac[] = { VK_FORMAT_EAC_R11_UNORM_BLOCK, VK_FORMAT_EAC_R11G11_UNORM_BLOCK },
                              astc[] = { VK_FORMAT_ASTC_4x4_UNORM_BLOCK };
        say(FORMATS, VK_API_VERSION_MAJOR(device.apiVersion), VK_API_VERSION_MINOR(device.apiVersion),
               device.deviceName, samples(format, physical, bc, 4), samples(format, physical, etc2, 1),
               samples(format, physical, eac, 2), samples(format, physical, astc, 1));
    }
    if (destroy) destroy(instance, NULL);
}

/*
 * Factorio's GPU compressor writes its blocks as integers, then copies them into the atlas: BC3's 16 bytes are one
 * RGBA32UI texel, BC1's 8 one RG32UI texel.
 */
static int copies(GLint at, GLint level)
{
    if (!has_extension("GL_ARB_copy_image")) {
        say("no ARB_copy_image: blocks can't be copied in");
        return 0;
    }
    struct { const char *name; GLenum format, integers, layout; int bytes; } kinds[] = {
        { "copied BC3", GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, GL_RGBA32UI, GL_RGBA_INTEGER, 16 },
        { "copied BC1", GL_COMPRESSED_RGB_S3TC_DXT1_EXT, GL_RG32UI, GL_RG_INTEGER, 8 },
    };
    int right = 1;
    for (size_t k = 0; k < sizeof(kinds) / sizeof(kinds[0]); k++) {
        unsigned char blocks[16 * 16];
        for (int b = 0; b < 16; b++) encode(blocks + b * kinds[k].bytes, kinds[k].bytes, b % 4, b / 4, 0);
        while (glGetError() != GL_NO_ERROR) {}
        GLuint source = texture();
        glTexImage2D(GL_TEXTURE_2D, 0, kinds[k].integers, 4, 4, 0, kinds[k].layout, GL_UNSIGNED_INT, blocks);
        GLuint target = texture();
        glTexImage2D(GL_TEXTURE_2D, 0, kinds[k].format, 16, 16, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
        glCopyImageSubData(source, GL_TEXTURE_2D, 0, 0, 0, 0, target, GL_TEXTURE_2D, 0, 0, 0, 0, 4, 4, 1);
        GLenum error = glGetError();
        if (error != GL_NO_ERROR) {
            say("copying %s blocks in failed with 0x%x", kinds[k].name, error);
            right = 0;
        }
        for (int b = 0; right && b < 16; b++) right = read_block(at, level, kinds[k].name, b % 4, b / 4, 0);
        glDeleteTextures(1, &source);
        glDeleteTextures(1, &target);
    }
    return right;
}

static int textures(void)
{
    if (!has_extension("GL_EXT_texture_compression_s3tc")) {
        say("no S3TC: the game's atlases can't be made");
        return 1;
    }
    GLuint fetch = program(VERTEX_SHADER, FETCH_SHADER);
    if (!fetch) {
        say("the shaders didn't compile");
        return 2;
    }
    glUseProgram(fetch);
    GLint at = glGetUniformLocation(fetch, "at"), level = glGetUniformLocation(fetch, "level");
    static const float strip[] = { -1, -1, 1, -1, -1, 1, 1, 1 };
    glBindVertexArray(square(strip, 4, 2));

    struct { const char *name; GLenum format; int bytes, size, levels; } atlases[] = {
        { "BC3", GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, 16, ATLAS, 1 },
        { "BC1", GL_COMPRESSED_RGB_S3TC_DXT1_EXT, 8, ATLAS, 1 },
        { "mipmapped BC3", GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, 16, MIPMAPPED, 2 },
    };
    int draws = 1, comes_back = 1;
    long takes = -1;
    for (size_t i = 0; i < sizeof(atlases) / sizeof(atlases[0]); i++) {
        long made, filled;
        GLuint t = atlas(atlases[i].format, atlases[i].bytes, atlases[i].size, atlases[i].levels, &made, &filled);
        if (glGetError() == GL_OUT_OF_MEMORY) {
            say("no memory for the %s atlas", atlases[i].name);
            glDeleteTextures(1, &t);
            draws = 0;
            break;
        }
        long compressed = (long)(atlases[i].size / 4) * (atlases[i].size / 4) * atlases[i].bytes >> 20;
        say("the %s atlas takes %ld MB made, %ld MB filled; %ld MB compressed", atlases[i].name,
               made, filled, compressed);
        if (i == 0) takes = made > 0 ? made : filled;
        for (int l = 0; l < atlases[i].levels; l++) {
            int blocks = (atlases[i].size >> l) / 4;
            for (int s = 0; s < SPOT_COUNT; s++)
                draws &= read_block(at, level, atlases[i].name, SPOTS[s][0] % blocks, SPOTS[s][1] % blocks, l);
            comes_back &= read_back(atlases[i].name, atlases[i].bytes, atlases[i].size, l);
        }
        glDeleteTextures(1, &t);
        glFinish();
    }
    int copied = copies(at, level);
    say("the atlases %s, %s; blocks copied in read %s", draws ? "read right" : "read wrong",
           comes_back ? "come back right" : "come back wrong", copied ? "right" : "wrong");
    say(ATLASES, draws, comes_back, copied, takes, (long)ATLAS / 4 * (ATLAS / 4) * 16 >> 20);
    return 0;
}

static int make_target(void)
{
    GLuint target = texture(), depth, framebuffer;
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, WIDTH, HEIGHT, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glGenRenderbuffers(1, &depth);
    glBindRenderbuffer(GL_RENDERBUFFER, depth);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, WIDTH, HEIGHT);
    glGenFramebuffers(1, &framebuffer);
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depth);
    return glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
}

typedef struct { int s3tc, instanced; } Drawn;

static int draw_instanced(GLuint packed)
{
    GLuint instanced = program(INSTANCED_VERTEX_SHADER, INSTANCED_FRAGMENT_SHADER);
    if (!instanced) return 0;
    static const float per_instance[] = { -0.5f, 1, 1, 0, 0.5f, 0, 1, 1 };
    glUseProgram(instanced);
    glBindVertexArray(packed);
    GLuint instances;
    glGenBuffers(1, &instances);
    glBindBuffer(GL_ARRAY_BUFFER, instances);
    glBufferData(GL_ARRAY_BUFFER, sizeof(per_instance), per_instance, GL_STATIC_DRAW);
    glVertexAttribPointer(1, 1, GL_FLOAT, GL_FALSE, 4 * sizeof(float), NULL);
    glVertexAttribPointer(2, 3, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (void *)sizeof(float));
    glVertexAttribDivisor(1, 1);
    glVertexAttribDivisor(2, 1);
    glEnableVertexAttribArray(1);
    glEnableVertexAttribArray(2);
    glDrawArraysInstanced(GL_TRIANGLES, 0, 6, 2);
    return 1;
}

static int draw_cells(Drawn *drawn)
{
    GLuint cells = program(VERTEX_SHADER, FRAGMENT_SHADER);
    if (!cells) return 0;
    glUseProgram(cells);
    GLint color = glGetUniformLocation(cells, "color"), textured = glGetUniformLocation(cells, "textured");

    static const float strip[] = { -1, -1, 0, 0, 1, -1, 0, 0, -1, 1, 0, 0, 1, 1, 0, 0 };
    static const float triangles[] = { -1, -1, 1, -1, -1, 1, -1, 1, 1, -1, 1, 1 };
    GLuint padded = square(strip, 4, 4), packed = square(triangles, 6, 2);

    static const unsigned char blue_texels[] = { 0, 0, 255, 255, 0, 0, 255, 255, 0, 0, 255, 255, 0, 0, 255, 255 };
    GLuint sprite = texture();
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE, blue_texels);

    // The compat layer's transcoder turns BC4 and BC5 into EAC, which can't keep every value between two ends exactly.
    unsigned char bc1[8], bc3[16], bc4[8], bc5[16], corner[8], opposite[8], small[8];
    bc1_block(bc1, YELLOW, BLUE, pattern);
    bc4_block(bc3, 255, 96, checkered);
    bc1_block(bc3 + 8, MAGENTA, GREEN, pattern);
    bc4_block(bc4, 192, 64, pattern);
    bc4_block(bc5, 192, 64, pattern);
    bc4_block(bc5 + 8, 64, 192, reversed);
    bc1_block(corner, WHITE, BLACK, pattern);
    bc1_block(opposite, RED, CYAN, reversed);
    bc1_block(small, RED, GREEN, pattern);
    int s3tc = has_extension("GL_EXT_texture_compression_s3tc");
    // After the transcoder fills part of a texture, Adreno's own driver garbles the next copy.
    GLuint mipmapped_texture = s3tc ? mipmapped(corner, opposite, small) : 0;
    GLuint bc1_texture = s3tc ? compressed(GL_COMPRESSED_RGB_S3TC_DXT1_EXT, bc1, sizeof(bc1)) : 0;
    GLuint bc3_texture = s3tc ? compressed(GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, bc3, sizeof(bc3)) : 0;
    GLuint bc4_texture = compressed(GL_COMPRESSED_RED_RGTC1, bc4, sizeof(bc4));
    GLuint bc5_texture = compressed(GL_COMPRESSED_RG_RGTC2, bc5, sizeof(bc5));
    if (!s3tc) say("no S3TC, so no BC1, BC3 and mipmapped squares");

    glViewport(0, 0, WIDTH, HEIGHT);
    glClearColor(GREY / 255.0f, GREY / 255.0f, GREY / 255.0f, 1);
    glClearDepth(1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);

    viewport(0, 0);
    glBindVertexArray(padded);
    glUniform1f(textured, 0);
    glUniform4f(color, 1, 0, 0, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    viewport(1, 0);
    glEnable(GL_CULL_FACE);
    glCullFace(GL_BACK);
    glFrontFace(GL_CCW);
    glEnable(GL_DEPTH_TEST);
    glDepthFunc(GL_LESS);
    glBindVertexArray(packed);
    glUniform4f(color, 0, 1, 0, 1);
    glDrawArrays(GL_TRIANGLES, 0, 6);

    glDisable(GL_CULL_FACE);
    glDisable(GL_DEPTH_TEST);
    viewport(0, 1);
    glEnable(GL_SCISSOR_TEST);
    glScissor(0, CELL, CELL, CELL);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glBindVertexArray(padded);
    glBindTexture(GL_TEXTURE_2D, sprite);
    glUniform1f(textured, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glDisable(GL_SCISSOR_TEST);

    viewport(0, 2);
    glDisable(GL_BLEND);
    glUniform1f(textured, 0);
    glUniform4f(color, 1, 0, 0, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glEnable(GL_BLEND);
    glBlendFunc(GL_ZERO, GL_ONE_MINUS_SRC_ALPHA);
    glUniform4f(color, 0, 1, 0, 0.25f);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    viewport(1, 2);
    glDisable(GL_BLEND);
    glUniform4f(color, 1, 0.5f, 1, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glEnable(GL_BLEND);
    glBlendFunc(GL_DST_COLOR, GL_ZERO);
    glUniform4f(color, 0.5f, 0.5f, 1, 1);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    glUniform1f(textured, 1);
    const GLuint compressed_squares[] = { bc1_texture, bc3_texture, bc4_texture, bc5_texture };
    for (int i = 0; i < 4; i++) {
        if (!compressed_squares[i]) continue;
        viewport(2 + i % 2, i / 2);
        glBindTexture(GL_TEXTURE_2D, compressed_squares[i]);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
    if (mipmapped_texture) {
        glBindTexture(GL_TEXTURE_2D, mipmapped_texture);
        viewport(2, 2);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glViewport(3 * CELL, 2 * CELL, 4, 4);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }
    glDisable(GL_BLEND);

    viewport(4, 0);
    *drawn = (Drawn){ .s3tc = s3tc, .instanced = draw_instanced(packed) };
    return 1;
}

static int check_cells(const Drawn *drawn)
{
    glReadPixels(0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, picture);
    static const Rgb grey = { GREY, GREY, GREY }, kept = { 191, 0, 0 }, multiplied = { 128, 64, 255 };
    Texels want;
    int right = expect_cell("the red", 0, 0, plain(want, RED));
    right &= expect_cell("the green", 1, 0, plain(want, GREEN));
    right &= expect_cell("the textured", 0, 1, plain(want, BLUE));
    right &= expect_cell("the cleared", 1, 1, plain(want, grey));
    right &= expect_cell("the darkened", 0, 2, plain(want, kept));
    right &= expect_cell("the multiplied", 1, 2, plain(want, multiplied));
    if (drawn->instanced) {
        for (int t = 0; t < 16; t++) memcpy(want[t], t % 4 < 2 ? YELLOW : CYAN, 3);
        right &= expect_cell("the instanced", 4, 0, want);
    } else {
        say("the instanced square's shaders didn't compile");
        right = 0;
    }
    if (drawn->s3tc) {
        right &= expect_cell("the BC1", 2, 0, bc1_texels(want, YELLOW, BLUE, pattern));
        bc1_texels(want, MAGENTA, GREEN, pattern);
        for (int t = 0; t < 16; t++) {
            int alpha = on_line(255, 96, checkered(t % 4, t / 4), 7);
            for (int c = 0; c < 3; c++) want[t][c] = (want[t][c] * alpha + GREY * (255 - alpha) + 127) / 255;
        }
        right &= expect_cell("the BC3", 3, 0, want);
        right &= expect("the mipmapped", 2 * CELL, 2 * CELL, CELL / 8, bc1_texels(want, WHITE, BLACK, pattern));
        right &= expect("the mipmapped", 2 * CELL + CELL / 2, 2 * CELL + CELL / 2, CELL / 8,
                        bc1_texels(want, RED, CYAN, reversed));
        right &= expect("the second mipmap level's", 3 * CELL, 2 * CELL, 1, bc1_texels(want, RED, GREEN, pattern));
    }
    plain(want, BLACK);
    channel(want, 0, 192, 64, 7, pattern);
    right &= expect_cell("the BC4", 2, 1, want);
    channel(want, 1, 64, 192, 5, reversed);
    right &= expect_cell("the BC5", 3, 1, want);
    return right;
}

#define TILER_TILES 128
#define TILER_SIZE (TILER_TILES * 16)
#define TEXT(x) #x
#define NUMBER(x) TEXT(x)
#define TILER_LAYERS 128
#define TILER_PASSES 16
#define TILER_TRIANGLES (TILER_TILES * TILER_TILES * TILER_LAYERS)

static const char *TILER_VERTEX_SHADER =
    "#version 330 core\n"
    "const int TILES = " NUMBER(TILER_TILES) ";\n"
    "void main() {\n"
    "    int tile = (gl_VertexID / 3) % (TILES * TILES);\n"
    "    vec2 corner = vec2[3](vec2(-0.4, -0.4), vec2(0.4, -0.4), vec2(0.0, 0.4))[gl_VertexID % 3];\n"
    "    vec2 at = (vec2(tile % TILES, tile / TILES) + 0.5 + corner) / float(TILES);\n"
    "    gl_Position = vec4(at * 2.0 - 1.0, 0.0, 1.0);\n"
    "}\n";

static const char *TILER_FRAGMENT_SHADER =
    "#version 330 core\n"
    "uniform vec4 color;\n"
    "out vec4 fragment;\n"
    "void main() { fragment = color; }\n";

// Factorio loads its sprites into many framebuffers between flushes, and PanVK-kbase without its tiler heap recycling
// (PANVK_KBASE_TILER_IR) filled the heap across those passes until the GPU was lost. Sixteen passes of two million
// small triangles in one submit, about a gigabyte of tiler data, do the same in a second or two.
static int tiler(void)
{
    GLuint targets[2], framebuffers[2], empty;
    glGenFramebuffers(2, framebuffers);
    for (int t = 0; t < 2; t++) {
        targets[t] = texture();
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, TILER_SIZE, TILER_SIZE, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[t]);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, targets[t], 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            say("tiler: the pictures couldn't be made");
            return 2;
        }
        glViewport(0, 0, TILER_SIZE, TILER_SIZE);
        glClearColor(0, 0, 1, 1);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    GLuint drawing = program(TILER_VERTEX_SHADER, TILER_FRAGMENT_SHADER);
    if (!drawing) {
        say("tiler: the shaders didn't compile");
        return 2;
    }
    glGenVertexArrays(1, &empty);
    glBindVertexArray(empty);
    glUseProgram(drawing);
    GLint color = glGetUniformLocation(drawing, "color");
    glUniform4f(color, 1, 0, 0, 1);
    for (int pass = 0; pass < TILER_PASSES; pass++) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[pass % 2]);
        glDrawArrays(GL_TRIANGLES, 0, 3 * TILER_TRIANGLES);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[0]);
    glUniform4f(color, 0, 1, 0, 1);
    glDrawArrays(GL_TRIANGLES, 0, 3 * TILER_TILES * TILER_TILES / 2);
    static unsigned char row[TILER_SIZE][4];
    int wrong = 0;
    for (int y = 8; y < TILER_SIZE && !wrong; y += 16 * 37) {
        glReadPixels(0, y, TILER_SIZE, 1, GL_RGBA, GL_UNSIGNED_BYTE, row);
        for (int x = 8; x < TILER_SIZE; x += 16) {
            const int green = y < TILER_SIZE / 2;
            const unsigned char *got = row[x];
            if (got[0] != (green ? 0 : 255) || got[1] != (green ? 255 : 0) || got[2] != 0) {
                say("tiler: the picture is %d,%d,%d at %d,%d", got[0], got[1], got[2], x, y);
                wrong = 1;
                break;
            }
        }
    }
    if (glGetError() != GL_NO_ERROR) wrong = 1;
    say("tiler: %s", wrong ? "the picture is wrong" : "the picture is right");
    return wrong;
}

int main(int argc, char **argv)
{
    on_crash("drivercheck");
    Display *display = XOpenDisplay(NULL);
    if (!display) {
        say("no X display");
        return 2;
    }
    Glx glx;
    if (!glx_open(&glx, display, WIDTH, HEIGHT, 0)) return 2;
    say("%s", (const char *)glGetString(GL_RENDERER));
    if (!make_target()) {
        say("the offscreen picture couldn't be made");
        return 2;
    }
    memory();
    if (argc > 1 && !strcmp(argv[1], "tiler")) {
        int result = tiler();
        glx_close(&glx);
        return result;
    }
    if (argc > 1 && !strcmp(argv[1], "textures")) {
        int result = textures();
        glx_close(&glx);
        formats();
        return result;
    }
    Drawn drawn;
    if (!draw_cells(&drawn)) {
        say("the shaders didn't compile");
        return 2;
    }
    int right = check_cells(&drawn);
    say("%s", right ? "the picture is right" : "the picture is wrong");

    glx_close(&glx);
    return right ? 0 : 1;
}
