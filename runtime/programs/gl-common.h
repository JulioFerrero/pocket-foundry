#include <GL/gl.h>
#include <GL/glext.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifndef SPEEDTEST_SDL
#include <GL/glx.h>
#include <X11/Xlib.h>
#endif

#include "crash.h"

__attribute__((format(printf, 1, 2))) static void say(const char *format, ...)
{
    va_list args;
    va_start(args, format);
    printf("%s: ", crash_program);
    vprintf(format, args);
    putchar('\n');
    va_end(args);
}

static void *must_alloc(size_t size)
{
    void *memory = malloc(size);
    if (!memory) {
        say("out of memory");
        exit(2);
    }
    return memory;
}

static GLuint shader(GLenum type, const char *source)
{
    GLuint s = glCreateShader(type);
    GLint ok = 0;
    glShaderSource(s, 1, &source, NULL);
    glCompileShader(s);
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    return ok ? s : 0;
}

static GLuint program(const char *vertex_source, const char *fragment_source)
{
    GLuint made = glCreateProgram();
    GLuint vertex = shader(GL_VERTEX_SHADER, vertex_source), fragment = shader(GL_FRAGMENT_SHADER, fragment_source);
    GLint linked = 0;
    if (vertex && fragment) {
        glAttachShader(made, vertex);
        glAttachShader(made, fragment);
        glLinkProgram(made);
        glGetProgramiv(made, GL_LINK_STATUS, &linked);
    }
    return linked ? made : 0;
}

static int has_extension(const char *name)
{
    GLint count = 0;
    glGetIntegerv(GL_NUM_EXTENSIONS, &count);
    for (GLint i = 0; i < count; i++) {
        // The drivers this checks can answer NULL.
        const GLubyte *extension = glGetStringi(GL_EXTENSIONS, (GLuint)i);
        if (extension && !strcmp((const char *)extension, name)) return 1;
    }
    return 0;
}

#ifndef SPEEDTEST_SDL
typedef GLXContext (*CreateContextAttribs)(Display *, GLXFBConfig, GLXContext, Bool, const int *);

typedef struct {
    Display *display;
    Window window;
    GLXContext context;
} Glx;

/*
 * Xlib's own handler exits with 1, which reads as drivercheck's wrong picture, and a driver without OpenGL 3.3 refuses
 * the context that way (GLXBadFBConfig).
 */
static int glx_error(Display *display, XErrorEvent *event)
{
    (void)display;
    say("X error %d on request %d.%d", event->error_code, event->request_code, event->minor_code);
    return 0;
}

static int glx_open(Glx *glx, Display *display, int width, int height, int on_screen)
{
    XSetErrorHandler(glx_error);
    static const int config_attributes[] = {
        GLX_X_RENDERABLE, True, GLX_DRAWABLE_TYPE, GLX_WINDOW_BIT, GLX_RENDER_TYPE, GLX_RGBA_BIT,
        GLX_RED_SIZE, 8, GLX_GREEN_SIZE, 8, GLX_BLUE_SIZE, 8, GLX_DOUBLEBUFFER, True, None,
    };
    int configs = 0;
    GLXFBConfig *config = glXChooseFBConfig(display, DefaultScreen(display), config_attributes, &configs);
    CreateContextAttribs create =
        (CreateContextAttribs)glXGetProcAddressARB((const GLubyte *)"glXCreateContextAttribsARB");
    XVisualInfo *visual = config && configs ? glXGetVisualFromFBConfig(display, config[0]) : NULL;
    if (!visual || !create) {
        say("no OpenGL configuration");
        return 0;
    }
    // The game makes its window this way.
    Window root = RootWindow(display, visual->screen);
    XSetWindowAttributes window_attributes = {
        .colormap = XCreateColormap(display, root, visual->visual, AllocNone),
        .override_redirect = on_screen ? True : False,
    };
    Window window = XCreateWindow(display, root, 0, 0, width, height, 0, visual->depth, InputOutput, visual->visual,
                                  CWColormap | (on_screen ? CWOverrideRedirect : 0), &window_attributes);
    // The game's frames go all the way to the X server.
    if (on_screen) {
        XMapWindow(display, window);
        XSync(display, False);
    }
    static const int context_attributes[] = {
        GLX_CONTEXT_MAJOR_VERSION_ARB, 3, GLX_CONTEXT_MINOR_VERSION_ARB, 3,
        GLX_CONTEXT_PROFILE_MASK_ARB, GLX_CONTEXT_CORE_PROFILE_BIT_ARB, None,
    };
    GLXContext context = create(display, config[0], NULL, True, context_attributes);
    XSync(display, False);
    if (!context || !glXMakeCurrent(display, window, context)) {
        say("no OpenGL 3.3 context");
        return 0;
    }
    *glx = (Glx){ display, window, context };
    return 1;
}

static void glx_close(const Glx *glx)
{
    glXMakeCurrent(glx->display, None, NULL);
    glXDestroyContext(glx->display, glx->context);
    XDestroyWindow(glx->display, glx->window);
    XCloseDisplay(glx->display);
}
#endif
