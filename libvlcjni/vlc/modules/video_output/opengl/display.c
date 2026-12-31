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
/**
 * @file display.c
 * @brief OpenGL video output module
 */
/*****************************************************************************
 * Copyright © 2010-2011 Rémi Denis-Courmont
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

#include <vlc_common.h>
#include <vlc_plugin.h>
#include <vlc_vout_display.h>
#include <vlc_opengl.h>
#include "vout_helper.h"
#include "dan_hdr.h"
#ifdef __ANDROID__
# include <errno.h>
# include <unistd.h>
# include <sys/syscall.h>
# include <sys/resource.h>
#endif

/* Plugin callbacks */
static int Open (vlc_object_t *);
static void Close (vlc_object_t *);

#define GL_TEXT N_("OpenGL extension")
#define GLES2_TEXT N_("OpenGL ES 2 extension")
#define PROVIDER_LONGTEXT N_( \
    "Extension through which to use the Open Graphics Library (OpenGL).")

vlc_module_begin ()
#if defined (USE_OPENGL_ES2)
# define API VLC_OPENGL_ES2
# define MODULE_VARNAME "gles2"
    set_shortname (N_("OpenGL ES2"))
    set_description (N_("OpenGL for Embedded Systems 2 video output"))
    set_capability ("vout display", 265)
    set_callbacks (Open, Close)
    add_shortcut ("opengles2", "gles2")
    add_module ("gles2", "opengl es2", NULL,
                GLES2_TEXT, PROVIDER_LONGTEXT, true)

#else

# define API VLC_OPENGL
# define MODULE_VARNAME "gl"
    set_shortname (N_("OpenGL"))
    set_description (N_("OpenGL video output"))
    set_category (CAT_VIDEO)
    set_subcategory (SUBCAT_VIDEO_VOUT)
    set_capability ("vout display", 270)
    set_callbacks (Open, Close)
    add_shortcut ("opengl", "gl")
    add_module ("gl", "opengl", NULL,
                GL_TEXT, PROVIDER_LONGTEXT, true)
#endif
    add_glopts ()
vlc_module_end ()

struct vout_display_sys_t
{
    vout_display_opengl_t *vgl;
    vlc_gl_t *gl;
    picture_pool_t *pool;
    bool b_dandiag;             /* DANDIAG_CLIP (comutator DanDiag.CLIP -> optiunea dan-diag-clip) */
    unsigned i_dandiag_n;       /* DANDIAG_CLIP */
    vlc_tick_t i_dandiag_last;  /* DANDIAG_CLIP */
    int64_t i_dan_gen;          /* Dan (2026-12-06): numarul acestui afisaj (dan-vout-gen) */
    bool b_dan_709;             /* Dan (2026-12-06): "709" - film HDR desenat aici cu formula PIP SDR */
    int i_dan_709_tid;          /* firul care deseneaza (prioritate +19 cat filmul e in PIP) */
    int i_dan_709_nice0;        /* prioritatea lui initiala */
    int i_dan_709_pip;          /* ultima stare PIP aplicata (-1 = inca nimic) */
    unsigned i_dan_q_pip;       /* Dan (2026-12-26): "Calitate GLES" - PIP, procent din fereastra (100 = intreg) */
    int64_t i_dan_log;          /* ultima marime scrisa in jurnal */
    unsigned i_dan_q_min;       /* PIP: procentul doar la filmele peste marimea asta (latura mica 16:9; 0 = toate) */
    unsigned i_dan_q_full;      /* Full Screen: procent din fereastra (100 = intreg) */
    bool b_dan_4k;              /* Dan (2026-12-27): "Forteaza pe 4K" pe Shield - film peste 1080p, ecran intreg: desen la dublul ferestrei (4K) */
    bool b_dan_up;              /* PIP: filmul desenat mic si marit pe placa video */
    bool b_dan_tex;           /* in PIP filmul trece mereu prin textura, si la 100%, cu sau fara bifa "Incarcare usoara GLES" */
    unsigned i_dan_q_low;       /* Dan (2026-12-27): procentul din PIP la filmele de pana la 1080p (glisor separat) */
    unsigned i_dan_mult;        /* textura din PIP fata de fereastra, in zecimi: 25 = de 2,5 ori (film 2K / 4K), micsorata cu media punctelor */
    unsigned i_dan_num, i_dan_den;  /* raportul desenat acum (1/1 = intreg) */
    bool b_dan_pip_nosubs;      /* Dan (2026-12-11): PIP SDR (gles2 propriu) + "Subtitrari in PIP" debifata -> fara subtitrare */
};

/* Display callbacks */
static picture_pool_t *Pool (vout_display_t *, unsigned);
static void PictureRender (vout_display_t *, picture_t *, subpicture_t *);
static void PictureDisplay (vout_display_t *, picture_t *, subpicture_t *);
static int Control (vout_display_t *, int, va_list);

/* Dan (2026-12-26): Setari / Video -> "Calitate GLES". Cat fereastra PIP e deschisa ("dan-709-pip", pus de aplicatie) filmul se
 * deseneaza la i_dan_q_pip % din fereastra; pe ecran intreg la i_dan_q_full % din fereastra. Android mareste imaginea la loc.
 * 100% / 0 (implicit): marimea de pana acum. Intoarce true daca raportul s-a schimbat (viewportul trebuie pus din nou). */
static unsigned DanScale(const vout_display_sys_t *sys, unsigned v)
{
    return ((uint64_t) v * sys->i_dan_num + sys->i_dan_den / 2) / sys->i_dan_den;
}

