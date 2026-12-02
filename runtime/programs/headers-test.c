#define _GNU_SOURCE
#include <stdio.h>

#include "crash.h"
#include "low-codec.h"
#include "low-shader.h"

/* CI's tests run without Khronos' headers, which the runtime gets in its Docker image: gpu-memory.h's names, copied. */
enum {
    GL_TEXTURE_2D = 0x0DE1, GL_UNSIGNED_BYTE = 0x1401, GL_SHORT = 0x1402, GL_UNSIGNED_SHORT = 0x1403, GL_INT = 0x1404,
    GL_UNSIGNED_INT = 0x1405, GL_FLOAT = 0x1406, GL_HALF_FLOAT = 0x140B, GL_STENCIL_INDEX = 0x1901,
    GL_DEPTH_COMPONENT = 0x1902, GL_RED = 0x1903, GL_ALPHA = 0x1906, GL_RGB = 0x1907, GL_RGBA = 0x1908,
    GL_LUMINANCE = 0x1909, GL_LUMINANCE_ALPHA = 0x190A, GL_R3_G3_B2 = 0x2A10, GL_UNSIGNED_BYTE_3_3_2 = 0x8032,
    GL_UNSIGNED_SHORT_4_4_4_4 = 0x8033, GL_UNSIGNED_SHORT_5_5_5_1 = 0x8034, GL_UNSIGNED_INT_8_8_8_8 = 0x8035,
    GL_UNSIGNED_INT_10_10_10_2 = 0x8036, GL_ALPHA8 = 0x803C, GL_ALPHA16 = 0x803E, GL_LUMINANCE8 = 0x8040,
    GL_LUMINANCE16 = 0x8042, GL_LUMINANCE8_ALPHA8 = 0x8045, GL_INTENSITY = 0x8049, GL_INTENSITY8 = 0x804B,
    GL_RGB8 = 0x8051, GL_RGB16 = 0x8054, GL_RGBA4 = 0x8056, GL_RGB5_A1 = 0x8057, GL_RGBA8 = 0x8058, GL_RGBA16 = 0x805B,
    GL_TEXTURE_3D = 0x806F, GL_BGR = 0x80E0, GL_BGRA = 0x80E1, GL_DEPTH_COMPONENT16 = 0x81A5, GL_RG = 0x8227,
    GL_R8 = 0x8229, GL_R16 = 0x822A, GL_RG8 = 0x822B, GL_R16F = 0x822D, GL_RG16F = 0x822F, GL_RG32F = 0x8230,
    GL_R8I = 0x8231, GL_R8UI = 0x8232, GL_R16I = 0x8233, GL_R16UI = 0x8234, GL_RG8I = 0x8237, GL_RG8UI = 0x8238,
    GL_RG32I = 0x823B, GL_RG32UI = 0x823C, GL_UNSIGNED_BYTE_2_3_3_REV = 0x8362, GL_UNSIGNED_SHORT_5_6_5 = 0x8363,
    GL_UNSIGNED_SHORT_5_6_5_REV = 0x8364, GL_UNSIGNED_SHORT_4_4_4_4_REV = 0x8365,
    GL_UNSIGNED_SHORT_1_5_5_5_REV = 0x8366, GL_UNSIGNED_INT_8_8_8_8_REV = 0x8367,
    GL_UNSIGNED_INT_2_10_10_10_REV = 0x8368, GL_COMPRESSED_RGB_S3TC_DXT1_EXT = 0x83F0,
    GL_COMPRESSED_RGBA_S3TC_DXT1_EXT = 0x83F1, GL_COMPRESSED_RGBA_S3TC_DXT3_EXT = 0x83F2,
    GL_COMPRESSED_RGBA_S3TC_DXT5_EXT = 0x83F3, GL_DEPTH_STENCIL = 0x84F9, GL_UNSIGNED_INT_24_8 = 0x84FA,
    GL_TEXTURE_CUBE_MAP = 0x8513, GL_TEXTURE_CUBE_MAP_POSITIVE_X = 0x8515, GL_TEXTURE_CUBE_MAP_NEGATIVE_Z = 0x851A,
    GL_RGBA32F = 0x8814, GL_RGB32F = 0x8815, GL_RGBA16F = 0x881A, GL_RGB16F = 0x881B, GL_DEPTH24_STENCIL8 = 0x88F0,
    GL_TEXTURE_1D_ARRAY = 0x8C18, GL_TEXTURE_2D_ARRAY = 0x8C1A, GL_UNSIGNED_INT_10F_11F_11F_REV = 0x8C3B,
    GL_UNSIGNED_INT_5_9_9_9_REV = 0x8C3E, GL_COMPRESSED_SRGB_S3TC_DXT1_EXT = 0x8C4C,
    GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT1_EXT = 0x8C4D, GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT3_EXT = 0x8C4E,
    GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT5_EXT = 0x8C4F, GL_DEPTH32F_STENCIL8 = 0x8CAD, GL_STENCIL_INDEX8 = 0x8D48,
    GL_RGB565 = 0x8D62, GL_RGBA32UI = 0x8D70, GL_RGB32UI = 0x8D71, GL_RGBA16UI = 0x8D76, GL_RGB16UI = 0x8D77,
    GL_RGBA32I = 0x8D82, GL_RGB32I = 0x8D83, GL_RGBA16I = 0x8D88, GL_RGB16I = 0x8D89,
    GL_FLOAT_32_UNSIGNED_INT_24_8_REV = 0x8DAD, GL_COMPRESSED_RED_RGTC1 = 0x8DBB,
    GL_COMPRESSED_SIGNED_RED_RGTC1 = 0x8DBC, GL_COMPRESSED_RG_RGTC2 = 0x8DBD, GL_COMPRESSED_SIGNED_RG_RGTC2 = 0x8DBE,
    GL_COMPRESSED_RGBA_BPTC_UNORM = 0x8E8C, GL_COMPRESSED_SRGB_ALPHA_BPTC_UNORM = 0x8E8D,
    GL_COMPRESSED_RGB_BPTC_SIGNED_FLOAT = 0x8E8E, GL_COMPRESSED_RGB_BPTC_UNSIGNED_FLOAT = 0x8E8F, GL_R8_SNORM = 0x8F94,
    GL_RG8_SNORM = 0x8F95, GL_R16_SNORM = 0x8F98, GL_RGB16_SNORM = 0x8F9A, GL_RGBA16_SNORM = 0x8F9B,
    GL_COMPRESSED_R11_EAC = 0x9270, GL_COMPRESSED_SIGNED_R11_EAC = 0x9271, GL_COMPRESSED_RG11_EAC = 0x9272,
    GL_COMPRESSED_SIGNED_RG11_EAC = 0x9273, GL_COMPRESSED_RGB8_ETC2 = 0x9274, GL_COMPRESSED_SRGB8_ETC2 = 0x9275,
    GL_COMPRESSED_RGB8_PUNCHTHROUGH_ALPHA1_ETC2 = 0x9276, GL_COMPRESSED_SRGB8_PUNCHTHROUGH_ALPHA1_ETC2 = 0x9277,
    GL_COMPRESSED_RGBA8_ETC2_EAC = 0x9278, GL_COMPRESSED_SRGB8_ALPHA8_ETC2_EAC = 0x9279,
    GL_COMPRESSED_RGBA_ASTC_4x4_KHR = 0x93B0, GL_COMPRESSED_RGBA_ASTC_6x6_KHR = 0x93B4,
    GL_COMPRESSED_SRGB8_ALPHA8_ASTC_4x4_KHR = 0x93D0, GL_COMPRESSED_SRGB8_ALPHA8_ASTC_12x12_KHR = 0x93DD
};

