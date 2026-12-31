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
 * converter_android_adjust.c: OpenGL Android opaque converter (image adjust)
 *****************************************************************************
 * Copyright (C) 2016 VLC authors and VideoLAN
 * Copyright (C) 2026 Dan Player Universal
 *
 * "Dan Player Universal": modul SEPARAT de tip glconv pentru calea HW opaca
 * (VLC_CODEC_ANDROID_OPAQUE), destinat procesarii imaginii pe GPU in etapa de
 * afisare gles2. Structura = clona converter_android.c (acelasi handshake
 * SurfaceTexture / pool / uSTMatrix), prioritate 2 (bate converter_android,
 * prioritate 1) si nume propriu "dan_adjust". In plus, in shader:
 *   - sharpen (unsharp mask 5-tap), independent de restul;
 *   - HDR->SDR tone-map (PQ / HLG -> BT.709), gated pe --dan-tonemap;
 *   - 5 reglaje de culoare (brightness/contrast/saturation/gamma/hue).
 * Toate cu valori implicite perfect neutre (passthrough).
 *
 * Motorul HW/SW, decoderul si converter_android.c raman NEATINSE: cand nici
 * "Setari imagine HW" nici "PLUS -> HDR -> SDR" nu sunt active, aplicatia nu
 * forteaza --vout=gles2, deci vout-ul ramane android-opaque si acest modul nici
 * nu se incarca.
 *
 * Tone-map: --dan-tonemap (din meniul PLUS -> HDR -> SDR) = doar PERMISIUNE. Modulul
 * detecteaza singur HDR vs SDR din `tc->fmt.transfer` (corectat la SURSA de packetizer-ele
 * hevc.c/av1.c: containerele MKV/MP4 pot pune un tag `Colour` GRESIT (BT.709) pe continut
 * HDR; packetizer-ele iau valoarea corecta din SPS/OBU inainte de crearea vout-ului).
 * Conversia se face DOAR daca sursa e HDR -> filmele SDR nu sunt niciodata tone-mapped.
 * Sampler-ul OES intoarce valori codate PQ/HLG in [0,1]: EOTF -> BT.2020->709 -> Hable -> 709.
 *
 * Protectie HDR (uHdrProtect): cand sursa e HDR si NU convertim (ex. "Setari imagine HW"
 * pornit fara modul SDR), sharpen + grading sunt OFF ca sa nu alteram HDR-ul. Layer 1
 * (opengl/display.c) impiedica in plus gles2 sa preia continutul HDR neconvertit -> ramane
 * pe android-opaque -> HDR ajunge curat la TV. Sharpen functional pe HDR = feature viitoare
 * (scoate "&& uHdrProtect < 0.5" din shader).
 *
 * STARE TEST: PQ verificat pe device (HEVC HDR10 + AV1 HDR). HLG NETESTAT inca.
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

#ifndef __ANDROID__
# error this file must be built from android
#endif

#include <math.h>

#include "converter.h"
#include "dan_hdr.h"
#include "../android/display.h"
#include "../android/utils.h"

struct priv
{
    bool b_over_1080p;   /* Dan (2026-12-27): film peste 1080p - functiile de imagine nu se aplica */
    bool b_dan_sdr_big;  /* Dan (2026-12-29): film dovedit SDR peste 1080p, numarat in "dan-gles-sdr-big" */
    bool b_dan_light;    /* Dan (2026-12-29): bifa "Incarcare usoara GLES" */
    AWindowHandler *awh;
    const float *transform_mtx;
    bool stex_attached;
    /* Obiectul pt var_Inherit* in pf_prepare_shader (citit per cadru; live la Pas 5). */
    vlc_object_t *obj;

    /* Modul de tone-map dedus la Open() din tc->fmt.transfer (corectat la sursa de
     * packetizer-ele hevc.c/av1.c): 0=nu-e-HDR, 1=PQ, 2=HLG. "dan-tonemap" (din meniu)
     * = doar PERMISIUNE - conversia se face DOAR daca tonemap_mode > 0. */
    int tonemap_mode;

    /* Dimensiunea texturii (video) - pt pasul de texel la sharpen. */
    GLsizei tex_w, tex_h;

    struct {
        GLint uSTMatrix;
        GLint uBrightness;
        GLint uContrast;
        GLint uSaturation;
        GLint uGamma;
        GLint uHueMatrix;
        GLint uSharpenSigma;
        GLint uLsSigma;       /* Dan: amount LumaSharpen (mode 1) - uniform separat de uSharpenSigma */
        GLint uSharpenMode;   /* 0 = Sigma (5-tap Laplacian), 1 = Unsharp uniform (lumina liniara) */
        GLint uGradingActive; /* 1 = vreun reglaj de imagine != neutru -> ruleaza blocul grading */
        GLint uTexelStep;
        GLint uProbe;   /* SONDĂ - 0 = randare normală; 1..5 = moduri de diagnostic */
        /* HDR->SDR tone-map. uTonemapMode: 0=off, 1=PQ, 2=HLG. */
        GLint uTonemapMode;
        GLint uPeak;          /* vârf, în unități de 100 niți (10.0 = 1000 niți) */
        GLint uInvHablePeak;  /* 1.0 / hable(uPeak), calculat pe CPU */
        GLint uOutGamma;      /* exponent OETF ieșire (2.2 implicit) */
        GLint uGamutSoft;     /* 0..1 cantitate de BT.2020->709 în lumină liniară */
        GLint uHdrProtect;    /* 1 = sursă HDR, nu convertim -> nu atinge sharpen/grading */
        GLint uSdrdBoost;     /* SDRD: multiplicator final pe culoare, doar cand tonemap>0.5 */
        /* SDRD knee - comprimare progresiva a highlight-urilor DUPA uSdrdBoost, analiza
         * 2026-09-13 (Tema/PLANURI). uSdrdKneeOn=0 -> inert, rezultat identic cu v4 (fara knee). */
        GLint uSdrdKneeOn;
        GLint uSdrdKnee;
        GLint uSdrdKneeInvD;
        GLint uSdrdKneeA;
        GLint uSdrdKneeB;
        /* SDRD2: copie completa, independenta si separat activabila a mecanismului SDRD de mai
         * sus (aceeasi formula), cu propriile variabile de instanta (dan-sdrd2-*), pentru teste
         * fara a atinge SDRD. Doar unul dintre SDRD/SDRD2 e activ la un moment dat (selectia din
         * meniul HDR / Setari), 2026-09-13. */
        GLint uSdrd2Boost;
        GLint uSdrd2KneeOn;
        GLint uSdrd2Knee;
        GLint uSdrd2KneeInvD;
        GLint uSdrd2KneeA;
        GLint uSdrd2KneeB;
    } uloc;

    /* Dan grupa 1 - cache pt prepare_shader: uniformele GL persista intre cadre, deci le
     * impingem DOAR cand se schimba (in regim stabil: doar uSTMatrix/cadru). Scapa de
     * ~15 glUniform + cosf/sinf + matrice hue pe fiecare cadru pe thread-ul vout. */
    struct {
        float brightness, contrast, saturation, gamma, hueDeg;
        float sharpen, lsSharpen, sharpenMode, probe;
        float tonemap, peak, invHablePeak, outGamma, gamutSoft, hdrProtect, gradingActive, sdrdBoost;
        float kneeOn, kneeKs, kneeInvD, kneeA, kneeB;
        float sdrd2Boost, knee2On, knee2Ks, knee2InvD, knee2A, knee2B;
        float stepx, stepy;
    } cache;
    bool cache_valid;
};

/* Uncharted2 / Hable filmic tone curve (A=.15 B=.50 C=.10 D=.20 E=.02 F=.30). */
static float
dan_hable(float x)
{
    return ((x * (0.15f * x + 0.05f) + 0.004f)
          / (x * (0.15f * x + 0.50f) + 0.06f)) - 0.0666667f;
}

static int
pool_lock_pic(picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;

    p_picsys->b_locked = true;
    return 0;
}

static void
pool_unlock_pic(picture_t *p_pic)
{
    picture_sys_t *p_picsys = p_pic->p_sys;
    if (p_picsys->b_locked)
    {
        AndroidOpaquePicture_Release(p_picsys, false);
        p_picsys->b_locked  = false;
    }
}

static int
tc_anop_allocate_textures(const opengl_tex_converter_t *tc, GLuint *textures,
                          const GLsizei *tex_width, const GLsizei *tex_height)
{
    (void) tex_width; (void) tex_height;
    struct priv *priv = tc->priv;
    assert(textures[0] != 0);
    if (SurfaceTexture_attachToGLContext(priv->awh, textures[0]) != 0)
    {
        msg_Err(tc->gl, "SurfaceTexture_attachToGLContext failed");
        return VLC_EGENERIC;
    }
    priv->stex_attached = true;
    return VLC_SUCCESS;
}