static bool DanLightGeom(vout_display_t *vd, vout_display_sys_t *sys, const vout_display_cfg_t *cfg)
{
    if (sys->i_dan_q_pip >= 100 && sys->i_dan_q_full >= 100 && !sys->b_dan_tex)
        return false;
    const unsigned w = cfg->display.width, h = cfg->display.height;
    const unsigned i_short = w < h ? w : h;
    const bool b_pip = var_Type(vd->obj.libvlc, "dan-709-pip") != 0
        && var_GetInteger(vd->obj.libvlc, "dan-709-pip") == 1;
    unsigned num = 1, den = 1, mult = 10;
    if (b_pip)
    {
        /* pragul se compara pe numarul de pixeli: 3840x1600 e "peste 1080p", 1920x1088 nu (toleranta 2%) */
        const uint64_t i_film = (uint64_t) vd->source.i_visible_width * vd->source.i_visible_height;
        const uint64_t i_min = (uint64_t) sys->i_dan_q_min * sys->i_dan_q_min * 16 / 9 * 102 / 100;
        if (sys->i_dan_q_pip < 100 && i_short >= 64 && (sys->i_dan_q_min == 0 || i_film > i_min))
            num = sys->i_dan_q_pip, den = 100;
        else if (sys->i_dan_q_low < 100 && i_short >= 64 && i_film <= (uint64_t) 1920 * 1080 * 102 / 100)
            num = sys->i_dan_q_low, den = 100;
        /* Dan (2026-12-26): la 4K se lua un punct din ~8 pe latime (pixelat; 1080p, unul din ~4, e curat). Filmul de peste
         * ~4,5 ori mai lat decat fereastra: textura de 2,5 ori mai mare, apoi media punctelor. */
        if (sys->b_dan_tex && i_film > (uint64_t) w * h * 20)
            mult = 25;
#ifdef __ANDROID__
        /* Dan (2026-12-30): si filmele SDR de 1080p (de ~14 ori mai multe puncte decat fereastra): cu o singura citire pe punct
         * contururile subtiri ale desenelor animate (Captain Fall) se rupeau. HDR (Open GL PIP) si 720p: ca inainte. */
        else if (sys->b_dan_tex && i_film > (uint64_t) w * h * 10
              && vd->fmt.transfer != TRANSFER_FUNC_SMPTE_ST2084 && vd->fmt.transfer != TRANSFER_FUNC_HLG
              && !dan_hdr_kind_wide(dan_var_get_int(VLC_OBJECT(vd->obj.libvlc), DAN_HDR_KIND_VAR, DAN_HDR_SDR)))
            mult = 25;
#endif
    }
    else if (sys->i_dan_q_full < 100 && i_short >= 64)
        num = sys->i_dan_q_full, den = 100;
    else if (sys->b_dan_4k && i_short >= 64 && w <= 1920 && h <= 1088
          && (uint64_t) vd->source.i_visible_width * vd->source.i_visible_height > (uint64_t) 1920 * 1080 * 102 / 100)
        num = 2, den = 1;

    const bool b_changed = num != sys->i_dan_num || den != sys->i_dan_den || mult != sys->i_dan_mult
                        || (sys->b_dan_tex && b_pip != sys->b_dan_up);
    sys->i_dan_mult = mult;
    sys->i_dan_num = num;
    sys->i_dan_den = den;
#ifdef __ANDROID__
    const int64_t i_log = ((int64_t) DanScale(sys, w) << 32) | (DanScale(sys, h) << 1) | b_pip;
    if (i_log != sys->i_dan_log)
    {
        sys->i_dan_log = i_log;
        msg_Dbg(vd, "dan gles light: %s: film %ux%u, prag %u, ales %u%% (pana la 1080p: %u%%), fereastra %ux%u -> desen cerut %ux%u",
                            b_pip ? "PIP" : "ecran intreg", vd->source.i_visible_width, vd->source.i_visible_height, sys->i_dan_q_min, sys->i_dan_q_pip, sys->i_dan_q_low,
                            w, h, DanScale(sys, w), DanScale(sys, h));
    }
#endif
    sys->b_dan_up = b_pip;      /* PIP: marirea o face placa video (vout_helper.c), nu cipul de afisare */
    var_SetInteger(sys->gl, "dan-light-geom",
                   num != den && !b_pip ? ((int64_t) DanScale(sys, w) << 32) | DanScale(sys, h) : 0);
    vlc_gl_Resize(sys->gl, w, h);
    return b_changed;
}

static void DanViewport(vout_display_sys_t *sys, const vout_display_place_t *place)
{
    const bool b_small = sys->i_dan_num != sys->i_dan_den;
#ifdef __ANDROID__
    const bool b_up = (b_small || sys->b_dan_tex) && sys->b_dan_up;
    vout_display_opengl_DanUpscale(sys->vgl, b_up ? DanScale(sys, place->width) * sys->i_dan_mult / 10 : 0,
                                   b_up ? DanScale(sys, place->height) * sys->i_dan_mult / 10 : 0);
#else
    const bool b_up = false;
#endif
    if (b_small && !b_up)
        vout_display_opengl_Viewport(sys->vgl,
                                     (int64_t) place->x * sys->i_dan_num / sys->i_dan_den,
                                     (int64_t) place->y * sys->i_dan_num / sys->i_dan_den,
                                     DanScale(sys, place->width), DanScale(sys, place->height));
    else
        vout_display_opengl_Viewport(sys->vgl, place->x, place->y, place->width, place->height);
}

/**
 * Allocates a surface and an OpenGL context for video output.
 */
