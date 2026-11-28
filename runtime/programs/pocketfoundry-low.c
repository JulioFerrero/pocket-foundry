// Low sprites, on any driver: SDL loads this as the game's OpenGL and EGL library (SDL_OPENGL_LIBRARY,
// SDL_EGL_LIBRARY) in front of the driver's own, named in POCKETFOUNDRY_LOW_GL and POCKETFOUNDRY_LOW_EGL. Everything
// passes through, except that the game's BC sprite atlases (BC1, BC3, BC4, BC5, from 1024 wide) are kept at half
// their width and height: each 2x2 of the game's blocks averaged into one, a quarter of the memory. The game still
// sees its own sizes, in size queries and in the shaders that ask a texture's size (textureSize) or fetch its texels
// by position (texelFetch): Factorio's trees take a pixel position from textureSize and turn it back into a place in
// the atlas with the size they know.
//
// The game's GPU compressor writes into the atlases itself, so with Low the app has the CPU compress (FactorioConfig).
#define _GNU_SOURCE
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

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
#define MAX_UNITS 192

static void say(const char* format, ...) {
    va_list args;
    va_start(args, format);
    fputs("Low sprites: ", stderr);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
    va_end(args);
}

// ---------------------------------------------------------------------------------------------------------------------
// BC blocks: decoded to 16 texels, an 8x8 of them averaged to 4x4, encoded again.

enum codec { BC1, BC3, BC4, BC5 };

static int codec_of(GLenum format, enum codec* out) {
    switch (format) {
    case 0x83F0: case 0x8C4C: *out = BC1; return 1;   // RGB S3TC DXT1, its sRGB
    case 0x83F3: case 0x8C4F: *out = BC3; return 1;   // RGBA S3TC DXT5, its sRGB
    case 0x8DBB: *out = BC4; return 1;                // RED RGTC1
    case 0x8DBD: *out = BC5; return 1;                // RG RGTC2
    default: return 0;                                // signed RGTC, DXT1 with alpha, DXT3, BPTC: left as they are
    }
}

static int block_bytes(enum codec c) { return c == BC1 || c == BC4 ? 8 : 16; }

static void color565(uint16_t c, int rgb[3]) {
    rgb[0] = ((c >> 11) & 31) * 255 / 31;
    rgb[1] = ((c >> 5) & 63) * 255 / 63;
    rgb[2] = (c & 31) * 255 / 31;
}

// The 16 texels' RGB of a BC1 color block, 4 colors always (as BC3 reads its own).
static void decode_color(const uint8_t* b, uint8_t out[16][4]) {
    const uint16_t c0 = b[0] | b[1] << 8, c1 = b[2] | b[3] << 8;
    int p[4][3];
    color565(c0, p[0]);
    color565(c1, p[1]);
    const int four = c0 > c1;
    for (int k = 0; k < 3; k++) {
        p[2][k] = four ? (2 * p[0][k] + p[1][k]) / 3 : (p[0][k] + p[1][k]) / 2;
        p[3][k] = four ? (p[0][k] + 2 * p[1][k]) / 3 : 0;
    }
    const uint32_t bits = b[4] | b[5] << 8 | b[6] << 16 | (uint32_t)b[7] << 24;
    for (int t = 0; t < 16; t++)
        for (int k = 0; k < 3; k++) out[t][k] = (uint8_t)p[(bits >> (2 * t)) & 3][k];
}

static void decode_bc4(const uint8_t* b, uint8_t out[16]) {
    int v[8];
    v[0] = b[0];
    v[1] = b[1];
    if (v[0] > v[1])
        for (int i = 1; i < 7; i++) v[i + 1] = ((7 - i) * v[0] + i * v[1]) / 7;
    else {
        for (int i = 1; i < 5; i++) v[i + 1] = ((5 - i) * v[0] + i * v[1]) / 5;
        v[6] = 0;
        v[7] = 255;
    }
    uint64_t bits = 0;
    for (int i = 0; i < 6; i++) bits |= (uint64_t)b[2 + i] << (8 * i);
    for (int t = 0; t < 16; t++) out[t] = (uint8_t)v[(bits >> (3 * t)) & 7];
}