static picture_pool_t *
tc_anop_get_pool(const opengl_tex_converter_t *tc, unsigned requested_count)
{
    struct priv *priv = tc->priv;
#define FORCED_COUNT 31
    requested_count = FORCED_COUNT;
    picture_t *picture[FORCED_COUNT] = {NULL, };
    unsigned count;

    for (count = 0; count < requested_count; count++)
    {
        picture_sys_t *p_picsys = calloc(1, sizeof(*p_picsys));
        if (unlikely(p_picsys == NULL))
            goto error;
        picture_resource_t rsc = {
            .p_sys = p_picsys,
            .pf_destroy = AndroidOpaquePicture_DetachVout,
        };

        p_picsys->hw.b_vd_ref = true;
        p_picsys->hw.p_surface = SurfaceTexture_getANativeWindow(priv->awh);
        p_picsys->hw.p_jsurface = SurfaceTexture_getSurface(priv->awh);
        p_picsys->hw.i_index = -1;
        vlc_mutex_init(&p_picsys->hw.lock);

        picture[count] = picture_NewFromResource(&tc->fmt, &rsc);
        if (!picture[count])
        {
            free(p_picsys);
            goto error;
        }
    }

    /* Wrap the pictures into a pool */
    picture_pool_configuration_t pool_cfg = {
        .picture_count = requested_count,
        .picture       = picture,
        .lock          = pool_lock_pic,
        .unlock        = pool_unlock_pic,
    };
    picture_pool_t *pool = picture_pool_NewExtended(&pool_cfg);
    if (!pool)
        goto error;

    return pool;
error:
    for (unsigned i = 0; i < count; i++)
        picture_Release(picture[i]);
    return NULL;
}

static int
tc_anop_update(const opengl_tex_converter_t *tc, GLuint *textures,
               const GLsizei *tex_width, const GLsizei *tex_height,
               picture_t *pic, const size_t *plane_offset)
{
    (void) tex_width; (void) tex_height; (void) plane_offset;
    assert(textures[0] != 0);

    if (plane_offset != NULL)
        return VLC_EGENERIC;

    if (!pic->p_sys->b_locked)
        return VLC_SUCCESS;

    struct priv *priv = tc->priv;

    AndroidOpaquePicture_Release(pic->p_sys, true);

    if (SurfaceTexture_waitAndUpdateTexImage(priv->awh, &priv->transform_mtx)
        != VLC_SUCCESS)
    {
        priv->transform_mtx = NULL;
        return VLC_EGENERIC;
    }

    tc->vt->ActiveTexture(GL_TEXTURE0);
    tc->vt->BindTexture(tc->tex_target, textures[0]);

    return VLC_SUCCESS;
}

static int
tc_anop_fetch_locations(opengl_tex_converter_t *tc, GLuint program)
{
    struct priv *priv = tc->priv;
    priv->cache_valid = false;   /* Dan (2026-12-29): alt program -> toate valorile se trimit din nou */
    priv->uloc.uSTMatrix   = tc->vt->GetUniformLocation(program, "uSTMatrix");
    priv->uloc.uBrightness = tc->vt->GetUniformLocation(program, "uBrightness");
    priv->uloc.uContrast   = tc->vt->GetUniformLocation(program, "uContrast");
    priv->uloc.uSaturation = tc->vt->GetUniformLocation(program, "uSaturation");
    priv->uloc.uGamma        = tc->vt->GetUniformLocation(program, "uGamma");
    priv->uloc.uHueMatrix    = tc->vt->GetUniformLocation(program, "uHueMatrix");
    priv->uloc.uSharpenSigma = tc->vt->GetUniformLocation(program, "uSharpenSigma");
    priv->uloc.uLsSigma      = tc->vt->GetUniformLocation(program, "uLsSigma");
    priv->uloc.uSharpenMode  = tc->vt->GetUniformLocation(program, "uSharpenMode");
    priv->uloc.uGradingActive = tc->vt->GetUniformLocation(program, "uGradingActive");
    priv->uloc.uTexelStep    = tc->vt->GetUniformLocation(program, "uTexelStep");
    priv->uloc.uProbe        = tc->vt->GetUniformLocation(program, "uProbe");
    priv->uloc.uTonemapMode  = tc->vt->GetUniformLocation(program, "uTonemapMode");
    priv->uloc.uPeak         = tc->vt->GetUniformLocation(program, "uPeak");
    priv->uloc.uInvHablePeak = tc->vt->GetUniformLocation(program, "uInvHablePeak");
    priv->uloc.uOutGamma     = tc->vt->GetUniformLocation(program, "uOutGamma");
    priv->uloc.uGamutSoft    = tc->vt->GetUniformLocation(program, "uGamutSoft");
    priv->uloc.uHdrProtect   = tc->vt->GetUniformLocation(program, "uHdrProtect");
    priv->uloc.uSdrdBoost    = tc->vt->GetUniformLocation(program, "uSdrdBoost");
    priv->uloc.uSdrdKneeOn   = tc->vt->GetUniformLocation(program, "uSdrdKneeOn");
    priv->uloc.uSdrdKnee     = tc->vt->GetUniformLocation(program, "uSdrdKnee");
    priv->uloc.uSdrdKneeInvD = tc->vt->GetUniformLocation(program, "uSdrdKneeInvD");
    priv->uloc.uSdrdKneeA    = tc->vt->GetUniformLocation(program, "uSdrdKneeA");
    priv->uloc.uSdrdKneeB    = tc->vt->GetUniformLocation(program, "uSdrdKneeB");
    priv->uloc.uSdrd2Boost    = tc->vt->GetUniformLocation(program, "uSdrd2Boost");
    priv->uloc.uSdrd2KneeOn   = tc->vt->GetUniformLocation(program, "uSdrd2KneeOn");
    priv->uloc.uSdrd2Knee     = tc->vt->GetUniformLocation(program, "uSdrd2Knee");
    priv->uloc.uSdrd2KneeInvD = tc->vt->GetUniformLocation(program, "uSdrd2KneeInvD");
    priv->uloc.uSdrd2KneeA    = tc->vt->GetUniformLocation(program, "uSdrd2KneeA");
    priv->uloc.uSdrd2KneeB    = tc->vt->GetUniformLocation(program, "uSdrd2KneeB");
    return priv->uloc.uSTMatrix != -1 ? VLC_SUCCESS : VLC_EGENERIC;
}