static int Open (vlc_object_t *obj)
{
    vout_display_t *vd = (vout_display_t *)obj;

#ifdef __ANDROID__
    /* Dan (2026-12-05): regula universala - tipul HDR al filmului scris si pentru filmele decodate SOFTWARE
     * (cadre ne-opace), din formatul lor, ca sa nu ramana cel al filmului anterior (il scria doar decodorul HW).
     * Doar se noteaza: cititorii existenti din motor sunt toti pe cadre HW, redarea nu se schimba. */
    if (vd->fmt.i_chroma != VLC_CODEC_ANDROID_OPAQUE)
    {
        const int i_kind = dan_hdr_classify(vd->source.transfer, vd->source.primaries);
        dan_var_set_int(VLC_OBJECT(vd->obj.libvlc), DAN_HDR_KIND_VAR, i_kind);
        msg_Dbg(vd, "dan HDR: film decodat software -> tip %d (transfer=%d primaries=%d)",
                i_kind, (int)vd->source.transfer, (int)vd->source.primaries);
        /* Dan (2026-12-20): + "dan-bs-transfer" (transferul HDR citit din flux) pe 0 - il scrie DOAR decodorul HW la
         * deschidere, deci la un film SW ramanea al filmului HDR anterior (dovedit .253: Redwoods HDR -> Fierce SW,
         * bsTransfer=6 -> PIP pe motorul HDR, negru ~2 s). Cititorii lui din motor sunt pe cadre HW; filmele HW il scriu
         * din nou la deschiderea decodorului. */
        dan_var_set_int(VLC_OBJECT(vd->obj.libvlc), "dan-bs-transfer", 0);
    }
#endif

#ifdef __ANDROID__
    /* Dan (2026-12-13, ZONA PROTEJATA - PIP OpenGL independent de setari): fereastra PIP View + gles2 FORTAT de lista
     * --vout pusa de setari (imagine HW, claritate HW, SDR, 709, compozitor). Fara setari nu exista lista: afisajul normal
     * se deschide primul si motorul PIP OpenGL (DanPipSepDecide, android/display.c) decide. Cu lista, gles2 era incercat
     * primul si refuzat de protectiile de mai jos, apoi afisajul normal FORTAT sarea decizia PIP -> drumul original -> HDR
     * in PIP (jurnal .253 13.12 21:30). Aici: ACEEASI decizie ca fara setari, iar blocurile setarilor (709, protectia
     * imaginii, tonemap) nu se aplica. Neatins: ecran intreg, PIP fara PIP View, gles2 atins fara lista (vd->obj.force). */
    bool b_dan_pip_free = false;
    /* Dan (2026-12-23): "Utilizare OpenGL ES2" = "Numai SDR" (--dan-gles-sdr-only): filmul SIGUR SDR pe gles2 (ecran
     * intreg si PIP), filmul HDR / nesigur pe afisajul original (ecran intreg) si pe motorul PIP OpenGL (fereastra 2). */
    const bool b_dan_sdr_only = var_InheritBool(vd, "dan-gles-sdr-only");
    bool b_dan_sdr_gles = false;
    if (vd->obj.force && vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE)
    {
        vlc_object_t *p_dan_lib = VLC_OBJECT(vd->obj.libvlc);
        const int i_dan_pv0 = dan_var_get_int(p_dan_lib, "dan-pip-view-win", 0);
        /* Doar fereastra motorului PIP OpenGL (2). Celelalte ferestre PIP View (1) raman exact ca inainte (acolo sta si
         * reparatia Shield "Compozitor video pe placa grafica"). */
        if (i_dan_pv0 == 2)
        {
            const bool b_hdr_known = vd->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084
                                  || vd->fmt.transfer == TRANSFER_FUNC_HLG;
            if (!b_hdr_known && dan_film_is_sdr(p_dan_lib))
            {
                /* Dan (2026-12-23): Setari imagine / claritate HW (--dan-hw-adjust) cu film SDR -> si in PIP pe gles2 cu
                 * motorul de imagine (doar HDR ramane protejat, regula Nr.66) - mai jos, blocul motorului de imagine. */
                if (!b_dan_sdr_only && !var_InheritBool(vd, "dan-hw-adjust"))
                {
                    msg_Dbg(vd, "dan pip view: film sigur SDR -> afisajul normal, ca fara setari");
                    return VLC_EGENERIC;
                }
                msg_Dbg(vd, "dan pip view: film sigur SDR in PIP OpenGL -> gles2 (Numai SDR / Setari imagine HW)");
                b_dan_sdr_gles = true;
            }
            else
            {
            msg_Warn(vd, "dan pip view: film HDR %s -> PIP OpenGL (gles2), setarile nu se aplica",
                     b_hdr_known ? "sigur" : "posibil");
            b_dan_pip_free = true;
            }
        }
    }
    /* Dan (2026-12-23): "Numai SDR" pe ecran intreg / celelalte ferestre - HDR sau nesigur -> afisajul original.
     * DAN_VOUT_DIRECT_VAR = drumul filmului (1 = sigur SDR pe gles2, 0 = HDR pe original), citit de video_output.c. */
    if (b_dan_sdr_only && !b_dan_pip_free && !b_dan_sdr_gles && vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE)
    {
        vlc_object_t *p_lib = VLC_OBJECT(vd->obj.libvlc);
        const int i_hdr_kind = (var_Type(p_lib, DAN_HDR_KIND_VAR) != 0)
                             ? var_GetInteger(p_lib, DAN_HDR_KIND_VAR) : -1;
        const bool b_hdr =
               (vd->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084)
            || (vd->fmt.transfer == TRANSFER_FUNC_HLG)
            || (vd->fmt.transfer == TRANSFER_FUNC_UNDEF && vd->fmt.primaries == COLOR_PRIMARIES_BT2020)
            || (i_hdr_kind >= 0 && dan_hdr_kind_wide(i_hdr_kind));
        const bool b_sure_sdr = !b_hdr && dan_film_is_sdr(p_lib);
        dan_var_set_int(p_lib, DAN_VOUT_DIRECT_VAR, b_sure_sdr ? 1 : 0);
        if (!b_sure_sdr)
        {
            msg_Dbg(vd, "dan numai SDR: film HDR %s -> afisajul original", b_hdr ? "sigur" : "posibil");
            return VLC_EGENERIC;
        }
        msg_Dbg(vd, "dan numai SDR: film sigur SDR -> gles2");
        b_dan_sdr_gles = true;
    }

    /* Dan (2026-12-06): optiunea HDR "709" - filmul HDR (sau nesigur: AV1/VP9 fara culori declarate) desenat de gles2 cu
     * formula PIP SDR, pe ecran intreg si in PIP (stratul se muta, afisajul ramane -> fara intrerupere). Filmul sigur SDR
     * -> afisajul normal (ca pe HDR), cu exceptia compozitorului pe placa grafica (ramane pe gles2 simplu). Decodare
     * software: neatinsa (afisajul normal), daca setarile de imagine HW nu cer gles2. */
    const bool b_dan_709 = !b_dan_pip_free && var_InheritBool(vd, "dan-709");
    bool b_dan_709_hdr = false;
    if (b_dan_709)
    {
        vlc_object_t *p_lib = VLC_OBJECT(vd->obj.libvlc);
        if (vd->fmt.i_chroma != VLC_CODEC_ANDROID_OPAQUE)
        {
            dan_var_set_int(p_lib, "dan-709-hdr", 0);
            dan_var_set_int(p_lib, DAN_VOUT_DIRECT_VAR, 1);
            if (!var_InheritBool(vd, "dan-hw-adjust") && !var_InheritBool(vd, "dan-709-sdr-gles"))
                return VLC_EGENERIC;
        }
        else
        {
            const int i_hdr_kind = (var_Type(p_lib, DAN_HDR_KIND_VAR) != 0)
                                 ? var_GetInteger(p_lib, DAN_HDR_KIND_VAR) : -1;
            const bool b_hdr =
                   (vd->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084)
                || (vd->fmt.transfer == TRANSFER_FUNC_HLG)
                || (vd->fmt.transfer == TRANSFER_FUNC_UNDEF && vd->fmt.primaries == COLOR_PRIMARIES_BT2020)
                || (i_hdr_kind >= 0 && dan_hdr_kind_wide(i_hdr_kind));
            const bool b_sure_sdr = !b_hdr && dan_film_is_sdr(p_lib);
            b_dan_709_hdr = !b_sure_sdr;
            dan_var_set_int(p_lib, "dan-709-hdr", b_dan_709_hdr ? 1 : 0);
            /* afisajul ramas de la filmul anterior se refoloseste doar pe acelasi drum (video_output.c) */
            dan_var_set_int(p_lib, DAN_VOUT_DIRECT_VAR, b_dan_709_hdr ? 0 : 1);
            if (!b_dan_709_hdr && !var_InheritBool(vd, "dan-hw-adjust") && !var_InheritBool(vd, "dan-709-sdr-gles"))
            {
                msg_Dbg(vd, "dan 709: film sigur SDR -> afisaj normal");
                return VLC_EGENERIC;
            }
            if (b_dan_709_hdr)
                msg_Warn(vd, "dan 709: film HDR %s -> gles2 cu formula PIP SDR", b_hdr ? "sigur" : "posibil");
        }
    }
#endif

    /* Dan Player Universal - Protectie HDR (Layer 1). Cand motorul de imagine HW e pornit
     * (--dan-hw-adjust) forteaza --vout=gles2,android_display,none. Dar gles2 = suprafata EGL
     * 8-bit sRGB neetichetata -> continutul HDR NECONVERTIT ar ajunge spalacit. Aici refuzam
     * gles2 pentru cadre HW opaque HDR cand NU se face conversie -> lista de vout avanseaza la
     * android_display / android-opaque -> bufferul MediaCodec merge direct la compozitor cu
     * dataspace-ul HDR intact -> HDR ajunge curat la TV (setarile de imagine pur si simplu nu
     * se aplica). Nu afecteaza: modul SDR (converteste), continut SDR, decodare software,
     * calea gles2 folosita din alt motiv (fara --dan-hw-adjust). tc->fmt/vd->fmt.transfer sunt
     * corectate la sursa de packetizer-ele hevc.c/av1.c. */
    if (vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE
     && var_InheritBool(vd, "dan-hw-adjust")
#ifdef __ANDROID__
     && !b_dan_709_hdr   /* Dan (2026-12-06): "709" cu film HDR - decizia e deja luata mai sus */
     && !b_dan_pip_free  /* Dan (2026-12-13): fereastra PIP OpenGL - decizia luata sus, ca fara setari */
#endif
       )
    {
        /* Dan Player Universal - Grup 1: b_hdr din subsistemul de stare HDR
         * (dan_hdr.h). La primul Open() valoarea e baseline-ul din container (setat de
         * mediacodec.c inainte de UpdateVout). Pastram si testul direct pe vd->fmt ca
         * plasa de siguranta pentru caile non-MediaCodec. SDR_WIDE_GAMUT (BT.2020 +
         * transfer SDR) intra si el aici - nu supravietuieste unei suprafete EGL 8-bit. */
        vlc_object_t *p_lib = VLC_OBJECT(vd->obj.libvlc);
        const int i_hdr_kind = (var_Type(p_lib, DAN_HDR_KIND_VAR) != 0)
                             ? var_GetInteger(p_lib, DAN_HDR_KIND_VAR) : -1;
        const bool b_hdr =
               (vd->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084)
            || (vd->fmt.transfer == TRANSFER_FUNC_HLG)
            || (vd->fmt.transfer == TRANSFER_FUNC_UNDEF
                && vd->fmt.primaries == COLOR_PRIMARIES_BT2020)
            || (i_hdr_kind >= 0 && dan_hdr_kind_wide(i_hdr_kind));
        /* Dan (2026-12-06): PIP View activ (fereastra PIP a unui mod PIP View, var "dan-pip-view-win" pusa de aplicatie):
         * setarile de imagine NU ating PIP-ul (protectia HDR extinsa la PIP View). gles2 fortat de ele e refuzat ->
         * android_display. Exceptie: motorul PIP SDR (2) cu film HDR foloseste gles2-ul LUI - fara modulul de imagine
         * dan_adjust (vezi converter_android_adjust.c), cu culorile proprii PIP SDR. PIP View oprit (0) = neatins. */
        const int i_dan_pv = dan_var_get_int(p_lib, "dan-pip-view-win", 0);
        /* Dan (2026-12-23): regula Nr.66 DOAR pentru filmele HDR - filmul SDR primeste Setari imagine / claritatea si in
         * PIP (gles2 + dan_adjust). Altfel filmul pornit in PIP ramanea fara motor si pe ecranul intreg (stratul
         * Suprafata se muta, afisajul ramane; dovedit jurnal .253 23.12 19:28). */
        if (i_dan_pv != 0 && b_hdr && i_dan_pv != 2)
        {
            msg_Dbg (vd, "dan pip view: film HDR - setarile de imagine nu ating PIP-ul -> fara gles2 fortat");
            return VLC_EGENERIC;
        }
        const float f_force = var_InheritFloat(vd, "dan-tonemap-force");
        const float f_perm  = var_InheritFloat(vd, "dan-tonemap");
        const bool b_converting = (f_force >= 0.5f)
                               || (f_force <= -0.5f && f_perm >= 0.5f);
        if (b_hdr && !b_converting && i_dan_pv == 0)
        {
            msg_Warn (vd, "dan HDR protect: refuz gles2 pt HDR neconvertit -> android-opaque");
            return VLC_EGENERIC;
        }

        /* Dan (2026-12-27): film peste 1080p, iar gles2 e cerut DOAR de functiile de imagine (--dan-hw-max1080, pusa de
         * aplicatie numai cand nicio alta setare nu cere gles2) -> afisajul original, ca fara ele (ecran intreg si PIP).
         * Cu conversia HDR->SDR pornita: doar filmul sigur SDR; HDR sau nesigur ramane pe gles2, pentru conversie. */
        if (dan_over_1080p(VLC_OBJECT(vd), &vd->source) && var_InheritBool(vd, "dan-hw-max1080"))
        {
            const bool b_orig = !b_converting
                || (!b_hdr && dan_film_is_sdr(p_lib));
            dan_var_set_int(p_lib, DAN_VOUT_DIRECT_VAR, b_orig ? 1 : 0);
            if (b_orig)
            {
                msg_Dbg (vd, "dan imagine max 1080p: film %ux%u -> afisajul original",
                         vd->source.i_visible_width, vd->source.i_visible_height);
                return VLC_EGENERIC;
            }
        }

        /* Dan (2026-11-22, 1B): pe SDR/SDRD/SDRD2 cu "Setari imagine HW" oprit, gles2 e cerut
         * DOAR pentru conversie. Un film SIGUR SDR n-are ce converti -> calea originala
         * (android_display), ca pe setarea HDR. HDR sau nesigur -> gles2, exact ca inainte. */
        if (i_dan_pv == 0 && var_InheritBool(vd, "dan-tonemap-only"))
        {
            const bool b_direct = !b_hdr
                && dan_film_is_sdr(p_lib);
            dan_var_set_int(p_lib, DAN_VOUT_DIRECT_VAR, b_direct ? 1 : 0);
            if (b_direct)
            {
                msg_Dbg (vd, "dan SDR direct: film sigur SDR -> android-opaque, fara conversie");
                return VLC_EGENERIC;
            }
        }
    }

    vout_display_sys_t *sys = malloc (sizeof (*sys));
    if (unlikely(sys == NULL))
        return VLC_ENOMEM;

    sys->gl = NULL;
    sys->pool = NULL;
    sys->b_dandiag = var_InheritBool(vd, "dan-diag-clip");   /* DANDIAG_CLIP (comutator) */
    sys->i_dandiag_n = 0;      /* DANDIAG_CLIP */
    sys->i_dandiag_last = 0;   /* DANDIAG_CLIP */
#ifdef __ANDROID__
    sys->b_dan_709 = b_dan_709_hdr;
#else
    sys->b_dan_709 = false;
#endif
    sys->i_dan_709_tid = 0;
    sys->i_dan_709_nice0 = 0;
    sys->i_dan_709_pip = -1;
    /* Dan (2026-12-11): fereastra PIP pe motorul PIP SDR (dan-pip-view-win = 2: gles2-ul lui, doar filme HDR) si
     * "Subtitrari in PIP" debifata (dan-pip-no-subs, pusa de aplicatie) -> subtitrarea NU se picteaza in imagine.
     * Pista ramane aleasa in player (ecranul intreg o arata imediat). Orice alt caz = neatins. */
    sys->b_dan_pip_nosubs = false;
#ifdef __ANDROID__
    {
        vlc_object_t *p_dan_lib = VLC_OBJECT(vd->obj.libvlc);
        sys->b_dan_pip_nosubs = dan_var_get_int(p_dan_lib, "dan-pip-view-win", 0) == 2
                             && dan_var_get_int(p_dan_lib, "dan-pip-no-subs", 0) == 1;
        if (sys->b_dan_pip_nosubs)
            msg_Dbg(vd, "dan pip sdr: Subtitrari in PIP debifata -> fara subtitrare in PIP");
    }
#endif

    vout_window_t *surface = vout_display_NewWindow (vd, VOUT_WINDOW_TYPE_INVALID);
    if (surface == NULL)
    {
        msg_Err (vd, "parent window not available");
        goto error;
    }

    const char *gl_name = "$" MODULE_VARNAME;

    /* VDPAU GL interop works only with GLX. Override the "gl" option to force
     * it. */
#ifndef USE_OPENGL_ES2
    if (surface->type == VOUT_WINDOW_TYPE_XID)
    {
        switch (vd->fmt.i_chroma)
        {
            case VLC_CODEC_VDPAU_VIDEO_444:
            case VLC_CODEC_VDPAU_VIDEO_422:
            case VLC_CODEC_VDPAU_VIDEO_420:
            {
                /* Force the option only if it was not previously set */
                char *str = var_InheritString(surface, MODULE_VARNAME);
                if (str == NULL || str[0] == 0 || strcmp(str, "any") == 0)
                    gl_name = "glx";
                free(str);
                break;
            }
            default:
                break;
        }
    }
#endif

    sys->gl = vlc_gl_Create (surface, API, gl_name);
    if (sys->gl == NULL)
        goto error;
    /* Dan (2026-12-06): contorul cadrelor afisate (PIP: negrul din rama se ascunde la primul cadru) */
    if (var_Type(vd->obj.libvlc, "dan-vout-frame") == 0)
        var_Create(vd->obj.libvlc, "dan-vout-frame", VLC_VAR_INTEGER);
    if (var_Type(vd->obj.libvlc, "dan-vout-gen") == 0)
        var_Create(vd->obj.libvlc, "dan-vout-gen", VLC_VAR_INTEGER);
    sys->i_dan_gen = var_IncInteger(vd->obj.libvlc, "dan-vout-gen");   /* Dan (2026-12-06): afisaj nou -> numar nou */

    sys->i_dan_q_pip = 100;
    sys->i_dan_q_low = 100;
    sys->i_dan_q_full = 100;
    sys->b_dan_4k = false;
    sys->i_dan_q_min = 0;
    sys->b_dan_up = false;
    sys->b_dan_tex = false;
    sys->i_dan_mult = 10;
    sys->i_dan_log = 0;
    sys->i_dan_num = sys->i_dan_den = 1;
#ifdef __ANDROID__
    /* Dan (2026-12-30): "Incarcare usoara GLES" doar la filmele HW. Filmul SW se bloca in PIP la inceput cu ea pornita (Nokia):
     * la el ca si cum bifa ar fi oprita (procentele raman 100, contextul nu ramane conectat). */
    const bool b_dan_hw = vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE;
    const int64_t i_q_pip = b_dan_hw ? var_InheritInteger(vd, "dan-gles-pip") : 100;
    const int64_t i_q_full = b_dan_hw ? var_InheritInteger(vd, "dan-gles-full-pct") : 100;
    if (i_q_pip >= 10 && i_q_pip < 100)
        sys->i_dan_q_pip = i_q_pip;
    const int64_t i_q_low = b_dan_hw ? var_InheritInteger(vd, "dan-gles-pip-low") : 100;
    if (i_q_low >= 10 && i_q_low < 100)
        sys->i_dan_q_low = i_q_low;
    const int64_t i_q_min = var_InheritInteger(vd, "dan-gles-pip-min");
    if (i_q_min > 0 && i_q_min <= 4320)
        sys->i_dan_q_min = i_q_min;
    if (i_q_full >= 50 && i_q_full < 100)
        sys->i_dan_q_full = i_q_full;
    /* Dan (2026-12-27): bit 1 = filme HW, bit 2 = filme SW. Filmul HDR pe HW (convertit in SDR) ramane la 1080p, ca in textul optiunii. */
    const int64_t i_4k = var_InheritInteger(vd, "dan-gles-4k");
    if (vd->fmt.i_chroma != VLC_CODEC_ANDROID_OPAQUE)
        sys->b_dan_4k = (i_4k & 2) != 0
                     && !dan_over_frame(vd->source.i_visible_width, vd->source.i_visible_height, var_InheritInteger(vd, "dan-sw-max-p"));   /* glisorul SW */
    else
        sys->b_dan_4k = (i_4k & 1) != 0
                     && !dan_over_1080p(VLC_OBJECT(vd), &vd->source)   /* glisorul HW */
                     && vd->fmt.transfer != TRANSFER_FUNC_SMPTE_ST2084 && vd->fmt.transfer != TRANSFER_FUNC_HLG
                     && !dan_hdr_kind_wide(dan_var_get_int(VLC_OBJECT(vd->obj.libvlc), DAN_HDR_KIND_VAR, DAN_HDR_SDR));
    sys->b_dan_tex = true;
    if (sys->i_dan_q_pip < 100 || sys->i_dan_q_full < 100 || sys->b_dan_tex)
        var_Create(sys->gl, "dan-light-geom", VLC_VAR_INTEGER);
    DanLightGeom(vd, sys, vd->cfg);
    /* fara munca in plus la fiecare cadru + contextul tinut conectat: cu bifa "Incarcare usoara GLES" (si la 100%) sau cand limita Full Screen chiar
     * micsoreaza imaginea (nu pe un ecran de 1080p) */
    if (!b_dan_hw || var_InheritBool(vd, "dan-gles-light") || sys->i_dan_q_pip < 100 || sys->i_dan_num != sys->i_dan_den)
    {
        var_Create(sys->gl, "dan-gles-light", VLC_VAR_BOOL);
        var_SetBool(sys->gl, "dan-gles-light", b_dan_hw);   /* SW: "nu" scris aici acopera optiunea si pentru vout_helper.c / egl.c */
    }
#endif

    vlc_gl_Resize (sys->gl, vd->cfg->display.width, vd->cfg->display.height);

    /* Initialize video display */
    const vlc_fourcc_t *spu_chromas;

    if (vlc_gl_MakeCurrent (sys->gl))
        goto error;

    sys->vgl = vout_display_opengl_New (&vd->fmt, &spu_chromas, sys->gl,
                                        &vd->cfg->viewpoint);
#ifdef __ANDROID__
    msg_Dbg(vd, "dan gles light: " "film %ux%u deschis pe GLES, %s, usoara %d, ales %u%%",
                        vd->source.i_visible_width, vd->source.i_visible_height, sys->b_dan_up ? "PIP" : "ecran intreg",
                        var_InheritBool(sys->gl, "dan-gles-light"), sys->i_dan_q_pip);
    /* Dan (2026-12-26): la deschidere nimeni nu pune viewportul (cel implicit = toata fereastra); marirea pe placa video are
     * nevoie de locul filmului de la primul cadru, altfel filmul ramanea desenat la 100% */
    if (sys->vgl != NULL && ((sys->b_dan_up && (sys->b_dan_tex || sys->i_dan_num != sys->i_dan_den)) || sys->i_dan_num > sys->i_dan_den))
    {
        /* toata fereastra = viewportul implicit de pana acum (forma imaginii neatinsa) */
        const vout_display_place_t place = { .x = 0, .y = 0, .width = vd->cfg->display.width, .height = vd->cfg->display.height };
        DanViewport(sys, &place);
    }
#endif
    vlc_gl_ReleaseCurrent (sys->gl);

    if (sys->vgl == NULL)
        goto error;

    vd->sys = sys;
    vd->info.has_pictures_invalid = false;
    vd->info.subpicture_chromas = spu_chromas;
    vd->pool = Pool;
    vd->prepare = PictureRender;
    vd->display = PictureDisplay;
    vd->control = Control;
#ifdef __ANDROID__
    /* Dan (2026-12-27): in PIP textul subtitrarii se scrie direct la marimea ferestrei (video_output.c) */
    var_Create(vd, "dan-subs-gles", VLC_VAR_BOOL);
    /* Dan (2026-12-16, varianta E): drumul afisajului DESCHIS acum pentru cadre HW = gles2 (0); oglinda afisajului real,
     * citita de video_output.c la refolosirea afisajului in fereastra PIP OpenGL. */
    if (vd->fmt.i_chroma == VLC_CODEC_ANDROID_OPAQUE)
        dan_var_set_int(VLC_OBJECT(vd->obj.libvlc), DAN_PIP_SEP_DIRECT_VAR, b_dan_sdr_gles ? 1 : 0);   /* "Numai SDR": SDR = drumul SDR */
#endif
    return VLC_SUCCESS;

error:
    if (sys->gl != NULL)
        vlc_gl_Release (sys->gl);
    if (surface != NULL)
        vout_display_DeleteWindow (vd, surface);
    free (sys);
    return VLC_EGENERIC;
}