#include "gpu-memory.h"

static int failures;

#define CHECK(condition, ...) \
    do { \
        if (!(condition)) { \
            failures++; \
            printf("headers-test.c:%d: ", __LINE__); \
            printf(__VA_ARGS__); \
            putchar('\n'); \
        } \
    } while (0)

typedef uint8_t Texels[16][4];

static void color_block(uint8_t *block, uint16_t c0, uint16_t c1, uint32_t indices)
{
    const uint8_t bytes[8] = { c0, c0 >> 8, c1, c1 >> 8, indices, indices >> 8, indices >> 16, indices >> 24 };
    memcpy(block, bytes, 8);
}

/* Texel t uses index t % 4. */
#define EACH_INDEX 0xE4E4E4E4u

/* 565 keeps 5 bits of red and blue. */
#define BC1_STEP (255 / 31 + 1)
/* BC4's eight values between its two ends. */
#define BC4_STEP (255 / 7)

static void expect_texel(const char *what, const Texels got, int t, int r, int g, int b, int close)
{
    CHECK(abs(got[t][0] - r) <= close && abs(got[t][1] - g) <= close && abs(got[t][2] - b) <= close,
          "%s: texel %d is %d,%d,%d, not %d,%d,%d", what, t, got[t][0], got[t][1], got[t][2], r, g, b);
}

