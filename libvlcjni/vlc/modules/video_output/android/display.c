/*****************************************************************************
 *  1. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  2. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  3. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  4. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  5. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  6. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  7. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  8. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *  9. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 * 10. REGULA DAN: FILMUL CARE NU E HDR ESTE SDR. PUNCT. SDR NU INTRA NICIODATA PE OPEN GL PIP.
 *****************************************************************************/
/*****************************************************************************
 * display.c: Android video output module
 *****************************************************************************
 * Copyright (C) 2014 VLC authors and VideoLAN
 *
 * Authors: Thomas Guillem <thomas@gllm.fr>
 *          Felix Abecassis <felix.abecassis@gmail.com>
 *          Ming Hu <tewilove@gmail.com>
 *          Ludovic Fauvet <etix@l0cal.com>
 *          Sébastien Toque <xilasz@gmail.com>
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
# include "config.h"
#endif

#include <vlc_common.h>
#include <vlc_plugin.h>
#include <vlc_vout_display.h>
#include <vlc_picture_pool.h>
#include <vlc_filter.h>

#include <vlc_opengl.h> /* for ClearSurface */
#include <GLES2/gl2.h>  /* for ClearSurface */

#include <dlfcn.h>

#include "display.h"
#include "utils.h"
#include "../opengl/dan_hdr.h" /* Dan (2026-11-27): "HDR psihovizual" - starea HDR a filmului */

/*****************************************************************************
 * Module descriptor
 *****************************************************************************/
#define USE_ANWP
#define CHROMA_TEXT "Chroma used"
#define CHROMA_LONGTEXT \
    "Force use of a specific chroma for output. Default is RGB32."

#define CFG_PREFIX "android-display-"
static int  Open (vlc_object_t *);
static int  OpenOpaque (vlc_object_t *);
static void Close(vlc_object_t *);
static void SubpicturePrepare(vout_display_t *vd, subpicture_t *subpicture);

vlc_module_begin()
    set_category(CAT_VIDEO)
    set_subcategory(SUBCAT_VIDEO_VOUT)
    set_description("Android video output")
    set_capability("vout display", 260)
    add_shortcut("android-display")
    add_string(CFG_PREFIX "chroma", NULL, CHROMA_TEXT, CHROMA_LONGTEXT, true)
    set_callbacks(Open, Close)
    add_submodule ()
        set_description("Android opaque video output")
        set_capability("vout display", 280)
        add_shortcut("android-opaque")
        set_callbacks(OpenOpaque, Close)
vlc_module_end()

/*****************************************************************************
 * Local prototypes
 *****************************************************************************/

#define THREAD_NAME "android-display"

static const vlc_fourcc_t subpicture_chromas[] =
{
    VLC_CODEC_RGBA,
    0
};

static picture_pool_t   *Pool  (vout_display_t *, unsigned);
static void             Prepare(vout_display_t *, picture_t *, subpicture_t *);
static void             Display(vout_display_t *, picture_t *, subpicture_t *);
static int              Control(vout_display_t *, int, va_list);

typedef struct android_window android_window;
struct android_window
{
    video_format_t fmt;
    int i_android_hal;
    unsigned int i_angle;
    unsigned int i_pic_count;
    unsigned int i_min_undequeued;
    bool b_use_priv;
    bool b_opaque;

    enum AWindow_ID id;
    ANativeWindow *p_surface;
    jobject       *p_jsurface;
    native_window_priv *p_surface_priv;
};

typedef struct buffer_bounds buffer_bounds;
struct buffer_bounds
{
    uint8_t *p_pixels;
    ARect bounds;
};

struct vout_display_sys_t
{
    vout_window_t *embed;
    picture_pool_t *pool;

    int i_display_width;
    int i_display_height;

    AWindowHandler *p_awh;
    native_window_api_t *anw;
    native_window_priv_api_t anwp;
    bool b_has_anwp;

    android_window *p_window;
    android_window *p_sub_window;

    bool b_displayed;
    bool b_dandiag;             /* DANDIAG_CLIP (comutator DanDiag.CLIP -> optiunea dan-diag-clip) */
    unsigned i_dandiag_n;       /* DANDIAG_CLIP: cadre afisate de la pornire */
    vlc_tick_t i_dandiag_last;  /* DANDIAG_CLIP: ora ultimului cadru afisat */
    int64_t i_dan_gen;          /* Dan (2026-12-06): numarul acestui afisaj (dan-vout-gen) */
    bool b_sub_invalid;
    filter_t *p_spu_blend;
    picture_t *p_sub_pic;
    buffer_bounds *p_sub_buffer_bounds;
    int64_t i_sub_last_order;
    ARect sub_last_region;

    bool b_has_subpictures;

    uint8_t hash[16];

    /* Dan (2026-11-27): "HDR psihovizual" - ultima stare anuntata aplicatiei (-1 = inca nimic)
     * si contorul de cadre intre verificari. */
    int i_dan_hdr_out;
    unsigned i_dan_hdr_frames;

    /* Dan (2026-11-29): schimbarea suprafetei video FARA repornirea decodorului (PIP pe TextureView si inapoi).
     * Generatia vine din AWindow.danReplaceSurfaces; pozele pool-ului primesc suprafata noua, iar decodorul
     * (mediacodec.c) o vede pe poza urmatoare si se muta pe ea cu setOutputSurface. */
    int i_dan_video_gen;
    bool b_dan_video_gen_init;
    picture_sys_t **pp_dan_picsys;
    unsigned i_dan_picsys;
    bool b_dan_tex_prep; /* Dan (2026-11-29): pozele pool-ului arata inca spre SurfaceTexture (film HDR, "TextureView HDR") */
};

/* Dan (2026-11-27): ieșirea e HDR = cadre HW (opace) direct pe suprafață + film PQ/HLG. La schimbare
 * se anunță aplicația (AWindow.danSetHdrOutput); verificat la ~1 din 15 cadre (starea poate urca
 * după primele cadre, când MediaCodec citește culorile reale). */
static void DanHdrOutputCheck(vout_display_t *vd, bool b_force_off)
{
    vout_display_sys_t *sys = vd->sys;
    if (sys->p_awh == NULL)
        return;
    int i_hdr = 0;
    if (!b_force_off && sys->p_window != NULL && sys->p_window->b_opaque)
    {
        const int kind = dan_var_get_int(VLC_OBJECT(vd->obj.libvlc), DAN_HDR_KIND_VAR, DAN_HDR_SDR);
        i_hdr = (kind == DAN_HDR_PQ || kind == DAN_HDR_HLG) ? 1 : 0;
    }
    if (i_hdr == sys->i_dan_hdr_out)
        return;
    if (b_force_off && sys->i_dan_hdr_out != 1)
        return; /* nu s-a anuntat niciodata HDR - nimic de stins */
    sys->i_dan_hdr_out = i_hdr;
    AWindowHandler_danSetHdrOutput(sys->p_awh, i_hdr == 1);
}

#define PRIV_WINDOW_FORMAT_YV12 0x32315659

static inline int ChromaToAndroidHal(vlc_fourcc_t i_chroma)
{
    switch (i_chroma) {
        case VLC_CODEC_YV12:
        case VLC_CODEC_I420:
            return PRIV_WINDOW_FORMAT_YV12;
        case VLC_CODEC_RGB16:
            return WINDOW_FORMAT_RGB_565;
        case VLC_CODEC_RGB32:
            return WINDOW_FORMAT_RGBX_8888;
        case VLC_CODEC_RGBA:
            return WINDOW_FORMAT_RGBA_8888;
        default:
            return -1;
    }
}