/**
 * Destroys the OpenGL context.
 */
static void Close (vlc_object_t *obj)
{
    vout_display_t *vd = (vout_display_t *)obj;
    vout_display_sys_t *sys = vd->sys;
    vlc_gl_t *gl = sys->gl;
    vout_window_t *surface = gl->surface;

    vlc_gl_MakeCurrent (gl);
    vout_display_opengl_Delete (sys->vgl);
    vlc_gl_ReleaseCurrent (gl);

    vlc_gl_Release (gl);
    vout_display_DeleteWindow (vd, surface);
#ifdef __ANDROID__
    /* Dan (2026-12-06): "709" - firul video revine la prioritatea initiala (firul ramane pentru filmul urmator) */
    if (sys->b_dan_709 && sys->i_dan_709_pip == 1 && sys->i_dan_709_tid != 0)
        setpriority(PRIO_PROCESS, (id_t) sys->i_dan_709_tid, sys->i_dan_709_nice0);
#endif
    free (sys);
}

/**
 * Returns picture buffers
 */
static picture_pool_t *Pool (vout_display_t *vd, unsigned count)
{
    vout_display_sys_t *sys = vd->sys;

    if (!sys->pool && vlc_gl_MakeCurrent (sys->gl) == VLC_SUCCESS)
    {
        sys->pool = vout_display_opengl_GetPool (sys->vgl, count);
        vlc_gl_ReleaseCurrent (sys->gl);
    }
    return sys->pool;
}