static void bc1_four_colours(void)
{
    uint8_t block[8];
    Texels got;
    color_block(block, 0xF800, 0x001F, EACH_INDEX);
    decode_block(BC1, block, got);
    expect_texel("BC1 red to blue", got, 0, 255, 0, 0, 1);
    expect_texel("BC1 red to blue", got, 1, 0, 0, 255, 1);
    expect_texel("BC1 red to blue", got, 2, 170, 0, 85, 1);
    expect_texel("BC1 red to blue", got, 3, 85, 0, 170, 1);
}

static void bc1_three_colours_and_black(void)
{
    uint8_t block[8];
    Texels got;
    color_block(block, 0x001F, 0xF800, EACH_INDEX);
    decode_block(BC1, block, got);
    expect_texel("BC1 blue to red", got, 2, 127, 0, 127, 1);
    expect_texel("BC1 blue to red", got, 3, 0, 0, 0, 1);
}

/* The encoder's ends come out green first, under red, and BC1 reads ends in that order as three colours. */
static void bc1_ends_swapped_for_four_colours(void)
{
    static const uint8_t red[4] = { 255, 0, 0, 255 }, green[4] = { 0, 255, 0, 255 };
    Texels stripes, got;
    uint8_t block[8];
    for (int t = 0; t < 16; t++) memcpy(stripes[t], t % 2 ? red : green, 4);
    encode_block(BC1, stripes, block);
    const int c0 = block[0] | block[1] << 8, c1 = block[2] | block[3] << 8;
    CHECK(c0 > c1, "BC1 red and green: ends %04x, %04x read as three colours", c0, c1);
    decode_block(BC1, block, got);
    for (int t = 0; t < 16; t++) {
        const uint8_t *want = t % 2 ? red : green;
        expect_texel("BC1 red and green", got, t, want[0], want[1], want[2], 0);
    }
}

static void bc3_four_colours_either_way(void)
{
    uint8_t block[16] = { 255, 255 };
    Texels got;
    color_block(block + 8, 0x001F, 0xF800, EACH_INDEX);
    decode_block(BC3, block, got);
    expect_texel("BC3 blue to red", got, 2, 85, 0, 170, 1);
    expect_texel("BC3 blue to red", got, 3, 170, 0, 85, 1);
    CHECK(got[3][3] == 255, "BC3 blue to red: alpha %d, not 255", got[3][3]);
}

static void bc4_eight_and_six_values(void)
{
    const uint8_t eight[8] = { 255, 0, 0x88, 0xC6, 0xFA, 0, 0, 0 }, six[8] = { 0, 255, 0x88, 0xC6, 0xFA, 0, 0, 0 };
    static const int eight_values[8] = { 255, 0, 218, 182, 145, 109, 72, 36 },
                     six_values[8] = { 0, 255, 51, 102, 153, 204, 0, 255 };
    uint8_t got[16];
    decode_bc4(eight, got);
    for (int t = 0; t < 8; t++)
        CHECK(got[t] == eight_values[t], "BC4 8 values: texel %d is %d, not %d", t, got[t], eight_values[t]);
    decode_bc4(six, got);
    for (int t = 0; t < 8; t++)
        CHECK(got[t] == six_values[t], "BC4 6 values: texel %d is %d, not %d", t, got[t], six_values[t]);
}

static void bc4_round_trip(void)
{
    uint8_t ramp[16], block[8], got[16];
    for (int t = 0; t < 16; t++) ramp[t] = t * 17;
    encode_bc4(ramp, block);
    decode_bc4(block, got);
    for (int t = 0; t < 16; t++)
        CHECK(abs(got[t] - ramp[t]) <= BC4_STEP / 2 + 1, "BC4 ramp: %d came back %d", ramp[t], got[t]);
}

/* A block's colours lie on a line between its two ends, so the four quarters can only be told apart along one. */
static const uint8_t QUARTERS[4][4] = {
    { 0, 0, 0, 255 }, { 85, 85, 85, 170 }, { 170, 170, 170, 85 }, { 255, 255, 255, 0 },
};