static int UpdateVideoSize(vout_display_sys_t *sys, video_format_t *p_fmt,
                           bool b_cropped)
{
    unsigned int i_width, i_height;
    unsigned int i_sar_num = 1, i_sar_den = 1;
    video_format_t rot_fmt;

    video_format_ApplyRotation(&rot_fmt, p_fmt);

    if (rot_fmt.i_sar_num != 0 && rot_fmt.i_sar_den != 0) {
        i_sar_num = rot_fmt.i_sar_num;
        i_sar_den = rot_fmt.i_sar_den;
    }
    if (b_cropped) {
        i_width = rot_fmt.i_visible_width;
        i_height = rot_fmt.i_visible_height;
    } else {
        i_width = rot_fmt.i_width;
        i_height = rot_fmt.i_height;
    }

    AWindowHandler_setVideoLayout(sys->p_awh, i_width, i_height,
                                  rot_fmt.i_visible_width,
                                  rot_fmt.i_visible_height,
                                  i_sar_num, i_sar_den);
    return 0;
}

static picture_t *PictureAlloc(vout_display_sys_t *sys, video_format_t *fmt,
                               bool b_opaque)
{
    picture_t *p_pic;
    picture_resource_t rsc;
    picture_sys_t *p_picsys = calloc(1, sizeof(*p_picsys));

    if (unlikely(p_picsys == NULL))
        return NULL;


    memset(&rsc, 0, sizeof(picture_resource_t));
    rsc.p_sys = p_picsys;

    if (b_opaque)
    {
        p_picsys->hw.b_vd_ref = true;
        p_picsys->hw.p_surface = sys->p_window->p_surface;
        p_picsys->hw.p_jsurface =  sys->p_window->p_jsurface;
        p_picsys->hw.i_index = -1;
        vlc_mutex_init(&p_picsys->hw.lock);
        rsc.pf_destroy = AndroidOpaquePicture_DetachVout;
    }
    else
        p_picsys->sw.p_vd_sys = sys;

    p_pic = picture_NewFromResource(fmt, &rsc);
    if (!p_pic)
    {
        free(p_picsys);
        return NULL;
    }
    return p_pic;
}

static void FixSubtitleFormat(vout_display_t *vd)
{
    vout_display_sys_t *sys = vd->sys;
    video_format_t *p_subfmt;
    video_format_t fmt;
    int i_width, i_height;
    int i_video_width, i_video_height;
    int i_display_width, i_display_height;
    double aspect;

    if (!sys->p_sub_window)
        return;
    p_subfmt = &sys->p_sub_window->fmt;

    video_format_ApplyRotation(&fmt, &sys->p_window->fmt);

    if (fmt.i_visible_width == 0 || fmt.i_visible_height == 0) {
        i_video_width = fmt.i_width;
        i_video_height = fmt.i_height;
    } else {
        i_video_width = fmt.i_visible_width;
        i_video_height = fmt.i_visible_height;
    }

    if (fmt.i_sar_num > 0 && fmt.i_sar_den > 0) {
        if (fmt.i_sar_num >= fmt.i_sar_den)
            i_video_width = i_video_width * fmt.i_sar_num / fmt.i_sar_den;
        else
            i_video_height = i_video_height * fmt.i_sar_den / fmt.i_sar_num;
    }

    if (sys->p_window->i_angle == 90 || sys->p_window->i_angle == 180) {
        i_display_width = sys->i_display_height;
        i_display_height = sys->i_display_width;
        aspect = i_video_height / (double) i_video_width;
    } else {
        i_display_width = sys->i_display_width;
        i_display_height = sys->i_display_height;
        aspect = i_video_width / (double) i_video_height;
    }

    if (i_display_width / aspect < i_display_height) {
        i_width = i_display_width;
        i_height = i_display_width / aspect;
    } else {
        i_width = i_display_height * aspect;
        i_height = i_display_height;
    }

    // Use the biggest size available
    if (i_width * i_height < i_video_width * i_video_height) {
        i_width = i_video_width;
        i_height = i_video_height;
    }

    // Dan Player Universal AR Fix: Force the subtitle canvas to REAL screen dimensions.
    // We use vd as a safe reference object to inherit the global screen parameters.
    int i_dan_screen_width = var_InheritInteger(vd, "dan-screen-width");
    int i_dan_screen_height = var_InheritInteger(vd, "dan-screen-height");
    if (i_dan_screen_width > 0 && i_dan_screen_height > 0) {
        msg_Dbg(vd, "Dan Player: Forcing subtitle canvas to screen resolution: %dx%d",
                i_dan_screen_width, i_dan_screen_height);
        i_width = i_dan_screen_width;
        i_height = i_dan_screen_height;
    }

    p_subfmt->i_width =
    p_subfmt->i_visible_width = i_width;
    p_subfmt->i_height =
    p_subfmt->i_visible_height = i_height;
    p_subfmt->i_x_offset = 0;
    p_subfmt->i_y_offset = 0;
    p_subfmt->i_sar_num = 1;
    p_subfmt->i_sar_den = 1;
    sys->b_sub_invalid = true;
}

/* Dan (2026-11-25): "Subtitrari alternative" (bifa, --dan-alternative-subs). Bucata noua, separata;
 * cu bifa oprita nu face nimic (FixSubtitleFormat de mai sus ramane neatins).
 * Suprafata de subtitrare are forma zonei filmului pe ecran (ex. GOAT 4K: 3840x1606), dar bufferul
 * era 1920x1080 -> televizorul il intindea INEGAL (x2 latime, x1.49 inaltime); pe Sony, compozitorul
 * hardware taia jumatatea dreapta. Aici bufferul primeste latimea UI (dan-screen-width) si inaltimea
 * dupa FORMA zonei filmului -> marire EGALA (ca la Kodi: 1920x1080 pe 3840x2160). Textul ramane pe film:
 * regiunile sunt calculate pentru zona filmului, iar bufferul are aceeasi forma. */
static void DanAltSubsFixFormat(vout_display_t *vd)
{
    vout_display_sys_t *sys = vd->sys;

    if (!sys->p_sub_window || !var_InheritBool(vd, "dan-alternative-subs"))
        return;

    int i_area_w = sys->i_display_width;
    int i_area_h = sys->i_display_height;
    if (sys->p_window->i_angle == 90 || sys->p_window->i_angle == 270) {
        i_area_w = sys->i_display_height;
        i_area_h = sys->i_display_width;
    }
    if (i_area_w <= 0 || i_area_h <= 0)
        return;

    int i_w = var_InheritInteger(vd, "dan-screen-width");
    if (i_w <= 0 || i_w > i_area_w)
        i_w = i_area_w;
    int i_h = (int)(((int64_t)i_w * i_area_h + i_area_w / 2) / i_area_w);
    i_w &= ~1;
    i_h &= ~1;
    if (i_w <= 0 || i_h <= 0)
        return;

    video_format_t *p_subfmt = &sys->p_sub_window->fmt;
    p_subfmt->i_width = p_subfmt->i_visible_width = i_w;
    p_subfmt->i_height = p_subfmt->i_visible_height = i_h;
    p_subfmt->i_x_offset = 0;
    p_subfmt->i_y_offset = 0;
    p_subfmt->i_sar_num = 1;
    p_subfmt->i_sar_den = 1;
    sys->b_sub_invalid = true;
    msg_Dbg(vd, "dan subs alt: buffer subtitrare %dx%d pe zona filmului %dx%d (marire egala)",
            i_w, i_h, i_area_w, i_area_h);
}