static void PictureRender (vout_display_t *vd, picture_t *pic, subpicture_t *subpicture)
{
    vout_display_sys_t *sys = vd->sys;

    /* Dan (2026-12-12): "Subtitrari in PIP" debifata -> fara subtitrare in PIP pe ORICE drum prin gles2 (ex. film SW: gles2
     * picteaza textul in imagine, stratul de subtitrare ramane gol). Citit la fiecare cadru: "dan-709-pip" = PIP deschis
     * (pus de aplicatie la deschiderea / inchiderea ferestrei), "dan-pip-no-subs" = bifa. Ecran intreg = neatins. */
    bool b_dan_nosubs = sys->b_dan_pip_nosubs;
#ifdef __ANDROID__
    if (!b_dan_nosubs && subpicture != NULL)
    {
        vlc_object_t *p_dan_lib = VLC_OBJECT(vd->obj.libvlc);
        b_dan_nosubs = dan_var_get_int(p_dan_lib, "dan-709-pip", 0) == 1
                    && dan_var_get_int(p_dan_lib, "dan-pip-no-subs", 0) == 1;
    }
#endif

    if (vlc_gl_MakeCurrent (sys->gl) == VLC_SUCCESS)
    {
        vout_display_opengl_Prepare (sys->vgl, pic, b_dan_nosubs ? NULL : subpicture);
        vlc_gl_ReleaseCurrent (sys->gl);
    }
}

