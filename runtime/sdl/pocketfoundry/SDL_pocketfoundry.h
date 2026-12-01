/* Pocket Foundry's additions to SDL. Released under the zlib licence, like SDL. */
#ifndef SDL_pocketfoundry_h_
#define SDL_pocketfoundry_h_

extern void SDL_POCKETFOUNDRY_StartInput(void);
extern void SDL_POCKETFOUNDRY_StopInput(void);
extern void SDL_POCKETFOUNDRY_TextInput(bool on);

extern void SDL_POCKETFOUNDRY_PaceFrame(void);
extern void SDL_POCKETFOUNDRY_CountFrame(void);
extern void SDL_POCKETFOUNDRY_FrameWorked(void);
extern void SDL_POCKETFOUNDRY_FrameSwapping(void);
extern void SDL_POCKETFOUNDRY_FrameSwapped(void);

#endif