static void encode_bc4(const uint8_t in[16], uint8_t* b) {
    int lo = 255, hi = 0;
    for (int t = 0; t < 16; t++) {
        if (in[t] < lo) lo = in[t];
        if (in[t] > hi) hi = in[t];
    }
    memset(b, 0, 8);
    b[0] = (uint8_t)hi;
    b[1] = (uint8_t)lo;
    if (hi == lo) return;   // 6-value mode with equal ends: index 0 is the value
    int v[8];
    v[0] = hi;
    v[1] = lo;
    for (int i = 1; i < 7; i++) v[i + 1] = ((7 - i) * hi + i * lo) / 7;
    uint64_t bits = 0;
    for (int t = 0; t < 16; t++) {
        int best = 0, error = 1 << 30;
        for (int i = 0; i < 8; i++) {
            const int e = abs(v[i] - in[t]);
            if (e < error) error = e, best = i;
        }
        bits |= (uint64_t)best << (3 * t);
    }
    for (int i = 0; i < 6; i++) b[2 + i] = (uint8_t)(bits >> (8 * i));
}

static uint16_t to565(const float c[3]) {
    int r = (int)(c[0] * 31.0f / 255.0f + 0.5f), g = (int)(c[1] * 63.0f / 255.0f + 0.5f),
        bl = (int)(c[2] * 31.0f / 255.0f + 0.5f);
    r = r < 0 ? 0 : r > 31 ? 31 : r;
    g = g < 0 ? 0 : g > 63 ? 63 : g;
    bl = bl < 0 ? 0 : bl > 31 ? 31 : bl;
    return (uint16_t)(r << 11 | g << 5 | bl);
}

// Indices of [in] against ends [c0] and [c1] (4 colors); their total squared error.
static long color_indices(const uint8_t in[16][4], uint16_t c0, uint16_t c1, uint32_t* bits) {
    int p[4][3];
    color565(c0, p[0]);
    color565(c1, p[1]);
    for (int k = 0; k < 3; k++) {
        p[2][k] = (2 * p[0][k] + p[1][k]) / 3;
        p[3][k] = (p[0][k] + 2 * p[1][k]) / 3;
    }
    long total = 0;
    *bits = 0;
    for (int t = 0; t < 16; t++) {
        int best = 0;
        long error = 1L << 40;
        for (int i = 0; i < 4; i++) {
            long e = 0;
            for (int k = 0; k < 3; k++) e += (long)(p[i][k] - in[t][k]) * (p[i][k] - in[t][k]);
            if (e < error) error = e, best = i;
        }
        total += error;
        *bits |= (uint32_t)best << (2 * t);
    }
    return total;
}

// A BC1 color block in 4-color mode: ends along the colors' main axis, then refined by least squares.
static void encode_color(const uint8_t in[16][4], uint8_t* b) {
    float mean[3] = {0, 0, 0};
    for (int t = 0; t < 16; t++)
        for (int k = 0; k < 3; k++) mean[k] += in[t][k] / 16.0f;
    float cov[6] = {0};
    for (int t = 0; t < 16; t++) {
        const float d[3] = {in[t][0] - mean[0], in[t][1] - mean[1], in[t][2] - mean[2]};
        cov[0] += d[0] * d[0], cov[1] += d[0] * d[1], cov[2] += d[0] * d[2];
        cov[3] += d[1] * d[1], cov[4] += d[1] * d[2], cov[5] += d[2] * d[2];
    }
    float axis[3] = {0.9f, 1.0f, 0.7f};
    for (int i = 0; i < 8; i++) {
        const float x = cov[0] * axis[0] + cov[1] * axis[1] + cov[2] * axis[2];
        const float y = cov[1] * axis[0] + cov[3] * axis[1] + cov[4] * axis[2];
        const float z = cov[2] * axis[0] + cov[4] * axis[1] + cov[5] * axis[2];
        float m = x * x + y * y + z * z;
        if (m < 1e-12f) break;
        m = 1.0f / __builtin_sqrtf(m);
        axis[0] = x * m, axis[1] = y * m, axis[2] = z * m;
    }
    float lo = 1e30f, hi = -1e30f;
    for (int t = 0; t < 16; t++) {
        const float s = (in[t][0] - mean[0]) * axis[0] + (in[t][1] - mean[1]) * axis[1] + (in[t][2] - mean[2]) * axis[2];
        if (s < lo) lo = s;
        if (s > hi) hi = s;
    }
    float e0[3], e1[3];
    for (int k = 0; k < 3; k++) e0[k] = mean[k] + axis[k] * hi, e1[k] = mean[k] + axis[k] * lo;
    uint16_t c0 = to565(e0), c1 = to565(e1);
    uint32_t bits;
    long error = color_indices(in, c0, c1, &bits);
    for (int pass = 0; pass < 2 && error > 0; pass++) {
        // The ends that fit these indices best: weights 1, 2/3, 1/3, 0 for the first.
        static const float w0[4] = {1.0f, 0.0f, 2.0f / 3.0f, 1.0f / 3.0f};
        float aa = 0, bb = 0, ab = 0, ax[3] = {0, 0, 0}, bx[3] = {0, 0, 0};
        for (int t = 0; t < 16; t++) {
            const float a = w0[(bits >> (2 * t)) & 3], c = 1.0f - a;
            aa += a * a, bb += c * c, ab += a * c;
            for (int k = 0; k < 3; k++) ax[k] += a * in[t][k], bx[k] += c * in[t][k];
        }
        const float det = aa * bb - ab * ab;
        if (det < 1e-6f && det > -1e-6f) break;
        float n0[3], n1[3];
        for (int k = 0; k < 3; k++) {
            n0[k] = (ax[k] * bb - bx[k] * ab) / det;
            n1[k] = (bx[k] * aa - ax[k] * ab) / det;
        }
        const uint16_t d0 = to565(n0), d1 = to565(n1);
        uint32_t next;
        const long e = color_indices(in, d0, d1, &next);
        if (e >= error) break;
        c0 = d0, c1 = d1, bits = next, error = e;
    }
    if (c0 < c1) {   // 4-color mode needs c0 > c1: swap the ends, and indices 0<->1, 2<->3
        const uint16_t c = c0;
        c0 = c1, c1 = c;
        bits ^= 0x55555555u;
    } else if (c0 == c1)
        bits = 0;   // read as 3 colors then, whose index 0 is still c0
    b[0] = (uint8_t)c0, b[1] = (uint8_t)(c0 >> 8), b[2] = (uint8_t)c1, b[3] = (uint8_t)(c1 >> 8);
    b[4] = (uint8_t)bits, b[5] = (uint8_t)(bits >> 8), b[6] = (uint8_t)(bits >> 16), b[7] = (uint8_t)(bits >> 24);
}