#define ALIGN_16_PIXELS( x ) ( ( ( x ) + 15 ) / 16 * 16 )
static void SetupPictureYV12(picture_t *p_picture, uint32_t i_in_stride)
{
    /* according to document of android.graphics.ImageFormat.YV12 */
    int i_stride = ALIGN_16_PIXELS(i_in_stride);
    int i_c_stride = ALIGN_16_PIXELS(i_stride / 2);

    p_picture->p->i_pitch = i_stride;

    /* Fill chroma planes for planar YUV */
    for (int n = 1; n < p_picture->i_planes; n++)
    {
        const plane_t *o = &p_picture->p[n-1];
        plane_t *p = &p_picture->p[n];

        p->p_pixels = o->p_pixels + o->i_lines * o->i_pitch;
        p->i_pitch  = i_c_stride;
        p->i_lines  = p_picture->format.i_height / 2;
        /*
          Explicitly set the padding lines of the picture to black (127 for YUV)
          since they might be used by Android during rescaling.
        */
        int visible_lines = p_picture->format.i_visible_height / 2;
        if (visible_lines < p->i_lines)
            memset(&p->p_pixels[visible_lines * p->i_pitch], 127, (p->i_lines - visible_lines) * p->i_pitch);
    }

    if (vlc_fourcc_AreUVPlanesSwapped(p_picture->format.i_chroma,
                                      VLC_CODEC_YV12)) {
        uint8_t *p_tmp = p_picture->p[1].p_pixels;
        p_picture->p[1].p_pixels = p_picture->p[2].p_pixels;
        p_picture->p[2].p_pixels = p_tmp;
    }
}

static void AndroidWindow_DisconnectSurface(vout_display_sys_t *sys,
                                            android_window *p_window)
{
    if (p_window->p_surface_priv) {
        sys->anwp.disconnect(p_window->p_surface_priv);
        p_window->p_surface_priv = NULL;
    }
    if (p_window->p_surface) {
        AWindowHandler_releaseANativeWindow(sys->p_awh, p_window->id);
        p_window->p_surface = NULL;
    }
}

static int AndroidWindow_ConnectSurface(vout_display_sys_t *sys,
                                        android_window *p_window)
{
    /* Dan (2026-11-30): generatia suprafetei se noteaza IN MOMENTUL legarii (citita inainte), nu la primul cadru.
     * Altfel o mutare facuta de aplicatie intre legare si primul cadru era luata drept punct de plecare si ratata:
     * afisarea ramanea pe suprafata veche, eliberata apoi -> "BufferQueue has been abandoned", film blocat minute
     * (Sony 29.11 23:53, film SDR dupa HDR in PIP). */
    if (p_window->id == AWindow_Video && sys->p_awh != NULL)
    {
        const int gen = AWindowHandler_danVideoGeneration(sys->p_awh);
        if (gen >= 0)
        {
            sys->i_dan_video_gen = gen;
            sys->b_dan_video_gen_init = true;
        }
    }
    if (!p_window->p_surface) {
        p_window->p_surface = AWindowHandler_getANativeWindow(sys->p_awh,
                                                              p_window->id);
        if (!p_window->p_surface)
            return -1;
        if (p_window->b_opaque)
            p_window->p_jsurface = AWindowHandler_getSurface(sys->p_awh,
                                                             p_window->id);
    }

    return 0;
}

static android_window *AndroidWindow_New(vout_display_t *vd,
                                         video_format_t *p_fmt,
                                         enum AWindow_ID id,
                                         bool b_use_priv)
{
    vout_display_sys_t *sys = vd->sys;
    android_window *p_window = NULL;

    p_window = calloc(1, sizeof(android_window));
    if (!p_window)
        goto error;

    p_window->id = id;
    p_window->b_opaque = p_fmt->i_chroma == VLC_CODEC_ANDROID_OPAQUE;
    if (!p_window->b_opaque) {
        p_window->b_use_priv = sys->b_has_anwp && b_use_priv;

        p_window->i_android_hal = ChromaToAndroidHal(p_fmt->i_chroma);
        if (p_window->i_android_hal == -1)
            goto error;
    }

    switch (p_fmt->orientation)
    {
        case ORIENT_ROTATED_90:
            p_window->i_angle = 90;
            break;
        case ORIENT_ROTATED_180:
            p_window->i_angle = 180;
            break;
        case ORIENT_ROTATED_270:
            p_window->i_angle = 270;
            break;
        default:
            p_window->i_angle = 0;
    }
    if (p_window->b_use_priv)
        p_window->fmt = *p_fmt;
    else
        video_format_ApplyRotation(&p_window->fmt, p_fmt);
    p_window->i_pic_count = 1;

    if (AndroidWindow_ConnectSurface(sys, p_window) != 0)
    {
        if (id == AWindow_Video)
            msg_Err(vd, "can't get Video Surface");
        else if (id == AWindow_Subtitles)
            msg_Err(vd, "can't get Subtitles Surface");
        goto error;
    }

    return p_window;
error:
    free(p_window);
    return NULL;
}

static void AndroidWindow_Destroy(vout_display_t *vd,
                                  android_window *p_window)
{
    AndroidWindow_DisconnectSurface(vd->sys, p_window);
    free(p_window);
}

static int AndroidWindow_UpdateCrop(vout_display_sys_t *sys,
                                    android_window *p_window)
{
    if (!p_window->p_surface_priv)
        return -1;

    return sys->anwp.setCrop(p_window->p_surface_priv,
                             p_window->fmt.i_x_offset,
                             p_window->fmt.i_y_offset,
                             p_window->fmt.i_visible_width,
                             p_window->fmt.i_visible_height);
}

static int AndroidWindow_SetupANWP(vout_display_sys_t *sys,
                                   android_window *p_window)
{
    unsigned int i_max_buffer_count = 0;

    if (!p_window->p_surface_priv)
        p_window->p_surface_priv = sys->anwp.connect(p_window->p_surface);

    if (!p_window->p_surface_priv)
        goto error;

    if (sys->anwp.setUsage(p_window->p_surface_priv, false, 0) != 0)
        goto error;

    if (sys->anwp.setBuffersGeometry(p_window->p_surface_priv,
                                        p_window->fmt.i_width,
                                        p_window->fmt.i_height,
                                        p_window->i_android_hal) != 0)
        goto error;

    sys->anwp.getMinUndequeued(p_window->p_surface_priv,
                               &p_window->i_min_undequeued);

    sys->anwp.getMaxBufferCount(p_window->p_surface_priv, &i_max_buffer_count);

    if ((p_window->i_min_undequeued + p_window->i_pic_count) >
         i_max_buffer_count)
        p_window->i_pic_count = i_max_buffer_count - p_window->i_min_undequeued;

    if (sys->anwp.setBufferCount(p_window->p_surface_priv,
                                 p_window->i_pic_count +
                                 p_window->i_min_undequeued) != 0)
        goto error;

    if (sys->anwp.setOrientation(p_window->p_surface_priv,
                                 p_window->i_angle) != 0)
        goto error;

    AndroidWindow_UpdateCrop(sys, p_window);

    return 0;
error:
    if (p_window->p_surface_priv) {
        sys->anwp.disconnect(p_window->p_surface_priv);
        p_window->p_surface_priv = NULL;
    }
    p_window->b_use_priv = false;
    if (p_window->i_angle != 0)
        video_format_TransformTo(&p_window->fmt, ORIENT_NORMAL);
    return -1;
}

static int AndroidWindow_SetupANW(vout_display_sys_t *sys,
                                  android_window *p_window)
{
    p_window->i_pic_count = 1;
    p_window->i_min_undequeued = 0;

    if (sys->anw->setBuffersGeometry)
        return sys->anw->setBuffersGeometry(p_window->p_surface,
                                            p_window->fmt.i_width,
                                            p_window->fmt.i_height,
                                            p_window->i_android_hal);
    else
        return 0;
}

static int AndroidWindow_Setup(vout_display_sys_t *sys,
                               android_window *p_window,
                               unsigned int i_pic_count)
{
    if (i_pic_count != 0)
        p_window->i_pic_count = i_pic_count;

    if (!p_window->b_opaque) {
        int align_pixels;
        picture_t *p_pic = PictureAlloc(sys, &p_window->fmt, false);

        // For RGB (32 or 16) we need to align on 8 or 4 pixels, 16 pixels for YUV
        align_pixels = (16 / p_pic->p[0].i_pixel_pitch) - 1;
        p_window->fmt.i_height = p_pic->format.i_height;
        p_window->fmt.i_width = (p_pic->format.i_width + align_pixels) & ~align_pixels;
        picture_Release(p_pic);

        if (!p_window->b_use_priv
            || AndroidWindow_SetupANWP(sys, p_window) != 0) {
            if (AndroidWindow_SetupANW(sys, p_window) != 0)
                return -1;
        }
    } else {
        sys->p_window->i_pic_count = 31; // TODO
        sys->p_window->i_min_undequeued = 0;
    }

    return 0;
}