static void
tc_anop_prepare_shader(const opengl_tex_converter_t *tc,
                       const GLsizei *tex_width, const GLsizei *tex_height,
                       float alpha)
{
    (void) alpha;
    struct priv *priv = tc->priv;
    if (tex_width  && tex_width[0]  > 0) priv->tex_w = tex_width[0];
    if (tex_height && tex_height[0] > 0) priv->tex_h = tex_height[0];

    if (priv->transform_mtx != NULL)
        tc->vt->UniformMatrix4fv(priv->uloc.uSTMatrix, 1, GL_FALSE,
                                  priv->transform_mtx);

    /* Dan (2026-12-27): film peste 1080p -> functiile de imagine NEUTRE (ramane doar conversia HDR->SDR) */
    const bool b_max = priv->b_over_1080p;
    /* Reglajele de imagine. Valori implicite = perfect neutre (identitate/passthrough).
     * Citite per cadru -> live cand Pas 5 le seteaza pe media_player. */
    const float brightness = b_max ? 1.0f : var_InheritFloat(priv->obj, "dan-hw-brightness");
    const float contrast   = b_max ? 1.0f : var_InheritFloat(priv->obj, "dan-hw-contrast");
    const float saturation = b_max ? 1.0f : var_InheritFloat(priv->obj, "dan-hw-saturation");
    float gamma            = b_max ? 1.0f : var_InheritFloat(priv->obj, "dan-hw-gamma");
    const float hueDeg     = b_max ? 0.0f : var_InheritFloat(priv->obj, "dan-hw-hue");
    const float sharpen    = b_max ? 0.0f : var_InheritFloat(priv->obj, "dan-hw-sharpen-sigma");
    const float lsSharpen  = b_max ? 0.0f : var_InheritFloat(priv->obj, "dan-hw-sharpen-ls"); /* Dan: amount LumaSharpen (mode 1) */
    const float sharpenMode = var_InheritFloat(priv->obj, "dan-hw-sharpen-mode"); /* 0=Sigma, 1=Unsharp */
    const float probe      = var_InheritFloat(priv->obj, "dan-probe");

    /* HDR->SDR tone-map. "dan-tonemap" (din meniul SDR) = doar PERMISIUNE. Conversia se face
     * DOAR daca priv->tonemap_mode > 0 (sursa detectata HDR la Open din tc->fmt.transfer).
     * Astfel filmele SDR nu sunt niciodata tone-mapped. "dan-tonemap-force" = override manual
     * DIAGNOSTIC (-1 auto / 0 off / 1 PQ / 2 HLG), nu solutie finala. */
    const float tonemapPerm  = var_InheritFloat(priv->obj, "dan-tonemap");
    const float tonemapForce = var_InheritFloat(priv->obj, "dan-tonemap-force");

    /* Modul HDR efectiv: intai tc->fmt (corectat de packetizer la Open), apoi - daca inca 0 -
     * semnalul LIVE de la MediaCodec (mediacodec.c publica transferul real dupa primele cadre;
     * prinde HEVC/AV1/VP9 indiferent de ce minte containerul). 6=ST2084->PQ, 8=HLG. */
    int hdrMode = priv->tonemap_mode;
    if (hdrMode == 0)
    {
        const int i_mc = var_InheritInteger(priv->obj, "dan-mc-transfer");
        if (i_mc == 6)      hdrMode = 1;
        else if (i_mc == 8) hdrMode = 2;
    }
    /* Dan (2026-11-21): ultima sursa - transferul citit din FLUXUL video de mediacodec.c
     * ("dan-bs-transfer"). Consultat DOAR daca nici containerul, nici decodorul n-au spus HDR
     * (unele decodoare raporteaza SDR pentru un flux PQ -> imagine cenusie). Doar spre HDR. */
    if (hdrMode == 0)
    {
        const int i_bs = var_InheritInteger(priv->obj, "dan-bs-transfer");
        if (i_bs == 6)      hdrMode = 1;
        else if (i_bs == 8) hdrMode = 2;
    }

    float tonemap;
    if (tonemapForce >= -0.5f)
        tonemap = tonemapForce;                     /* diagnostic: valoare fortata */
    else if (tonemapPerm >= 0.5f)
        tonemap = (float) hdrMode;                  /* meniul SDR + sursa HDR -> converteste */
    else
        tonemap = 0.0f;

    float peak             = var_InheritFloat(priv->obj, "dan-tonemap-peak");
    float outGamma         = var_InheritFloat(priv->obj, "dan-tonemap-outgamma");
    const float gamutSoft  = var_InheritFloat(priv->obj, "dan-tonemap-gamutsoft");
    if (peak < 0.5f)     peak = 10.0f;      /* implicit 1000 niți */
    if (outGamma < 0.1f) outGamma = 2.2f;

    float hablePeak = dan_hable(peak);
    if (hablePeak < 1e-4f) hablePeak = 1e-4f;

    /* SDRD: copie mai luminoasă a SDR. Istoricul deciziei (3 incercari, pastrate ca referinta -
     * testate empiric pe device de Dan, nu doar calculat):
     *  v1: multiplicator FINAL pe culoare, NECONDITIONAT (rula pe orice cadru) - confirmat
     *    vizual CORECT ca aspect de luminozitate, dar lovea si sursele SDR native (nelegat de
     *    uTonemapMode) -> pe alea (fara nicio curba care sa absoarba excesul) taia luminile,
     *    aspect "radioactiv"/suprasaturat.
     *  v2 (scoasa): boost pe NUMITORUL curbei (hable(peak/boost)) - ramanea in interiorul
     *    curbei (fara taiere), dar hable() e puternic neliniara: efect aproape imperceptibil
     *    (~10% la boost=1.4, nu 40%).
     *  v3 (scoasa): boost pe NUMARATOR, inainte de hable() - efect vizibil, dar rescalarea
     *    per-canal (lin * sig_comprimat/sig_original) da un aspect de "vibrance"/saturatie,
     *    nu de luminozitate uniforma - nedorit.
     *  v4 (actuala): mecanismul lui v1 (multiplicator FINAL pe culoare - confirmat corect ca
     *    aspect), dar LEGAT de "if (uTonemapMode > 0.5)" (vezi mai jos, langa gl_FragColor) -
     *    ruleaza DOAR pe pixeli care au trecut prin conversia HDR->SDR reala. O sursa SDR
     *    nativa (tonemap=0) nu poate fi atinsa STRUCTURAL, indiferent de uSdrdBoost.
     * "dan-sdrd-boost" = 1.0 implicit (neutru, identic SDR/HDR); aplicatia trimite 1.4 DOAR
     * cand userul alege explicit "SDRD". */
    float sdrdBoost = var_InheritFloat(priv->obj, "dan-sdrd-boost");
    if (sdrdBoost < 0.5f) sdrdBoost = 1.0f;

    /* SDRD knee: comprimare progresiva a highlight-urilor DUPA uSdrdBoost, in ACELASI spatiu
     * (gamma-encodat) unde ruleaza deja multiplicatorul - nu un filtru separat.
     * Coeficientii de mai jos (curba Hermite cubica, f(kS)=kS, f(boost)=1.0) sunt IDENTICI cu
     * runda 2 - doar norma pe care se aplica formula s-a schimbat, in shader (Y = luminanta, nu
     * max(R,G,B) - runda 2 a fost respinsa empiric: rescalarea per-canal pe canal maxim facea
     * zgomotul de crominanta sa moduleze luminanta -> "blocuri in zonele de culoare"). Vezi
     * Tema/PLANURI/SDRD-banding-vibrance-analiza-runda3-2026-09-13.md pentru analiza completa.
     * "dan-sdrd-knee": 1.0 (implicit, sentinel) = DEZACTIVAT - blocul din shader nici nu ruleaza,
     * rezultat identic bit-cu-bit cu varianta fara knee. Orice valoare < 1.0 activeaza knee-ul, cu
     * kS clampat la (3-boost)/2 - peste asta curba s-ar inversa (artefact), vezi analiza. */
    float kneeCerut = var_InheritFloat(priv->obj, "dan-sdrd-knee");
    const bool kneeEnabled = sdrdBoost > 1.001f && kneeCerut < 0.999f;
    float kneeKs = 1.0f, kneeInvD = 0.0f, kneeA = 0.0f, kneeB = 0.0f;
    if (kneeEnabled) {
        float kMax = (3.0f - sdrdBoost) * 0.5f;
        kneeKs = kneeCerut;
        if (kneeKs > kMax) kneeKs = kMax;
        if (kneeKs < 0.0f) kneeKs = 0.0f;
        float kneeD = sdrdBoost - kneeKs;
        if (kneeD < 1e-3f) kneeD = 1e-3f;
        kneeInvD = 1.0f / kneeD;
        kneeA = 3.0f - 3.0f * kneeKs - 2.0f * kneeD;
        kneeB = 2.0f * kneeKs + kneeD - 2.0f;
    }
    const float kneeOn = kneeEnabled ? 1.0f : 0.0f;

    /* SDRD2: copie completa, independenta a mecanismului SDRD de mai sus (aceeasi formula,
     * aceiasi pasi), doar cu variabilele ei proprii de instanta - separat activabila din
     * meniul HDR / Setari (2026-09-13). Niciodata active simultan: aplicatia trimite fie
     * dan-sdrd-boost, fie dan-sdrd2-boost, in functie de optiunea aleasa de user. */
    float sdrd2Boost = var_InheritFloat(priv->obj, "dan-sdrd2-boost");
    if (sdrd2Boost < 0.5f) sdrd2Boost = 1.0f;

    float knee2Cerut = var_InheritFloat(priv->obj, "dan-sdrd2-knee");
    const bool knee2Enabled = sdrd2Boost > 1.001f && knee2Cerut < 0.999f;
    float knee2Ks = 1.0f, knee2InvD = 0.0f, knee2A = 0.0f, knee2B = 0.0f;
    if (knee2Enabled) {
        float k2Max = (3.0f - sdrd2Boost) * 0.5f;
        knee2Ks = knee2Cerut;
        if (knee2Ks > k2Max) knee2Ks = k2Max;
        if (knee2Ks < 0.0f) knee2Ks = 0.0f;
        float knee2D = sdrd2Boost - knee2Ks;
        if (knee2D < 1e-3f) knee2D = 1e-3f;
        knee2InvD = 1.0f / knee2D;
        knee2A = 3.0f - 3.0f * knee2Ks - 2.0f * knee2D;
        knee2B = 2.0f * knee2Ks + knee2D - 2.0f;
    }
    const float knee2On = knee2Enabled ? 1.0f : 0.0f;

    /* Protectie HDR: cand sursa e HDR si NU convertim (tonemap==0), dezactivam sharpen +
     * grading ca sa nu alteram redarea HDR. "dan-hw-protect-force" = override diagnostic. */
    const float protectForce = var_InheritFloat(priv->obj, "dan-hw-protect-force");
    float hdrProtect;
    if (protectForce >= -0.5f)
        hdrProtect = protectForce;
    else
        hdrProtect = (hdrMode > 0 && tonemap < 0.5f) ? 1.0f : 0.0f;

    if (gamma < 0.01f) gamma = 0.01f;

    /* Blocul de grading (brightness/contrast/saturation/hue/gamma) e identitate perfecta la
     * valori neutre. In modul "doar sharpen" (toate neutre) sarim tot blocul -> scapam de
     * 3x pow()/pixel + ~40 ALU/pixel de ecran. Ruleaza normal cand vreun reglaj e efectiv folosit. */
    const float gradingActive =
        (fabsf(brightness - 1.0f) > 0.001f ||
         fabsf(contrast   - 1.0f) > 0.001f ||
         fabsf(saturation - 1.0f) > 0.001f ||
         fabsf(gamma      - 1.0f) > 0.001f ||
         fabsf(hueDeg)            > 0.01f) ? 1.0f : 0.0f;

    float sx = 1.0f, sy = 1.0f;
    if (priv->transform_mtx != NULL) { sx = priv->transform_mtx[0]; sy = priv->transform_mtx[5]; }
    const float stepx = (priv->tex_w > 0) ? (sx / (float)priv->tex_w) : 0.0f;
    const float stepy = (priv->tex_h > 0) ? (sy / (float)priv->tex_h) : 0.0f;

    /* Dan grupa 1 - impinge uniformele DOAR cand ceva s-a schimbat (persista intre cadre). */
    const float invHablePeak = 1.0f / hablePeak;
    const bool hue_changed = !priv->cache_valid || priv->cache.hueDeg != hueDeg;
    const bool any_changed = !priv->cache_valid
        || priv->cache.brightness   != brightness
        || priv->cache.contrast     != contrast
        || priv->cache.saturation   != saturation
        || priv->cache.gamma        != gamma
        || priv->cache.hueDeg       != hueDeg
        || priv->cache.sharpen      != sharpen
        || priv->cache.lsSharpen    != lsSharpen
        || priv->cache.sharpenMode  != sharpenMode
        || priv->cache.probe        != probe
        || priv->cache.tonemap      != tonemap
        || priv->cache.peak         != peak
        || priv->cache.invHablePeak != invHablePeak
        || priv->cache.outGamma     != outGamma
        || priv->cache.gamutSoft    != gamutSoft
        || priv->cache.hdrProtect   != hdrProtect
        || priv->cache.gradingActive != gradingActive
        || priv->cache.sdrdBoost    != sdrdBoost
        || priv->cache.kneeOn       != kneeOn
        || priv->cache.kneeKs       != kneeKs
        || priv->cache.kneeInvD     != kneeInvD
        || priv->cache.kneeA        != kneeA
        || priv->cache.kneeB        != kneeB
        || priv->cache.sdrd2Boost   != sdrd2Boost
        || priv->cache.knee2On      != knee2On
        || priv->cache.knee2Ks      != knee2Ks
        || priv->cache.knee2InvD    != knee2InvD
        || priv->cache.knee2A       != knee2A
        || priv->cache.knee2B       != knee2B
        || priv->cache.stepx        != stepx
        || priv->cache.stepy        != stepy;

    if (any_changed)
    {
        /* location == -1 -> GL ignoreaza silentios (conform specificatiei). */
        tc->vt->Uniform1f(priv->uloc.uBrightness, brightness);
        tc->vt->Uniform1f(priv->uloc.uContrast,   contrast);
        tc->vt->Uniform1f(priv->uloc.uSaturation, saturation);
        tc->vt->Uniform1f(priv->uloc.uGamma,      gamma);
        tc->vt->Uniform1f(priv->uloc.uSharpenSigma, sharpen);
        tc->vt->Uniform1f(priv->uloc.uLsSigma, lsSharpen);
        tc->vt->Uniform1f(priv->uloc.uSharpenMode, sharpenMode);
        tc->vt->Uniform1f(priv->uloc.uGradingActive, gradingActive);
        tc->vt->Uniform1f(priv->uloc.uProbe,      probe);
        tc->vt->Uniform1f(priv->uloc.uTonemapMode,  tonemap);
        tc->vt->Uniform1f(priv->uloc.uPeak,         peak);
        tc->vt->Uniform1f(priv->uloc.uInvHablePeak, invHablePeak);
        tc->vt->Uniform1f(priv->uloc.uOutGamma,     outGamma);
        tc->vt->Uniform1f(priv->uloc.uGamutSoft,    gamutSoft);
        tc->vt->Uniform1f(priv->uloc.uHdrProtect,   hdrProtect);
        tc->vt->Uniform1f(priv->uloc.uSdrdBoost,    sdrdBoost);
        tc->vt->Uniform1f(priv->uloc.uSdrdKneeOn,   kneeOn);
        tc->vt->Uniform1f(priv->uloc.uSdrdKnee,     kneeKs);
        tc->vt->Uniform1f(priv->uloc.uSdrdKneeInvD, kneeInvD);
        tc->vt->Uniform1f(priv->uloc.uSdrdKneeA,    kneeA);
        tc->vt->Uniform1f(priv->uloc.uSdrdKneeB,    kneeB);
        tc->vt->Uniform1f(priv->uloc.uSdrd2Boost,    sdrd2Boost);
        tc->vt->Uniform1f(priv->uloc.uSdrd2KneeOn,   knee2On);
        tc->vt->Uniform1f(priv->uloc.uSdrd2Knee,     knee2Ks);
        tc->vt->Uniform1f(priv->uloc.uSdrd2KneeInvD, knee2InvD);
        tc->vt->Uniform1f(priv->uloc.uSdrd2KneeA,    knee2A);
        tc->vt->Uniform1f(priv->uloc.uSdrd2KneeB,    knee2B);
        /* Pasul de texel pt sharpen, in spatiul texturii samplate (dupa uSTMatrix). */
        tc->vt->Uniform2f(priv->uloc.uTexelStep, stepx, stepy);

        if (hue_changed)
        {
            const float a = hueDeg * 0.01745329252f; /* grade -> radiani */
            const float c = cosf(a), s = sinf(a);
            /* Matrice de rotatie hue in jurul axei de luminanta (ponderi 0.213/0.715/0.072).
             * La hue=0 -> identitate. */
            const float R00 = 0.213f + c*0.787f - s*0.213f;
            const float R01 = 0.715f - c*0.715f - s*0.715f;
            const float R02 = 0.072f - c*0.072f + s*0.928f;
            const float R10 = 0.213f - c*0.213f + s*0.143f;
            const float R11 = 0.715f + c*0.285f + s*0.140f;
            const float R12 = 0.072f - c*0.072f - s*0.283f;
            const float R20 = 0.213f - c*0.213f - s*0.787f;
            const float R21 = 0.715f - c*0.715f + s*0.715f;
            const float R22 = 0.072f + c*0.928f + s*0.072f;
            /* GL_FALSE -> column-major: coloana j = (R0j, R1j, R2j). */
            const float m[9] = { R00, R10, R20,  R01, R11, R21,  R02, R12, R22 };
            tc->vt->UniformMatrix3fv(priv->uloc.uHueMatrix, 1, GL_FALSE, m);
        }

        priv->cache.brightness = brightness;   priv->cache.contrast = contrast;
        priv->cache.saturation = saturation;   priv->cache.gamma = gamma;
        priv->cache.hueDeg = hueDeg;           priv->cache.sharpen = sharpen;
        priv->cache.lsSharpen = lsSharpen;     priv->cache.sharpenMode = sharpenMode;
        priv->cache.probe = probe;             priv->cache.tonemap = tonemap;
        priv->cache.peak = peak;               priv->cache.invHablePeak = invHablePeak;
        priv->cache.outGamma = outGamma;       priv->cache.gamutSoft = gamutSoft;
        priv->cache.hdrProtect = hdrProtect;   priv->cache.gradingActive = gradingActive;
        priv->cache.sdrdBoost = sdrdBoost;
        priv->cache.kneeOn = kneeOn;           priv->cache.kneeKs = kneeKs;
        priv->cache.kneeInvD = kneeInvD;       priv->cache.kneeA = kneeA;
        priv->cache.kneeB = kneeB;
        priv->cache.sdrd2Boost = sdrd2Boost;
        priv->cache.knee2On = knee2On;         priv->cache.knee2Ks = knee2Ks;
        priv->cache.knee2InvD = knee2InvD;     priv->cache.knee2A = knee2A;
        priv->cache.knee2B = knee2B;
        priv->cache.stepx = stepx;             priv->cache.stepy = stepy;
        priv->cache_valid = true;
    }
}