/* Each block one colour, halved into a quarter each, then given back at full size one quarter at a time. */
static void halved_and_doubled(enum codec c, const char *name)
{
    uint8_t blocks[4][16], half[16], full[16];
    const uint8_t *four[4];
    for (int q = 0; q < 4; q++) {
        Texels solid;
        for (int t = 0; t < 16; t++) memcpy(solid[t], QUARTERS[q], 4);
        encode_block(c, solid, blocks[q]);
        four[q] = blocks[q];
    }
    halve_blocks(c, four, half);
    static const int kept[4][4] = { { 1, 1, 1, 0 }, { 1, 1, 1, 1 }, { 1, 0, 0, 0 }, { 1, 1, 0, 0 } };
    const int *channels = kept[c];
    for (int q = 0; q < 4; q++) {
        Texels got;
        double_block(c, half, q, full);
        decode_block(c, full, got);
        for (int t = 0; t < 16; t++)
            for (int k = 0; k < 4; k++)
                CHECK(!channels[k] || abs(got[t][k] - QUARTERS[q][k]) <= BC4_STEP / 2 + 1,
                      "%s quarter %d: texel %d channel %d is %d, not %d",
                      name, q, t, k, got[t][k], QUARTERS[q][k]);
    }
}

static void halving_averages(void)
{
    uint8_t block[8], half[8];
    Texels stripes, got;
    static const uint8_t blue[4] = { 0, 0, 255, 255 };
    for (int t = 0; t < 16; t++) memcpy(stripes[t], t % 2 ? QUARTERS[3] : blue, 4);
    encode_block(BC1, stripes, block);
    const uint8_t *four[4] = { block, block, block, block };
    halve_blocks(BC1, four, half);
    decode_block(BC1, half, got);
    for (int t = 0; t < 16; t++) expect_texel("BC1 stripes halved", got, t, 128, 128, 255, BC1_STEP / 2);
}

static void rewritten(const char *source, const char *want, int samplers)
{
    struct names used = { 0 };
    char *got = rewrite_shader(source, &used);
    if (!want) CHECK(!got, "%s\nwas rewritten as\n%s", source, got);
    else CHECK(got && !strcmp(got, want), "%s\nwas rewritten as\n%s\nnot\n%s", source, got ? got : "nothing", want);
    CHECK(used.count == samplers, "%s\nuses %d samplers, not %d", source, used.count, samplers);
    free(got);
    names_free(&used);
}

static void shaders(void)
{
    rewritten("uniform sampler2D atlas;\nvoid main() { ivec2 s = textureSize(atlas, 0); }\n",
              "uniform sampler2D atlas;\nuniform int pocketfoundry_half_atlas;\n"
              "void main() { ivec2 s = (textureSize(atlas,  0) << pocketfoundry_half_atlas); }\n", 1);
    rewritten("uniform highp sampler2D atlas ;\nvoid main() { vec4 c = texelFetch(atlas, p, 0); }\n",
              "uniform highp sampler2D atlas ;\nuniform int pocketfoundry_half_atlas;\n"
              "void main() { vec4 c = texelFetch(atlas, (( p) >> pocketfoundry_half_atlas),  0); }\n", 1);
    rewritten("uniform sampler2D a;\nuniform sampler2D b;\n"
              "void main() { vec4 c = texelFetch(a, ivec2(textureSize(b, 0)) - 1, 0); }\n",
              "uniform sampler2D a;\nuniform int pocketfoundry_half_a;\nuniform sampler2D b;\n"
              "uniform int pocketfoundry_half_b;\nvoid main() { vec4 c = texelFetch(a, (( ivec2((textureSize(b,  0) << "
              "pocketfoundry_half_b)) - 1) >> pocketfoundry_half_a),  0); }\n", 2);
    rewritten("uniform sampler2D atlas;\nvoid main() { ivec2 s = mytextureSize(atlas, 0) + textureSize (atlas,0); }\n",
              "uniform sampler2D atlas;\nuniform int pocketfoundry_half_atlas;\n"
              "void main() { ivec2 s = mytextureSize(atlas, 0) + "
              "(textureSize(atlas, 0) << pocketfoundry_half_atlas); }\n", 1);
    rewritten("// uniform sampler2D atlas; was here\nuniform sampler2D atlas;\n/* uniform sampler2D atlas; */\n"
              "void main() { ivec2 s = textureSize(atlas, 0); }\n",
              "// uniform sampler2D atlas; was here\nuniform sampler2D atlas;\nuniform int pocketfoundry_half_atlas;\n"
              "/* uniform sampler2D atlas; */\n"
              "void main() { ivec2 s = (textureSize(atlas,  0) << pocketfoundry_half_atlas); }\n", 1);
    rewritten("uniform sampler2D atlas;\nvoid main() { vec4 c = texture(atlas, uv); }\n", NULL, 0);
    rewritten("vec4 f(sampler2D s) { return texelFetch(s, ivec2(0), 0); }\n", NULL, 0);
}

