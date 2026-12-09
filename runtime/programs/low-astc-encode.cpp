// Arm's astcenc for the GL layer, which is C: ASTC 4x4 blocks from RGBA8 and back, one image a call on the calling
// thread, so the layer's workers each encode their own piece.
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <vector>

#include "astcenc.h"
#include "low-astc.h"

namespace {

float effort = ASTCENC_PRE_FASTEST;

// A context a thread: astcenc_compress_image wants every thread a context has to take part in each image.
struct Contexts {
    astcenc_context* encode = nullptr;
    astcenc_context* decode = nullptr;
    std::vector<uint8_t> image;
    ~Contexts() {
        if (encode) astcenc_context_free(encode);
        if (decode) astcenc_context_free(decode);
    }
};
thread_local Contexts contexts;

astcenc_context* context(bool decode) {
    astcenc_context*& made = decode ? contexts.decode : contexts.encode;
    if (made) return made;
    astcenc_config config;
    const unsigned flags = ASTCENC_FLG_USE_DECODE_UNORM8 | (decode ? ASTCENC_FLG_DECOMPRESS_ONLY : 0);
    if (astcenc_config_init(ASTCENC_PRF_LDR, 4, 4, 1, effort, flags, &config) != ASTCENC_SUCCESS) return nullptr;
    if (astcenc_context_alloc(&config, 1, &made, nullptr) != ASTCENC_SUCCESS) made = nullptr;
    return made;
}

const astcenc_swizzle RGBA{ASTCENC_SWZ_R, ASTCENC_SWZ_G, ASTCENC_SWZ_B, ASTCENC_SWZ_A};

}  // namespace

extern "C" int low_astc_set_effort(const char* name) {
    if (!name || !*name || !strcmp(name, "fastest")) effort = ASTCENC_PRE_FASTEST;
    else if (!strcmp(name, "fast")) effort = ASTCENC_PRE_FAST;
    else if (!strcmp(name, "medium")) effort = ASTCENC_PRE_MEDIUM;
    else if (!strcmp(name, "thorough")) effort = ASTCENC_PRE_THOROUGH;
    else return 0;
    return 1;
}

extern "C" int low_astc_encode(const uint8_t* rgba, size_t stride, int width, int height, uint8_t* blocks) {
    astcenc_context* c = context(false);
    if (!c || width <= 0 || height <= 0) return 0;
    std::vector<uint8_t>& image = contexts.image;
    image.resize((size_t)width * height * 4);
    for (int y = 0; y < height; y++) memcpy(&image[(size_t)y * width * 4], rgba + y * stride, (size_t)width * 4);
    void* slice = image.data();
    astcenc_image in{(unsigned)width, (unsigned)height, 1, ASTCENC_TYPE_U8, &slice};
    const size_t size = (size_t)((width + 3) / 4) * ((height + 3) / 4) * 16;
    const astcenc_error done = astcenc_compress_image(c, &in, &RGBA, blocks, size, 0);
    astcenc_compress_reset(c);
    return done == ASTCENC_SUCCESS;
}

extern "C" int low_astc_decode(const uint8_t* blocks, int width, int height, uint8_t* rgba) {
    astcenc_context* c = context(true);
    if (!c || width <= 0 || height <= 0) return 0;
    void* slice = rgba;
    astcenc_image out{(unsigned)width, (unsigned)height, 1, ASTCENC_TYPE_U8, &slice};
    const size_t size = (size_t)((width + 3) / 4) * ((height + 3) / 4) * 16;
    const astcenc_error done = astcenc_decompress_image(c, blocks, size, &out, &RGBA, 0);
    astcenc_decompress_reset(c);
    return done == ASTCENC_SUCCESS;
}