/* Dan (2026-12-29): "Incarcare usoara GLES" - se poate desena filmul cu programul simplu (o citire pe punct in loc de 9)? Doar film
 * DOVEDIT SDR peste 1080p, cu claritatea pe 0 (cele 8 citiri in plus sunt ale ei) si fara conversie; reglajele de imagine raman.
 * HDR-ul din PIP nu trece pe aici: Open GL PIP are deja o singura citire. Intra pe el numai in PIP; odata intrat, ramane
 * cat se poate (fara schimbare de program la trecerea pe ecran intreg). */
static bool
dan_simple_ok(const opengl_tex_converter_t *tc, bool b_pip)
{
    const struct priv *priv = tc->priv;
    if (!priv->b_dan_sdr_big || !priv->b_dan_light || (!b_pip && !tc->b_dan_simple))
        return false;
    if (var_InheritFloat(priv->obj, "dan-tonemap-force") >= 0.5f || var_InheritFloat(priv->obj, "dan-probe") > 0.5f)
        return false;
    if (var_InheritFloat(priv->obj, "dan-tonemap") >= 0.5f)
    {
        /* conversia permisa: programul intreg o porneste si daca decodorul / fluxul spune HDR in timpul redarii */
        const int i_mc = var_InheritInteger(priv->obj, "dan-mc-transfer"), i_bs = var_InheritInteger(priv->obj, "dan-bs-transfer");
        if (i_mc == 6 || i_mc == 8 || i_bs == 6 || i_bs == 8)
            return false;
    }
    return priv->b_over_1080p
        || (fabsf(var_InheritFloat(priv->obj, "dan-hw-sharpen-sigma")) <= 0.0001f
         && fabsf(var_InheritFloat(priv->obj, "dan-hw-sharpen-ls")) <= 0.0001f);
}

static GLuint DanShader(opengl_tex_converter_t *tc, bool b_simple);

static void
Close(vlc_object_t *obj)
{
    opengl_tex_converter_t *tc = (void *)obj;
    struct priv *priv = tc->priv;

    if (priv->stex_attached)
        SurfaceTexture_detachFromGLContext(priv->awh);
    if (priv->b_dan_sdr_big)
        var_DecInteger(tc->obj.libvlc, "dan-gles-sdr-big");

    free(priv);
}

