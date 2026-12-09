// Arm's astcenc for the GL layer, which is C: ASTC 4x4 blocks from RGBA8 and back, one image a call on the calling
// thread, so the layer's workers each encode their own piece.
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <mutex>
#include <vector>

#include "astcenc.h"
#include "astcenc_internal_entry.h"
#include "low-astc.h"

namespace {

float effort = ASTCENC_PRE_FASTEST;

// A context a thread: astcenc_compress_image wants every thread a context has to take part in each image. Each had
// its own tables, 4.5 MB of them in memory: the threads' contexts share the first one's.
astcenc_context* root = nullptr;
std::mutex root_lock;

struct Contexts {
    astcenc_context* own = nullptr;
    std::vector<uint8_t> image;
    ~Contexts() {
        if (own) astcenc_context_free(own);
    }
};
thread_local Contexts contexts;

astcenc_context* context() {
    if (contexts.own) return contexts.own;
    std::lock_guard<std::mutex> guard(root_lock);
    if (!root) {
        astcenc_config config;
        const bool made = astcenc_config_init(ASTCENC_PRF_LDR, 4, 4, 1, effort, ASTCENC_FLG_USE_DECODE_UNORM8,
                                              &config) == ASTCENC_SUCCESS;
        // A Medium start encodes 730 Mpixels. On the game's sprites one candidate, and no search past 40 dB, made
        // astcenc's fastest 1.6 times as fast for 0.2 dB.
        if (made && effort == ASTCENC_PRE_FASTEST) {
            config.tune_candidate_limit = 1;
            config.tune_2partitioning_candidate_limit = 1;
            config.tune_refinement_limit = 1;
            config.tune_db_limit = 40;
        }
        if (!made || astcenc_context_alloc(&config, 1, &root, nullptr) != ASTCENC_SUCCESS) root = nullptr;
    }
    if (root && astcenc_context_alloc(nullptr, 1, &contexts.own, root) != ASTCENC_SUCCESS) contexts.own = nullptr;
    // astcenc 5.7.1 makes a child's dB limit into an error from its parent's, which is one already: 0, so no block
    // stopped early and encoding took 5 times as long.
    if (contexts.own) contexts.own->context.config.tune_db_limit = root->context.config.tune_db_limit;
    return contexts.own;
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
    astcenc_context* c = context();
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
    astcenc_context* c = context();
    if (!c || width <= 0 || height <= 0) return 0;
    void* slice = rgba;
    astcenc_image out{(unsigned)width, (unsigned)height, 1, ASTCENC_TYPE_U8, &slice};
    const size_t size = (size_t)((width + 3) / 4) * ((height + 3) / 4) * 16;
    const astcenc_error done = astcenc_decompress_image(c, blocks, size, &out, &RGBA, 0);
    astcenc_decompress_reset(c);
    return done == ASTCENC_SUCCESS;
}
