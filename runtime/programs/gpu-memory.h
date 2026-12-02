#include <stdint.h>

#define MAX_LEVELS 16

static int level_size(int size, int level) { return size >> level ? size >> level : 1; }

static int64_t sized_texel_bytes(unsigned format) {
    switch (format) {
    case GL_R8: case GL_R8_SNORM: case GL_R8I: case GL_R8UI: case GL_ALPHA8: case GL_LUMINANCE8: case GL_INTENSITY8:
    case GL_R3_G3_B2: case GL_STENCIL_INDEX8:
        return 1;
    case GL_RG8: case GL_RG8_SNORM: case GL_RG8I: case GL_RG8UI: case GL_R16: case GL_R16_SNORM: case GL_R16F:
    case GL_R16I: case GL_R16UI: case GL_RGB565: case GL_RGBA4: case GL_RGB5_A1: case GL_LUMINANCE8_ALPHA8:
    case GL_LUMINANCE16: case GL_ALPHA16: case GL_DEPTH_COMPONENT16:
        return 2;
    case GL_RGB16: case GL_RGB16_SNORM: case GL_RGB16F: case GL_RGB16I: case GL_RGB16UI: case GL_RGBA16:
    case GL_RGBA16_SNORM: case GL_RGBA16F: case GL_RGBA16I: case GL_RGBA16UI: case GL_RG32F: case GL_RG32I:
    case GL_RG32UI: case GL_DEPTH32F_STENCIL8:
        return 8;
    case GL_RGB32F: case GL_RGB32I: case GL_RGB32UI: case GL_RGBA32F: case GL_RGBA32I: case GL_RGBA32UI:
        return 16;
    default:
        return 0;
    }
}

static int channels_of(unsigned format) {
    switch (format) {
    case GL_RED: case GL_ALPHA: case GL_LUMINANCE: case GL_INTENSITY: case GL_DEPTH_COMPONENT: case GL_STENCIL_INDEX:
        return 1;
    case GL_RG: case GL_LUMINANCE_ALPHA:
        return 2;
    // GPUs keep three channels in the room of four.
    case GL_RGB: case GL_BGR: case GL_RGBA: case GL_BGRA:
        return 4;
    default:
        return 0;
    }
}

// OpenGL ES sizes an unsized format by the type of the pixels given with it, and Mesa picks a format to match them.
static int64_t texel_bytes(unsigned format, unsigned type) {
    const int64_t sized = sized_texel_bytes(format);
    if (sized) return sized;
    if (format == GL_DEPTH_STENCIL) return type == GL_FLOAT_32_UNSIGNED_INT_24_8_REV ? 8 : 4;
    const int channels = channels_of(format);
    if (!channels) return 4;
    switch (type) {
    case GL_UNSIGNED_BYTE_3_3_2: case GL_UNSIGNED_BYTE_2_3_3_REV:
        return 1;
    case GL_UNSIGNED_SHORT_5_6_5: case GL_UNSIGNED_SHORT_5_6_5_REV: case GL_UNSIGNED_SHORT_4_4_4_4:
    case GL_UNSIGNED_SHORT_4_4_4_4_REV: case GL_UNSIGNED_SHORT_5_5_5_1: case GL_UNSIGNED_SHORT_1_5_5_5_REV:
        return 2;
    case GL_UNSIGNED_INT_8_8_8_8: case GL_UNSIGNED_INT_8_8_8_8_REV: case GL_UNSIGNED_INT_10_10_10_2:
    case GL_UNSIGNED_INT_2_10_10_10_REV: case GL_UNSIGNED_INT_10F_11F_11F_REV: case GL_UNSIGNED_INT_5_9_9_9_REV:
        return 4;
    case GL_SHORT: case GL_UNSIGNED_SHORT: case GL_HALF_FLOAT:
        return channels * 2;
    case GL_INT: case GL_UNSIGNED_INT: case GL_FLOAT:
        return channels * 4;
    default:
        return channels;
    }
}

static const uint8_t ASTC_BLOCKS[14][2] = {
    {4, 4}, {5, 4}, {5, 5}, {6, 5}, {6, 6}, {8, 5}, {8, 6}, {8, 8}, {10, 5}, {10, 6}, {10, 8}, {10, 10}, {12, 10}, {12, 12},
};