static void mappings(void)
{
    static const char maps[] =
        "5500000000-5500021000 r-xp 00001000 fd:01 1234                       /data/app/lib/libGL.so.1\n"
        "5500021000-5500022000 ---p 00000000 00:00 0 \n"
        "7f00000000-7f00004000 rw-p 00000000 00:00 0\n";
    memcpy(crash_maps, maps, sizeof(maps) - 1);
    crash_maps_length = sizeof(maps) - 1;
    CrashMapping region;
    CHECK(crash_mapping_of(0x5500000010, &region), "0x5500000010 isn't mapped");
    CHECK(region.start == 0x5500000000 && region.end == 0x5500021000 && region.offset == 0x1000 && region.readable,
          "libGL's mapping is %lx-%lx +%lx, readable %d", (unsigned long)region.start, (unsigned long)region.end,
          (unsigned long)region.offset, region.readable);
    CHECK(region.path_length == 24 && !memcmp(region.path, "/data/app/lib/libGL.so.1", 24), "libGL's path is %.*s",
          region.path_length, region.path);
    CHECK(crash_mapping_of(0x5500021800, &region) && !region.readable && !region.path_length,
          "the guard page reads as readable %d, %.*s", region.readable, region.path_length, region.path);
    CHECK(crash_mapping_of(0x7f00003ff8, &region) && region.readable && !region.path_length,
          "the anonymous mapping reads as readable %d, %.*s", region.readable, region.path_length, region.path);
    CHECK(!crash_mapping_of(0x7f00004000, &region), "0x7f00004000 is mapped");
    crash_maps_length = 0;
}

static void expect_bytes(const char *what, int64_t got, int64_t want)
{
    CHECK(got == want, "%s: %lld bytes, not %lld", what, (long long)got, (long long)want);
}

static void texel_sizes(void)
{
    expect_bytes("RGBA8", image_bytes(GL_RGBA8, 0, 256, 256, 1), 256 * 256 * 4);
    expect_bytes("RGB8 as four", image_bytes(GL_RGB8, 0, 256, 256, 1), 256 * 256 * 4);
    expect_bytes("R8", image_bytes(GL_R8, 0, 256, 256, 1), 256 * 256);
    expect_bytes("RG16F", image_bytes(GL_RG16F, 0, 256, 256, 1), 256 * 256 * 4);
    expect_bytes("RGBA16F", image_bytes(GL_RGBA16F, 0, 256, 256, 1), 256 * 256 * 8);
    expect_bytes("RGBA32UI, the compressor's BC3 blocks", image_bytes(GL_RGBA32UI, 0, 64, 64, 1), 64 * 64 * 16);
    expect_bytes("RG32UI, the compressor's BC1 blocks", image_bytes(GL_RG32UI, 0, 64, 64, 1), 64 * 64 * 8);
    expect_bytes("DEPTH24_STENCIL8", image_bytes(GL_DEPTH24_STENCIL8, 0, 100, 10, 1), 4000);
    expect_bytes("DEPTH32F_STENCIL8", image_bytes(GL_DEPTH32F_STENCIL8, 0, 100, 10, 1), 8000);
    expect_bytes("RGBA bytes", image_bytes(GL_RGBA, GL_UNSIGNED_BYTE, 16, 16, 1), 16 * 16 * 4);
    expect_bytes("RGBA floats", image_bytes(GL_RGBA, GL_FLOAT, 16, 16, 1), 16 * 16 * 16);
    expect_bytes("RGBA halves", image_bytes(GL_RGBA, GL_HALF_FLOAT, 16, 16, 1), 16 * 16 * 8);
    expect_bytes("RGB bytes as four", image_bytes(GL_RGB, GL_UNSIGNED_BYTE, 16, 16, 1), 16 * 16 * 4);
    expect_bytes("RGB 565", image_bytes(GL_RGB, GL_UNSIGNED_SHORT_5_6_5, 16, 16, 1), 16 * 16 * 2);
    expect_bytes("RED bytes", image_bytes(GL_RED, GL_UNSIGNED_BYTE, 16, 16, 1), 16 * 16);
    expect_bytes("LUMINANCE_ALPHA bytes", image_bytes(GL_LUMINANCE_ALPHA, GL_UNSIGNED_BYTE, 16, 16, 1), 16 * 16 * 2);
    expect_bytes("DEPTH_COMPONENT shorts", image_bytes(GL_DEPTH_COMPONENT, GL_UNSIGNED_SHORT, 16, 16, 1), 16 * 16 * 2);
    expect_bytes("DEPTH_COMPONENT floats", image_bytes(GL_DEPTH_COMPONENT, GL_FLOAT, 16, 16, 1), 16 * 16 * 4);
    expect_bytes("DEPTH_STENCIL 24_8", image_bytes(GL_DEPTH_STENCIL, GL_UNSIGNED_INT_24_8, 16, 16, 1), 16 * 16 * 4);
    expect_bytes("DEPTH_STENCIL 32F_24_8",
                 image_bytes(GL_DEPTH_STENCIL, GL_FLOAT_32_UNSIGNED_INT_24_8_REV, 16, 16, 1), 16 * 16 * 8);
    expect_bytes("no texels", image_bytes(GL_RGBA8, 0, 0, 16, 1), 0);
}