static int
Open(vlc_object_t *obj)
{
    opengl_tex_converter_t *tc = (void *) obj;

    if (tc->fmt.i_chroma != VLC_CODEC_ANDROID_OPAQUE
     || !tc->gl->surface->handle.anativewindow)
        return VLC_EGENERIC;

    /* Poarta de activare: fara "--dan-hw-adjust" (setat de aplicatie doar cand functia
     * "Setari imagine HW" e ON) refuzam -> bucla modules.c cade automat pe converter_android
     * (scor 1). Astfel modulul e inert cand utilizatorul foloseste gles2 din alt motiv. */
    if (!var_InheritBool(tc, "dan-hw-adjust"))
        return VLC_EGENERIC;

    /* Dan (2026-12-06): "709" cu film HDR - culorile sunt ale formulei PIP SDR; setarile de imagine nu se aplica */
    if (dan_var_get_int(VLC_OBJECT(tc->obj.libvlc), "dan-709-hdr", 0) == 1)
    {
        msg_Dbg(tc, "dan 709: film HDR - modulul de imagine nu se aplica");
        return VLC_EGENERIC;
    }

    /* Dan (2026-12-06): fereastra PIP a unui mod PIP View (var "dan-pip-view-win" != 0) - setarile de imagine NU ating
     * PIP-ul (protectia HDR extinsa la PIP View): ne retragem -> converter_android simplu, cu culorile proprii PIP SDR. */
    {
        vlc_object_t *p_dan_lib = VLC_OBJECT(tc->obj.libvlc);
        /* Dan (2026-12-23): doar filmul HDR (aceeasi detectie ca protectia HDR din opengl/display.c); SDR -> modulul se
         * aplica si in PIP */
        const int i_k = (var_Type(p_dan_lib, DAN_HDR_KIND_VAR) != 0) ? var_GetInteger(p_dan_lib, DAN_HDR_KIND_VAR) : -1;
        const bool b_dan_hdr = tc->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084
                            || tc->fmt.transfer == TRANSFER_FUNC_HLG
                            || (tc->fmt.transfer == TRANSFER_FUNC_UNDEF && tc->fmt.primaries == COLOR_PRIMARIES_BT2020)
                            || (i_k >= 0 && dan_hdr_kind_wide(i_k));
        const int i_dan_pvw = dan_var_get_int(p_dan_lib, "dan-pip-view-win", 0);
        /* G2: fereastra PIP OpenGL (2) - modulul DOAR la film DOVEDIT SDR (sursele container / flux / cadru-cheie VP9);
         * nedovedit = PIP-ul OpenGL cu formula lui, ca inainte */
        const bool b_dan_proven_sdr = !b_dan_hdr && dan_film_is_sdr(p_dan_lib);
        if ((i_dan_pvw == 2 && !b_dan_proven_sdr) || (i_dan_pvw != 0 && b_dan_hdr))
        {
            msg_Dbg(tc, "dan pip view: film HDR / nedovedit SDR - modulul de imagine nu se aplica in PIP");
            return VLC_EGENERIC;
        }
    }

    /* Dan (2026-11-28): bifa "Compozitor video pe placa grafica" + SDR/SDRD/SDRD2 (aplicatia trimite
     * --dan-adjust-sdr-skip in locul lui --dan-tonemap-only). Filmul SIGUR SDR ramane pe gles2 (imagine RGB
     * pentru compozitor) dar NU trece prin acest modul: ne retragem -> VLC alege converter_android simplu,
     * ca pe setarea HDR. Aceeasi regula "sigur SDR" ca ocolirea 1B din opengl/display.c. Pe Sony,
     * dan_adjust pe filme SDR 4K (fara conversie) = 717 cadre intarziate in 40 s; simplu = fluid. */
    if (var_InheritBool(tc, "dan-adjust-sdr-skip"))
    {
        vlc_object_t *p_lib = VLC_OBJECT(tc->gl->obj.libvlc);
        const int i_hdr_kind = (var_Type(p_lib, DAN_HDR_KIND_VAR) != 0)
                             ? var_GetInteger(p_lib, DAN_HDR_KIND_VAR) : -1;
        const bool b_hdr = tc->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084
                        || tc->fmt.transfer == TRANSFER_FUNC_HLG
                        || (tc->fmt.transfer == TRANSFER_FUNC_UNDEF
                            && tc->fmt.primaries == COLOR_PRIMARIES_BT2020)
                        || (i_hdr_kind >= 0 && dan_hdr_kind_wide(i_hdr_kind));
        if (!b_hdr && dan_film_is_sdr(p_lib))
        {
            msg_Dbg(tc->gl, "dan_adjust: film sigur SDR -> gles2 simplu, fara modulul de imagine");
            return VLC_EGENERIC;
        }
    }

    /* Dan (2026-12-27): film peste 1080p ajuns pe gles2 prin alta setare, fara conversie HDR->SDR -> modulul de imagine nu
     * se aplica (gles2 simplu). Cu conversia pornita ramane, cu reglajele neutre. */
    const bool b_over_1080p = dan_over_1080p(VLC_OBJECT(tc), &tc->fmt);
    if (b_over_1080p && var_InheritFloat(tc, "dan-tonemap") < 0.5f && var_InheritFloat(tc, "dan-tonemap-force") < 0.5f)
    {
        msg_Dbg(tc->gl, "dan_adjust: film peste 1080p -> gles2 simplu, fara functiile de imagine");
        return VLC_EGENERIC;
    }

    tc->priv = malloc(sizeof(struct priv));
    if (unlikely(tc->priv == NULL))
        return VLC_ENOMEM;

    struct priv *priv = tc->priv;
    priv->awh = tc->gl->surface->handle.anativewindow;
    priv->transform_mtx = NULL;
    priv->stex_attached = false;
    priv->obj = VLC_OBJECT(tc);
    priv->b_over_1080p = b_over_1080p;
    priv->tex_w = priv->tex_h = 0;
    priv->cache_valid = false;   /* Dan grupa 1 - primul cadru impinge toate uniformele */

    /* Detectie HDR din tc->fmt (corectat la sursa de packetizer-ele hevc.c/av1.c cand
     * containerul minte). 1=PQ, 2=HLG, 0=nu-e-HDR. Filmele SDR -> 0 -> nu se tone-mapeaza. */
    if (tc->fmt.transfer == TRANSFER_FUNC_HLG)
        priv->tonemap_mode = 2;
    else if (tc->fmt.transfer == TRANSFER_FUNC_SMPTE_ST2084
          || (tc->fmt.transfer == TRANSFER_FUNC_UNDEF
              && tc->fmt.primaries == COLOR_PRIMARIES_BT2020))
        priv->tonemap_mode = 1;
    else
        priv->tonemap_mode = 0;
    msg_Warn(tc->gl, "dan_adjust: tonemap_mode=%d (0=SDR, 1=PQ, 2=HLG)", priv->tonemap_mode);

    priv->uloc.uBrightness = priv->uloc.uContrast = priv->uloc.uSaturation =
        priv->uloc.uGamma = priv->uloc.uHueMatrix = priv->uloc.uSharpenSigma =
        priv->uloc.uLsSigma =
        priv->uloc.uSharpenMode = priv->uloc.uGradingActive =
        priv->uloc.uTexelStep = priv->uloc.uProbe = priv->uloc.uTonemapMode =
        priv->uloc.uPeak = priv->uloc.uInvHablePeak = priv->uloc.uOutGamma =
        priv->uloc.uGamutSoft = priv->uloc.uHdrProtect = priv->uloc.uSdrdBoost = -1;
        priv->uloc.uSdrdKneeOn = priv->uloc.uSdrdKnee = priv->uloc.uSdrdKneeInvD =
        priv->uloc.uSdrdKneeA = priv->uloc.uSdrdKneeB = priv->uloc.uSdrd2Boost = -1;
        priv->uloc.uSdrd2KneeOn = priv->uloc.uSdrd2Knee = priv->uloc.uSdrd2KneeInvD =
        priv->uloc.uSdrd2KneeA = priv->uloc.uSdrd2KneeB = -1;

    tc->pf_allocate_textures = tc_anop_allocate_textures;
    tc->pf_get_pool       = tc_anop_get_pool;
    tc->pf_update         = tc_anop_update;
    tc->pf_fetch_locations = tc_anop_fetch_locations;
    tc->pf_prepare_shader = tc_anop_prepare_shader;
    tc->pf_dan_simple_ok  = dan_simple_ok;
    tc->pf_dan_shader     = DanShader;

    tc->tex_count = 1;
    tc->texs[0] = (struct opengl_tex_cfg) { { 1, 1 }, { 1, 1 }, 0, 0, 0 };

    tc->tex_target   = GL_TEXTURE_EXTERNAL_OES;

    /* The transform Matrix (uSTMatrix) given by the SurfaceTexture is not
     * using the same origin than us. Ask the caller to rotate textures
     * coordinates, via the vertex shader, by forcing an orientation. */
    switch (tc->fmt.orientation)
    {
        case ORIENT_TOP_LEFT:
            tc->fmt.orientation = ORIENT_BOTTOM_LEFT;
            break;
        case ORIENT_TOP_RIGHT:
            tc->fmt.orientation = ORIENT_BOTTOM_RIGHT;
            break;
        case ORIENT_BOTTOM_LEFT:
            tc->fmt.orientation = ORIENT_TOP_LEFT;
            break;
        case ORIENT_BOTTOM_RIGHT:
            tc->fmt.orientation = ORIENT_TOP_RIGHT;
            break;
        case ORIENT_LEFT_TOP:
            tc->fmt.orientation = ORIENT_RIGHT_TOP;
            break;
        case ORIENT_LEFT_BOTTOM:
            tc->fmt.orientation = ORIENT_RIGHT_BOTTOM;
            break;
        case ORIENT_RIGHT_TOP:
            tc->fmt.orientation = ORIENT_LEFT_TOP;
            break;
        case ORIENT_RIGHT_BOTTOM:
            tc->fmt.orientation = ORIENT_LEFT_BOTTOM;
            break;
    }

    /* Dan (2026-12-29): deschis direct in PIP ("dan-709-pip" = fereastra PIP deschisa, ca in opengl/display.c) -> de la primul cadru pe
     * programul simplu, daca se poate; cel intreg nici nu se construieste. */
    {
        vlc_object_t *p_lib = VLC_OBJECT(tc->obj.libvlc);
        const int i_kind = dan_var_get_int(p_lib, DAN_HDR_KIND_VAR, -1);
        priv->b_dan_sdr_big = priv->tonemap_mode == 0 && !(i_kind >= 0 && dan_hdr_kind_wide(i_kind))
            && dan_film_is_sdr(p_lib)
            && (uint64_t) tc->fmt.i_visible_width * tc->fmt.i_visible_height > (uint64_t) 1920 * 1080 * 102 / 100;
        priv->b_dan_light = var_InheritBool(tc, "dan-gles-light");
        tc->b_dan_simple = false;
        tc->b_dan_simple = dan_simple_ok(tc, dan_var_get_int(p_lib, "dan-709-pip", 0) == 1);
        tc->fshader = DanShader(tc, tc->b_dan_simple);
        if (tc->fshader == 0)
        {
            free(priv);
            tc->priv = NULL;
            tc->pf_dan_simple_ok = NULL;    /* alt convertor il preia */
            tc->pf_dan_shader = NULL;
            return VLC_EGENERIC;
        }
        if (priv->b_dan_sdr_big)   /* aplicatia nu mai pune stratul gol din PIP peste un astfel de film */
        {
            if (var_Type(p_lib, "dan-gles-sdr-big") == 0)
                var_Create(p_lib, "dan-gles-sdr-big", VLC_VAR_INTEGER);
            var_IncInteger(p_lib, "dan-gles-sdr-big");
        }
        msg_Dbg(tc->gl, "dan imagine: film %ux%u deschis pe programul %s", tc->fmt.i_visible_width, tc->fmt.i_visible_height,
                tc->b_dan_simple ? "simplu" : "intreg");
    }
    return VLC_SUCCESS;
}

