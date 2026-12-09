#ifndef LOW_ASTC_H
#define LOW_ASTC_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

int low_astc_set_effort(const char* name);
int low_astc_encode(const uint8_t* rgba, size_t stride, int width, int height, uint8_t* blocks);
int low_astc_decode(const uint8_t* blocks, int width, int height, uint8_t* rgba);

#ifdef __cplusplus
}
#endif

#endif