static void compressed_sizes(void)
{
    expect_bytes("BC1 1x1, a whole block", image_bytes(GL_COMPRESSED_RGB_S3TC_DXT1_EXT, 0, 1, 1, 1), 8);
    expect_bytes("BC1 1024", image_bytes(GL_COMPRESSED_SRGB_S3TC_DXT1_EXT, 0, 1024, 1024, 1), 1024 * 1024 / 2);
    expect_bytes("BC3 5x5", image_bytes(GL_COMPRESSED_RGBA_S3TC_DXT5_EXT, 0, 5, 5, 1), 4 * 16);
    expect_bytes("BC4 8x8", image_bytes(GL_COMPRESSED_RED_RGTC1, 0, 8, 8, 1), 4 * 8);
    expect_bytes("BC5 8x8", image_bytes(GL_COMPRESSED_RG_RGTC2, 0, 8, 8, 1), 4 * 16);
    expect_bytes("BC7 16x16", image_bytes(GL_COMPRESSED_RGBA_BPTC_UNORM, 0, 16, 16, 1), 16 * 16);
    expect_bytes("ETC2 4x4", image_bytes(GL_COMPRESSED_RGB8_ETC2, 0, 4, 4, 1), 8);
    expect_bytes("EAC RG11 4x4", image_bytes(GL_COMPRESSED_RG11_EAC, 0, 4, 4, 1), 16);
    expect_bytes("ASTC 4x4 8x8", image_bytes(GL_COMPRESSED_RGBA_ASTC_4x4_KHR, 0, 8, 8, 1), 4 * 16);
    expect_bytes("ASTC 6x6 13x13", image_bytes(GL_COMPRESSED_RGBA_ASTC_6x6_KHR, 0, 13, 13, 1), 9 * 16);
    expect_bytes("sRGB ASTC 12x12 24x24", image_bytes(GL_COMPRESSED_SRGB8_ALPHA8_ASTC_12x12_KHR, 0, 24, 24, 1),
                 4 * 16);
    expect_bytes("BC1 8x8, 3 layers", image_bytes(GL_COMPRESSED_RGB_S3TC_DXT1_EXT, 0, 8, 8, 3), 3 * 4 * 8);
}