static void AndroidWindow_UnlockPicture(vout_display_sys_t *sys,
                                        android_window *p_window,
                                        picture_t *p_pic,
                                        bool b_render)
{
    picture_sys_t *p_picsys = p_pic->p_sys;

    if (!p_picsys->b_locked)
        return;

    if (p_window->b_use_priv) {
        void *p_handle = p_picsys->sw.p_handle;

        if (p_handle != NULL)
            sys->anwp.unlockData(p_window->p_surface_priv, p_handle, b_render);
    } else
        sys->anw->unlockAndPost(p_window->p_surface);

    p_picsys->b_locked = false;
}

static int AndroidWindow_LockPicture(vout_display_sys_t *sys,
                                     android_window *p_window,
                                     picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;

    if (p_picsys->b_locked)
        return -1;

    if (p_window->b_use_priv) {
        void *p_handle;
        int err;

        err = sys->anwp.lockData(p_window->p_surface_priv,
                                 &p_handle, &p_picsys->sw.buf);
        if (err != 0)
            return -1;
        p_picsys->sw.p_handle = p_handle;
    } else {
        if (sys->anw->winLock(p_window->p_surface,
                              &p_picsys->sw.buf, NULL) != 0)
            return -1;
    }
    if (p_picsys->sw.buf.width < 0 ||
        p_picsys->sw.buf.height < 0 ||
        (unsigned)p_picsys->sw.buf.width < p_window->fmt.i_width ||
        (unsigned)p_picsys->sw.buf.height < p_window->fmt.i_height)
    {
        p_picsys->b_locked = true;
        AndroidWindow_UnlockPicture(sys, p_window, p_pic, false);
        return -1;
    }

    p_pic->p[0].p_pixels = p_picsys->sw.buf.bits;
    p_pic->p[0].i_lines = p_picsys->sw.buf.height;
    p_pic->p[0].i_pitch = p_pic->p[0].i_pixel_pitch * p_picsys->sw.buf.stride;

    if (p_picsys->sw.buf.format == PRIV_WINDOW_FORMAT_YV12)
        SetupPictureYV12(p_pic, p_picsys->sw.buf.stride);

    p_picsys->b_locked = true;
    return 0;
}

static void SetRGBMask(video_format_t *p_fmt)
{
    switch(p_fmt->i_chroma) {
        case VLC_CODEC_RGB16:
            p_fmt->i_bmask = 0x0000001f;
            p_fmt->i_gmask = 0x000007e0;
            p_fmt->i_rmask = 0x0000f800;
            break;

        case VLC_CODEC_RGB32:
        case VLC_CODEC_RGBA:
            p_fmt->i_rmask = 0x000000ff;
            p_fmt->i_gmask = 0x0000ff00;
            p_fmt->i_bmask = 0x00ff0000;
            break;
    }
}

/* Dan (2026-12-02): "PIP View" -> "PIP SDR separat", cat fereastra PIP e deschisa (AWindow.sDanPipSep). Functie
 * proprie, folosita DOAR de acest mod: film HDR (sau HDR posibil - AV1/VP9 cu culori necunoscute la deschidere) ->
 * refuz -> VLC alege gles2 (iesire SDR, televizorul nu trece pe HDR); film sigur SDR -> afisajul normal, ca pana acum.
 * Verificarea e aceeasi ca la "TextureView HDR" (DAN_SRC_SDR_VAR publicat de decodor inainte de afisaj). */
static bool DanPipSepDecide(vout_display_t *vd)
{
    vout_display_sys_t *sys = vd->sys;
    if (!AWindowHandler_danPipSep(sys->p_awh))
        return false;
    const bool b_hdr_known = vd->source.transfer == TRANSFER_FUNC_SMPTE_ST2084
                          || vd->source.transfer == TRANSFER_FUNC_HLG;
    const bool b_sure_sdr = dan_film_is_sdr(VLC_OBJECT(vd->obj.libvlc));
    if (!b_hdr_known && b_sure_sdr)
    {
        msg_Dbg(vd, "dan pip sep: film sigur SDR -> afisaj normal");
        return false;
    }
    msg_Warn(vd, "dan pip sep: film HDR %s -> gles2 (iesire SDR)", b_hdr_known ? "sigur" : "posibil");
    return true;
}

