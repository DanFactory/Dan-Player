/**
 * @file egl.c
 * @brief EGL OpenGL extension module
 */
/*****************************************************************************
 * Copyright © 2010-2014 Rémi Denis-Courmont
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *****************************************************************************/

#ifdef HAVE_CONFIG_H
# include <config.h>
#endif

#include <stdlib.h>
#include <assert.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#if defined (__ANDROID__)
# include <errno.h>
# include <unistd.h>
# include <sys/syscall.h>
# include <sys/resource.h>
#endif

#include <vlc_common.h>
#include <vlc_plugin.h>
#include <vlc_opengl.h>
#include <vlc_vout_window.h>
#ifdef USE_PLATFORM_X11
# include <vlc_xlib.h>
#endif
#ifdef USE_PLATFORM_WAYLAND
# include <wayland-egl.h>
#endif
#if defined (USE_PLATFORM_ANDROID)
# include "../android/utils.h"
#endif

/* Dan (2026-12-26): filmul din PIP OpenGL ruleaza cu prioritate NORMALA (placa video + procesor): la 100% sacada mai mult cu cea
 * mica. 0 = inapoi la prioritatea mica (Nr.40 placa video, Nr.43 / 66 procesor). */
#define DAN_PIP_PRIO_NORMALA 1

typedef struct vlc_gl_sys_t
{
    EGLDisplay display;
    EGLSurface surface;
    EGLContext context;
#if defined (USE_PLATFORM_X11)
    Display *x11;
    bool restore_forget_gravity;
#endif
#if defined (USE_PLATFORM_WAYLAND)
    struct wl_egl_window *window;
    unsigned width, height;
#endif
    PFNEGLCREATEIMAGEKHRPROC    eglCreateImageKHR;
    PFNEGLDESTROYIMAGEKHRPROC   eglDestroyImageKHR;
#if defined (__ANDROID__)
    /* Dan (2026-12-05): prioritatea de procesor schimbata in PIP SDR - pusa inapoi la inchidere */
    int dan_prio_tid;
    int dan_prio_orig;
#endif
#if defined (USE_PLATFORM_ANDROID)
    /* Dan (2026-12-26): "Calitate GLES" - marimea ceruta a imaginii desenate (0 = marimea ferestrei) */
    int64_t i_dan_geom;
    /* calitatea scazuta -> contextul ramane conectat pe firul video (fara conectare / deconectare la fiecare cadru) */
    bool b_dan_keep;
    EGLint i_dan_visual;
#endif
} vlc_gl_sys_t;

static int MakeCurrent (vlc_gl_t *gl)
{
    vlc_gl_sys_t *sys = gl->sys;

#if defined (USE_PLATFORM_ANDROID)
    if (sys->b_dan_keep && eglGetCurrentContext() == sys->context
     && eglGetCurrentSurface(EGL_DRAW) == sys->surface)
        return VLC_SUCCESS;
#endif
    if (eglMakeCurrent (sys->display, sys->surface, sys->surface,
                        sys->context) != EGL_TRUE)
        return VLC_EGENERIC;
    return VLC_SUCCESS;
}

static void ReleaseCurrent (vlc_gl_t *gl)
{
    vlc_gl_sys_t *sys = gl->sys;

#if defined (USE_PLATFORM_ANDROID)
    if (sys->b_dan_keep)
        return;     /* deconectat in Close */
#endif
    eglMakeCurrent (sys->display, EGL_NO_SURFACE, EGL_NO_SURFACE,
                    EGL_NO_CONTEXT);
}

#ifdef USE_PLATFORM_WAYLAND
static void Resize (vlc_gl_t *gl, unsigned width, unsigned height)
{
    vlc_gl_sys_t *sys = gl->sys;

    wl_egl_window_resize(sys->window, width, height,
                         (sys->width - width) / 2,
                         (sys->height - height) / 2);
    sys->width = width;
    sys->height = height;
}
#elif defined (USE_PLATFORM_ANDROID)
/* Dan (2026-12-26): "Calitate GLES" - display.c scrie in "dan-light-geom" (doar sub 100% / sub 4K) marimea imaginii
 * desenate, (latime << 32) | inaltime; 0 = marimea ferestrei. Android o mareste singur la fereastra. Fara variabila: nimic. */