static int block_size(unsigned format, int* width, int* height) {
    *width = *height = 4;
    switch (format) {
    case GL_COMPRESSED_RGB_S3TC_DXT1_EXT: case GL_COMPRESSED_RGBA_S3TC_DXT1_EXT:
    case GL_COMPRESSED_SRGB_S3TC_DXT1_EXT: case GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT1_EXT:
    case GL_COMPRESSED_RED_RGTC1: case GL_COMPRESSED_SIGNED_RED_RGTC1:
    case GL_COMPRESSED_RGB8_ETC2: case GL_COMPRESSED_SRGB8_ETC2: case GL_COMPRESSED_RGB8_PUNCHTHROUGH_ALPHA1_ETC2:
    case GL_COMPRESSED_SRGB8_PUNCHTHROUGH_ALPHA1_ETC2: case GL_COMPRESSED_R11_EAC: case GL_COMPRESSED_SIGNED_R11_EAC:
        return 8;
    case GL_COMPRESSED_RGBA_S3TC_DXT3_EXT: case GL_COMPRESSED_RGBA_S3TC_DXT5_EXT:
    case GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT3_EXT: case GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT5_EXT:
    case GL_COMPRESSED_RG_RGTC2: case GL_COMPRESSED_SIGNED_RG_RGTC2:
    case GL_COMPRESSED_RGBA_BPTC_UNORM: case GL_COMPRESSED_SRGB_ALPHA_BPTC_UNORM:
    case GL_COMPRESSED_RGB_BPTC_SIGNED_FLOAT: case GL_COMPRESSED_RGB_BPTC_UNSIGNED_FLOAT:
    case GL_COMPRESSED_RGBA8_ETC2_EAC: case GL_COMPRESSED_SRGB8_ALPHA8_ETC2_EAC:
    case GL_COMPRESSED_RG11_EAC: case GL_COMPRESSED_SIGNED_RG11_EAC:
        return 16;
    }
    unsigned astc = format - GL_COMPRESSED_RGBA_ASTC_4x4_KHR;
    if (astc >= 14) astc = format - GL_COMPRESSED_SRGB8_ALPHA8_ASTC_4x4_KHR;
    if (astc >= 14) return 0;
    *width = ASTC_BLOCKS[astc][0];
    *height = ASTC_BLOCKS[astc][1];
    return 16;
}

static int64_t image_bytes(unsigned format, unsigned type, int width, int height, int depth) {
    if (width <= 0 || height <= 0 || depth <= 0) return 0;
    int block_width, block_height;
    const int block = block_size(format, &block_width, &block_height);
    if (block)
        return (int64_t)((width + block_width - 1) / block_width) * ((height + block_height - 1) / block_height) *
               depth * block;
    return (int64_t)width * height * depth * texel_bytes(format, type);
}

static int cube_face(unsigned target) {
    const unsigned face = target - GL_TEXTURE_CUBE_MAP_POSITIVE_X;
    return face < 6 ? (int)face : -1;
}

static unsigned texture_target(unsigned target) { return cube_face(target) >= 0 ? GL_TEXTURE_CUBE_MAP : target; }

// A 1D array's height and a 2D or cube array's depth are its layers, the same at every level.
static void level_dims(unsigned target, int level, int* width, int* height, int* depth) {
    *width = level_size(*width, level);
    if (target != GL_TEXTURE_1D_ARRAY) *height = level_size(*height, level);
    if (target == GL_TEXTURE_3D) *depth = level_size(*depth, level);
}

static int full_levels(unsigned target, int width, int height, int depth) {
    int most = width;
    if (target != GL_TEXTURE_1D_ARRAY && height > most) most = height;
    if (target == GL_TEXTURE_3D && depth > most) most = depth;
    int levels = 1;
    while (levels < MAX_LEVELS && most >> levels) levels++;
    return levels;
}

static int64_t storage_bytes(unsigned target, int levels, unsigned format, int width, int height, int depth,
                             int samples) {
    const int most = full_levels(target, width, height, depth);
    int64_t bytes = 0;
    for (int level = 0; level < levels && level < most; level++) {
        int w = width, h = height, d = depth;
        level_dims(target, level, &w, &h, &d);
        bytes += image_bytes(format, 0, w, h, d);
    }
    return bytes * (target == GL_TEXTURE_CUBE_MAP ? 6 : 1) * (samples > 1 ? samples : 1);
}
