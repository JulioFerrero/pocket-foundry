/*
  The input socket's messages, apart from SDL_pocketfoundry.c so that the app's tests build them with the machine's
  compiler and read them with InputBridge. Released under the zlib licence, like SDL.
*/
#ifndef SDL_pocketfoundry_input_h_
#define SDL_pocketfoundry_input_h_

#include <stdint.h>

#define POCKETFOUNDRY_MESSAGE_SIZE 4
#define POCKETFOUNDRY_BUTTON 'B'
#define POCKETFOUNDRY_AXIS 'A'
#define POCKETFOUNDRY_RUMBLE 'R'
#define POCKETFOUNDRY_TEXT_INPUT 'T'

static inline void POCKETFOUNDRY_Message(uint8_t *message, char kind, uint8_t index, uint16_t value)
{
    message[0] = (uint8_t)kind;
    message[1] = index;
    message[2] = (uint8_t)(value & 0xFF);
    message[3] = (uint8_t)(value >> 8);
}

static inline int16_t POCKETFOUNDRY_MessageValue(const uint8_t *message)
{
    return (int16_t)(message[2] | (message[3] << 8));
}

#endif