static void Resize (vlc_gl_t *gl, unsigned width, unsigned height)
{
    (void) width; (void) height;
    vlc_gl_sys_t *sys = gl->sys;

    if (!sys->b_dan_keep && var_Type(gl, "dan-gles-light") != 0 && var_GetBool(gl, "dan-gles-light"))
    {
        sys->b_dan_keep = true;
        msg_Dbg(gl, "dan gles light: contextul ramane conectat");
    }
    if (var_Type(gl, "dan-light-geom") == 0)
        return;
    const int64_t i_geom = var_GetInteger(gl, "dan-light-geom");
    if (i_geom == sys->i_dan_geom)
        return;

    AWindowHandler *p_awh = gl->surface->handle.anativewindow;
    ANativeWindow *p_anw = AWindowHandler_getANativeWindow(p_awh, AWindow_Video);
    native_window_api_t *p_api = AWindowHandler_getANativeWindowAPI(p_awh);
    if (p_anw == NULL || p_api == NULL || p_api->setBuffersGeometry == NULL)
        return;
    const int ret = p_api->setBuffersGeometry(p_anw, (int32_t)(i_geom >> 32),
                                              (int32_t)(i_geom & 0xffffffff), sys->i_dan_visual);
    msg_Dbg(gl, "dan gles light: imagine desenata la %dx%d (%d)", (int)(i_geom >> 32), (int)(i_geom & 0xffffffff), ret);
    sys->i_dan_geom = i_geom;
}
#else
# define Resize (NULL)
#endif

static void SwapBuffers (vlc_gl_t *gl)
{
    vlc_gl_sys_t *sys = gl->sys;

    eglSwapBuffers (sys->display, sys->surface);
}

static void *GetSymbol(vlc_gl_t *gl, const char *procname)
{
    (void) gl;
    return (void *)eglGetProcAddress (procname);
}

static const char *QueryString(vlc_gl_t *gl, int32_t name)
{
    vlc_gl_sys_t *sys = gl->sys;

    return eglQueryString(sys->display, name);
}

static void *CreateImageKHR(vlc_gl_t *gl, unsigned target, void *buffer,
                            const int32_t *attrib_list)
{
    vlc_gl_sys_t *sys = gl->sys;

    return sys->eglCreateImageKHR(sys->display, NULL, target, buffer,
                                  attrib_list);
}

static bool DestroyImageKHR(vlc_gl_t *gl, void *image)
{
    vlc_gl_sys_t *sys = gl->sys;

    return sys->eglDestroyImageKHR(sys->display, image);
}

static bool CheckToken(const char *haystack, const char *needle)
{
    size_t len = strlen(needle);

    while (haystack != NULL)
    {
        while (*haystack == ' ')
            haystack++;
        if (!strncmp(haystack, needle, len)
         && (memchr(" ", haystack[len], 2) != NULL))
            return true;

        haystack = strchr(haystack, ' ');
    }
    return false;
}

static bool CheckAPI (EGLDisplay dpy, const char *api)
{
    const char *apis = eglQueryString (dpy, EGL_CLIENT_APIS);
    return CheckToken(apis, api);
}

static bool CheckClientExt(const char *name)
{
    const char *exts = eglQueryString(EGL_NO_DISPLAY, EGL_EXTENSIONS);
    return CheckToken(exts, name);
}

struct gl_api
{
   const char name[10];
   EGLenum    api;
   EGLint     min_minor;
   EGLint     render_bit;
   EGLint     attr[3];
};