static int OpenCommon(vout_display_t *vd)
{
    vout_display_sys_t *sys;
    video_format_t sub_fmt;

    /* Fallback to normal projection in case of soft decoding/display (the
     * openGL vout, with a higher priority, should be used when the projection
     * need to be handled). */
    if (vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE
     && vd->fmt.projection_mode != PROJECTION_MODE_RECTANGULAR)
        return VLC_EGENERIC;
    vd->fmt.projection_mode = PROJECTION_MODE_RECTANGULAR;

    vout_window_t *embed =
        vout_display_NewWindow(vd, VOUT_WINDOW_TYPE_ANDROID_NATIVE);

    if (embed == NULL)
        return VLC_EGENERIC;
    /* Dan (2026-12-06): contorul cadrelor afisate (PIP: negrul din rama se ascunde la primul cadru) + numarul afisajului
     * (fiecare afisaj nou primeste urmatorul numar; doar cel mai nou numara cadre - cadrele afisajului care se opreste nu
     * mai ascund negrul ferestrei noi) */
    if (var_Type(vd->obj.libvlc, "dan-vout-frame") == 0)
        var_Create(vd->obj.libvlc, "dan-vout-frame", VLC_VAR_INTEGER);
    if (var_Type(vd->obj.libvlc, "dan-vout-gen") == 0)
        var_Create(vd->obj.libvlc, "dan-vout-gen", VLC_VAR_INTEGER);
    assert(embed->handle.anativewindow);
    AWindowHandler *p_awh = embed->handle.anativewindow;

    if (!AWindowHandler_canSetVideoLayout(p_awh))
    {
        /* It's better to use gles2 if we are not able to change the video
         * layout */
        vout_display_DeleteWindow(vd, embed);
        return VLC_EGENERIC;
    }

    /* Allocate structure */
    vd->sys = sys = (struct vout_display_sys_t*)calloc(1, sizeof(*sys));
    if (!sys)
    {
        vout_display_DeleteWindow(vd, embed);
        return VLC_ENOMEM;
    }

    sys->embed = embed;
    sys->b_dandiag = var_InheritBool(vd, "dan-diag-clip");   /* DANDIAG_CLIP (comutator) */
    sys->i_dan_gen = var_IncInteger(vd->obj.libvlc, "dan-vout-gen");   /* Dan (2026-12-06): afisaj nou -> numar nou */
    sys->p_awh = p_awh;
    sys->i_dan_hdr_out = -1;
    sys->anw = AWindowHandler_getANativeWindowAPI(sys->p_awh);

#ifdef USE_ANWP
    sys->b_has_anwp = android_loadNativeWindowPrivApi(&sys->anwp) == 0;
    if (!sys->b_has_anwp)
        msg_Warn(vd, "Could not initialize NativeWindow Priv API.");
#endif

    sys->i_display_width = vd->cfg->display.width;
    sys->i_display_height = vd->cfg->display.height;

    if (vd->fmt.i_chroma != VLC_CODEC_ANDROID_OPAQUE) {
        /* Setup chroma */
        char *psz_fcc = var_InheritString(vd, CFG_PREFIX "chroma");
        if (psz_fcc) {
            vd->fmt.i_chroma = vlc_fourcc_GetCodecFromString(VIDEO_ES, psz_fcc);
            free(psz_fcc);
        } else
            vd->fmt.i_chroma = VLC_CODEC_RGB32;

        switch(vd->fmt.i_chroma) {
            case VLC_CODEC_YV12:
                /* avoid swscale usage by asking for I420 instead since the
                 * vout already has code to swap the buffers */
                vd->fmt.i_chroma = VLC_CODEC_I420;
            case VLC_CODEC_I420:
                break;
            case VLC_CODEC_RGB16:
            case VLC_CODEC_RGB32:
            case VLC_CODEC_RGBA:
                SetRGBMask(&vd->fmt);
                video_format_FixRgb(&vd->fmt);
                break;
            default:
                goto error;
        }
    }

    sys->p_window = AndroidWindow_New(vd, &vd->fmt, AWindow_Video, true);
    if (!sys->p_window)
        goto error;

    if (AndroidWindow_Setup(sys, sys->p_window, 0) != 0)
        goto error;

    /* use software rotation if we don't use private anw */
    if (!sys->p_window->b_opaque && !sys->p_window->b_use_priv)
        video_format_TransformTo(&vd->fmt, ORIENT_NORMAL);

    msg_Dbg(vd, "using %s", sys->p_window->b_opaque ? "opaque" :
            (sys->p_window->b_use_priv ? "ANWP" : "ANW"));

    video_format_ApplyRotation(&sub_fmt, &vd->fmt);
    sub_fmt.i_chroma = subpicture_chromas[0];
    SetRGBMask(&sub_fmt);
    video_format_FixRgb(&sub_fmt);
    sys->p_sub_window = AndroidWindow_New(vd, &sub_fmt, AWindow_Subtitles, false);
    if (sys->p_sub_window) {

        FixSubtitleFormat(vd);
        DanAltSubsFixFormat(vd); /* Dan: Subtitrari alternative (doar cu bifa) */
        /* Dan (2026-11-26): semn pentru motor (video_output.c) ca afisajul e cel Android cu suprafata
         * de subtitrare separata - doar aici se aplica Subtitrarile alternative (nu pe gles2/SW). */
        if (var_InheritBool(vd, "dan-alternative-subs")
         && var_Create(vd, "dan-subs-alt-display", VLC_VAR_BOOL) == VLC_SUCCESS)
            var_SetBool(vd, "dan-subs-alt-display", true);
        sys->i_sub_last_order = -1;

        /* Export the subpicture capability of this vout. */
        vd->info.subpicture_chromas = subpicture_chromas;
    }
    else if (!vd->obj.force && sys->p_window->b_opaque)
    {
        msg_Warn(vd, "cannot blend subtitles with an opaque surface, "
                     "trying next vout");
        goto error;
    }
    /* Dan (2026-12-02): "PIP SDR separat" - decizia separata, INAINTE de primul cadru */
    if (!vd->obj.force && sys->p_window->b_opaque && DanPipSepDecide(vd))
        goto error;

    /* Setup vout_display */
    vd->pool    = Pool;
    vd->prepare = Prepare;
    vd->display = Display;
    vd->control = Control;
    vd->info.is_slow = !sys->p_window->b_opaque;

    /* Dan (2026-12-16, varianta E): drumul afisajului DESCHIS acum pentru cadre HW = afisajul normal (1); oglinda
     * afisajului real (orice ecran), citita de video_output.c la refolosirea afisajului in fereastra PIP OpenGL. */
    if (sys->p_window->b_opaque)
        dan_var_set_int(VLC_OBJECT(vd->obj.libvlc), DAN_PIP_SEP_DIRECT_VAR, 1);

    return VLC_SUCCESS;

error:
    Close(VLC_OBJECT(vd));
    return VLC_EGENERIC;
}

static int Open(vlc_object_t *p_this)
{
    vout_display_t *vd = (vout_display_t*)p_this;

    if (vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE)
        return VLC_EGENERIC;

    /* Dan (2026-12-05): regula universala - tipul HDR scris si pentru filmele decodate SOFTWARE (ca in
     * opengl/display.c), ca sa nu ramana cel al filmului anterior. Doar se noteaza; redarea nu se schimba. */
    {
        const int i_kind = dan_hdr_classify(vd->source.transfer, vd->source.primaries);
        dan_var_set_int(VLC_OBJECT(vd->obj.libvlc), DAN_HDR_KIND_VAR, i_kind);
        msg_Dbg(vd, "dan HDR: film decodat software -> tip %d", i_kind);
        /* Dan (2026-12-20): + "dan-bs-transfer" pe 0 - ramanea al filmului HW HDR anterior (vezi opengl/display.c). */
        dan_var_set_int(VLC_OBJECT(vd->obj.libvlc), "dan-bs-transfer", 0);
    }

    /* At this point, gles2 vout failed (old Android device) */
    vd->fmt.projection_mode = PROJECTION_MODE_RECTANGULAR;
    return OpenCommon(vd);
}

static int OpenOpaque(vlc_object_t *p_this)
{
    vout_display_t *vd = (vout_display_t*)p_this;

    if (vd->fmt.i_chroma != VLC_CODEC_ANDROID_OPAQUE
     || vd->fmt.projection_mode != PROJECTION_MODE_RECTANGULAR
     || vd->fmt.orientation != ORIENT_NORMAL)
    {
        /* Let the gles2 vout handle orientation and projection */
        return VLC_EGENERIC;
    }

    return OpenCommon(vd);
}

static void ClearSurface(vout_display_t *vd)
{
    vout_display_sys_t *sys = vd->sys;

    if (sys->p_window->b_opaque)
    {
        /* Clear the surface to black with OpenGL ES 2 */
        vlc_gl_t *gl = vlc_gl_Create(sys->embed, VLC_OPENGL_ES2, "$gles2");
        if (gl == NULL)
            return;

        if (vlc_gl_MakeCurrent(gl))
            goto end;

        vlc_gl_Resize(gl, 1, 1);
        glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
        glClear(GL_COLOR_BUFFER_BIT);
        vlc_gl_Swap(gl);

        vlc_gl_ReleaseCurrent(gl);

end:
        vlc_gl_Release(gl);
    }
    else
    {
        android_window *p_window = sys->p_window;
        ANativeWindow_Buffer buf;

        if (p_window->p_surface_priv) {
            sys->anwp.disconnect(p_window->p_surface_priv);
            p_window->p_surface_priv = NULL;
        }

        if (sys->anw->setBuffersGeometry(p_window->p_surface, 1, 1,
                                         WINDOW_FORMAT_RGB_565) == 0
          && sys->anw->winLock(p_window->p_surface, &buf, NULL) == 0)
        {
            uint16_t *p_bit = buf.bits;
            p_bit[0] = 0x0000;
            sys->anw->unlockAndPost(p_window->p_surface);
        }
    }
}

static void Close(vlc_object_t *p_this)
{
    vout_display_t *vd = (vout_display_t *)p_this;
    vout_display_sys_t *sys = vd->sys;

    /* Dan (2026-11-27): afisarea se inchide -> HDR stins pentru interfata (daca fusese anuntat) */
    DanHdrOutputCheck(vd, true);

    /* Check if SPU regions have been properly cleared, and clear them if they
     * were not. */
    if (sys->b_has_subpictures)
    {
        SubpicturePrepare(vd, NULL);
        AndroidWindow_UnlockPicture(sys, sys->p_sub_window, sys->p_sub_pic, true);
    }

    if (sys->pool)
        picture_pool_Release(sys->pool);
        free(sys->pp_dan_picsys); sys->pp_dan_picsys = NULL; sys->i_dan_picsys = 0; /* Dan */

    if (sys->p_window)
    {
        if (sys->b_displayed)
            ClearSurface(vd);
        if (!sys->p_window->b_opaque && !sys->p_window->b_use_priv)
            sys->anw->setBuffersGeometry(sys->p_window->p_surface, 0, 0, 0);
        AndroidWindow_Destroy(vd, sys->p_window);
    }

    if (sys->p_sub_pic)
        picture_Release(sys->p_sub_pic);
    if (sys->p_spu_blend)
        filter_DeleteBlend(sys->p_spu_blend);
    free(sys->p_sub_buffer_bounds);
    if (sys->p_sub_window)
        AndroidWindow_Destroy(vd, sys->p_sub_window);

    if (sys->embed)
    {
        AWindowHandler_setVideoLayout(sys->p_awh, 0, 0, 0, 0, 0, 0);
        vout_display_DeleteWindow(vd, sys->embed);
    }

    free(sys);
}