static void PictureDisplay (vout_display_t *vd, picture_t *pic, subpicture_t *subpicture)
{
    vout_display_sys_t *sys = vd->sys;

#ifdef __ANDROID__
    /* Dan (2026-12-06): "709" - firul care deseneaza filmul: prioritate normala pe ecran intreg, +19 cat filmul e in PIP
     * (interfata cursiva la derulare). Starea PIP o pune aplicatia (var "dan-709-pip"); schimbata din mers, fara refacere. */
    if (sys->b_dan_709)
    {
        const int i_pip = dan_var_get_int(VLC_OBJECT(vd->obj.libvlc), "dan-709-pip", 0) ? 1 : 0;
        if (i_pip != sys->i_dan_709_pip)
        {
            const pid_t tid = (pid_t) syscall(__NR_gettid);
            if (sys->i_dan_709_pip < 0 || sys->i_dan_709_tid != (int) tid)
            {
                errno = 0;
                const int cur = getpriority(PRIO_PROCESS, tid);
                sys->i_dan_709_nice0 = errno == 0 ? cur : 0;
                sys->i_dan_709_tid = (int) tid;
            }
            const int want = sys->i_dan_709_nice0 + (i_pip ? 19 : 0);
            if (setpriority(PRIO_PROCESS, tid, want) == 0)
                msg_Dbg(vd, "dan 709: fir video prioritate %d (%s)", want, i_pip ? "PIP" : "ecran intreg");
            sys->i_dan_709_pip = i_pip;
        }
    }
#endif

    /* DANDIAG_CLIP (comutator DanDiag.CLIP): primele cadre afisate pe gles2 (PIP) si pauzele > 300 ms */
    if (sys->b_dandiag)
    {
        vlc_tick_t dan_now = mdate();
        if (sys->i_dandiag_n < 3
         || (sys->i_dandiag_n < 300 && sys->i_dandiag_last && dan_now - sys->i_dandiag_last > INT64_C(300000)))
            msg_Info(vd, "DANDIAG_CLIP afisaj gles2: cadrul #%u, fata de ora lui %+"PRId64" ms, pauza de la precedentul %"PRId64" ms",
                     sys->i_dandiag_n, (pic->date - dan_now) / 1000,
                     sys->i_dandiag_last ? (dan_now - sys->i_dandiag_last) / 1000 : 0);
        sys->i_dandiag_n++;
        sys->i_dandiag_last = dan_now;
    }

    if (vlc_gl_MakeCurrent (sys->gl) == VLC_SUCCESS)
    {
        vout_display_opengl_Display (sys->vgl, &vd->source);
        vlc_gl_ReleaseCurrent (sys->gl);
        /* Dan (2026-12-06): cadru afisat -> contor citit de aplicatie (PIP: negrul din rama se ascunde la primul cadru) */
        if (sys->i_dan_gen == var_GetInteger(vd->obj.libvlc, "dan-vout-gen"))   /* doar cel mai nou afisaj numara */
            var_IncInteger(vd->obj.libvlc, "dan-vout-frame");
    }

    /* Dan (2026-12-26): "Calitate GLES" - filmul a intrat in PIP / a iesit din el: cadrul urmator la noua marime */
    if (DanLightGeom(vd, sys, vd->cfg))
    {
        vout_display_cfg_t c = *vd->cfg;
        vout_display_place_t place;
        if (c.align.vertical == VOUT_DISPLAY_ALIGN_TOP)
            c.align.vertical = VOUT_DISPLAY_ALIGN_BOTTOM;
        else if (c.align.vertical == VOUT_DISPLAY_ALIGN_BOTTOM)
            c.align.vertical = VOUT_DISPLAY_ALIGN_TOP;
        vout_display_PlacePicture (&place, &vd->source, &c, false);
        if (vlc_gl_MakeCurrent (sys->gl) == VLC_SUCCESS)
        {
            DanViewport(sys, &place);
            vlc_gl_ReleaseCurrent (sys->gl);
        }
    }

    picture_Release (pic);
    if (subpicture != NULL)
        subpicture_Delete(subpicture);
}