// One block from 4 (the 2x2 under it: top left, top right, bottom left, bottom right), each texel the plain average
// of the 2x2 under it: the game's sprites are premultiplied.
static void halve_blocks(enum codec c, const uint8_t* const src[4], uint8_t* out) {
    uint8_t texels[4][16][4];
    for (int q = 0; q < 4; q++) {
        memset(texels[q], 0, sizeof texels[q]);
        uint8_t channel[16];
        switch (c) {
        case BC1: decode_color(src[q], texels[q]); break;
        case BC3:
            decode_bc4(src[q], channel);
            for (int t = 0; t < 16; t++) texels[q][t][3] = channel[t];
            decode_color(src[q] + 8, texels[q]);
            break;
        case BC4:
            decode_bc4(src[q], channel);
            for (int t = 0; t < 16; t++) texels[q][t][0] = channel[t];
            break;
        case BC5:
            decode_bc4(src[q], channel);
            for (int t = 0; t < 16; t++) texels[q][t][0] = channel[t];
            decode_bc4(src[q] + 8, channel);
            for (int t = 0; t < 16; t++) texels[q][t][1] = channel[t];
            break;
        }
    }
    uint8_t half[16][4];
    for (int y = 0; y < 4; y++)
        for (int x = 0; x < 4; x++) {
            const int q = (y >= 2) * 2 + (x >= 2), sx = (x & 1) * 2, sy = (y & 1) * 2;
            for (int k = 0; k < 4; k++) {
                const int sum = texels[q][sy * 4 + sx][k] + texels[q][sy * 4 + sx + 1][k] +
                                texels[q][(sy + 1) * 4 + sx][k] + texels[q][(sy + 1) * 4 + sx + 1][k];
                half[y * 4 + x][k] = (uint8_t)((sum + 2) / 4);
            }
        }
    uint8_t channel[16];
    switch (c) {
    case BC1: encode_color(half, out); break;
    case BC3:
        for (int t = 0; t < 16; t++) channel[t] = half[t][3];
        encode_bc4(channel, out);
        encode_color(half, out + 8);
        break;
    case BC4:
        for (int t = 0; t < 16; t++) channel[t] = half[t][0];
        encode_bc4(channel, out);
        break;
    case BC5:
        for (int t = 0; t < 16; t++) channel[t] = half[t][0];
        encode_bc4(channel, out);
        for (int t = 0; t < 16; t++) channel[t] = half[t][1];
        encode_bc4(channel, out + 8);
        break;
    }
}