static int PoolLockPicture(picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;
    vout_display_sys_t *sys = p_picsys->sw.p_vd_sys;

    if (AndroidWindow_LockPicture(sys, sys->p_window, p_pic) != 0)
        return -1;

    return 0;
}

static void PoolUnlockPicture(picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;
    vout_display_sys_t *sys = p_picsys->sw.p_vd_sys;

    AndroidWindow_UnlockPicture(sys, sys->p_window, p_pic, false);
}

static int PoolLockOpaquePicture(picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;

    p_picsys->b_locked = true;
    return 0;
}

static void PoolUnlockOpaquePicture(picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;

    AndroidOpaquePicture_Release(p_picsys, false);
}

static picture_pool_t *PoolAlloc(vout_display_t *vd, unsigned requested_count)
{
    vout_display_sys_t *sys = vd->sys;
    picture_pool_t *pool = NULL;
    picture_t **pp_pics = NULL;
    unsigned int i = 0;

    msg_Dbg(vd, "PoolAlloc: request %d frames", requested_count);
    if (AndroidWindow_Setup(sys, sys->p_window, requested_count) != 0)
        goto error;

    requested_count = sys->p_window->i_pic_count;
    msg_Dbg(vd, "PoolAlloc: got %d frames", requested_count);

    UpdateVideoSize(sys, &sys->p_window->fmt, sys->p_window->b_use_priv);

    pp_pics = calloc(requested_count, sizeof(picture_t));

    for (i = 0; i < requested_count; i++)
    {
        picture_t *p_pic = PictureAlloc(sys, &sys->p_window->fmt,
                                        sys->p_window->b_opaque);
        if (!p_pic)
            goto error;

        pp_pics[i] = p_pic;
    }

    picture_pool_configuration_t pool_cfg;
    memset(&pool_cfg, 0, sizeof(pool_cfg));
    pool_cfg.picture_count = requested_count;
    pool_cfg.picture       = pp_pics;
    if (sys->p_window->b_opaque)
    {
        pool_cfg.lock      = PoolLockOpaquePicture;
        pool_cfg.unlock    = PoolUnlockOpaquePicture;
    }
    else
    {
        pool_cfg.lock      = PoolLockPicture;
        pool_cfg.unlock    = PoolUnlockPicture;
    }
    pool = picture_pool_NewExtended(&pool_cfg);
    if (pool && sys->p_window->b_opaque)
    {
        free(sys->pp_dan_picsys);
        sys->pp_dan_picsys = calloc(requested_count, sizeof(*sys->pp_dan_picsys));
        sys->i_dan_picsys = 0;
        if (sys->pp_dan_picsys)
            for (unsigned j = 0; j < requested_count; j++)
                sys->pp_dan_picsys[sys->i_dan_picsys++] = pp_pics[j]->p_sys;

        /* Dan (2026-11-29): bifa "TextureView HDR", film HDR. Decodorul se configureaza pe suprafata primei poze din
         * pool: o punem intai pe SurfaceTexture-ul ferestrei, ca decodorul sa-si faca imaginile potrivite pentru
         * placa grafica. La primul cadru (Prepare) pozele revin pe suprafata video, iar decodorul se muta acolo fara
         * repornire (mediacodec.c setOutputSurface). Imaginile mutate apoi in PIP pe TextureView raman fluente (cele
         * facute direct pentru afisare se citesc greu de placa grafica: Nokia sacadare, Streamer negru). */
        /* Dan (2026-11-30): si filmele cu HDR inca necunoscut la deschidere (AV1/VP9 - culorile le afla abia
         * decodorul; Mi Box: Redwoods AV1 sarit -> "migration 6/6" -> sacadare). Sarit doar filmul sigur SDR
         * (aceeasi verificare ca "dan SDR direct", publicata de decodor inainte de crearea afisarii). */
        const bool b_hdr_known = vd->source.transfer == TRANSFER_FUNC_SMPTE_ST2084
                              || vd->source.transfer == TRANSFER_FUNC_HLG;
        const bool b_sure_sdr = dan_film_is_sdr(VLC_OBJECT(vd->obj.libvlc));
        sys->b_dan_tex_prep = false;
        if (sys->pp_dan_picsys
         && (b_hdr_known || !b_sure_sdr)
         && AWindowHandler_danTexturePrep(sys->p_awh))
        {
            void *st_anw = SurfaceTexture_getANativeWindow(sys->p_awh);
            jobject st_js = SurfaceTexture_getSurface(sys->p_awh);
            if (st_anw != NULL && st_js != NULL)
            {
                for (unsigned j = 0; j < sys->i_dan_picsys; j++)
                {
                    picture_sys_t *p = sys->pp_dan_picsys[j];
                    vlc_mutex_lock(&p->hw.lock);
                    p->hw.p_surface = st_anw;
                    p->hw.p_jsurface = st_js;
                    vlc_mutex_unlock(&p->hw.lock);
                }
                sys->b_dan_tex_prep = true;
                msg_Dbg(vd, "dan tex prep: film pornit pe SurfaceTexture (HDR %s)", b_hdr_known ? "sigur" : "posibil");
            }
        }
    }

error:
    if (!pool && pp_pics) {
        for (unsigned j = 0; j < i; j++)
            picture_Release(pp_pics[j]);
    }
    free(pp_pics);
    return pool;
}

static void SubtitleRegionToBounds(subpicture_t *subpicture,
                                   ARect *p_out_bounds)
{
    if (subpicture) {
        for (subpicture_region_t *r = subpicture->p_region; r != NULL; r = r->p_next) {
            ARect new_bounds;

            new_bounds.left = r->i_x;
            new_bounds.top = r->i_y;
            if (new_bounds.left < 0)
                new_bounds.left = 0;
            if (new_bounds.top < 0)
                new_bounds.top = 0;
            new_bounds.right = r->fmt.i_visible_width + r->i_x;
            new_bounds.bottom = r->fmt.i_visible_height + r->i_y;
            if (r == &subpicture->p_region[0])
                *p_out_bounds = new_bounds;
            else {
                if (p_out_bounds->left > new_bounds.left)
                    p_out_bounds->left = new_bounds.left;
                if (p_out_bounds->right < new_bounds.right)
                    p_out_bounds->right = new_bounds.right;
                if (p_out_bounds->top > new_bounds.top)
                    p_out_bounds->top = new_bounds.top;
                if (p_out_bounds->bottom < new_bounds.bottom)
                    p_out_bounds->bottom = new_bounds.bottom;
            }
        }
    } else {
        p_out_bounds->left = p_out_bounds->top = 0;
        p_out_bounds->right = p_out_bounds->bottom = 0;
    }
}

