#include <stdint.h>
#include <stdlib.h>
#include <string.h>

enum codec { BC1, BC3, BC4, BC5 };

static int block_bytes(enum codec c) { return c == BC1 || c == BC4 ? 8 : 16; }

static void color565(uint16_t c, int rgb[3]) {
    rgb[0] = ((c >> 11) & 31) * 255 / 31;
    rgb[1] = ((c >> 5) & 63) * 255 / 63;
    rgb[2] = (c & 31) * 255 / 31;
}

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
    if (c0 < c1) {   // 4-color mode needs c0 > c1
        const uint16_t c = c0;
        c0 = c1, c1 = c;
        bits ^= 0x55555555u;
    } else if (c0 == c1)
        bits = 0;   // equal ends read as 3 colors, whose index 0 is still c0
    b[0] = (uint8_t)c0, b[1] = (uint8_t)(c0 >> 8), b[2] = (uint8_t)c1, b[3] = (uint8_t)(c1 >> 8);
    b[4] = (uint8_t)bits, b[5] = (uint8_t)(bits >> 8), b[6] = (uint8_t)(bits >> 16), b[7] = (uint8_t)(bits >> 24);
}

// The game's sprites are premultiplied.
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

static void index_quarter(const uint8_t* src, uint8_t* out, int q, int bits) {
    uint64_t in = 0, result = 0;
    const int count = bits == 2 ? 4 : 6;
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