static GLuint
DanShader(opengl_tex_converter_t *tc, bool b_simple)
{
    /* b_simple (Dan 2026-12-29): fara sonda, claritate (8 citiri) si conversie HDR; reglajele de imagine raman */
    /* Shader = passthrough SurfaceTexture (uSTMatrix) + sharpen + tone-map HDR->SDR +
     * reglaje de imagine in RGB. La valorile implicite (sharpen=0, tonemap=0,
     * brightness=1, contrast=1, saturation=1, gamma=1, uHueMatrix=identitate)
     * devine EXACT `gl_FragColor = pixel` -> passthrough perfect (toate branch-urile
     * sunt uniform-coherente si sarite). */
    static const char *template =
        "#version %u\n"
        "#extension GL_OES_EGL_image_external : require\n"
        "%s" /* DAN_SIMPLE */
        "%s" /* precision */
        "varying vec2 TexCoord0;"
        "uniform samplerExternalOES sTexture;"
        "uniform mat4 uSTMatrix;"
        "uniform float uBrightness;"
        "uniform float uContrast;"
        "uniform float uSaturation;"
        "uniform float uGamma;"
        "uniform mat3 uHueMatrix;"
        "uniform float uSharpenSigma;"
        "uniform float uLsSigma;"      /* Dan: amount LumaSharpen (mode 1), separat de uSharpenSigma */
        "uniform float uSharpenMode;"  /* 0 = Sigma (4-tap luma), 1 = LumaSharpen uniform */
        "uniform float uGradingActive;" /* 0 -> sari blocul de grading (mod doar-sharpen) */
        "uniform vec2 uTexelStep;"
        "uniform float uProbe;"        /* SONDĂ: 0 = normal; 1..5 = diagnostic */
        "uniform float uTonemapMode;"  /* 0=off 1=PQ 2=HLG */
        "uniform float uPeak;"         /* vârf, x100 niți */
        "uniform float uInvHablePeak;" /* 1/hable(uPeak), CPU */
        "uniform float uOutGamma;"
        "uniform float uGamutSoft;"
        "uniform float uHdrProtect;"   /* 1 = sursă HDR, nu convertim -> sharpen+grading OFF */
        "uniform float uSdrdBoost;"    /* SDRD: multiplicator final pe culoare, doar cand tonemap>0.5 */
        "uniform float uSdrdKneeOn;"   /* SDRD knee: 0=inert (identic v4), 1=activ */
        "uniform float uSdrdKnee;"     /* prag kS - sub el, identitate exacta */
        "uniform float uSdrdKneeInvD;" /* 1/(boost-kS), precalculat pe CPU */
        "uniform float uSdrdKneeA;"    /* coeficient cubica Hermite */
        "uniform float uSdrdKneeB;"    /* coeficient cubica Hermite */
        "uniform float uSdrd2Boost;"    /* SDRD2: copie independenta a uSdrdBoost */
        "uniform float uSdrd2KneeOn;"   /* SDRD2 knee: 0=inert, 1=activ */
        "uniform float uSdrd2Knee;"     /* SDRD2 prag kS */
        "uniform float uSdrd2KneeInvD;" /* SDRD2 1/(boost-kS) */
        "uniform float uSdrd2KneeA;"    /* SDRD2 coeficient cubica Hermite */
        "uniform float uSdrd2KneeB;"    /* SDRD2 coeficient cubica Hermite */
        /* Inverse SMPTE ST 2084 (PQ) EOTF -> lumină liniară, 1.0 = 100 niți (100.0 = 10000). */
        "vec3 pq_eotf(vec3 e) {"
        "  e = max(e, 0.0);"
        "  vec3 pw = pow(e, vec3(1.0/78.84375));"
        "  vec3 n = max(pw - vec3(0.8359375), 0.0);"
        "  vec3 d = vec3(18.8515625) - vec3(18.6875) * pw;"
        "  return pow(n / max(d, 1e-6), vec3(1.0/0.1593017578125)) * 100.0;"
        "}"
        /* Inverse HLG OETF -> scene-linear [0,1]. */
        "vec3 hlg_scene(vec3 e) {"
        "  e = max(e, 0.0);"
        "  vec3 lo = e * e * (1.0/3.0);"
        "  vec3 hi = (exp((e - vec3(0.55991073)) * vec3(1.0/0.17883277)) + vec3(0.28466892)) * (1.0/12.0);"
        "  return mix(lo, hi, vec3(lessThan(vec3(0.5), e)));"
        "}"
        "float hable(float x) {"
        "  return ((x*(0.15*x + 0.05) + 0.004) / (x*(0.15*x + 0.50) + 0.06)) - 0.0666667;"
        "}"
        "void main()"
        "{ "
        "  vec2 p = (uSTMatrix * vec4(TexCoord0, 1, 1)).xy;"
        "  vec4 pix = texture2D(sTexture, p).rgba;"
        "  vec3 col = pix.rgb;"
        /* SONDĂ: scurtcircuitează pipeline-ul normal.
         *  1 = posterizare 8 benzi/canal   2 = hartă false-colour pe max(r,g,b)
         *  3 = test PQ EOTF   4 = test HLG   5 = split: stânga raw / dreapta test PQ */
        "\n#ifndef DAN_SIMPLE\n"
        "  if (uProbe > 0.5) {"
        "    float m = max(max(col.r, col.g), col.b);"
        "    if (uProbe < 1.5) col = fract(col * 8.0);"
        "    else if (uProbe < 2.5) col = vec3(step(0.45, m), step(0.70, m), step(0.90, m));"
        "    else if (uProbe < 3.5) col = pow(clamp(pq_eotf(col) * 0.01, 0.0, 1.0), vec3(1.0/2.2));"
        "    else if (uProbe < 4.5) col = pow(clamp(hlg_scene(col), 0.0, 1.0), vec3(1.0/2.2));"
        "    else { if (TexCoord0.x > 0.5) col = pow(clamp(pq_eotf(col) * 0.01, 0.0, 1.0), vec3(1.0/2.2)); }"
        "    gl_FragColor = vec4(clamp(col, 0.0, 1.0), pix.a);"
        "    return;"
        "  }"
        /* Claritate INAINTE de tone-map/grading, in domeniul codat. uSharpenSigma==0 -> sarit.
         * uHdrProtect: pe HDR neconvertit, claritatea e OFF (protectie totala). Ca sa reactivezi
         * claritatea functionala pe HDR mai tarziu, scoate "&& uHdrProtect < 0.5" de pe linia urmatoare.
         * Ambele ramuri lucreaza pe LUMA (delta scalara pe RGB) -> fara ringing cromatic /
         * aspect pictural. uSharpenMode:
         *   0 = Sigma  (high-pass 4-tap cruce, deadzone ~1 LSB + soft-clamp toleranta 0.25 pe luma);
         *   1 = LumaSharpen (unsharp uniform, linear aproximat x*x/sqrt, deadzone ~1 LSB). */
        /* Grup 4: sample-urile OES ale claritatii RIDICATE din conditionala. Cu texture2D
         * intr-un `if`, driverul GLSL nu poate calcula derivatele -> "may return undefined
         * results" + aplatizarea branch-ului (pe PowerVR: cele 8 tap-uri se plateau oricum
         * pe fiecare cadru, chiar cu claritatea 0). Aici: fara UB, cost identic pe GPU-ul
         * de test. Un castig real (skip tap-uri cand claritatea e 0) cere 2 programe -
         * amanat (framework-ul glconv detine programul). */
        "  vec3 LW = vec3(0.2126, 0.7152, 0.0722);"
        "  float Yc  = dot(col, LW);"
        "  float Ye  = dot(texture2D(sTexture, p + vec2( uTexelStep.x, 0.0)).rgb, LW);"
        "  float Yw  = dot(texture2D(sTexture, p + vec2(-uTexelStep.x, 0.0)).rgb, LW);"
        "  float Yn  = dot(texture2D(sTexture, p + vec2(0.0,  uTexelStep.y)).rgb, LW);"
        "  float Ys  = dot(texture2D(sTexture, p + vec2(0.0, -uTexelStep.y)).rgb, LW);"
        "  float Yne = dot(texture2D(sTexture, p + vec2( uTexelStep.x,  uTexelStep.y)).rgb, LW);"
        "  float Ynw = dot(texture2D(sTexture, p + vec2(-uTexelStep.x,  uTexelStep.y)).rgb, LW);"
        "  float Yse = dot(texture2D(sTexture, p + vec2( uTexelStep.x, -uTexelStep.y)).rgb, LW);"
        "  float Ysw = dot(texture2D(sTexture, p + vec2(-uTexelStep.x, -uTexelStep.y)).rgb, LW);"
        "  if ((uSharpenSigma > 0.001 || uLsSigma > 0.001) && uHdrProtect < 0.5) {"
        "    float Ynew = Yc;"
        "    if (uSharpenMode < 0.5) {"
        "      float detail = Yc - 0.25 * (Ye + Yw + Yn + Ys);"
        "      detail *= step(1.0/255.0, abs(detail));"                /* deadzone ~1 LSB */
        "      float lo = min(min(min(Ye, Yw), min(Yn, Ys)), Yc);"
        "      float hi = max(max(max(Ye, Yw), max(Yn, Ys)), Yc);"
        "      float o = 0.25 * (hi - lo);"                            /* soft-clamp toleranta 0.25 */
        "      Ynew = clamp(Yc + detail * uSharpenSigma, lo - o, hi + o);"
        "    } else {"
        "      float Yb = ( Ynw + 2.0*Yn + Yne + 2.0*Yw + 4.0*Yc + 2.0*Ye + Ysw + 2.0*Ys + Yse ) * (1.0/16.0);"
        "      float detail = Yc - Yb;"
        "      detail *= step(1.0/255.0, abs(detail));"                /* deadzone ~1 LSB */
        "      float newLin = max(Yc*Yc + uLsSigma * detail * (Yc + Yb), 0.0);" /* linear aprox x*x (amount separat) */
        "      Ynew = sqrt(newLin);"
        "    }"
        "    col += (Ynew - Yc);"                                      /* delta de luma pe RGB */
        "  }"
        /* HDR->SDR tone-map. Independent de sharpen si de grading. uTonemapMode==0 -> sarit. */
        "  if (uTonemapMode > 0.5) {"
        "    vec3 lin;"
        "    if (uTonemapMode < 1.5) {"
        "      lin = pq_eotf(col);"
        "    } else {"
        "      vec3 sc = hlg_scene(col);"
        "      float ys = dot(sc, vec3(0.2627, 0.6780, 0.0593));"
        "      lin = sc * (uPeak * pow(max(ys, 1e-4), 0.2));"
        "    }"
        "    mat3 m2020_709 = mat3("
        "       1.6605, -0.1246, -0.0182,"
        "      -0.5876,  1.1329, -0.1006,"
        "      -0.0728, -0.0083,  1.1187);"
        "    lin = mix(lin, m2020_709 * lin, uGamutSoft);"
        "    lin = max(lin, 0.0);"
        "    float sig  = max(max(lin.r, lin.g), lin.b);"
        "    float sigo = max(sig, 1e-6);"
        "    sig = clamp(hable(sig) * uInvHablePeak, 0.0, 1.0);"
        "    lin = lin * (sig / sigo);"
        "    col = pow(max(lin, 0.0), vec3(1.0 / uOutGamma));"
        "  }"
        /* Grading (brightness/contrast/saturation/hue/gamma). Pe HDR neconvertit (uHdrProtect)
         * blocul e sarit complet -> HDR nu e alterat. uGradingActive==0 (toate reglajele neutre,
         * mod "doar sharpen") -> sarit -> scapam de 3x pow()/pixel. Altfel se aplica. */
        "\n#endif\n"
        "  if (uHdrProtect < 0.5 && uGradingActive > 0.5) {"
        "    col = col * uBrightness;"
        "    col = (col - 0.5) * uContrast + 0.5;"
        "    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));"
        "    col = mix(vec3(luma), col, uSaturation);"
        "    col = uHueMatrix * col;"
        "    col = pow(max(col, 0.0), vec3(1.0 / uGamma));"
        "  }"
        /* SDRD: multiplicator liniar pe imaginea FINALA (mecanismul original, confirmat vizual
         * corect ca luminozitate) - LEGAT de uTonemapMode, deci ruleaza DOAR pe pixeli care au
         * trecut prin conversia HDR->SDR reala. O sursa SDR nativa (uTonemapMode==0) nu poate fi
         * atinsa STRUCTURAL, indiferent de valoarea uSdrdBoost.
         * Knee - runda 3 (analiza 2026-09-13, Tema/PLANURI/SDRD-banding-vibrance-analiza-
         * runda3-2026-09-13.md). Runda 2 (norma pe canal maxim) a fost RESPINSA empiric: acelasi
         * scalar (mm/m) aplicat pe toate 3 canale face ca zgomotul de crominanta (tolerat de ochi)
         * sa moduleze luminanta de iesire (nu, nu-i tolerat) -> "blocuri in zonele de culoare".
         * Mecanism nou, 3 blocuri, fiecare rezolva un simptom distinct:
         * B1) Norma = LUMINANTA (Y=dot(col,LW), LW deja in scope de la sharpen) -> Y_iesire =
         *     f(Y_intrare) EXACT (suma LW=1) -> zero cuplaj crominanta->luminanta -> blocurile
         *     din zonele de culoare dispar STRUCTURAL, nu aproximativ.
         * B2) Desaturare DOAR CAT TREBUIE (k), nu totala: highlight-urile care tot depasesc 1.0
         *     dupa compresia pe Y (posibil pe culori saturate) vireaza progresiv spre neutru -
         *     comportamentul natural asteptat de la clipping - dar aterizeaza EXACT pe 1.0 (nu
         *     tăiat), fara sa piarda luminanta (Yc ramane neschimbat de blend, iar dot(Yc,LW)=Yc).
         *     Pixelii care oricum incap (m<=1) nu sunt atinsi (k=0).
         * B3) Dither +-0.5 cod: bugetul de coduri disponibile in banda comprimata e fix (aritmetic,
         *     universal, nu tine de norma aleasa) - dither-ul converteste treptele vizibile in
         *     zgomot sub prag. Hash simplu pe gl_FragCoord, doar aici, doar cand knee e activ.
         * uSdrdKneeOn==0 (implicit) -> blocul nici nu ruleaza, "col" ramane EXACT ca fara knee -
         * identitate structurala, nu aproximativa. Coeficientii Hermite (uSdrdKnee/InvD/A/B) sunt
         * NESCHIMBATI fata de runda 2 - aceeasi curba, aplicata acum pe Y in loc de max(R,G,B). */
        "\n#ifndef DAN_SIMPLE\n"
        "  if (uTonemapMode > 0.5) {"
        "    col *= uSdrdBoost;"
        "    if (uSdrdKneeOn > 0.5) {"
        "      float Y = dot(col, LW);"
        "      float t = clamp((Y - uSdrdKnee) * uSdrdKneeInvD, 0.0, 1.0);"
        "      float Yc = Y + t*t*(uSdrdKneeA + t*uSdrdKneeB);"
        "      col *= Yc / max(Y, 1e-6);"
        "      float m = max(max(col.r, col.g), col.b);"
        "      float k = clamp((m - 1.0) / max(m - Yc, 1e-6), 0.0, 1.0);"
        "      col = mix(col, vec3(Yc), k);"
        "      float dith = (fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5) * (1.0 / 255.0);"
        "      col += vec3(dith);"
        "    }"
        /* SDRD2: copie completa a blocului de mai sus, cu variabilele ei proprii. Doar una
         * dintre SDRD/SDRD2 e trimisa cu boost!=1.0 la un moment dat (aplicatia trimite ori
         * dan-sdrd-boost, ori dan-sdrd2-boost, niciodata ambele) - deci celalalt bloc ramane
         * un no-op exact (uSdrd*Boost=1.0, uSdrd*KneeOn=0), fara nicio interactiune intre ele. */
        "    col *= uSdrd2Boost;"
        "    if (uSdrd2KneeOn > 0.5) {"
        "      float Y2 = dot(col, LW);"
        "      float t2 = clamp((Y2 - uSdrd2Knee) * uSdrd2KneeInvD, 0.0, 1.0);"
        "      float Yc2 = Y2 + t2*t2*(uSdrd2KneeA + t2*uSdrd2KneeB);"
        "      col *= Yc2 / max(Y2, 1e-6);"
        "      float m2 = max(max(col.r, col.g), col.b);"
        "      float k2 = clamp((m2 - 1.0) / max(m2 - Yc2, 1e-6), 0.0, 1.0);"
        "      col = mix(col, vec3(Yc2), k2);"
        "      float dith2 = (fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5) * (1.0 / 255.0);"
        "      col += vec3(dith2);"
        "    }"
        "  }"
        "\n#endif\n"
        "  gl_FragColor = vec4(clamp(col, 0.0, 1.0), pix.a);"
        "}";

    char *code;
    if (asprintf(&code, template, tc->glsl_version, b_simple ? "#define DAN_SIMPLE\n" : "", tc->glsl_precision_header) < 0)
        return 0;
    GLuint fragment_shader = tc->vt->CreateShader(GL_FRAGMENT_SHADER);
    tc->vt->ShaderSource(fragment_shader, 1, (const char **) &code, NULL);
    tc->vt->CompileShader(fragment_shader);
    free(code);

    return fragment_shader;
}