#ifdef EGL_EXT_platform_base
static EGLDisplay GetDisplayEXT(EGLenum plat, void *dpy, const EGLint *attrs)
{
    PFNEGLGETPLATFORMDISPLAYEXTPROC getDisplay =
        (PFNEGLGETPLATFORMDISPLAYEXTPROC)
        eglGetProcAddress("eglGetPlatformDisplayEXT");

    assert(getDisplay != NULL);
    return getDisplay(plat, dpy, attrs);
}

static EGLSurface CreateWindowSurfaceEXT(EGLDisplay dpy, EGLConfig config,
                                         void *window, const EGLint *attrs)
{
    PFNEGLCREATEPLATFORMWINDOWSURFACEEXTPROC createSurface =
        (PFNEGLCREATEPLATFORMWINDOWSURFACEEXTPROC)
        eglGetProcAddress("eglCreatePlatformWindowSurfaceEXT");

    assert(createSurface != NULL);
    return createSurface(dpy, config, window, attrs);
}
#endif

static EGLSurface CreateWindowSurface(EGLDisplay dpy, EGLConfig config,
                                      void *window, const EGLint *attrs)
{
    EGLNativeWindowType *native = window;

    return eglCreateWindowSurface(dpy, config, *native, attrs);
}

static void Close (vlc_object_t *obj)
{
    vlc_gl_t *gl = (vlc_gl_t *)obj;
    vlc_gl_sys_t *sys = gl->sys;

#if defined (__ANDROID__)
    /* Dan (2026-12-05): prioritatea de procesor a firului video inapoi la valoarea dinainte de PIP SDR */
    if (sys->dan_prio_tid != 0)
    {
        setpriority(PRIO_PROCESS, (id_t) sys->dan_prio_tid, sys->dan_prio_orig);
        msg_Dbg(obj, "dan pip sdr: prioritate procesor fir video inapoi la %d", sys->dan_prio_orig);
        sys->dan_prio_tid = 0;
    }
#endif

    if (sys->display != EGL_NO_DISPLAY)
    {
#if defined (USE_PLATFORM_ANDROID)
        if (sys->b_dan_keep && eglGetCurrentContext() == sys->context)
            eglMakeCurrent(sys->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
#endif
        if (sys->context != EGL_NO_CONTEXT)
            eglDestroyContext(sys->display, sys->context);
        if (sys->surface != EGL_NO_SURFACE)
            eglDestroySurface(sys->display, sys->surface);
        eglTerminate(sys->display);
    }
#ifdef USE_PLATFORM_X11
    if (sys->x11 != NULL) {
        if (sys->restore_forget_gravity) {
            XSetWindowAttributes swa;
            swa.bit_gravity = ForgetGravity;
            XChangeWindowAttributes (sys->x11, gl->surface->handle.xid,
                                     CWBitGravity, &swa);
        }
        XCloseDisplay(sys->x11);
    }
#endif
#ifdef USE_PLATFORM_WAYLAND
    if (sys->window != NULL)
        wl_egl_window_destroy(sys->window);
#endif
#ifdef USE_PLATFORM_ANDROID
    /* Dan (2026-12-26): "Calitate GLES" - suprafata ramane pentru filmul urmator: inapoi la marimea ferestrei */
    if (sys->i_dan_geom != 0)
    {
        AWindowHandler *p_awh = gl->surface->handle.anativewindow;
        ANativeWindow *p_anw = AWindowHandler_getANativeWindow(p_awh, AWindow_Video);
        native_window_api_t *p_api = AWindowHandler_getANativeWindowAPI(p_awh);
        if (p_anw != NULL && p_api != NULL && p_api->setBuffersGeometry != NULL)
            p_api->setBuffersGeometry(p_anw, 0, 0, sys->i_dan_visual);
    }
    AWindowHandler_releaseANativeWindow(gl->surface->handle.anativewindow,
                                        AWindow_Video);
#endif
    free (sys);
}

/**
 * Probe EGL display availability
 */
static int Open (vlc_object_t *obj, const struct gl_api *api)
{
    vlc_gl_t *gl = (vlc_gl_t *)obj;
    vlc_gl_sys_t *sys = calloc(1, sizeof (*sys));   /* Dan: calloc - campurile dan_prio_* pornesc la 0 */
    if (unlikely(sys == NULL))
        return VLC_ENOMEM;

    gl->sys = sys;
    sys->display = EGL_NO_DISPLAY;
    sys->surface = EGL_NO_SURFACE;
    sys->context = EGL_NO_CONTEXT;
    sys->eglCreateImageKHR = NULL;
    sys->eglDestroyImageKHR = NULL;

    vout_window_t *wnd = gl->surface;
    EGLSurface (*createSurface)(EGLDisplay, EGLConfig, void *, const EGLint *)
        = CreateWindowSurface;
    void *window;

#ifdef USE_PLATFORM_X11
    sys->x11 = NULL;

    if (wnd->type != VOUT_WINDOW_TYPE_XID || !vlc_xlib_init(obj))
        goto error;

    window = &wnd->handle.xid;
    sys->x11 = XOpenDisplay(wnd->display.x11);
    if (sys->x11 == NULL)
        goto error;

    int snum;
    {
        XWindowAttributes wa;
        XSetWindowAttributes swa;

        sys->restore_forget_gravity = false;
        if (!XGetWindowAttributes(sys->x11, wnd->handle.xid, &wa))
            goto error;
        snum = XScreenNumberOfScreen(wa.screen);
        if (wa.bit_gravity == ForgetGravity) {
            swa.bit_gravity = NorthWestGravity;
            XChangeWindowAttributes(sys->x11, wnd->handle.xid, CWBitGravity,
                                    &swa);
            sys->restore_forget_gravity = true;
        }
    }
# ifdef EGL_EXT_platform_x11
    if (CheckClientExt("EGL_EXT_platform_x11"))
    {
        const EGLint attrs[] = {
            EGL_PLATFORM_X11_SCREEN_EXT, snum,
            EGL_NONE
        };
        sys->display = GetDisplayEXT(EGL_PLATFORM_X11_EXT, sys->x11, attrs);
        createSurface = CreateWindowSurfaceEXT;
    }
    else
# endif
    {
# ifdef __unix__
        if (snum == XDefaultScreen(sys->x11))
            sys->display = eglGetDisplay(sys->x11);
# endif
    }

#elif defined (USE_PLATFORM_WAYLAND)
    sys->window = NULL;

    if (wnd->type != VOUT_WINDOW_TYPE_WAYLAND)
        goto error;

# ifdef EGL_EXT_platform_wayland
    if (!CheckClientExt("EGL_EXT_platform_wayland"))
        goto error;

    /* Resize() should be called with the proper size before Swap() */
    window = wl_egl_window_create(wnd->handle.wl, 1, 1);
    if (window == NULL)
        goto error;
    sys->window = window;

    sys->display = GetDisplayEXT(EGL_PLATFORM_WAYLAND_EXT, wnd->display.wl,
                                 NULL);
    createSurface = CreateWindowSurfaceEXT;

# endif

#elif defined (USE_PLATFORM_WIN32)
    if (wnd->type != VOUT_WINDOW_TYPE_HWND)
        goto error;

    window = &wnd->handle.hwnd;
# if defined (_WIN32) || defined (__VC32__) \
  && !defined (__CYGWIN__) && !defined (__SCITECH_SNAP__)
    sys->display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
# endif

#elif defined (USE_PLATFORM_ANDROID)
    if (wnd->type != VOUT_WINDOW_TYPE_ANDROID_NATIVE)
        goto error;

    ANativeWindow *anw =
        AWindowHandler_getANativeWindow(wnd->handle.anativewindow,
                                        AWindow_Video);
    if (anw == NULL)
        goto error;
    window = &anw;
# if defined (__ANDROID__) || defined (ANDROID)
    sys->display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
# endif

#endif

    if (sys->display == EGL_NO_DISPLAY)
        goto error;

    /* Initialize EGL display */
    EGLint major, minor;
    if (eglInitialize(sys->display, &major, &minor) != EGL_TRUE)
        goto error;
    msg_Dbg(obj, "EGL version %s by %s",
            eglQueryString(sys->display, EGL_VERSION),
            eglQueryString(sys->display, EGL_VENDOR));

    const char *ext = eglQueryString(sys->display, EGL_EXTENSIONS);
    if (*ext)
        msg_Dbg(obj, " extensions: %s", ext);

    if (major != 1 || minor < api->min_minor
     || !CheckAPI(sys->display, api->name))
    {
        msg_Err(obj, "cannot select %s API", api->name);
        goto error;
    }

    const EGLint conf_attr[] = {
        EGL_RED_SIZE, 5,
        EGL_GREEN_SIZE, 5,
        EGL_BLUE_SIZE, 5,
        EGL_RENDERABLE_TYPE, api->render_bit,
        EGL_NONE
    };
    EGLConfig cfgv[1];
    EGLint cfgc = 0;

    /* Dan (2026-12-05): bifa "GLES 3" (Setari / Video) - cale separata: se cere o configuratie si un context
     * GLES 3; daca driverul refuza oricare -> GLES 2, exact ca inainte. Bifa oprita = cod neschimbat. */
    EGLint i_dan_ctx_ver = api->attr[1];
    bool b_dan_gles3 = false;
#if defined (USE_PLATFORM_ANDROID)
    if (api->attr[0] == EGL_CONTEXT_CLIENT_VERSION && var_InheritBool(obj, "dan-gles3"))
    {
        const EGLint conf3_attr[] = {
            EGL_RED_SIZE, 5,
            EGL_GREEN_SIZE, 5,
            EGL_BLUE_SIZE, 5,
            EGL_RENDERABLE_TYPE, 0x0040 /* EGL_OPENGL_ES3_BIT_KHR */,
            EGL_NONE
        };
        if (eglChooseConfig(sys->display, conf3_attr, cfgv, 1, &cfgc) == EGL_TRUE && cfgc > 0)
        {
            b_dan_gles3 = true;
            i_dan_ctx_ver = 3;
        }
        else
        {
            cfgc = 0;
            msg_Warn(obj, "dan gles3: configuratie GLES 3 refuzata de driver -> GLES 2");
        }
    }
#endif

    if (cfgc == 0
     && (eglChooseConfig(sys->display, conf_attr, cfgv, 1, &cfgc) != EGL_TRUE
      || cfgc == 0))
    {
        msg_Err (obj, "cannot choose EGL configuration");
        goto error;
    }

#if defined (USE_PLATFORM_ANDROID)
    if (eglGetConfigAttrib(sys->display, cfgv[0], EGL_NATIVE_VISUAL_ID, &sys->i_dan_visual) != EGL_TRUE)
        sys->i_dan_visual = 0;
#endif
    /* Create a drawing surface */
    sys->surface = createSurface(sys->display, cfgv[0], window, NULL);
    if (sys->surface == EGL_NO_SURFACE)
    {
        msg_Err (obj, "cannot create EGL window surface");
        goto error;
    }

    if (eglBindAPI (api->api) != EGL_TRUE)
    {
        msg_Err (obj, "cannot bind EGL API");
        goto error;
    }

    EGLContext ctx = EGL_NO_CONTEXT;
#if defined (USE_PLATFORM_ANDROID)
    /* Dan (2026-12-05): "PIP SDR" / "PIP SDR separat" cu fereastra PIP deschisa (AWindow.sDanPipSep): contextul grafic
     * al filmului cere prioritate MICA pe placa grafica (EGL_IMG_context_priority), ca interfata sa fie desenata
     * inaintea lui si sa mearga cursiv. Driverul poate refuza -> context normal, ca inainte. In afara modului: neschimbat. */
    if (!DAN_PIP_PRIO_NORMALA && AWindowHandler_danPipSep(gl->surface->handle.anativewindow)
     && ext != NULL && strstr(ext, "EGL_IMG_context_priority") != NULL
     && api->attr[0] == EGL_CONTEXT_CLIENT_VERSION)
    {
        const EGLint low_attr[] = {
            EGL_CONTEXT_CLIENT_VERSION, i_dan_ctx_ver,
            0x3100 /* EGL_CONTEXT_PRIORITY_LEVEL_IMG */, 0x3103 /* EGL_CONTEXT_PRIORITY_LOW_IMG */,
            EGL_NONE
        };
        ctx = eglCreateContext(sys->display, cfgv[0], EGL_NO_CONTEXT, low_attr);
        if (ctx != EGL_NO_CONTEXT)
        {
            EGLint prio = 0;
            eglQueryContext(sys->display, ctx, 0x3100, &prio);
            msg_Dbg(obj, "dan pip sdr: context grafic cu prioritate %s (0x%x)",
                    prio == 0x3103 ? "MICA" : "normala (driverul a refuzat-o pe cea mica)", (unsigned)prio);
        }
    }
    /* Dan (2026-12-05): bifa "GLES 3" - context GLES 3; refuzat -> context GLES 2 (ca inainte), mai jos */
    if (ctx == EGL_NO_CONTEXT && b_dan_gles3)
    {
        const EGLint ctx3_attr[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
        ctx = eglCreateContext(sys->display, cfgv[0], EGL_NO_CONTEXT, ctx3_attr);
        if (ctx == EGL_NO_CONTEXT)
            msg_Warn(obj, "dan gles3: context GLES 3 refuzat de driver -> GLES 2");
    }
    if (b_dan_gles3 && ctx != EGL_NO_CONTEXT)
        msg_Dbg(obj, "dan gles3: context GLES 3 creat");
#endif
    if (ctx == EGL_NO_CONTEXT)
        ctx = eglCreateContext(sys->display, cfgv[0], EGL_NO_CONTEXT, api->attr);
    if (ctx == EGL_NO_CONTEXT)
    {
        msg_Err (obj, "cannot create EGL context");
        goto error;
    }
    sys->context = ctx;

    /* Initialize OpenGL callbacks */
    gl->ext = VLC_GL_EXT_EGL;
    gl->makeCurrent = MakeCurrent;
    gl->releaseCurrent = ReleaseCurrent;
    gl->resize = Resize;
    gl->swap = SwapBuffers;
    gl->getProcAddress = GetSymbol;
    gl->egl.queryString = QueryString;

    sys->eglCreateImageKHR = (void *)eglGetProcAddress("eglCreateImageKHR");
    sys->eglDestroyImageKHR = (void *)eglGetProcAddress("eglDestroyImageKHR");
    if (sys->eglCreateImageKHR != NULL && sys->eglDestroyImageKHR != NULL)
    {
        gl->egl.createImageKHR = CreateImageKHR;
        gl->egl.destroyImageKHR = DestroyImageKHR;
    }

#if defined (USE_PLATFORM_ANDROID)
    /* Dan (2026-12-02): "PIP SDR" / "PIP SDR separat" cu fereastra PIP deschisa (AWindow.sDanPipSep): swap fara
     * asteptarea reimprospatarii ecranului (eglSwapInterval 0). Firul video nu se mai blocheaza in eglSwapBuffers
     * pe langa asteptarea cadrului din SurfaceTexture -> mai putine cadre intarziate la 50/60 fps; compozitorul
     * Android ia ultimul cadru (fara rupere pe SurfaceView). In afara modului: neschimbat (interval implicit). */
    if (AWindowHandler_danPipSep(gl->surface->handle.anativewindow)
     && MakeCurrent(gl) == VLC_SUCCESS)
    {
        if (eglSwapInterval(sys->display, 0) == EGL_TRUE)
            msg_Dbg(obj, "dan pip sdr: eglSwapInterval 0");
        ReleaseCurrent(gl);

        /* Dan (2026-12-05): firul care deseneaza filmul in PIP SDR (firul vout, care deschide acest afisaj) cu prioritate
         * de PROCESOR mai mica: +19 "nice" (Dan 2026-12-06; inainte +3) = prioritatea minima, interfata trece mereu inainte.
         * Interfata (firul principal) trece inainte la derulare. Doar in PIP SDR; in rest neschimbat. */
        {
            const pid_t tid = (pid_t) syscall(__NR_gettid);
            errno = 0;
            const int cur = getpriority(PRIO_PROCESS, tid);
            if (!DAN_PIP_PRIO_NORMALA && errno == 0 && setpriority(PRIO_PROCESS, tid, cur + 19) == 0)
            {
                sys->dan_prio_tid = (int) tid;     /* pusa inapoi in Close (si cand gles2 e doar incercat) */
                sys->dan_prio_orig = cur;
                msg_Dbg(obj, "dan pip sdr: prioritate procesor fir video %d -> %d", cur, cur + 19);
            }
        }
    }
#endif

    return VLC_SUCCESS;

error:
    Close (obj);
    return VLC_EGENERIC;
}

static int OpenGLES2 (vlc_object_t *obj)
{
    static const struct gl_api api = {
        "OpenGL_ES", EGL_OPENGL_ES_API, 3, EGL_OPENGL_ES2_BIT,
        { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE },
    };
    return Open (obj, &api);
}

static int OpenGL (vlc_object_t *obj)
{
    static const struct gl_api api = {
        "OpenGL", EGL_OPENGL_API, 4, EGL_OPENGL_BIT,
        { EGL_NONE },
    };
    return Open (obj, &api);
}

vlc_module_begin ()
    set_shortname (N_("EGL"))
    set_description (N_("EGL extension for OpenGL"))
    set_category (CAT_VIDEO)
    set_subcategory (SUBCAT_VIDEO_VOUT)
    set_capability ("opengl", 50)
    set_callbacks (OpenGL, Close)
    add_shortcut ("egl")
    /* Dan (2026-12-05): bifa "GLES 3" din Setari / Video - context GLES 3 in locul GLES 2 (cadere pe GLES 2) */
    add_bool ("dan-gles3", false, "Dan GLES 3", "Context GLES 3 in locul GLES 2", true)
    /* Dan (2026-12-26): Setari / Video -> "Calitate GLES": PIP = procent din fereastra (100 = intreg), Full Screen = procent
     * din fereastra (100 = intreg). "dan-gles-light" = bifa "Incarcare usoara GLES": context tinut conectat (culoarea ramane cea originala). */
    add_integer ("dan-gles-pip", 100, "Dan GLES PIP", "Procentul desenat in PIP", true)
    add_integer ("dan-gles-pip-low", 100, "Dan GLES PIP 1080p", "Procentul desenat in PIP la filmele de pana la 1080p", true)
    add_integer ("dan-gles-pip-min", 0, "Dan GLES PIP prag", "Procentul din PIP doar la filmele peste aceasta marime (0 = toate)", true)
    add_integer ("dan-gles-full-pct", 100, "Dan GLES Full Screen", "Procentul desenat pe ecran intreg", true)
    add_integer ("dan-gles-4k", 0, "Dan GLES 4K", "Filmele peste 1080p desenate la 4K pe ecran intreg (1 = HW, 2 = SW, 3 = ambele)", true)
    add_integer ("dan-sw-max-p", 2160, "Dan GLES 4K SW max", "--dan-gles-4k la filmele SW: rama 16:9 cu atatea linii (2160 = tot pana la 4K)", true)
    add_bool ("dan-gles-light", false, "Dan GLES light", "Incarcare usoara GLES", true)

    add_submodule ()
    set_capability ("opengl es2", 50)
    set_callbacks (OpenGLES2, Close)
    add_shortcut ("egl")

vlc_module_end ()