static void SubtitleGetDirtyBounds(vout_display_t *vd,
                                   subpicture_t *subpicture,
                                   ARect *p_out_bounds)
{
    vout_display_sys_t *sys = vd->sys;
    int i = 0;
    bool b_found = false;

    /* Try to find last bounds set by current locked buffer.
     * Indeed, even if we can lock only one buffer at a time, differents
     * buffers can be locked. This functions will find the last bounds set by
     * the current buffer. */
    if (sys->p_sub_buffer_bounds) {
        for (; sys->p_sub_buffer_bounds[i].p_pixels != NULL; ++i) {
            buffer_bounds *p_bb = &sys->p_sub_buffer_bounds[i];
            if (p_bb->p_pixels == sys->p_sub_pic->p[0].p_pixels) {
                *p_out_bounds = p_bb->bounds;
                b_found = true;
                break;
            }
        }
    }

    if (!b_found
     || p_out_bounds->left < 0
     || p_out_bounds->right < 0
     || (unsigned int) p_out_bounds->right > sys->p_sub_pic->format.i_width
     || p_out_bounds->bottom < 0
     || p_out_bounds->top < 0
     || (unsigned int) p_out_bounds->top > sys->p_sub_pic->format.i_height)
    {
        /* default is full picture */
        p_out_bounds->left = 0;
        p_out_bounds->top = 0;
        p_out_bounds->right = sys->p_sub_pic->format.i_width;
        p_out_bounds->bottom = sys->p_sub_pic->format.i_height;
    }

    /* buffer not found, add it to the array */
    if (!sys->p_sub_buffer_bounds
     || sys->p_sub_buffer_bounds[i].p_pixels == NULL) {
        buffer_bounds *p_bb = realloc(sys->p_sub_buffer_bounds,
                                      (i + 2) * sizeof(buffer_bounds));
        if (p_bb) {
            sys->p_sub_buffer_bounds = p_bb;
            sys->p_sub_buffer_bounds[i].p_pixels = sys->p_sub_pic->p[0].p_pixels;
            sys->p_sub_buffer_bounds[i+1].p_pixels = NULL;
        }
    }

    /* set buffer bounds */
    if (sys->p_sub_buffer_bounds
     && sys->p_sub_buffer_bounds[i].p_pixels != NULL)
        SubtitleRegionToBounds(subpicture, &sys->p_sub_buffer_bounds[i].bounds);
}

static void SubpicturePrepare(vout_display_t *vd, subpicture_t *subpicture)
{
    vout_display_sys_t *sys = vd->sys;
    ARect memset_bounds;

    SubtitleRegionToBounds(subpicture, &memset_bounds);

    if( subpicture )
    {
        if( subpicture->i_order == sys->i_sub_last_order
         && memcmp( &memset_bounds, &sys->sub_last_region, sizeof(ARect) ) == 0 )
            return;

        sys->i_sub_last_order = subpicture->i_order;
        sys->sub_last_region = memset_bounds;
    }

    if (AndroidWindow_LockPicture(sys, sys->p_sub_window, sys->p_sub_pic) != 0)
        return;

    /* Clear the subtitles surface. */
    SubtitleGetDirtyBounds(vd, subpicture, &memset_bounds);
    /* Dan (2026-11-26): Subtitrari alternative - zona de sters limitata la buffer (cadere 26.11:
     * buffer cu un rand mai mic decat panza -> memset in afara). Doar cu bifa. */
    if (var_InheritBool(vd, "dan-alternative-subs")) {
        const int i_bw = sys->p_sub_pic->format.i_width, i_bh = sys->p_sub_pic->format.i_height;
        if (memset_bounds.left < 0) memset_bounds.left = 0;
        if (memset_bounds.top < 0) memset_bounds.top = 0;
        if (memset_bounds.right > i_bw) memset_bounds.right = i_bw;
        if (memset_bounds.bottom > i_bh) memset_bounds.bottom = i_bh;
        if (memset_bounds.right < memset_bounds.left) memset_bounds.right = memset_bounds.left;
        if (memset_bounds.bottom < memset_bounds.top) memset_bounds.bottom = memset_bounds.top;
    }
    const int x_pixels_offset = memset_bounds.left
                                * sys->p_sub_pic->p[0].i_pixel_pitch;
    const int i_line_size = (memset_bounds.right - memset_bounds.left)
                            * sys->p_sub_pic->p->i_pixel_pitch;
    for (int y = memset_bounds.top; y < memset_bounds.bottom; y++)
        memset(&sys->p_sub_pic->p[0].p_pixels[y * sys->p_sub_pic->p[0].i_pitch
                                              + x_pixels_offset], 0, i_line_size);

    /* Dan (2026-11-25): "dan-alternative-subs" era aici o rezerva care OPREA desenarea; acum bifa
     * schimba doar forma bufferului (DanAltSubsFixFormat), iar subtitrarea se deseneaza in ambele moduri. */
    if (subpicture)
    {
        if (var_InheritBool(vd, "dan-alternative-subs"))
            for (subpicture_region_t *r = subpicture->p_region; r != NULL; r = r->p_next)
                msg_Dbg(vd, "dan subs alt: regiune x=%d y=%d %ux%u in buffer %ux%u (original %dx%d)",
                        r->i_x, r->i_y, r->fmt.i_visible_width, r->fmt.i_visible_height,
                        sys->p_sub_pic->format.i_visible_width, sys->p_sub_pic->format.i_visible_height,
                        subpicture->i_original_picture_width, subpicture->i_original_picture_height);
        picture_BlendSubpicture(sys->p_sub_pic, sys->p_spu_blend, subpicture);
    }
}

static picture_pool_t *Pool(vout_display_t *vd, unsigned requested_count)
{
    vout_display_sys_t *sys = vd->sys;

    if (sys->pool == NULL)
        sys->pool = PoolAlloc(vd, requested_count);
    return sys->pool;
}

/* Dan (2026-11-26): "Subtitrari alternative" (doar cu bifa). Bufferul subtitrarii = EXACT panza pe
 * care motorul a asezat textul (subpicture->i_original_picture_*; cu bifa, panza = zona filmului de pe
 * ecran - video_output.c). Lipirea nu scaleaza, deci buffer == panza => text la pozitia exacta, nimic in
 * afara, marire egala pe ecran. Se reface singur cand panza se schimba (tot ecranul <-> PIP, film nou). */
static void DanAltSubsMatchCanvas(vout_display_t *vd, const subpicture_t *subpicture)
{
    vout_display_sys_t *sys = vd->sys;
    const int i_w = (subpicture->i_original_picture_width + 1) & ~1; /* in sus: buffer >= panza */
    const int i_h = (subpicture->i_original_picture_height + 1) & ~1;
    if (i_w <= 0 || i_h <= 0)
        return;
    video_format_t *p_subfmt = &sys->p_sub_window->fmt;
    if ((int)p_subfmt->i_visible_width == i_w && (int)p_subfmt->i_visible_height == i_h)
        return;
    p_subfmt->i_width = p_subfmt->i_visible_width = i_w;
    p_subfmt->i_height = p_subfmt->i_visible_height = i_h;
    p_subfmt->i_x_offset = 0;
    p_subfmt->i_y_offset = 0;
    p_subfmt->i_sar_num = 1;
    p_subfmt->i_sar_den = 1;
    sys->b_sub_invalid = true;
    msg_Dbg(vd, "dan subs alt: buffer subtitrare = panza textului %dx%d", i_w, i_h);
}

/* Dan (2026-11-29): aplicatia a mutat filmul pe alta suprafata (AWindow.danReplaceSurfaces) - fereastra video se
 * reconecteaza la suprafata noua si toate pozele pool-ului o primesc; decodorul se muta pe ea (setOutputSurface)
 * la urmatoarea poza. Decodorul NU se opreste: fara asteptare de cadru cheie, fara intrerupere. */
static void DanCheckSurfaceSwap(vout_display_t *vd)
{
    vout_display_sys_t *sys = vd->sys;
    if (!sys->p_window || !sys->p_window->b_opaque || !sys->pp_dan_picsys)
        return;
    int gen = AWindowHandler_danVideoGeneration(sys->p_awh);
    if (gen < 0)
        return;
    if (!sys->b_dan_video_gen_init)
    {
        sys->i_dan_video_gen = gen;
        sys->b_dan_video_gen_init = true;
        return;
    }
    if (gen == sys->i_dan_video_gen)
        return;
    sys->i_dan_video_gen = gen;
    AndroidWindow_DisconnectSurface(sys, sys->p_window);
    if (AndroidWindow_ConnectSurface(sys, sys->p_window) != 0)
    {
        msg_Err(vd, "dan swap: suprafata noua indisponibila");
        return;
    }
    for (unsigned i = 0; i < sys->i_dan_picsys; i++)
    {
        picture_sys_t *p = sys->pp_dan_picsys[i];
        vlc_mutex_lock(&p->hw.lock);
        p->hw.p_surface = sys->p_window->p_surface;
        p->hw.p_jsurface = sys->p_window->p_jsurface;
        vlc_mutex_unlock(&p->hw.lock);
    }
    msg_Dbg(vd, "dan swap: suprafata video schimbata fara repornire (generatia %d)", gen);
}