static int Control (vout_display_t *vd, int query, va_list ap)
{
    vout_display_sys_t *sys = vd->sys;

    switch (query)
    {
#ifndef NDEBUG
      case VOUT_DISPLAY_RESET_PICTURES: // not needed
        vlc_assert_unreachable();
#endif

      case VOUT_DISPLAY_CHANGE_DISPLAY_SIZE:
      case VOUT_DISPLAY_CHANGE_DISPLAY_FILLED:
      case VOUT_DISPLAY_CHANGE_ZOOM:
      {
        vout_display_cfg_t c = *va_arg (ap, const vout_display_cfg_t *);
        const video_format_t *src = &vd->source;
        vout_display_place_t place;

        /* Reverse vertical alignment as the GL tex are Y inverted */
        if (c.align.vertical == VOUT_DISPLAY_ALIGN_TOP)
            c.align.vertical = VOUT_DISPLAY_ALIGN_BOTTOM;
        else if (c.align.vertical == VOUT_DISPLAY_ALIGN_BOTTOM)
            c.align.vertical = VOUT_DISPLAY_ALIGN_TOP;

        vout_display_PlacePicture (&place, src, &c, false);
        DanLightGeom(vd, sys, &c);   /* Dan (2026-12-26) */
        vlc_gl_Resize (sys->gl, place.width, place.height);
        if (vlc_gl_MakeCurrent (sys->gl) != VLC_SUCCESS)
            return VLC_EGENERIC;
        vout_display_opengl_SetWindowAspectRatio(sys->vgl, (float)place.width / place.height);
        DanViewport(sys, &place);
        vlc_gl_ReleaseCurrent (sys->gl);
        return VLC_SUCCESS;
      }

      case VOUT_DISPLAY_CHANGE_SOURCE_ASPECT:
      case VOUT_DISPLAY_CHANGE_SOURCE_CROP:
      {
        const vout_display_cfg_t *cfg = vd->cfg;
        vout_display_place_t place;

        vout_display_PlacePicture (&place, &vd->source, cfg, false);
        if (vlc_gl_MakeCurrent (sys->gl) != VLC_SUCCESS)
            return VLC_EGENERIC;
        vout_display_opengl_SetWindowAspectRatio(sys->vgl, (float)place.width / place.height);
        DanViewport(sys, &place);
        vlc_gl_ReleaseCurrent (sys->gl);
        return VLC_SUCCESS;
      }
      case VOUT_DISPLAY_CHANGE_VIEWPOINT:
        return vout_display_opengl_SetViewpoint (sys->vgl,
            &va_arg (ap, const vout_display_cfg_t* )->viewpoint);
      default:
        msg_Err (vd, "Unknown request %d", query);
    }
    return VLC_EGENERIC;
}