vlc_module_begin ()
    set_description("Dan Player Universal - Android OpenGL image adjust converter")
    set_capability("glconv", 2)
    /* Dan (2026-11-22, 1B): gles2 cerut DOAR pentru conversia SDR/SDRD/SDRD2 ("Setari imagine
     * HW" oprit) -> filmele sigur SDR merg pe calea directa (vezi opengl/display.c, dan_hdr.h). */
    add_bool("dan-tonemap-only", false,
             "Dan gles2 doar pentru conversie",
             "Filmele sigur SDR ocolesc conversia (cale directa).", true)
    /* Dan (2026-12-23): "Utilizare OpenGL ES2" = "Numai SDR" (vezi opengl/display.c) */
    add_bool("dan-gles-sdr-only", false,
             "Dan gles2 numai SDR", "Filmele sigur SDR pe gles2, cele HDR pe afisajul original / PIP OpenGL.", true)
    add_bool("dan-adjust-sdr-skip", false,
             "Dan: filmele sigur SDR ocolesc dan_adjust",
             "Compozitor pe placa grafica + SDR/SDRD/SDRD2: filmul sigur SDR pe gles2 simplu.", true)
    /* Dan (2026-12-06): optiunea HDR "709" - filmul HDR desenat de gles2 cu formula PIP SDR (vlc_dan_pipsdr.h) pe ecran
     * intreg si in PIP (vezi opengl/display.c, converter_android.c). */
    add_bool("dan-709", false,
             "Dan 709", "Filmele HDR pe gles2 cu formula PIP SDR.", true)
    add_bool("dan-709-sdr-gles", false,
             "Dan 709 + compozitor", "Compozitor pe placa grafica: filmele SDR raman pe gles2 simplu.", true)
    add_bool("dan-hw-force4k", false, "Dan image functions up to 4K",
             "Functiile de imagine si la filmele 4K, prin gles2 (downscaling la marimea ferestrei)", true)
    add_integer("dan-hw-max-p", 2160, "Dan image functions max resolution",
             "Limita functiilor de imagine HW cu --dan-hw-force4k: rama 16:9 cu atatea linii (2160 = tot pana la 4K)", true)
    add_bool("dan-hw-max1080", false, "Dan image functions up to 1080p",
             "Filme peste 1080p pe afisajul original cand gles2 e cerut doar de functiile de imagine", true)
    add_bool("dan-hw-adjust", false,
             "Dan HW image adjust",
             "Activeaza procesarea imaginii pe calea HW (gles2 + dan_adjust).", true)
    /* Reglaje de imagine (RGB, in shader). Valori implicite = perfect neutre.
     * change_safe() -> ISCOMMAND -> setabile live (Pas 5, via libvlc_video_set_filter_float). */
    add_float_with_range("dan-hw-brightness", 1.0, 0.0, 2.0,
                         "Luminozitate HW", NULL, true)
        change_safe()
    add_float_with_range("dan-hw-contrast", 1.0, 0.0, 2.0,
                         "Contrast HW", NULL, true)
        change_safe()
    add_float_with_range("dan-hw-saturation", 1.0, 0.0, 3.0,
                         "Saturatie HW", NULL, true)
        change_safe()
    add_float_with_range("dan-hw-gamma", 1.0, 0.01, 10.0,
                         "Gamma HW", NULL, true)
        change_safe()
    add_float_with_range("dan-hw-hue", 0.0, -180.0, 180.0,
                         "Colorit HW (grade)", NULL, true)
        change_safe()
    add_float_with_range("dan-hw-sharpen-sigma", 0.0, 0.0, 6.0,
                         "Claritate HW (0 = oprit)", NULL, true)
        change_safe()
    /* Pas 2: algoritm claritate. 0 = Sigma (5-tap Laplacian), 1 = Unsharp mask uniform
     * (lumina liniara). Condus live din Kotlin (setVideoFilterFloat("dan-hw-sharpen-mode", n)). */
    add_float_with_range("dan-hw-sharpen-mode", 0.0, 0.0, 1.0,
                         "Algoritm claritate HW", NULL, true)
        change_safe()
    /* Dan: amount LumaSharpen HW (mode 1). Optiune nativa SEPARATA de "dan-hw-sharpen-sigma"
     * (Sigma, mode 0) - condusa live din Kotlin. Range 0..4.0 (slider dublat). */
    add_float_with_range("dan-hw-sharpen-ls", 0.0, 0.0, 4.0,
                         "LumaSharpen HW (0 = oprit)", NULL, true)
        change_safe()
    /* SONDĂ (Pas 1) - diagnostic, condus live din Kotlin (setVideoFilterFloat("dan-probe", n)).
     * 0 = randare normală; 1..5 = moduri de investigare a sampler-ului OES. Fără efect la 0. */
    add_float_with_range("dan-probe", 0.0, 0.0, 5.0,
                         "Dan probe (diagnostic)", NULL, true)
        change_safe()
    /* HDR->SDR tone-map. "dan-tonemap" (din meniul PLUS -> HDR -> SDR) = doar PERMISIUNE (0/1):
     * conversia se face DOAR daca sursa e detectata HDR (tc->fmt.transfer, corectat la sursa de
     * packetizer-ele hevc.c/av1.c). Filmele SDR nu sunt niciodata tone-mapped.
     * NOTA: PQ verificat pe device; HLG NETESTAT inca. */
    add_float_with_range("dan-tonemap", 0.0, 0.0, 2.0,
                         "Dan HDR->SDR tone-map: permisiune (>=1 = converteste daca sursa e HDR)", NULL, true)
        change_safe()
    /* Override DIAGNOSTIC (nu solutie finala): -1 auto (dupa detectie) / 0 off / 1 PQ / 2 HLG. */
    add_float_with_range("dan-tonemap-force", -1.0, -1.0, 2.0,
                         "Dan tone-map FORCE (diagnostic; -1=auto)", NULL, true)
        change_safe()
    add_float_with_range("dan-tonemap-peak", 10.0, 1.0, 100.0,
                         "Dan tone-map varf (x100 niti)", NULL, true)
        change_safe()
    add_float_with_range("dan-tonemap-outgamma", 2.2, 1.0, 3.0,
                         "Dan tone-map gamma iesire", NULL, true)
        change_safe()
    /* Implicit 1.0 = conversie completa BT.2020->709 in lumina liniara (ca pe calea SW /
     * libplacebo). Daca sampler-ul OES aplica deja o matrice ~709, se scade catre 0. */
    add_float_with_range("dan-tonemap-gamutsoft", 1.0, 0.0, 1.0,
                         "Dan tone-map BT.2020->709 (0..1)", NULL, true)
        change_safe()
    /* Protectie HDR: cand sursa e HDR si NU convertim -> sharpen + grading OFF (nu alteram HDR).
     * Override DIAGNOSTIC: -1 auto / 0 off / 1 protejeaza mereu. */
    add_float_with_range("dan-hw-protect-force", -1.0, -1.0, 1.0,
                         "Dan HDR protect FORCE (diagnostic; -1=auto)", NULL, true)
        change_safe()
    /* SDRD (meniul PLUS -> HDR / Setari -> HDR): copie mai luminoasa a SDR. 1.0 implicit =
     * neutru (identic SDR). Aplicatia trimite 1.4 DOAR cand userul alege explicit "SDRD" -
     * "SDR"/"HDR" raman complet neatinse. Multiplicator FINAL pe culoare (confirmat vizual
     * corect ca aspect de luminozitate), dar aplicat DOAR cand "if (uTonemapMode > 0.5)"
     * (langa gl_FragColor) - deci nu poate atinge STRUCTURAL o sursa SDR nativa. */
    add_float_with_range("dan-sdrd-boost", 1.0, 1.0, 2.0,
                         "Dan SDRD - multiplicator final pe culoare, doar cand tonemap>0.5 (1.0 = neutru)", NULL, true)
        change_safe()
    /* SDRD knee (analiza 2026-09-13, Tema/PLANURI/SDRD-highlight-rolloff-analiza-2026-09-13.md):
     * comprimare progresiva a highlight-urilor DUPA dan-sdrd-boost, in acelasi shader/bloc de
     * tonemap - NU un filtru separat. 1.0 (implicit) = SENTINEL "dezactivat" - blocul din shader
     * nici nu ruleaza (uSdrdKneeOn=0), rezultat identic bit-cu-bit cu varianta fara knee. Sub 1.0,
     * pragul se clampeaza automat la (3-boost)/2 - peste asta curba s-ar inversa (artefact),
     * vezi analiza. change_safe() -> reglabil live, fara restart de instanta. */
    add_float_with_range("dan-sdrd-knee", 1.0, 0.60, 1.00,
                         "Dan SDRD - prag knee highlight, 1.0 = dezactivat", NULL, true)
        change_safe()
    /* SDRD2: copie completa, independenta a "dan-sdrd-boost"/"dan-sdrd-knee" de mai sus, cu
     * propriile chei de instanta - separat activabila din meniul HDR / Setari (optiunea
     * "SDRD2"), pentru testare fara a atinge SDRD. Acelasi mecanism, aceleasi limite. */
    add_float_with_range("dan-sdrd2-boost", 1.0, 1.0, 2.0,
                         "Dan SDRD2 - multiplicator final pe culoare, doar cand tonemap>0.5 (1.0 = neutru)", NULL, true)
        change_safe()
    add_float_with_range("dan-sdrd2-knee", 1.0, 0.60, 1.00,
                         "Dan SDRD2 - prag knee highlight, 1.0 = dezactivat", NULL, true)
        change_safe()
    set_callbacks(Open, Close)
    set_category(CAT_VIDEO)
    set_subcategory(SUBCAT_VIDEO_VOUT)
vlc_module_end ()