static void Prepare(vout_display_t *vd, picture_t *picture,
                    subpicture_t *subpicture)
{
    vout_display_sys_t *sys = vd->sys;
    VLC_UNUSED(picture);
    if (sys->b_dan_tex_prep)
    {
        /* Dan (2026-11-29): primul cadru - pozele revin pe suprafata video (vezi PoolAlloc) */
        sys->b_dan_tex_prep = false;
        for (unsigned i = 0; i < sys->i_dan_picsys; i++)
        {
            picture_sys_t *p = sys->pp_dan_picsys[i];
            vlc_mutex_lock(&p->hw.lock);
            p->hw.p_surface = sys->p_window->p_surface;
            p->hw.p_jsurface = sys->p_window->p_jsurface;
            vlc_mutex_unlock(&p->hw.lock);
        }
        msg_Dbg(vd, "dan tex prep: filmul mutat pe suprafata video (fara repornire)");
    }
    DanCheckSurfaceSwap(vd);

    if (subpicture && sys->p_sub_window && var_InheritBool(vd, "dan-alternative-subs"))
        DanAltSubsMatchCanvas(vd, subpicture); /* Dan: doar cu bifa */

    if (subpicture && sys->p_sub_window) {
        if (sys->b_sub_invalid) {
            sys->b_sub_invalid = false;
            if (sys->p_sub_pic) {
                picture_Release(sys->p_sub_pic);
                sys->p_sub_pic = NULL;
            }
            if (sys->p_spu_blend) {
                filter_DeleteBlend(sys->p_spu_blend);
                sys->p_spu_blend = NULL;
            }
            free(sys->p_sub_buffer_bounds);
            sys->p_sub_buffer_bounds = NULL;
        }

        if (!sys->p_sub_pic
         && AndroidWindow_Setup(sys, sys->p_sub_window, 1) == 0)
            sys->p_sub_pic = PictureAlloc(sys, &sys->p_sub_window->fmt, false);
        if (!sys->p_spu_blend && sys->p_sub_pic)
            sys->p_spu_blend = filter_NewBlend(VLC_OBJECT(vd),
                                               &sys->p_sub_pic->format);

        if (sys->p_sub_pic && sys->p_spu_blend)
            sys->b_has_subpictures = true;
    }
    /* As long as no subpicture was received, do not call
       SubpictureDisplay since JNI calls and clearing the subtitles
       surface are expensive operations. */
    if (sys->b_has_subpictures)
    {
        SubpicturePrepare(vd, subpicture);
        if (!subpicture)
        {
            /* The surface has been cleared and there is no new
               subpicture to upload, do not clear again until a new
               subpicture is received. */
            sys->b_has_subpictures = false;
        }
    }
    if (sys->p_window->b_opaque
     && AndroidOpaquePicture_CanReleaseAtTime(picture->p_sys))
    {
        vlc_tick_t now = mdate();
        if (picture->date > now)
        {
            if (picture->date - now <= INT64_C(1000000))
                AndroidOpaquePicture_ReleaseAtTime(picture->p_sys, picture->date);
            else /* The picture will be displayed from the Display callback */
                msg_Warn(vd, "picture way too early to release at time");
        }
    }
}

static void Display(vout_display_t *vd, picture_t *picture,
                    subpicture_t *subpicture)
{
    vout_display_sys_t *sys = vd->sys;

    /* DANDIAG_CLIP (comutator DanDiag.CLIP): primele cadre afisate si orice pauza > 300 ms in primele 300 de cadre -
     * cat de devreme/tarziu e cadrul fata de ora lui (date - acum) */
    if (sys->b_dandiag)
    {
        vlc_tick_t dan_now = mdate();
        if (sys->i_dandiag_n < 3
         || (sys->i_dandiag_n < 300 && sys->i_dandiag_last && dan_now - sys->i_dandiag_last > INT64_C(300000)))
            msg_Info(vd, "DANDIAG_CLIP afisaj android: cadrul #%u, fata de ora lui %+"PRId64" ms, pauza de la precedentul %"PRId64" ms",
                     sys->i_dandiag_n, (picture->date - dan_now) / 1000,
                     sys->i_dandiag_last ? (dan_now - sys->i_dandiag_last) / 1000 : 0);
        sys->i_dandiag_n++;
        sys->i_dandiag_last = dan_now;
    }

    if (sys->p_window->b_opaque)
        AndroidOpaquePicture_Release(picture->p_sys, true);
    else
        AndroidWindow_UnlockPicture(sys, sys->p_window, picture, true);

    picture_Release(picture);

    /* Dan (2026-12-06): cadru afisat -> contor citit de aplicatie (PIP: negrul din rama se ascunde la primul cadru) */
    if (sys->i_dan_gen == var_GetInteger(vd->obj.libvlc, "dan-vout-gen"))   /* doar cel mai nou afisaj numara */
        var_IncInteger(vd->obj.libvlc, "dan-vout-frame");

    if (sys->p_sub_pic)
        AndroidWindow_UnlockPicture(sys, sys->p_sub_window, sys->p_sub_pic,
                                    true);

    if (subpicture)
        subpicture_Delete(subpicture);

    sys->b_displayed = true;

    if ((sys->i_dan_hdr_frames++ % 15) == 0)
        DanHdrOutputCheck(vd, false);
}

static void CopySourceAspect(video_format_t *p_dest,
                             const video_format_t *p_src)
{
    p_dest->i_sar_num = p_src->i_sar_num;
    p_dest->i_sar_den = p_src->i_sar_den;
}

static int Control(vout_display_t *vd, int query, va_list args)
{
    vout_display_sys_t *sys = vd->sys;

    switch (query) {
    case VOUT_DISPLAY_CHANGE_SOURCE_CROP:
    case VOUT_DISPLAY_CHANGE_SOURCE_ASPECT:
    {
        msg_Dbg(vd, "change source crop/aspect");

        if (query == VOUT_DISPLAY_CHANGE_SOURCE_CROP) {
            video_format_CopyCrop(&sys->p_window->fmt, &vd->source);
            AndroidWindow_UpdateCrop(sys, sys->p_window);
        } else
            CopySourceAspect(&sys->p_window->fmt, &vd->source);

        UpdateVideoSize(sys, &sys->p_window->fmt, sys->p_window->b_use_priv);
        FixSubtitleFormat(vd);
        DanAltSubsFixFormat(vd); /* Dan: Subtitrari alternative (doar cu bifa) */
        return VLC_SUCCESS;
    }
    case VOUT_DISPLAY_CHANGE_DISPLAY_SIZE:
    {
        const vout_display_cfg_t *cfg = va_arg(args, const vout_display_cfg_t *);

        sys->i_display_width = cfg->display.width;
        sys->i_display_height = cfg->display.height;
        msg_Dbg(vd, "change display size: %dx%d", sys->i_display_width,
                                                  sys->i_display_height);
        FixSubtitleFormat(vd);
        DanAltSubsFixFormat(vd); /* Dan: Subtitrari alternative (doar cu bifa) */
        return VLC_SUCCESS;
    }
    case VOUT_DISPLAY_RESET_PICTURES:
        vlc_assert_unreachable();
    default:
        msg_Warn(vd, "Unknown request in android-display: %d", query);
    case VOUT_DISPLAY_CHANGE_ZOOM:
    case VOUT_DISPLAY_CHANGE_DISPLAY_FILLED:
        return VLC_EGENERIC;
    }
}
