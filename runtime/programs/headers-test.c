#define _GNU_SOURCE
#include <stdio.h>

#include "crash.h"
#include "low-codec.h"
#include "low-shader.h"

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
    printf("headers-test: %d failed\n", failures);
    return failures != 0;
}