// The game's block [q] (top left, top right, bottom left, bottom right) of a block twice the size of [src]: the same
// ends, each index of that quarter of [src] taken for the 2x2 it covers. Exact: what was halved comes back as it was.
static void index_quarter(const uint8_t* src, uint8_t* out, int q, int bits) {
    uint64_t in = 0, result = 0;
    const int count = bits == 2 ? 4 : 6;   // the index bytes
    for (int i = 0; i < count; i++) in |= (uint64_t)src[i] << (8 * i);
    const int qx = (q & 1) * 2, qy = (q >> 1) * 2, mask = (1 << bits) - 1;
    for (int t = 0; t < 16; t++) {
        const int x = qx + (t & 3) / 2, y = qy + (t >> 2) / 2;
        result |= ((in >> (bits * (y * 4 + x))) & (uint64_t)mask) << (bits * t);
    }
    for (int i = 0; i < count; i++) out[i] = (uint8_t)(result >> (8 * i));
}

static void double_block(enum codec c, const uint8_t* src, int q, uint8_t* out) {
    switch (c) {
    case BC1:
        memcpy(out, src, 4);
        index_quarter(src + 4, out + 4, q, 2);
        break;
    case BC3:
        memcpy(out, src, 2), index_quarter(src + 2, out + 2, q, 3);
        memcpy(out + 8, src + 8, 4), index_quarter(src + 12, out + 12, q, 2);
        break;
    case BC4:
        memcpy(out, src, 2), index_quarter(src + 2, out + 2, q, 3);
        break;
    case BC5:
        memcpy(out, src, 2), index_quarter(src + 2, out + 2, q, 3);
        memcpy(out + 8, src + 8, 2), index_quarter(src + 10, out + 10, q, 3);
        break;
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// Shaders: textureSize and texelFetch of each sampler2D made to see the game's size; pocketfoundry_half_<name> is 1
// while the texture bound to it is kept at half (set before each draw), else 0.

struct names {
    int count;
    char** name;
    size_t* end;   // find_samplers: where its declaration ends, past the ';'
};

static int names_has(const struct names* n, const char* name, size_t length) {
    for (int i = 0; i < n->count; i++)
        if (strlen(n->name[i]) == length && !memcmp(n->name[i], name, length)) return 1;
    return 0;
}

static void names_add_at(struct names* n, const char* name, size_t length, size_t end) {
    if (names_has(n, name, length)) return;
    n->name = realloc(n->name, sizeof(char*) * (n->count + 1));
    n->end = realloc(n->end, sizeof(size_t) * (n->count + 1));
    n->end[n->count] = end;
    n->name[n->count++] = strndup(name, length);
}

static void names_add(struct names* n, const char* name, size_t length) { names_add_at(n, name, length, 0); }

static size_t names_end(const struct names* n, const char* name) {
    for (int i = 0; i < n->count; i++)
        if (!strcmp(n->name[i], name)) return n->end[i];
    return 0;
}

static void names_free(struct names* n) {
    for (int i = 0; i < n->count; i++) free(n->name[i]);
    free(n->name);
    free(n->end);
    n->count = 0;
    n->name = NULL;
    n->end = NULL;
}

struct text {
    char* s;
    size_t length, room;
};

static void text_add(struct text* t, const char* s, size_t length) {
    if (t->length + length + 1 > t->room) {
        t->room = (t->length + length + 1) * 2;
        t->s = realloc(t->s, t->room);
    }
    memcpy(t->s + t->length, s, length);
    t->length += length;
    t->s[t->length] = 0;
}

static void text_puts(struct text* t, const char* s) { text_add(t, s, strlen(s)); }

static int word(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'; }
static int space(char c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r'; }

// The word before [at], its [length].
static const char* word_before(const char* src, const char* at, size_t* length) {
    const char* p = at;
    while (p > src && space(p[-1])) p--;
    const char* end = p;
    while (p > src && word(p[-1])) p--;
    *length = end - p;
    return p;
}

// The sampler2D uniforms [src] declares: `uniform [precision] sampler2D name;`
static void find_samplers(const char* src, struct names* out) {
    for (const char* at = strstr(src, "sampler2D"); at; at = strstr(at + 9, "sampler2D")) {
        if ((at > src && word(at[-1])) || word(at[9])) continue;
        size_t n;
        const char* w = word_before(src, at, &n);
        if ((n == 4 && !memcmp(w, "lowp", 4)) || (n == 5 && !memcmp(w, "highp", 5)) ||
            (n == 7 && !memcmp(w, "mediump", 7)))
            w = word_before(src, w, &n);
        if (n != 7 || memcmp(w, "uniform", 7)) continue;
        const char* name = at + 9;
        while (space(*name)) name++;
        const char* stop = name;
        while (word(*stop)) stop++;
        const char* semicolon = stop;
        while (space(*semicolon)) semicolon++;
        if (stop > name && *semicolon == ';') names_add_at(out, name, stop - name, semicolon + 1 - src);
    }
}

// [src][from, to) with its textureSize and texelFetch calls of [samplers] rewritten; the ones changed go in [used].
static void rewrite(const char* src, size_t from, size_t to, const struct names* samplers, struct names* used,
                    struct text* out) {
    size_t i = from;
    while (i < to) {
        const char* a = strstr(src + i, "textureSize");
        const char* b = strstr(src + i, "texelFetch");
        if (a && (size_t)(a - src) >= to) a = NULL;
        if (b && (size_t)(b - src) >= to) b = NULL;
        if (!a && !b) {
            text_add(out, src + i, to - i);
            return;
        }
        const char* at = !b || (a && a < b) ? a : b;
        const int size = at == a;
        const size_t name_end = (at - src) + (size ? 11 : 10);
        size_t open = name_end;
        while (open < to && space(src[open])) open++;
        if ((at > src && word(at[-1])) || open >= to || src[open] != '(' || word(src[name_end])) {
            text_add(out, src + i, name_end - i);
            i = name_end;
            continue;
        }
        // Its arguments, split at the top level.
        size_t starts[8], ends[8];
        int count = 0, depth = 0;
        size_t start = open + 1, close = 0;
        for (size_t k = open + 1; k < to; k++) {
            const char c = src[k];
            if (c == '(') depth++;
            else if (c == ')' && depth > 0) depth--;
            else if ((c == ',' || c == ')') && depth == 0) {
                if (count < 8) starts[count] = start, ends[count] = k;
                count++;
                start = k + 1;
                if (c == ')') {
                    close = k;
                    break;
                }
            }
        }
        size_t n0 = count ? starts[0] : 0, n1 = count ? ends[0] : 0;
        while (n0 < n1 && space(src[n0])) n0++;
        while (n1 > n0 && space(src[n1 - 1])) n1--;
        if (!close || count > 8 || !names_has(samplers, src + n0, n1 - n0) || (!size && count < 2)) {
            text_add(out, src + i, name_end - i);
            i = name_end;
            continue;
        }
        names_add(used, src + n0, n1 - n0);
        char shift[160];
        snprintf(shift, sizeof shift, "pocketfoundry_half_%.*s", (int)(n1 - n0), src + n0);
        text_add(out, src + i, (at - src) - i);
        if (size) text_puts(out, "(");
        text_puts(out, size ? "textureSize(" : "texelFetch(");
        text_add(out, src + n0, n1 - n0);
        for (int k = 1; k < count; k++) {
            text_puts(out, ", ");
            if (!size && k == 1) text_puts(out, "((");
            rewrite(src, starts[k], ends[k], samplers, used, out);
            if (!size && k == 1) {
                text_puts(out, ") >> ");
                text_puts(out, shift);
                text_puts(out, ")");
            }
        }
        text_puts(out, ")");
        if (size) {
            text_puts(out, " << ");
            text_puts(out, shift);
            text_puts(out, ")");
        }
        i = close + 1;
    }
}

// [src] rewritten, or NULL when it has nothing to change; the samplers changed go in [used].
static char* rewrite_shader(const char* src, struct names* used) {
    if (!strstr(src, "textureSize") && !strstr(src, "texelFetch")) return NULL;
    struct names samplers = {0};
    find_samplers(src, &samplers);
    struct text out = {0};
    if (samplers.count) rewrite(src, 0, strlen(src), &samplers, used, &out);   // which ones it changes
    if (!used->count) {
        names_free(&samplers);
        free(out.s);
        return NULL;
    }
    // Each shift declared right after its sampler, then the calls rewritten.
    struct text declared = {0};
    const size_t length = strlen(src);
    size_t from = 0;
    for (;;) {
        size_t next = (size_t)-1;
        const char* name = NULL;
        for (int i = 0; i < used->count; i++) {
            const size_t end = names_end(&samplers, used->name[i]);
            if (end > from && end < next) next = end, name = used->name[i];
        }
        if (!name) break;
        text_add(&declared, src + from, next - from);
        text_puts(&declared, "\nuniform int pocketfoundry_half_");
        text_puts(&declared, name);
        text_puts(&declared, ";");
        from = next;
    }
    text_add(&declared, src + from, length - from);
    names_free(&samplers);
    find_samplers(declared.s, &samplers);
    struct names again = {0};
    out.length = 0;
    rewrite(declared.s, 0, declared.length, &samplers, &again, &out);
    names_free(&samplers);
    names_free(&again);
    free(declared.s);
    return out.s;
}

#ifndef LOW_TEST_ONLY

// ---------------------------------------------------------------------------------------------------------------------
// The real libraries, and what passes straight through to them.

static void* gl_library;
static void* egl_library;
static void* (*real_glXGetProcAddressARB)(const char*);
static void* (*real_eglGetProcAddress)(const char*);
static int through_egl;   // which one SDL asked first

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

// Each one jumps to the real function, its arguments untouched.
#define FORWARD(name) \
    __attribute__((visibility("hidden"))) void* forward_##name; \
    __asm__(".text\n.globl " #name "\n.type " #name ", %function\n" #name ":\n" \
            "  adrp x16, forward_" #name "\n  ldr x16, [x16, #:lo12:forward_" #name "]\n  br x16\n" \
            ".size " #name ", .-" #name "\n");
EGL_FORWARDS(FORWARD)
GLX_FORWARDS(FORWARD)

// As SDL finds them: through EGL, the OpenGL library's own first (MobileGlues' EGL shim gives Android's stubs for some
// of its names, which do nothing); through GLX, glXGetProcAddress first.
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

// ---------------------------------------------------------------------------------------------------------------------
// The calls this layer changes, each with its real one.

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

// What the layer itself calls.
static void (*gl_GetIntegerv)(GLenum, GLint*);
static void (*gl_BindBuffer)(GLenum, GLuint);
static void* (*gl_MapBufferRange)(GLenum, GLintptr, GLsizeiptr, GLbitfield);
static GLboolean (*gl_UnmapBuffer)(GLenum);
static GLint (*gl_GetUniformLocation)(GLuint, const GLchar*);
static void (*gl_GetUniformiv)(GLuint, GLint, GLint*);
static void (*gl_BufferSubData)(GLenum, GLintptr, GLsizeiptr, const void*);

static void load_own(void) {
    if (gl_GetIntegerv) return;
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

// ---------------------------------------------------------------------------------------------------------------------
// Textures kept at half, and the blocks of theirs still waiting for the rest of their 2x2.

#define HALF_FROM 1024
#define MAX_LEVELS 16

struct texture {
    int half;
    enum codec codec;
    GLenum format;
    GLsizei width, height;   // the game's, of level 0
    int levels;              // the ones kept: the game's last can be one too many at half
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
        textures = realloc(textures, sizeof *textures * room);
        memset(textures + texture_room, 0, sizeof *textures * (room - texture_room));
        texture_room = room;
    }
    return &textures[id];
}

static int is_half(GLuint id) {
    pthread_mutex_lock(&lock);
    const struct texture* t = texture_of(id, 0);
    const int half = t && t->half;
    pthread_mutex_unlock(&lock);
    return half;
}

static GLsizei level_size(GLsizei size, int level) { return size >> level ? size >> level : 1; }
static GLsizei blocks(GLsizei size) { return (size + 3) / 4; }

static GLuint bound_2d(void) {
    load_own();
    GLint id = 0;
    gl_GetIntegerv(GL_TEXTURE_BINDING_2D, &id);
    return (GLuint)id;
}

// A 2x2 of the game's blocks split between uploads: the ones received so far.
struct group {
    GLuint texture;
    int level, x, y;   // in blocks of the half level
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

// While the atlases load: what the layer did, every 10 s while it changes.
static void* report(void* unused) {
    (void)unused;
    long last = -1;
    int still = 0;
    for (;;) {
        struct timespec ten = {10, 0};
        nanosleep(&ten, NULL);
        pthread_mutex_lock(&lock);
        // 30 s without an upload: the atlases are loaded, and the 2x2s still waiting for the rest won't get it.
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

// The levels kept of a texture of [format], [width] by [height] at level 0 if it's kept at half, else 0; recorded
// for [id].
static int start_texture(GLuint id, GLenum format, GLsizei width, GLsizei height, int levels) {
    enum codec codec;
    const int half = id && codec_of(format, &codec) && width >= HALF_FROM && height >= 8;
    pthread_mutex_lock(&lock);
    struct texture* t = texture_of(id, 1);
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

// [width] by [height] blocks of [t]'s half [level] at [x], [y] (blocks), written to the texture bound now.
static void write_blocks(const struct texture* t, int level, int x, int y, int width, int height, const uint8_t* data) {
    const GLsizei w = level_size(t->width / 2, level), h = level_size(t->height / 2, level);
    const GLsizei px = x * 4, py = y * 4;
    const GLsizei pw = (x + width) * 4 > w ? w - px : width * 4, ph = (y + height) * 4 > h ? h - py : height * 4;
    if (pw <= 0 || ph <= 0) return;
    real_glCompressedTexSubImage2D(GL_TEXTURE_2D, level, px, py, pw, ph, t->format,
                                   width * height * block_bytes(t->codec), data);
}

// The game's block (bx, by), of [src]'s blocks [sw] wide from (sx, sy).
static const uint8_t* game_block(const uint8_t* src, int sx, int sy, int sw, int bx, int by, int size) {
    return src + ((size_t)(by - sy) * sw + (bx - sx)) * size;
}

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

// The game's blocks [sw] by [sh] at (sx, sy) of [level], written at half to [id] (bound now) in one upload: every 2x2
// they touch. A 2x2 split with another upload is written with what has come of it so far, the rest transparent, and
// kept until the rest comes: the upload that brings it writes the 2x2 whole.
static void upload_half(GLuint id, const struct texture* t, int level, int sx, int sy, int sw, int sh,
                        const uint8_t* src) {
    if (level >= t->levels) return;
    const double started = now();
    const int size = block_bytes(t->codec);
    const int game_w = blocks(level_size(t->width, level)), game_h = blocks(level_size(t->height, level));
    const int half_w = blocks(level_size(t->width / 2, level)), half_h = blocks(level_size(t->height / 2, level));
    int gx0 = sx / 2, gy0 = sy / 2, gx1 = (sx + sw + 1) / 2, gy1 = (sy + sh + 1) / 2;
    if (gx1 > half_w) gx1 = half_w;
    if (gy1 > half_h) gy1 = half_h;
    if (gx1 <= gx0 || gy1 <= gy0) return;
    const int w = gx1 - gx0, h = gy1 - gy0;
    uint8_t* out = malloc((size_t)w * h * size);
    static const uint8_t clear[16] = {0};
    for (int gy = gy0; gy < gy1; gy++)
        for (int gx = gx0; gx < gx1; gx++) {
            // Each of its 4: from this upload, past the level's edge its neighbor, else the one kept from before.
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
                if ((g->mask & whole) == whole) {   // whole now: written so, and forgotten
                    *link = g->next;
                    free(g);
                    split_groups--;
                }
                pthread_mutex_unlock(&lock);
            }
            for (int q = 0; q < 4; q++) {
                // Past the right edge the left one, past the bottom the top one.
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
}

// The game's upload of [level] at (x, y), [width] by [height] texels, to [id] (bound now): at half if it's kept so.
// [data] is an offset into the bound unpack buffer, if one is bound.
static int sub_image(GLuint id, GLint level, GLint x, GLint y, GLsizei width, GLsizei height, GLenum format,
                     GLsizei size, const void* data) {
    pthread_mutex_lock(&lock);
    struct texture* found = texture_of(id, 0);
    struct texture t = found ? *found : (struct texture){0};
    pthread_mutex_unlock(&lock);
    if (!t.half) return 0;
    if (format != t.format || (x & 3) || (y & 3)) {
        say("an upload to atlas %u at %d,%d in format 0x%x left out", id, x, y, format);
        return 1;
    }
    const int sw = blocks(width), sh = blocks(height);
    if (size < sw * sh * block_bytes(t.codec)) return 1;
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
        // Copied out, so the buffer can go back before the layer's own uploads, which read client memory.
        uint8_t* copy = malloc(size);
        memcpy(copy, src, size);
        gl_UnmapBuffer(GL_PIXEL_UNPACK_BUFFER);
        gl_BindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        pthread_mutex_lock(&lock);
        buffer_uploads++;
        buffer_seconds += now() - started;
        pthread_mutex_unlock(&lock);
        upload_half(id, &t, level, x / 4, y / 4, sw, sh, copy);
        gl_BindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)unpack);
        free(copy);
    } else
        upload_half(id, &t, level, x / 4, y / 4, sw, sh, src);
    return 1;
}

// ---------------------------------------------------------------------------------------------------------------------
// The hooks.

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
    if (unit < MAX_UNITS) bound_units[unit] = texture;   // any target: a 2D one is the one asked about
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
            // A BC format with no data: an atlas the game fills later. Anything else forgets one made here before.
            const int bc = !data && codec_of((GLenum)format, &codec);
            if (start_texture(id, bc ? (GLenum)format : 0, width, height, MAX_LEVELS)) {
                real_glTexImage2D(target, 0, format, width / 2, height / 2, border, data_format, type, NULL);
                return;
            }
        } else if (is_half(id)) {
            const struct texture* t = texture_of(id, 0);
            if (level < t->levels)
                real_glTexImage2D(target, level, format, level_size(t->width / 2, level),
                                  level_size(t->height / 2, level), border, data_format, type, NULL);
            return;
        }
    }
    real_glTexImage2D(target, level, format, width, height, border, data_format, type, data);
}

static void hook_glCompressedTexImage2D(GLenum target, GLint level, GLenum format, GLsizei width, GLsizei height,
                                        GLint border, GLsizei size, const void* data) {
    if (target == GL_TEXTURE_2D) {
        const GLuint id = bound_2d();
        if (level == 0) start_texture(id, format, width, height, MAX_LEVELS);
        pthread_mutex_lock(&lock);
        const struct texture* found = texture_of(id, 0);
        const struct texture t = found ? *found : (struct texture){0};
        pthread_mutex_unlock(&lock);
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
        // Through the 2D binding, which the layer's writes use: put back after.
        const GLuint was = bound_2d();
        real_glBindTexture(GL_TEXTURE_2D, id);
        sub_image(id, level, x, y, width, height, format, size, data);
        real_glBindTexture(GL_TEXTURE_2D, was);
        return;
    }
    real_glCompressedTextureSubImage2D(id, level, x, y, width, height, format, size, data);
}

// The game's own sizes for a texture kept at half.
static int game_size(GLuint id, GLint level, GLenum name, GLint* out) {
    pthread_mutex_lock(&lock);
    const struct texture* found = texture_of(id, 0);
    const struct texture t = found ? *found : (struct texture){0};
    pthread_mutex_unlock(&lock);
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

// The game reading back [level] of [id], kept at half (Factorio's fast start keeps the atlases on disk): its own
// size, each block doubled from the half one. With a pack buffer bound, [out] is an offset into it.
static int read_back(GLuint id, GLint level, void* out, GLsizei room) {
    pthread_mutex_lock(&lock);
    const struct texture* found = texture_of(id, 0);
    const struct texture t = found ? *found : (struct texture){0};
    pthread_mutex_unlock(&lock);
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
    if (pack) gl_BindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    uint8_t* half = malloc((size_t)half_w * half_h * size);
    // Through the 2D binding: the call the app's driver check finds right (MobileGlues has no DSA one).
    if (real_glGetCompressedTexImage) {
        const GLuint was = bound_2d();
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, id);
        real_glGetCompressedTexImage(GL_TEXTURE_2D, kept, half);
        if (was != id) real_glBindTexture(GL_TEXTURE_2D, was);
    } else
        real_glGetCompressedTextureImage(id, kept, half_w * half_h * size, half);
    uint8_t* full = pack ? malloc(want) : out;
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

// Shaders and programs: the samplers rewritten in each, and each program's shifts.
struct uniform {
    GLint sampler, shift, unit, last;
};

struct program {
    struct names samplers;   // from its shaders
    int count;
    struct uniform* uniforms;
    int dirty;               // its sampler units may have changed
};

static struct names* shader_samplers;
static GLuint shader_room;
static struct program* programs;
static GLuint program_room;

static void* grow(void* array, GLuint* room, GLuint id, size_t size) {
    if (id < *room) return array;
    GLuint next = *room ? *room : 256;
    while (next <= id) next *= 2;
    array = realloc(array, size * next);
    memset((char*)array + size * *room, 0, size * (next - *room));
    *room = next;
    return array;
}

static void hook_glShaderSource(GLuint shader, GLsizei count, const GLchar* const* strings, const GLint* lengths) {
    struct text src = {0};
    for (GLsizei i = 0; i < count; i++)
        text_add(&src, strings[i], lengths && lengths[i] >= 0 ? (size_t)lengths[i] : strlen(strings[i]));
    struct names used = {0};
    char* changed = src.s ? rewrite_shader(src.s, &used) : NULL;
    pthread_mutex_lock(&lock);
    shader_samplers = grow(shader_samplers, &shader_room, shader, sizeof *shader_samplers);
    names_free(&shader_samplers[shader]);
    shader_samplers[shader] = used;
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
    programs = grow(programs, &program_room, program, sizeof *programs);
    if (shader < shader_room)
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
        for (int i = 0; i < p->samplers.count; i++) {
            char shift[160];
            snprintf(shift, sizeof shift, "pocketfoundry_half_%s", p->samplers.name[i]);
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

// Before each draw: the current program's shifts, 1 for each sampler whose texture is kept at half.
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

// ---------------------------------------------------------------------------------------------------------------------
// Where SDL gets the functions.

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

#endif