static void mip_chains(void)
{
    CHECK(full_levels(GL_TEXTURE_2D, 8192, 4096, 1) == 14, "8192x4096 has %d levels, not 14",
          full_levels(GL_TEXTURE_2D, 8192, 4096, 1));
    CHECK(full_levels(GL_TEXTURE_2D, 1, 1, 1) == 1, "1x1 has %d levels", full_levels(GL_TEXTURE_2D, 1, 1, 1));
    CHECK(full_levels(GL_TEXTURE_1D_ARRAY, 16, 100, 1) == 5, "a 1D array 16 wide in 100 layers has %d levels, not 5",
          full_levels(GL_TEXTURE_1D_ARRAY, 16, 100, 1));
    CHECK(full_levels(GL_TEXTURE_2D_ARRAY, 4, 4, 64) == 3, "a 2D array 4x4 in 64 layers has %d levels, not 3",
          full_levels(GL_TEXTURE_2D_ARRAY, 4, 4, 64));
    CHECK(full_levels(GL_TEXTURE_3D, 4, 4, 64) == 7, "a 3D texture 4x4x64 has %d levels, not 7",
          full_levels(GL_TEXTURE_3D, 4, 4, 64));
    int w = 16, h = 8, d = 6;
    level_dims(GL_TEXTURE_2D_ARRAY, 2, &w, &h, &d);
    CHECK(w == 4 && h == 2 && d == 6, "a 16x8 2D array of 6 is %dx%dx%d at level 2", w, h, d);
    w = 16, h = 8, d = 6;
    level_dims(GL_TEXTURE_3D, 2, &w, &h, &d);
    CHECK(w == 4 && h == 2 && d == 1, "a 16x8x6 3D texture is %dx%dx%d at level 2", w, h, d);
    CHECK(cube_face(GL_TEXTURE_CUBE_MAP_NEGATIVE_Z) == 5 && cube_face(GL_TEXTURE_2D) == -1,
          "cube faces: -Z is %d, 2D %d", cube_face(GL_TEXTURE_CUBE_MAP_NEGATIVE_Z), cube_face(GL_TEXTURE_2D));
    CHECK(texture_target(GL_TEXTURE_CUBE_MAP_POSITIVE_X) == GL_TEXTURE_CUBE_MAP, "+X isn't the cube map's face");
    expect_bytes("RGBA8 4x4, 3 levels", storage_bytes(GL_TEXTURE_2D, 3, GL_RGBA8, 4, 4, 1, 0), 64 + 16 + 4);
    expect_bytes("RGBA8 4x4, 10 levels asked", storage_bytes(GL_TEXTURE_2D, 10, GL_RGBA8, 4, 4, 1, 0), 64 + 16 + 4);
    expect_bytes("BC1 8x8, its small levels whole blocks",
                 storage_bytes(GL_TEXTURE_2D, 4, GL_COMPRESSED_RGB_S3TC_DXT1_EXT, 8, 8, 1, 0), 32 + 8 + 8 + 8);
    expect_bytes("RGBA8 cube 16x16", storage_bytes(GL_TEXTURE_CUBE_MAP, 1, GL_RGBA8, 16, 16, 1, 0), 16 * 16 * 4 * 6);
    expect_bytes("RGBA8 2D array 4x4 of 3, 2 levels",
                 storage_bytes(GL_TEXTURE_2D_ARRAY, 2, GL_RGBA8, 4, 4, 3, 0), (64 + 16) * 3);
    expect_bytes("RGBA8 3D 4x4x4, 2 levels", storage_bytes(GL_TEXTURE_3D, 2, GL_RGBA8, 4, 4, 4, 0), 256 + 32);
    expect_bytes("RGBA8 1D array 4 of 3, 2 levels",
                 storage_bytes(GL_TEXTURE_1D_ARRAY, 2, GL_RGBA8, 4, 3, 1, 0), (16 + 8) * 3);
    expect_bytes("RGBA8 4x4, 4 samples", storage_bytes(GL_TEXTURE_2D, 1, GL_RGBA8, 4, 4, 1, 4), 256);
}

int main(void)
{
    bc1_four_colours();
    bc1_three_colours_and_black();
    bc1_ends_swapped_for_four_colours();
    bc3_four_colours_either_way();
    bc4_eight_and_six_values();
    bc4_round_trip();
    halved_and_doubled(BC1, "BC1");
    halved_and_doubled(BC3, "BC3");
    halved_and_doubled(BC4, "BC4");
    halved_and_doubled(BC5, "BC5");
    halving_averages();
    shaders();
    mappings();
    texel_sizes();
    compressed_sizes();
    mip_chains();
    printf("headers-test: %d failed\n", failures);
    return failures != 0;
}
