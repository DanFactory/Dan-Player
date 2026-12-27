/*****************************************************************************
 * mediacodec.c: Video decoder module using the Android MediaCodec API
 *****************************************************************************
 * Copyright (C) 2012 Martin Storsjo
 *
 * Authors: Martin Storsjo <martin@martin.st>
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

/*****************************************************************************
 * Preamble
 *****************************************************************************/
#ifdef HAVE_CONFIG_H
# include "config.h"
#endif

#include <stdint.h>
#include <assert.h>

#include <vlc_common.h>
#include <vlc_aout.h>
#include <vlc_plugin.h>
#include <vlc_codec.h>
#include <vlc_block_helper.h>
#include <vlc_memory.h>
#include <vlc_timestamp_helper.h>
#include <vlc_threads.h>
#include <vlc_bits.h>

#include "mediacodec.h"
#include "dan_hw_profile_mem.h"   /* Dan (2026-12-05, H264) */
#include "../codec/hxxx_helper.h"
#include <OMX_Core.h>
#include <OMX_Component.h>
#include "omxil_utils.h"
#include "../../video_output/android/display.h"
#include "../../video_output/opengl/dan_hdr.h"
#include "../../packetizer/av1_obu.h"
#include "dan_vp9_hdr.h"   /* Dan (2026-12-16, varianta E): VP9 HDR/SDR din primul cadru-cheie - functia comuna */

#define BLOCK_FLAG_CSD (0x01 << BLOCK_FLAG_PRIVATE_SHIFT)

#define DECODE_FLAG_RESTART (0x01)
#define DECODE_FLAG_DRAIN (0x02)
/**
 * Callback called when a new block is processed from DecodeBlock.
 * It returns -1 in case of error, 0 if block should be dropped, 1 otherwise.
 */
typedef int (*dec_on_new_block_cb)(decoder_t *, block_t **);

/**
 * Callback called when decoder is flushing.
 */
typedef void (*dec_on_flush_cb)(decoder_t *);

/**
 * Callback called when DecodeBlock try to get an output buffer (pic or block).
 * It returns -1 in case of error, or the number of output buffer returned.
 */
typedef int (*dec_process_output_cb)(decoder_t *, mc_api_out *, picture_t **,
                                     block_t **);

struct decoder_sys_t
{
    mc_api api;

    /* Codec Specific Data buffer: sent in DecodeBlock after a start or a flush
     * with the BUFFER_FLAG_CODEC_CONFIG flag.*/
    #define MAX_CSD_COUNT 3
    block_t *pp_csd[MAX_CSD_COUNT];
    size_t i_csd_count;
    size_t i_csd_send;

    bool b_has_format;

    int64_t i_preroll_end;
    int     i_quirks;

    /* Specific Audio/Video callbacks */
    dec_on_new_block_cb     pf_on_new_block;
    dec_on_flush_cb         pf_on_flush;
    dec_process_output_cb   pf_process_output;

    vlc_mutex_t     lock;
    vlc_thread_t    out_thread;
    /* Cond used to signal the output thread */
    vlc_cond_t      cond;
    /* Cond used to signal the decoder thread */
    vlc_cond_t      dec_cond;
    /* Set to true by pf_flush to signal the output thread to flush */
    bool            b_flush_out;
    /* If true, the output thread will start to dequeue output pictures */
    bool            b_output_ready;
    /* If true, the first input block was successfully dequeued */
    bool            b_input_dequeued;
    bool            b_aborted;
    bool            b_drained;
    bool            b_adaptive;
    int             i_decode_flags;
    /* Dan (2026-12-05, H264): decodor HW ales desi NU declara profilul ("nedeclarat = se incearca") */
    bool            b_dan_forced;
    bool            b_dan_forced_ok;
    vlc_tick_t      i_dan_forced_t0;
    int             i_dan_forced_profile;

    union
    {
        struct
        {
            void *p_surface, *p_jsurface;
            unsigned i_angle;
            unsigned i_input_width, i_input_height;
            unsigned int i_stride, i_slice_height;
            int i_pixel_format;
            struct hxxx_helper hh;
            /* stores the inflight picture for each output buffer or NULL */
            picture_sys_t** pp_inflight_pictures;
            unsigned int i_inflight_pictures;
            timestamp_fifo_t *timestamp_fifo;
            int i_mpeg_dar_num, i_mpeg_dar_den;
            bool b_dan_dv_stripped; /* Dan: log o singura data / film */
            /* Dan (2026-11-30): asteptarea cadrului-cheie la pornire / dupa golire (DanBlockIsKey) */
            bool b_dan_kf_enabled; /* bifa "PIP SDR" (:dan-kf-wait) */
            bool b_dan_wait_kf;
            unsigned i_dan_kf_dropped;
            /* Dan (2026-12-16, varianta E): VP9 fara culori in container, in fereastra PIP OpenGL - primul cadru-cheie
             * citit (dan_vp9_hdr.h); b_dan_vp9_sdr = fluxul spune SIGUR SDR; b_dan_vp9_redecided = cererea de
             * redecizie a afisajului facuta (o singura data / decodor) */
            bool b_dan_vp9_checked;
            bool b_dan_vp9_sdr;
            bool b_dan_vp9_redecided;
            /* Dan (2026-12-23, G3): VP9 fara culori in container + Setari imagine HW - primul cadru-cheie citit si pentru
             * dovada de HDR, pe orice drum (in afara ferestrei PIP OpenGL) */
            bool b_dan_hdr_note;        /* Dan (2026-12-27): film VP9 cu "hdr-static-info" in container */
            bool b_dan_hdr_note_sent;   /* ... trimis decodorului pornit acum (nu si in fereastra PIP OpenGL) */
            bool b_dan_vp9_hdr_checked;
        } video;
        struct {
            date_t i_end_date;
            int i_channels;
            bool b_extract;
            /* Some audio decoders need a valid channel count */
            bool b_need_channels;
            int pi_extraction[AOUT_CHAN_MAX];
        } audio;
    };
};

/*****************************************************************************
 * Local prototypes
 *****************************************************************************/
static int  OpenDecoderJni(vlc_object_t *);
static int  OpenDecoderNdk(vlc_object_t *);
static void CleanDecoder(decoder_t *);
static void CloseDecoder(vlc_object_t *);

static int Video_OnNewBlock(decoder_t *, block_t **);
static int VideoHXXX_OnNewBlock(decoder_t *, block_t **);
static int VideoMPEG2_OnNewBlock(decoder_t *, block_t **);
static int VideoVC1_OnNewBlock(decoder_t *, block_t **);
static void Video_OnFlush(decoder_t *);
static int Video_ProcessOutput(decoder_t *, mc_api_out *, picture_t **,
                               block_t **);
static int DecodeBlock(decoder_t *, block_t *);

static int Audio_OnNewBlock(decoder_t *, block_t **);
static void Audio_OnFlush(decoder_t *);
static int Audio_ProcessOutput(decoder_t *, mc_api_out *, picture_t **,
                               block_t **);

static void DecodeFlushLocked(decoder_t *);
static void DecodeFlush(decoder_t *);
static void StopMediaCodec(decoder_t *);
static void *OutThread(void *);

static void InvalidateAllPictures(decoder_t *);
static void RemoveInflightPictures(decoder_t *);

/*****************************************************************************
 * Module descriptor
 *****************************************************************************/
#define DIRECTRENDERING_TEXT "Android direct rendering"
#define DIRECTRENDERING_LONGTEXT \
    "Enable Android direct rendering using opaque buffers."

#define MEDIACODEC_AUDIO_TEXT "Use MediaCodec for audio decoding"
#define MEDIACODEC_AUDIO_LONGTEXT "Still experimental."

#define MEDIACODEC_TUNNELEDPLAYBACK_TEXT "Use a tunneled surface for playback"

#define CFG_PREFIX "mediacodec-"

vlc_module_begin ()
    set_description("Video decoder using Android MediaCodec via NDK")
    set_category(CAT_INPUT)
    set_subcategory(SUBCAT_INPUT_VCODEC)
    set_section(N_("Decoding"), NULL)
    set_capability("video decoder", 0) /* Only enabled via commandline arguments */
    add_bool(CFG_PREFIX "dr", true,
             DIRECTRENDERING_TEXT, DIRECTRENDERING_LONGTEXT, true)
    add_bool(CFG_PREFIX "audio", false,
             MEDIACODEC_AUDIO_TEXT, MEDIACODEC_AUDIO_LONGTEXT, true)
    add_bool(CFG_PREFIX "tunneled-playback", false,
             MEDIACODEC_TUNNELEDPLAYBACK_TEXT, NULL, true)
    /* Dan (2026-11-22): Criterii redare pe pixeli, decise aici (vezi DanCriteriaWantsSW) */
    add_string("dan-hw-thresholds", NULL, "Dan HW thresholds", "Praguri HW/SW pe pixeli per codec", true)
    add_bool("dan-hw-override", false, "Dan HW override", "HW fortat manual (ignora pragurile)", true)
    /* Dan (2026-11-25): bifa "Daca HW nu suporta rezolutia -> SW" (vezi MediaCodec_DanSizeSupported) */
    add_bool("dan-hw-size-check", false, "Dan HW size check", "Decodor HW care nu suporta rezolutia -> SW", true)
    /* Dan (2026-11-30): bifa "PIP SDR" - asteptarea cadrului-cheie (vezi DanBlockIsKey); bifa oprita = nimic */
    add_bool("dan-kf-wait", false, "Dan keyframe wait", "Decodorul HW porneste de la cadrul-cheie", true)
    set_callbacks(OpenDecoderNdk, CloseDecoder)
    add_shortcut("mediacodec_ndk")
    add_submodule ()
        set_capability("audio decoder", 0)
        set_callbacks(OpenDecoderNdk, CloseDecoder)
        add_shortcut("mediacodec_ndk")
    add_submodule ()
        set_description("Video decoder using Android MediaCodec via JNI")
        set_capability("video decoder", 0)
        set_callbacks(OpenDecoderJni, CloseDecoder)
        add_shortcut("mediacodec_jni")
    add_submodule ()
        set_capability("audio decoder", 0)
        set_callbacks(OpenDecoderJni, CloseDecoder)
        add_shortcut("mediacodec_jni")
vlc_module_end ()

static void CSDFree(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    for (unsigned int i = 0; i < p_sys->i_csd_count; ++i)
        block_Release(p_sys->pp_csd[i]);
    p_sys->i_csd_count = 0;
}

/* Init the p_sys->p_csd that will be sent from DecodeBlock */
static void CSDInit(decoder_t *p_dec, block_t *p_blocks, size_t i_count)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    assert(i_count <= MAX_CSD_COUNT);

    CSDFree(p_dec);

    for (size_t i = 0; i < i_count; ++i)
    {
        assert(p_blocks != NULL);
        p_sys->pp_csd[i] = p_blocks;
        p_sys->pp_csd[i]->i_flags = BLOCK_FLAG_CSD;
        p_blocks = p_blocks->p_next;
        p_sys->pp_csd[i]->p_next = NULL;
    }

    p_sys->i_csd_count = i_count;
    p_sys->i_csd_send = 0;
}

static int CSDDup(decoder_t *p_dec, const void *p_buf, size_t i_buf)
{
    block_t *p_block = block_Alloc(i_buf);
    if (!p_block)
        return VLC_ENOMEM;
    memcpy(p_block->p_buffer, p_buf, i_buf);

    CSDInit(p_dec, p_block, 1);
    return VLC_SUCCESS;
}

static void HXXXInitSize(decoder_t *p_dec, bool *p_size_changed)
{
    if (p_size_changed)
    {
        decoder_sys_t *p_sys = p_dec->p_sys;
        struct hxxx_helper *hh = &p_sys->video.hh;
        unsigned i_w, i_h, i_vw, i_vh;
        hxxx_helper_get_current_picture_size(hh, &i_w, &i_h, &i_vw, &i_vh);

        *p_size_changed = (i_w != p_sys->video.i_input_width
                        || i_h != p_sys->video.i_input_height);
        p_sys->video.i_input_width = i_w;
        p_sys->video.i_input_height = i_h;
        /* fmt_out video size will be updated by mediacodec output callback */
    }
}

/* Fill the p_sys->p_csd struct with H264 Parameter Sets */
/* Dan Player Universal (2026-11-21) - transferul HDR citit din FLUXUL video.
 * Containerul (MP4/MKV) tace adesea, iar unele decodoare raporteaza SDR pentru un flux PQ ->
 * conversia SDR/SDRD/SDRD2 din `dan_adjust` nu pornea (imagine cenusie). Fluxul insusi (SPS la
 * H.264/HEVC, sequence header la AV1) e sursa care nu depinde de container sau de box.
 * Publicam DOAR in variabila separata "dan-bs-transfer" (6=ST2084, 8=HLG, 0=altceva), citita
 * de `dan_adjust` numai cand containerul si decodorul n-au spus HDR. Nu atinge configurarea
 * MediaCodec, fmt_out, dan-hdr-kind sau alegerea vout-ului. Resetata la fiecare deschidere. */
#define DAN_BS_TRANSFER_VAR "dan-bs-transfer"

static void DanBsTransferPublish(decoder_t *p_dec, video_transfer_func_t xfer)
{
    const int i_val = (xfer == TRANSFER_FUNC_SMPTE_ST2084 || xfer == TRANSFER_FUNC_HLG)
                    ? (int) xfer : 0;
    vlc_object_t *p_root = VLC_OBJECT(p_dec->obj.libvlc);
    if (var_Type(p_root, DAN_BS_TRANSFER_VAR) == 0)
        var_Create(p_root, DAN_BS_TRANSFER_VAR, VLC_VAR_INTEGER);
    var_SetInteger(p_root, DAN_BS_TRANSFER_VAR, i_val);
    if (i_val != 0)
        msg_Dbg(p_dec, "dan HDR: transfer din flux = %d", i_val);
}

static void DanBsTransferFromHxxx(decoder_t *p_dec)
{
    video_color_primaries_t prim;
    video_transfer_func_t xfer;
    video_color_space_t space;
    bool b_full;
    if (hxxx_helper_get_colorimetry(&p_dec->p_sys->video.hh,
                                    &prim, &xfer, &space, &b_full) == VLC_SUCCESS)
        DanBsTransferPublish(p_dec, xfer);
}

static void DanBsTransferFromAV1Extra(decoder_t *p_dec)
{
    /* av1C: 4 octeti antet + configOBUs (acelasi format ca in packetizer/av1.c) */
    if (p_dec->fmt_in.i_extra <= 4 || !p_dec->fmt_in.p_extra)
        return;
    AV1_OBU_iterator_ctx_t it;
    AV1_OBU_iterator_init(&it, (const uint8_t *)p_dec->fmt_in.p_extra + 4,
                          p_dec->fmt_in.i_extra - 4);
    const uint8_t *p_obu;
    size_t i_obu;
    while (AV1_OBU_iterate_next(&it, &p_obu, &i_obu))
    {
        if (AV1_OBUGetType(p_obu) != AV1_OBU_SEQUENCE_HEADER)
            continue;
        av1_OBU_sequence_header_t *p_seq = AV1_OBU_parse_sequence_header(p_obu, i_obu);
        if (!p_seq)
            break;
        video_color_primaries_t prim;
        video_transfer_func_t xfer;
        video_color_space_t space;
        bool b_full;
        if (AV1_get_colorimetry(p_seq, &prim, &xfer, &space, &b_full))
            DanBsTransferPublish(p_dec, xfer);
        AV1_release_sequence_header(p_seq);
        break;
    }
}

/* Dan Player Universal (2026-11-22, 1B) - e filmul SIGUR SDR? Citit la deschidere, INAINTE de
 * crearea afisarii (opengl/display.c alege calea pe baza lui). Sigur SDR =
 *  - codec care nu poate purta HDR (MPEG-1/2, MPEG-4 part 2, H.263, VC-1/WMV3), sau
 *  - H.264/HEVC/AV1 cu parametrii fluxului cititi din extradata si fara PQ/HLG/BT.2020
 *    (HDR10/HLG sunt semnalate obligatoriu in parametrii fluxului).
 * Containerul care spune HDR => niciodata sigur SDR. Orice altceva (VP9, flux fara
 * parametri in container, citire esuata) => nesigur => gles2, exact ca inainte. */
static bool DanXpsIsSdr(video_color_primaries_t prim, video_transfer_func_t xfer)
{
    return !dan_hdr_kind_wide(dan_hdr_classify(xfer, prim));
}

/* Dan (2026-12-27): culorile HDR scrise in FLUX, aflate INAINTE de alegerea drumului (HDR gasit oriunde = HDR).
 * Se retine perechea cu tipul cel mai inalt (SDR gama larga < HLG < PQ). */
static void DanStreamHdrKeep(video_color_primaries_t prim, video_transfer_func_t xfer,
                             video_color_primaries_t *p_prim, video_transfer_func_t *p_xfer)
{
    if (dan_hdr_classify(xfer, prim) > dan_hdr_classify(*p_xfer, *p_prim))
    {
        *p_prim = prim;
        *p_xfer = xfer;
    }
}

static int DanSrcSdrFromHxxx(decoder_t *p_dec, video_color_primaries_t *p_prim,
                             video_transfer_func_t *p_xfer)
{
    if (p_dec->fmt_in.i_extra <= 0 || !p_dec->fmt_in.p_extra)
        return 0;
    struct hxxx_helper hh;
    hxxx_helper_init(&hh, VLC_OBJECT(p_dec), p_dec->fmt_in.i_codec, false);
    int i_sure = 0;
    if (hxxx_helper_set_extra(&hh, p_dec->fmt_in.p_extra, p_dec->fmt_in.i_extra)
        == VLC_SUCCESS)
    {
        bool b_any_sps = false, b_any_hdr = false;
        video_color_primaries_t prim;
        video_transfer_func_t xfer;
        video_color_space_t space;
        bool b_full;
        if (p_dec->fmt_in.i_codec == VLC_CODEC_H264)
        {
            for (size_t i = 0; i < ARRAY_SIZE(hh.h264.sps_list); i++)
            {
                const h264_sequence_parameter_set_t *p_sps = hh.h264.sps_list[i].h264_sps;
                if (!p_sps)
                    continue;
                b_any_sps = true;
                if (h264_get_colorimetry(p_sps, &prim, &xfer, &space, &b_full)
                 && !DanXpsIsSdr(prim, xfer))
                {
                    b_any_hdr = true;
                    DanStreamHdrKeep(prim, xfer, p_prim, p_xfer);
                }
            }
        }
        else
        {
            for (size_t i = 0; i < ARRAY_SIZE(hh.hevc.sps_list); i++)
            {
                const hevc_sequence_parameter_set_t *p_sps = hh.hevc.sps_list[i].hevc_sps;
                if (!p_sps)
                    continue;
                b_any_sps = true;
                if (hevc_get_colorimetry(p_sps, &prim, &xfer, &space, &b_full)
                 && !DanXpsIsSdr(prim, xfer))
                {
                    b_any_hdr = true;
                    DanStreamHdrKeep(prim, xfer, p_prim, p_xfer);
                }
            }
        }
        i_sure = (b_any_sps && !b_any_hdr) ? 1 : 0;
    }
    hxxx_helper_clean(&hh);
    return i_sure;
}

static int DanSrcSdrFromAV1Extra(decoder_t *p_dec, video_color_primaries_t *p_prim,
                                 video_transfer_func_t *p_xfer)
{
    if (p_dec->fmt_in.i_extra <= 4 || !p_dec->fmt_in.p_extra)
        return 0;
    AV1_OBU_iterator_ctx_t it;
    AV1_OBU_iterator_init(&it, (const uint8_t *)p_dec->fmt_in.p_extra + 4,
                          p_dec->fmt_in.i_extra - 4);
    const uint8_t *p_obu;
    size_t i_obu;
    while (AV1_OBU_iterate_next(&it, &p_obu, &i_obu))
    {
        if (AV1_OBUGetType(p_obu) != AV1_OBU_SEQUENCE_HEADER)
            continue;
        av1_OBU_sequence_header_t *p_seq = AV1_OBU_parse_sequence_header(p_obu, i_obu);
        if (!p_seq)
            return 0;
        video_color_primaries_t prim;
        video_transfer_func_t xfer;
        video_color_space_t space;
        bool b_full;
        int i_sure = 1; /* sequence header citit, fara descriere de culoare => SDR */
        if (AV1_get_colorimetry(p_seq, &prim, &xfer, &space, &b_full)
         && !DanXpsIsSdr(prim, xfer))
        {
            i_sure = 0;
            DanStreamHdrKeep(prim, xfer, p_prim, p_xfer);
        }
        AV1_release_sequence_header(p_seq);
        return i_sure;
    }
    return 0;
}

/*
 * Dan (2026-11-30): ASTEPTAREA CADRULUI-CHEIE - universala, nu depinde de chip (MediaTek/Amlogic/Rockchip/NVIDIA).
 * Decodorul HW pornit la MIJLOCUL filmului (PIP gles2 <-> ecran intreg: pista video repornita) primea intai cadre
 * ne-cheie: unele decodoare le sar singure, altele dau eroare fatala (dovedit Streamer 30.11: AV1/VP9 MediaTek ->
 * mediacodec-failed -> SW pana la final). Regula, la fel pe orice box: dupa pornire / golire, decodorul primeste date
 * abia de la primul cadru-cheie. Sunetul nu e atins (fara salt). Pornire normala / salt: primul bloc e deja cheie.
 * Recunoastere: marcajul containerului (MKV: BLOCK_FLAG_TYPE_I), altfel citit din cadru (H.264, HEVC, AV1, VP9,
 * MPEG-2). Necunoscut -> nu se asteapta (ca pana acum). Plasa: dupa DAN_KF_MAX_DROP blocuri fara cheie -> fara asteptare.
 */
#define DAN_KF_MAX_DROP 300

/* cititor de biti pt. antete (exp-Golomb la H.264) */
typedef struct { const uint8_t *p; size_t n, bit; } dan_bits_t;
static int DanBit(dan_bits_t *b)
{
    if (b->bit >= b->n * 8) return -1;
    int v = (b->p[b->bit >> 3] >> (7 - (b->bit & 7))) & 1;
    b->bit++;
    return v;
}
static int DanUe(dan_bits_t *b)
{
    int zeros = 0, v;
    while ((v = DanBit(b)) == 0) if (++zeros > 31) return -1;
    if (v < 0) return -1;
    unsigned val = 0;
    for (int i = 0; i < zeros; i++) { v = DanBit(b); if (v < 0) return -1; val = (val << 1) | (unsigned)v; }
    return (int)((1u << zeros) - 1 + val);
}

/* NAL-urile unui bloc H.264/HEVC: Annex B (00 00 01) sau cu lungime pe 4 octeti (MP4/MKV). cb: 1 = cheie, 0 = ne-cheie,
 * -1 = continua cautarea. Intoarce rezultatul primului NAL hotarator, sau -1. */
static int DanNalWalk(const uint8_t *p, size_t n, bool annexb, int (*cb)(const uint8_t *, size_t))
{
    size_t i = 0;
    while (i < n)
    {
        size_t start, end;
        if (annexb)
        {
            while (i + 3 <= n && !(p[i] == 0 && p[i + 1] == 0 && p[i + 2] == 1)) i++;
            if (i + 3 > n) break;
            start = i + 3;
            end = start;
            while (end + 3 <= n && !(p[end] == 0 && p[end + 1] == 0 && (p[end + 2] == 1 || p[end + 2] == 0))) end++;
            if (end + 3 > n) end = n;
            i = end;
        }
        else
        {
            if (i + 4 > n) break;
            size_t len = ((size_t)p[i] << 24) | ((size_t)p[i + 1] << 16) | ((size_t)p[i + 2] << 8) | p[i + 3];
            start = i + 4;
            if (len == 0 || start + len > n) return -1;
            end = start + len;
            i = end;
        }
        if (end > start)
        {
            int r = cb(p + start, end - start);
            if (r >= 0) return r;
        }
    }
    return -1;
}

static int DanH264Nal(const uint8_t *nal, size_t n)
{
    const int type = nal[0] & 0x1f;
    if (type == 5) return 1;                       /* IDR */
    if (type != 1) return -1;                      /* SPS/PPS/SEI/AUD: cauta mai departe */
    dan_bits_t b = { nal + 1, n - 1, 0 };          /* felie ne-IDR: I/SI = cheie (GOP deschis) */
    if (DanUe(&b) < 0) return -1;                  /* first_mb_in_slice */
    const int st = DanUe(&b);
    if (st < 0) return -1;
    return (st % 5 == 2 || st % 5 == 4) ? 1 : 0;
}

static int DanHevcNal(const uint8_t *nal, size_t n)
{
    if (n < 2) return -1;
    const int type = (nal[0] >> 1) & 0x3f;
    if (type >= 16 && type <= 23) return 1;        /* IRAP: IDR/CRA/BLA */
    if (type <= 9) return 0;                       /* felie ne-cheie */
    return -1;                                     /* VPS/SPS/PPS/SEI/AUD */
}

/* AV1: primii biti ai antetului de cadru, cititi direct (cititorul complet al VLC cere starea cadrelor anterioare si,
 * la un cadru din mijlocul filmului, intorcea "nu stiu" - dovedit Streamer 30.11, Redwoods). Antet OBU: tip, extensie,
 * marime (leb128); apoi show_existing_frame (1 bit) si frame_type (2 biti: 0 KEY, 2 INTRA_ONLY). */
static int DanAV1IsKey(const uint8_t *p, size_t n)
{
    AV1_OBU_iterator_ctx_t it;
    AV1_OBU_iterator_init(&it, p, n);
    const uint8_t *p_obu;
    size_t i_obu;
    while (AV1_OBU_iterate_next(&it, &p_obu, &i_obu))
    {
        const enum av1_obu_type_e type = AV1_OBUGetType(p_obu);
        if ((type != AV1_OBU_FRAME && type != AV1_OBU_FRAME_HEADER) || !AV1_OBUIsBaseLayer(p_obu, i_obu))
            continue;
        size_t hdr = 1 + ((p_obu[0] >> 2) & 1);              /* antet + extensie */
        if ((p_obu[0] >> 1) & 1)                              /* obu_has_size_field: leb128 */
        {
            for (int i = 0; i < 8; i++)
            {
                if (hdr >= i_obu) return -1;
                if (!(p_obu[hdr++] & 0x80)) break;
            }
        }
        if (hdr >= i_obu) return -1;
        const uint8_t b = p_obu[hdr];
        if (b & 0x80) return 0;                               /* show_existing_frame */
        const int ft = (b >> 5) & 3;
        return (ft == 0 || ft == 2) ? 1 : 0;
    }
    return -1;
}

static int DanVP9IsKey(const uint8_t *p, size_t n)
{
    if (n < 1) return -1;
    dan_bits_t b = { p, n, 0 };
    const int m1 = DanBit(&b), m0 = DanBit(&b);   /* frame_marker = 2 */
    if (m1 != 1 || m0 != 0) return -1;
    const int pl = DanBit(&b), ph = DanBit(&b);   /* profile_low_bit, profile_high_bit */
    if (pl < 0 || ph < 0) return -1;
    if (((ph << 1) | pl) == 3) DanBit(&b);        /* reserved_zero */
    if (DanBit(&b) == 1) return 0;                 /* show_existing_frame */
    const int frame_type = DanBit(&b);
    return frame_type < 0 ? -1 : (frame_type == 0 ? 1 : 0);
}

static int DanMpeg2IsKey(const uint8_t *p, size_t n)
{
    for (size_t i = 0; i + 5 < n; i++)
        if (p[i] == 0 && p[i + 1] == 0 && p[i + 2] == 1 && p[i + 3] == 0x00)
        {
            const int type = (p[i + 5] >> 3) & 0x7; /* picture_coding_type */
            return type == 1 ? 1 : (type ? 0 : -1);
        }
    return -1;
}

/* 1 = bloc cu cadru-cheie, 0 = fara, -1 = nu se poate sti */
static int DanBlockIsKey(decoder_t *p_dec, const block_t *p_block)
{
    if (p_block->i_flags & BLOCK_FLAG_TYPE_I)
        return 1;
    const uint8_t *p = p_block->p_buffer;
    const size_t n = p_block->i_buffer;
    /* avcC/hvcC in extradata (primul octet = 1) -> NAL-uri cu lungime pe 4 octeti (MP4/MKV); altfel Annex B */
    const bool annexb = !(p_dec->fmt_in.i_extra > 0 && p_dec->fmt_in.p_extra
                          && ((const uint8_t *)p_dec->fmt_in.p_extra)[0] == 1);
    switch (p_dec->fmt_in.i_codec)
    {
    case VLC_CODEC_H264: return DanNalWalk(p, n, annexb, DanH264Nal);
    case VLC_CODEC_HEVC: return DanNalWalk(p, n, annexb, DanHevcNal);
    case VLC_CODEC_AV1:  return DanAV1IsKey(p, n);
    case VLC_CODEC_VP9:  return DanVP9IsKey(p, n);
    case VLC_CODEC_MPGV:
    case VLC_CODEC_MP2V: return DanMpeg2IsKey(p, n);
    default:             return -1;
    }
}

/* p_prim / p_xfer: culorile HDR din flux, cand containerul nu le spune (altfel raman UNDEF) */
static void DanSrcSdrPublish(decoder_t *p_dec, video_color_primaries_t *p_prim,
                             video_transfer_func_t *p_xfer)
{
    *p_prim = COLOR_PRIMARIES_UNDEF;
    *p_xfer = TRANSFER_FUNC_UNDEF;
    int i_sure = 0;
    const video_format_t *v = &p_dec->fmt_in.video;
    if (DanXpsIsSdr(v->primaries, v->transfer))
    {
        switch (p_dec->fmt_in.i_codec)
        {
        case VLC_CODEC_MPGV:
        case VLC_CODEC_MP2V:
        case VLC_CODEC_MP4V:
        case VLC_CODEC_H263:
        case VLC_CODEC_VC1:
        case VLC_CODEC_WMV3:
            i_sure = 1;
            break;
        case VLC_CODEC_H264:
        case VLC_CODEC_HEVC:
            i_sure = DanSrcSdrFromHxxx(p_dec, p_prim, p_xfer);
            break;
        case VLC_CODEC_AV1:
            i_sure = DanSrcSdrFromAV1Extra(p_dec, p_prim, p_xfer);
            break;
        case VLC_CODEC_VP9:
            /* Dan (2026-11-22): la VP9 fluxul NU poarta transferul (PQ/HLG); singura sursa e
             * containerul (vpcC / Colour) - aceeasi pe care o foloseste si recunoasterea HDR.
             * Container care spune EXPLICIT un transfer SDR (si nu BT.2020, verificat mai sus)
             * => sigur SDR. Fara informatie in container => nesigur => conversie, ca inainte. */
            if (v->transfer != TRANSFER_FUNC_UNDEF)
                i_sure = 1;
            break;
        default:
            break;
        }
    }
    dan_var_set_int(VLC_OBJECT(p_dec->obj.libvlc), DAN_SRC_SDR_VAR, i_sure);
    msg_Dbg(p_dec, "dan SDR direct: sursa sigur SDR = %d", i_sure);
}

static int H264SetCSD(decoder_t *p_dec, bool *p_size_changed)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    struct hxxx_helper *hh = &p_sys->video.hh;
    assert(hh->h264.i_sps_count > 0 || hh->h264.i_pps_count > 0);

    block_t *p_spspps_blocks = h264_helper_get_annexb_config(hh);

    if (p_spspps_blocks != NULL)
        CSDInit(p_dec, p_spspps_blocks, 2);

    DanBsTransferFromHxxx(p_dec);
    HXXXInitSize(p_dec, p_size_changed);

    return VLC_SUCCESS;
}

/* Fill the p_sys->p_csd struct with HEVC Parameter Sets */
static int HEVCSetCSD(decoder_t *p_dec, bool *p_size_changed)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    struct hxxx_helper *hh = &p_sys->video.hh;

    assert(hh->hevc.i_vps_count > 0 || hh->hevc.i_sps_count > 0 ||
           hh->hevc.i_pps_count > 0 );

    block_t *p_xps_blocks = hevc_helper_get_annexb_config(hh);
    if (p_xps_blocks != NULL)
    {
        block_t *p_monolith = block_ChainGather(p_xps_blocks);
        if (p_monolith == NULL)
        {
            block_ChainRelease(p_xps_blocks);
            return VLC_ENOMEM;
        }
        CSDInit(p_dec, p_monolith, 1);
    }

    DanBsTransferFromHxxx(p_dec);
    HXXXInitSize(p_dec, p_size_changed);
    return VLC_SUCCESS;
}

static int ParseVideoExtraH264(decoder_t *p_dec, uint8_t *p_extra, int i_extra)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    struct hxxx_helper *hh = &p_sys->video.hh;

    int i_ret = hxxx_helper_set_extra(hh, p_extra, i_extra);
    if (i_ret != VLC_SUCCESS)
        return i_ret;
    assert(hh->pf_process_block != NULL);

    if (p_sys->api.i_quirks & MC_API_VIDEO_QUIRKS_ADAPTIVE)
        p_sys->b_adaptive = true;

    p_sys->pf_on_new_block = VideoHXXX_OnNewBlock;

    if (hh->h264.i_sps_count > 0 || hh->h264.i_pps_count > 0)
        return H264SetCSD(p_dec, NULL);
    return VLC_SUCCESS;
}

static int ParseVideoExtraHEVC(decoder_t *p_dec, uint8_t *p_extra, int i_extra)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    struct hxxx_helper *hh = &p_sys->video.hh;

    int i_ret = hxxx_helper_set_extra(hh, p_extra, i_extra);
    if (i_ret != VLC_SUCCESS)
        return i_ret;
    assert(hh->pf_process_block != NULL);

    if (p_sys->api.i_quirks & MC_API_VIDEO_QUIRKS_ADAPTIVE)
        p_sys->b_adaptive = true;

    p_sys->pf_on_new_block = VideoHXXX_OnNewBlock;

    if (hh->hevc.i_vps_count > 0 || hh->hevc.i_sps_count > 0 ||
        hh->hevc.i_pps_count > 0 )
        return HEVCSetCSD(p_dec, NULL);
    return VLC_SUCCESS;
}

static int ParseVideoExtraVc1(decoder_t *p_dec, uint8_t *p_extra, int i_extra)
{
    int offset = 0;

    if (i_extra < 4)
        return VLC_EGENERIC;

    /* Initialisation data starts with : 0x00 0x00 0x01 0x0f */
    /* Skipping unnecessary data */
    static const uint8_t vc1_start_code[4] = {0x00, 0x00, 0x01, 0x0f};
    for (; offset < i_extra - 4 ; ++offset)
    {
        if (!memcmp(&p_extra[offset], vc1_start_code, 4))
            break;
    }

    /* Could not find the sequence header start code */
    if (offset >= i_extra - 4)
        return VLC_EGENERIC;

    p_dec->p_sys->pf_on_new_block = VideoVC1_OnNewBlock;
    return CSDDup(p_dec, p_extra + offset, i_extra - offset);
}

static int ParseVideoExtraWmv3(decoder_t *p_dec, uint8_t *p_extra, int i_extra)
{
    /* WMV3 initialisation data :
     * 8 fixed bytes
     * 4 extradata bytes
     * 4 height bytes (little endian)
     * 4 width bytes (little endian)
     * 16 fixed bytes */

    if (i_extra < 4)
        return VLC_EGENERIC;

    uint8_t p_data[36] = {
        0x8e, 0x01, 0x00, 0xc5, /* Fixed bytes values */
        0x04, 0x00, 0x00, 0x00, /* Same */
        0x00, 0x00, 0x00, 0x00, /* extradata emplacement */
        0x00, 0x00, 0x00, 0x00, /* height emplacement (little endian) */
        0x00, 0x00, 0x00, 0x00, /* width emplacement (little endian) */
        0x0c, 0x00, 0x00, 0x00, /* Fixed byte pattern */
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00
    };

    /* Adding extradata */
    memcpy(&p_data[8], p_extra, 4);
    /* Adding height and width, little endian */
    SetDWLE(&(p_data[12]), p_dec->fmt_in.video.i_height);
    SetDWLE(&(p_data[16]), p_dec->fmt_in.video.i_width);

    return CSDDup(p_dec, p_data, sizeof(p_data));
}

static int ParseExtra(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    uint8_t *p_extra = p_dec->fmt_in.p_extra;
    int i_extra = p_dec->fmt_in.i_extra;

    switch (p_dec->fmt_in.i_codec)
    {
    case VLC_CODEC_H264:
        return ParseVideoExtraH264(p_dec, p_extra, i_extra);
    case VLC_CODEC_HEVC:
        return ParseVideoExtraHEVC(p_dec, p_extra, i_extra);
    case VLC_CODEC_WMV3:
        return ParseVideoExtraWmv3(p_dec, p_extra, i_extra);
    case VLC_CODEC_VC1:
        return ParseVideoExtraVc1(p_dec, p_extra, i_extra);
    case VLC_CODEC_MP4V:
        if (!i_extra && p_sys->api.i_quirks & MC_API_VIDEO_QUIRKS_ADAPTIVE)
            p_sys->b_adaptive = true;
        /* Dan (2026-12-13): antetul MPEG-4 (VOS/VOL) din container trimis decodorului la pornire (csd-0, ca
         * MediaExtractor pentru MP4). Fara el, un decodor pornit din mijlocul filmului (OGM cu VOL doar la inceput,
         * dat acum de ogg.c ca p_extra) ramanea "MPEG4 without VOL" -> erori + blocaj (jurnal .253 13.12). */
        if (i_extra > 0)
            return CSDDup(p_dec, p_extra, i_extra);
        break;
    case VLC_CODEC_MPGV:
    case VLC_CODEC_MP2V:
        p_dec->p_sys->pf_on_new_block = VideoMPEG2_OnNewBlock;
        break;
    case VLC_CODEC_AV1:
        /* Dan: doar citire HDR din av1C; CSD-ul ramane cel implicit, ca inainte */
        DanBsTransferFromAV1Extra(p_dec);
        break;
    }
    /* Set default CSD */
    if (p_dec->fmt_in.i_extra)
        return CSDDup(p_dec, p_dec->fmt_in.p_extra, p_dec->fmt_in.i_extra);
    else
        return VLC_SUCCESS;
}

/* Dan Player Universal: plain integer GCD, no float/hardware involvement.
 * Used to keep SAR fractions communicated downstream (JNI video layout,
 * Kotlin aspect-ratio string) small and consistent, instead of forwarding
 * whatever raw numerator/denominator the container declared. */
static unsigned DanGcd(unsigned a, unsigned b)
{
    while (b != 0)
    {
        unsigned t = b;
        b = a % b;
        a = t;
    }
    return a;
}

static int UpdateVout(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    if ((p_dec->fmt_in.i_codec == VLC_CODEC_MPGV ||
         p_dec->fmt_in.i_codec == VLC_CODEC_MP2V) &&
        (p_sys->video.i_mpeg_dar_num * p_sys->video.i_mpeg_dar_den != 0))
    {
        p_dec->fmt_out.video.i_sar_num =
            p_sys->video.i_mpeg_dar_num * p_dec->fmt_out.video.i_height;
        p_dec->fmt_out.video.i_sar_den =
            p_sys->video.i_mpeg_dar_den * p_dec->fmt_out.video.i_width;
    }

    /* Dan Player Universal AR: Force SAR from input (file header) to output,
     * bypassing MediaCodec's often incorrect reporting on some boxes. */
    if (var_InheritBool(p_dec, "dan-universal-ar"))
    {
        if (p_dec->fmt_in.video.i_sar_num != 0 && p_dec->fmt_in.video.i_sar_den != 0)
        {
            unsigned i_sar_num = p_dec->fmt_in.video.i_sar_num;
            unsigned i_sar_den = p_dec->fmt_in.video.i_sar_den;
            unsigned i_gcd = DanGcd(i_sar_num, i_sar_den);
            if (i_gcd > 1)
            {
                i_sar_num /= i_gcd;
                i_sar_den /= i_gcd;
            }
            p_dec->fmt_out.video.i_sar_num = i_sar_num;
            p_dec->fmt_out.video.i_sar_den = i_sar_den;
            msg_Dbg(p_dec, "Dan Player Universal: Overriding output SAR with input SAR: %d:%d (reduced from %d:%d)",
                    p_dec->fmt_out.video.i_sar_num, p_dec->fmt_out.video.i_sar_den,
                    p_dec->fmt_in.video.i_sar_num, p_dec->fmt_in.video.i_sar_den);
        }
    }

    /* If MediaCodec can handle the rotation, reset the orientation to
     * Normal in order to ask the vout not to rotate. */
    p_dec->fmt_out.video.orientation = p_dec->fmt_in.video.orientation;
    if (p_sys->video.i_angle != 0)
    {
        assert(p_dec->fmt_out.i_codec == VLC_CODEC_ANDROID_OPAQUE);
        video_format_TransformTo(&p_dec->fmt_out.video, ORIENT_NORMAL);
    }

    if (decoder_UpdateVideoFormat(p_dec) != 0)
        return VLC_EGENERIC;

    if (p_dec->fmt_out.i_codec != VLC_CODEC_ANDROID_OPAQUE)
        return VLC_SUCCESS;

    /* Direct rendering: get the surface attached to the VOUT */
    picture_t *p_dummy_hwpic = decoder_NewPicture(p_dec);
    if (p_dummy_hwpic == NULL)
        return VLC_EGENERIC;

    assert(p_dummy_hwpic->p_sys);
    assert(p_dummy_hwpic->p_sys->hw.p_surface);
    assert(p_dummy_hwpic->p_sys->hw.p_jsurface);

    p_sys->video.p_surface = p_dummy_hwpic->p_sys->hw.p_surface;
    p_sys->video.p_jsurface = p_dummy_hwpic->p_sys->hw.p_jsurface;
    picture_Release(p_dummy_hwpic);
    return VLC_SUCCESS;
}

/*****************************************************************************
 * StartMediaCodec: Create the mediacodec instance
 *****************************************************************************/
/* Dan Player (2026-11-28) - VP9 HDR10: metadatele HDR din CONTAINER catre decodor.
 * La HEVC/AV1 masterizarea si MaxCLL/MaxFALL vin in flux (la HEVC pastram DOAR SEI 137/144 -
 * comit 4b7c5c12d0, fara clipire pe streamer / fara blocaje pe Sony). Fluxul VP9 nu le poate
 * purta: stau doar in .mkv, iar fara ele boxul (Mi Stick, Amlogic) nu trece HDMI pe HDR
 * (logul din nucleu: niciun pachet DRM tf=16 la VP9, da la AV1). Trimitem EXACT aceleasi doua
 * informatii, cheia standard Android "hdr-static-info" (CTA-861.3 tip 1, 25 octeti, little-endian):
 * id 0, R/G/B x,y + alb x,y (unitati 0.00002), max (cd/m2), min (0.0001 cd/m2), MaxCLL, MaxFALL.
 * DOAR VP9 + PQ; fara valori inventate (lipsesc din container -> nu se trimite nimic, ca inainte);
 * fara Dolby Vision. HEVC, AV1, H.264, SDR: neatinse. */
static inline void DanPutU16(uint8_t *p, unsigned v)
{
    if (v > 0xFFFF) v = 0xFFFF;
    p[0] = v & 0xFF;
    p[1] = (v >> 8) & 0xFF;
}

static bool DanVp9HdrStaticInfo(decoder_t *p_dec, uint8_t out[25])
{
    if (p_dec->fmt_in.i_cat != VIDEO_ES || p_dec->fmt_in.i_codec != VLC_CODEC_VP9)
        return false;
    if (p_dec->fmt_out.video.transfer != TRANSFER_FUNC_SMPTE_ST2084 &&
        p_dec->fmt_in.video.transfer != TRANSFER_FUNC_SMPTE_ST2084)
        return false;
    const video_format_t *v = &p_dec->fmt_in.video;
    const bool b_mastering = v->mastering.max_luminance != 0;
    const bool b_light = v->lighting.MaxCLL != 0 || v->lighting.MaxFALL != 0;
    if (!b_mastering && !b_light)
    {
        msg_Dbg(p_dec, "dan VP9 HDR: masterizare + MaxCLL/MaxFALL lipsesc din container -> nu se trimit");
        return false;
    }
    memset(out, 0, 25);
    out[0] = 0; /* static metadata descriptor id: tip 1 */
    /* VLC: G,B,R ; Android: R,G,B */
    DanPutU16(out + 1,  v->mastering.primaries[4]);
    DanPutU16(out + 3,  v->mastering.primaries[5]);
    DanPutU16(out + 5,  v->mastering.primaries[0]);
    DanPutU16(out + 7,  v->mastering.primaries[1]);
    DanPutU16(out + 9,  v->mastering.primaries[2]);
    DanPutU16(out + 11, v->mastering.primaries[3]);
    DanPutU16(out + 13, v->mastering.white_point[0]);
    DanPutU16(out + 15, v->mastering.white_point[1]);
    DanPutU16(out + 17, (v->mastering.max_luminance + 5000) / 10000); /* 0.0001 -> cd/m2 */
    DanPutU16(out + 19, v->mastering.min_luminance);                 /* ramane 0.0001 */
    DanPutU16(out + 21, v->lighting.MaxCLL);
    DanPutU16(out + 23, v->lighting.MaxFALL);
    msg_Dbg(p_dec, "dan VP9 HDR: hdr-static-info din container: max=%u min=%u (x0.0001) MaxCLL=%u MaxFALL=%u",
            (unsigned)((v->mastering.max_luminance + 5000) / 10000), (unsigned)v->mastering.min_luminance,
            (unsigned)v->lighting.MaxCLL, (unsigned)v->lighting.MaxFALL);
    return true;
}

/* Dan (2026-12-27): fereastra PIP OpenGL ("dan-pip-view-win" = 2) scoate SDR prin gles2. Pe Mi Stick datele HDR trimise si
 * acolo tineau decodorul pe scrierea pentru televizor (double_write 3), pe care gles2 nu o citeste -> dungi verzi. */
static bool DanHdrNoteWanted(decoder_t *p_dec)
{
    return dan_var_get_int(VLC_OBJECT(p_dec->obj.libvlc), "dan-pip-view-win", 0) != 2;
}

/* Filmul s-a mutat intre PIP OpenGL si celelalte drumuri cu decodorul pornit altfel -> repornire, nu mutare:
 * ecranul intreg primeste mereu datele HDR. */
static bool DanHdrNoteStale(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    return p_sys->video.b_dan_hdr_note && p_sys->video.b_dan_hdr_note_sent != DanHdrNoteWanted(p_dec);
}

static int StartMediaCodec(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    union mc_api_args args;

    if (p_dec->fmt_in.i_cat == VIDEO_ES)
    {
        args.video.i_width = p_dec->fmt_out.video.i_width;
        args.video.i_height = p_dec->fmt_out.video.i_height;
        args.video.i_angle = p_sys->video.i_angle;

        args.video.p_surface = p_sys->video.p_surface;
        args.video.p_jsurface = p_sys->video.p_jsurface;

        if (p_dec->fmt_out.video.b_color_range_full)
            args.video.color_range = MC_COLOR_RANGE_FULL;
        else
            args.video.color_range = MC_COLOR_RANGE_LIMITED;

        switch (p_dec->fmt_out.video.primaries)
        {
            case COLOR_PRIMARIES_BT601_525:
                args.video.color_standard = MC_COLOR_STANDARD_BT601_NTSC;
                break;
            case COLOR_PRIMARIES_BT601_625:
                args.video.color_standard = MC_COLOR_STANDARD_BT601_PAL;
                break;
            case COLOR_PRIMARIES_BT709:
                args.video.color_standard = MC_COLOR_STANDARD_BT709;
                break;
            case COLOR_PRIMARIES_BT2020:
                args.video.color_standard = MC_COLOR_STANDARD_BT2020;
                break;
            default:
                args.video.color_standard = MC_COLOR_STANDARD_UNSPECIFIED;
                break;
        }

        switch (p_dec->fmt_out.video.transfer)
        {
            case TRANSFER_FUNC_LINEAR:
                args.video.color_transfer = MC_COLOR_TRANSFER_LINEAR;
                break;
            case TRANSFER_FUNC_SMPTE_ST2084:
                args.video.color_transfer = MC_COLOR_TRANSFER_ST2084;
                break;
            case TRANSFER_FUNC_HLG:
                args.video.color_transfer = MC_COLOR_TRANSFER_HLG;
                break;
            case TRANSFER_FUNC_BT709:
                args.video.color_transfer = MC_COLOR_TRANSFER_SDR_VIDEO;
                break;
            default:
                args.video.color_transfer = MC_COLOR_TRANSFER_UNSPECIFIED;
                break;
        }

        p_sys->video.b_dan_hdr_note = DanVp9HdrStaticInfo(p_dec, args.video.dan_hdr_static);
        p_sys->video.b_dan_hdr_note_sent = p_sys->video.b_dan_hdr_note && DanHdrNoteWanted(p_dec);
        args.video.b_dan_hdr_static = p_sys->video.b_dan_hdr_note_sent;
        if (p_sys->video.b_dan_hdr_note && !p_sys->video.b_dan_hdr_note_sent)
            msg_Dbg(p_dec, "dan VP9 HDR: PIP OpenGL (iesire SDR) -> hdr-static-info nu se trimite");

        args.video.b_tunneled_playback = args.video.p_surface ?
                var_InheritBool(p_dec, CFG_PREFIX "tunneled-playback") : false;
        if (p_sys->b_adaptive)
            msg_Dbg(p_dec, "mediacodec configured for adaptative playback");
        args.video.b_adaptive_playback = p_sys->b_adaptive;
    }
    else
    {
        date_Set(&p_sys->audio.i_end_date, VLC_TICK_INVALID);

        args.audio.i_sample_rate    = p_dec->fmt_in.audio.i_rate;
        args.audio.i_channel_count  = p_dec->p_sys->audio.i_channels;
    }

    return p_sys->api.start(&p_sys->api, &args);
}

/*****************************************************************************
 * StopMediaCodec: Close the mediacodec instance
 *****************************************************************************/
static void StopMediaCodec(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    /* Remove all pictures that are currently in flight in order
     * to prevent the vout from using destroyed output buffers. */
    if (p_sys->api.b_direct_rendering)
        RemoveInflightPictures(p_dec);

    p_sys->api.stop(&p_sys->api);
}

/*****************************************************************************
 * OpenDecoder: Create the decoder instance
 *****************************************************************************/
/* Dan (2026-11-22): Criterii redare pe pixeli (ZONA PROTEJATA) - decizia mutata din Kotlin
 * (VLCOptions.setMediaOptions + "Vout TRAP") in decodor, la deschidere, cu codecul si dimensiunile
 * REALE: fara pornire provizorie pe HW si fara restart. Valorile/regulile sunt IDENTICE cu
 * CodecHardwareManager: prag per codec din whitelist, "legacy" pentru restul; regula INCLUSIV SW
 * (pixeli <= prag -> SW); 2147483647 = doar SW; -1 = HW pentru tot. Pragurile vin per media
 * (":dan-hw-thresholds=h264=2073600;hevc=-1;...;legacy=2147483647"); fara optiune -> comportament
 * VLC original. ":dan-hw-override" (butonul HW manual) -> pragurile nu se aplica.
 * true = MediaCodec trebuie sa refuze, VLC alege imediat avcodec (SW). */
static const char *DanCriteriaCodecName(vlc_fourcc_t i_codec)
{
    /* acelasi nume ca CodecHardwareManager.normalizeCodec() pentru codecurile pe care MediaCodec le
     * poate decoda; H263 nu e in whitelist -> "legacy" */
    switch (i_codec)
    {
    case VLC_CODEC_H264: return "h264";
    case VLC_CODEC_HEVC: return "hevc";
    case VLC_CODEC_AV1:  return "av1";
    case VLC_CODEC_VP8:  return "vp8";
    case VLC_CODEC_VP9:  return "vp9";
    case VLC_CODEC_MPGV:
    case VLC_CODEC_MP2V:
    case VLC_CODEC_MP1V: return "mpeg2video";
    case VLC_CODEC_MP4V: return "mpeg4";
    case VLC_CODEC_VC1:  return "vc1";
    case VLC_CODEC_WMV3: return "wmv3";
    default:             return NULL;
    }
}

static bool DanCriteriaWantsSW(decoder_t *p_dec)
{
    if (p_dec->fmt_in.i_cat != VIDEO_ES)
        return false;
    if (var_InheritBool(p_dec, "dan-hw-override"))
        return false;
    char *psz = var_InheritString(p_dec, "dan-hw-thresholds");
    if (psz == NULL)
        return false;

    const char *psz_name = DanCriteriaCodecName(p_dec->fmt_in.i_codec);
    long long i_threshold = -1, i_legacy = 2147483647LL;
    bool b_found = false;
    char *saveptr = NULL;
    for (char *tok = strtok_r(psz, ";", &saveptr); tok; tok = strtok_r(NULL, ";", &saveptr))
    {
        char *eq = strchr(tok, '=');
        if (!eq)
            continue;
        *eq = '\0';
        long long v = strtoll(eq + 1, NULL, 10);
        if (!strcmp(tok, "legacy"))
            i_legacy = v;
        else if (psz_name && !strcmp(tok, psz_name))
        {
            i_threshold = v;
            b_found = true;
        }
    }
    free(psz);
    if (!b_found)
        i_threshold = i_legacy; /* nu e in whitelist -> Lista 3 */

    const video_format_t *v = &p_dec->fmt_in.video;
    const long long i_w = v->i_visible_width ? v->i_visible_width : v->i_width;
    const long long i_h = v->i_visible_height ? v->i_visible_height : v->i_height;
    const long long i_pixels = i_w * i_h;
    const bool b_sw = i_threshold == 2147483647LL || (i_pixels > 0 && i_pixels <= i_threshold);
    msg_Dbg(p_dec, "dan criterii: codec=%4.4s nume=%s %lldx%lld (%lld px) prag=%lld -> %s",
            (const char *)&p_dec->fmt_in.i_codec, psz_name ? psz_name : "legacy",
            i_w, i_h, i_pixels, i_threshold, b_sw ? "SW" : "HW");
    return b_sw;
}

static int OpenDecoder(vlc_object_t *p_this, pf_MediaCodecApi_init pf_init)
{
    decoder_t *p_dec = (decoder_t *)p_this;
    decoder_sys_t *p_sys;
    int i_ret;
    int i_profile = p_dec->fmt_in.i_profile;
    const char *mime = NULL;

    /* Video or Audio if "mediacodec-audio" bool is true */
    if (p_dec->fmt_in.i_cat != VIDEO_ES && (p_dec->fmt_in.i_cat != AUDIO_ES
     || !var_InheritBool(p_dec, CFG_PREFIX "audio")))
        return VLC_EGENERIC;

    /* Fail if this module already failed to decode this ES */
    if (var_Type(p_dec, "mediacodec-failed") != 0)
        return VLC_EGENERIC;

    if (p_dec->fmt_in.i_cat == VIDEO_ES)
    {
        /* Not all mediacodec versions can handle a size of 0. Hopefully, the
         * packetizer will trigger a decoder restart when a new video size is
         * found. */
        if (!p_dec->fmt_in.video.i_width || !p_dec->fmt_in.video.i_height)
            return VLC_EGENERIC;

        /* Dan (2026-11-22): Criterii redare pe pixeli -> SW = MediaCodec refuza, VLC alege avcodec */
        if (DanCriteriaWantsSW(p_dec))
            return VLC_EGENERIC;

        switch (p_dec->fmt_in.i_codec) {
        case VLC_CODEC_HEVC:
            if (i_profile == -1)
            {
                uint8_t i_hevc_profile;
                if (hevc_get_profile_level(&p_dec->fmt_in, &i_hevc_profile, NULL, NULL))
                    i_profile = i_hevc_profile;
            }
            mime = "video/hevc";
            break;
        case VLC_CODEC_H264:
            if (i_profile == -1)
            {
                uint8_t i_h264_profile;
                if (h264_get_profile_level(&p_dec->fmt_in, &i_h264_profile, NULL, NULL))
                    i_profile = i_h264_profile;
            }
            mime = "video/avc";
            break;
        case VLC_CODEC_H263: mime = "video/3gpp"; break;
        case VLC_CODEC_MP4V: mime = "video/mp4v-es"; break;
        case VLC_CODEC_MPGV:
        case VLC_CODEC_MP2V:
            mime = "video/mpeg2";
            break;
        case VLC_CODEC_WMV3: mime = "video/x-ms-wmv"; break;
        case VLC_CODEC_VC1:  mime = "video/wvc1"; break;
        case VLC_CODEC_VP8:  mime = "video/x-vnd.on2.vp8"; break;
        case VLC_CODEC_VP9:  mime = "video/x-vnd.on2.vp9"; break;
        case VLC_CODEC_AV1:  mime = "video/av01"; break;
        }
    }
    else
    {
        switch (p_dec->fmt_in.i_codec) {
        case VLC_CODEC_AMR_NB: mime = "audio/3gpp"; break;
        case VLC_CODEC_AMR_WB: mime = "audio/amr-wb"; break;
        case VLC_CODEC_MPGA:
        case VLC_CODEC_MP3:    mime = "audio/mpeg"; break;
        case VLC_CODEC_MP2:    mime = "audio/mpeg-L2"; break;
        case VLC_CODEC_MP4A:   mime = "audio/mp4a-latm"; break;
        case VLC_CODEC_QCELP:  mime = "audio/qcelp"; break;
        case VLC_CODEC_VORBIS: mime = "audio/vorbis"; break;
        case VLC_CODEC_OPUS:   mime = "audio/opus"; break;
        case VLC_CODEC_ALAW:   mime = "audio/g711-alaw"; break;
        case VLC_CODEC_MULAW:  mime = "audio/g711-mlaw"; break;
        case VLC_CODEC_FLAC:   mime = "audio/flac"; break;
        case VLC_CODEC_GSM:    mime = "audio/gsm"; break;
        case VLC_CODEC_A52:    mime = "audio/ac3"; break;
        case VLC_CODEC_EAC3:   mime = "audio/eac3"; break;
        case VLC_CODEC_ALAC:   mime = "audio/alac"; break;
        case VLC_CODEC_DTS:    mime = "audio/vnd.dts"; break;
        /* case VLC_CODEC_: mime = "audio/mpeg-L1"; break; */
        /* case VLC_CODEC_: mime = "audio/aac-adts"; break; */
        }
    }
    if (!mime)
    {
        msg_Dbg(p_dec, "codec %4.4s not supported",
                (char *)&p_dec->fmt_in.i_codec);
        return VLC_EGENERIC;
    }

    /* Allocate the memory needed to store the decoder's structure */
    if ((p_sys = calloc(1, sizeof(*p_sys))) == NULL)
        return VLC_ENOMEM;

    p_sys->api.p_obj = p_this;
    p_sys->api.i_codec = p_dec->fmt_in.i_codec;
    p_sys->api.i_cat = p_dec->fmt_in.i_cat;
    p_sys->api.psz_mime = mime;
    p_sys->video.i_mpeg_dar_num = 0;
    p_sys->video.i_mpeg_dar_den = 0;

    if (pf_init(&p_sys->api) != 0)
    {
        free(p_sys);
        return VLC_EGENERIC;
    }
    if (p_sys->api.configure(&p_sys->api, i_profile) != 0)
    {
        /* If the device can't handle video/wvc1,
         * it can probably handle video/x-ms-wmv */
        if (!strcmp(mime, "video/wvc1") && p_dec->fmt_in.i_codec == VLC_CODEC_VC1)
        {
            p_sys->api.psz_mime = "video/x-ms-wmv";
            if (p_sys->api.configure(&p_sys->api, i_profile) != 0)
            {
                p_sys->api.clean(&p_sys->api);
                free(p_sys);
                return (VLC_EGENERIC);
            }
        }
        else
        {
            p_sys->api.clean(&p_sys->api);
            free(p_sys);
            return VLC_EGENERIC;
        }
    }
    /* Dan (2026-12-05, H264) */
    p_sys->b_dan_forced = (p_sys->api.i_quirks & MC_API_DAN_PROFILE_FORCED) != 0;
    p_sys->b_dan_forced_ok = false;
    p_sys->i_dan_forced_t0 = 0;
    p_sys->i_dan_forced_profile = i_profile;

    /* Dan (2026-11-25): bifa "Daca HW nu suporta rezolutia -> SW". VLC alegea decodorul HW doar dupa
     * tip si profil; daca decodorul ales declara ca nu poate rezolutia filmului (ex. MPEG-4 2560x1440
     * pe un decodor de max 1080p), MediaCodec refuza si VLC alege imediat avcodec (SW).
     * Butonul HW fortat manual (dan-hw-override) ramane deasupra. */
    if (p_dec->fmt_in.i_cat == VIDEO_ES && p_sys->api.psz_name
     && var_InheritBool(p_dec, "dan-hw-size-check") && !var_InheritBool(p_dec, "dan-hw-override"))
    {
        const video_format_t *v = &p_dec->fmt_in.video;
        int i_w = v->i_visible_width ? (int)v->i_visible_width : (int)v->i_width;
        int i_h = v->i_visible_height ? (int)v->i_visible_height : (int)v->i_height;
        if (!MediaCodec_DanSizeSupported(p_this, p_sys->api.psz_name, p_sys->api.psz_mime, i_w, i_h))
        {
            p_sys->api.clean(&p_sys->api);
            free(p_sys);
            return VLC_EGENERIC;
        }
    }

    p_dec->p_sys = p_sys;

    vlc_mutex_init(&p_sys->lock);
    vlc_cond_init(&p_sys->cond);
    vlc_cond_init(&p_sys->dec_cond);

    if (p_dec->fmt_in.i_cat == VIDEO_ES)
    {
        switch (p_dec->fmt_in.i_codec)
        {
        case VLC_CODEC_H264:
        case VLC_CODEC_HEVC:
            hxxx_helper_init(&p_sys->video.hh, VLC_OBJECT(p_dec),
                             p_dec->fmt_in.i_codec, false);
            break;
        }
        p_sys->pf_on_new_block = Video_OnNewBlock;
        p_sys->pf_on_flush = Video_OnFlush;
        p_sys->pf_process_output = Video_ProcessOutput;
        /* Dan (2026-11-30): asteptarea cadrului-cheie (DanBlockIsKey) - doar cu bifa "PIP SDR" */
        p_sys->video.b_dan_kf_enabled = var_InheritBool(p_dec, "dan-kf-wait");
        p_sys->video.b_dan_wait_kf = p_sys->video.b_dan_kf_enabled;
        p_sys->video.i_dan_kf_dropped = 0;

        p_sys->video.timestamp_fifo = timestamp_FifoNew(32);
        if (!p_sys->video.timestamp_fifo)
            goto bailout;

        TAB_INIT(p_sys->video.i_inflight_pictures,
                 p_sys->video.pp_inflight_pictures);

        if (var_InheritBool(p_dec, CFG_PREFIX "dr"))
        {
            /* Direct rendering: Request a valid OPAQUE Vout in order to get
             * the surface attached to it */
            p_dec->fmt_out.i_codec = VLC_CODEC_ANDROID_OPAQUE;

            if (p_sys->api.b_support_rotation)
            {
                switch (p_dec->fmt_in.video.orientation)
                {
                    case ORIENT_ROTATED_90:
                        p_sys->video.i_angle = 90;
                        break;
                    case ORIENT_ROTATED_180:
                        p_sys->video.i_angle = 180;
                        break;
                    case ORIENT_ROTATED_270:
                        p_sys->video.i_angle = 270;
                        break;
                    default:
                        p_sys->video.i_angle = 0;
                        break;
                }
            }
            else
                p_sys->video.i_angle = 0;

            p_dec->fmt_out.video = p_dec->fmt_in.video;
            if (p_dec->fmt_out.video.i_sar_num * p_dec->fmt_out.video.i_sar_den == 0)
            {
                p_dec->fmt_out.video.i_sar_num = 1;
                p_dec->fmt_out.video.i_sar_den = 1;
            }

            p_sys->video.i_input_width =
            p_dec->fmt_out.video.i_visible_width = p_dec->fmt_out.video.i_width;
            p_sys->video.i_input_height =
            p_dec->fmt_out.video.i_visible_height = p_dec->fmt_out.video.i_height;

            /* Dan Player Universal - Grup 1: baseline stare HDR din CONTAINER, publicat
             * INAINTE de crearea vout-ului (UpdateVout) ca Layer 1 din display.c sa-l vada
             * la Open(). Resetat aici la fiecare deschidere de decoder => fara stale intre
             * filme. MediaCodec il poate DOAR urca mai tarziu (regula monotona). */
            video_color_primaries_t dan_bs_prim;
            video_transfer_func_t dan_bs_xfer;
            DanSrcSdrPublish(p_dec, &dan_bs_prim, &dan_bs_xfer);
            /* Dan (2026-12-16, varianta E): o cerere de redecizie ramasa de la decodorul anterior nu trece la filmul nou */
            dan_var_set_int(VLC_OBJECT(p_dec->obj.libvlc), DAN_PIP_SEP_REDECIDE_VAR, 0);
            {
                /* Dan (2026-12-27): HDR gasit oriunde = HDR - containerul sau fluxul, ce e mai sus. Inainte, un film HDR
                 * cu containerul mut (MP4 fara "colr") pornea ca SDR -> gles2 pe ecran intreg cu Setari imagine HW. */
                const int i_cont = dan_hdr_classify(p_dec->fmt_in.video.transfer,
                                                    p_dec->fmt_in.video.primaries);
                const int i_flux = dan_hdr_classify(dan_bs_xfer, dan_bs_prim);
                const int i_base = i_flux > i_cont ? i_flux : i_cont;
                vlc_object_t *p_root = VLC_OBJECT(p_dec->obj.libvlc);
                if (var_Type(p_root, DAN_HDR_KIND_VAR) == 0)
                    var_Create(p_root, DAN_HDR_KIND_VAR, VLC_VAR_INTEGER);
                var_SetInteger(p_root, DAN_HDR_KIND_VAR, i_base);
                msg_Dbg(p_dec, "dan HDR: baseline din container = %d "
                               "(transfer=%d primaries=%d)", i_base,
                        (int)p_dec->fmt_in.video.transfer,
                        (int)p_dec->fmt_in.video.primaries);

                /* Aceeasi regula ca la renegocierea de dupa primele cadre (Video_ProcessOutput): doar cu motorul de
                 * imagine HW, fara conversie, in afara ferestrei PIP OpenGL - culorile reale in formatul de iesire, ca
                 * afisajul ramas de la un film SDR (gles2) sa nu fie refolosit. */
                const bool b_converting = (var_InheritFloat(p_dec, "dan-tonemap-force") >= 0.5f)
                                       || (var_InheritFloat(p_dec, "dan-tonemap") >= 0.5f);
                if (i_flux > i_cont && !b_converting && var_InheritBool(p_dec, "dan-hw-adjust")
                 && dan_var_get_int(p_root, "dan-pip-view-win", 0) != 2)
                {
                    p_dec->fmt_out.video.transfer = dan_bs_xfer;
                    p_dec->fmt_out.video.primaries = dan_bs_prim;
                    if (dan_bs_prim == COLOR_PRIMARIES_BT2020)
                        p_dec->fmt_out.video.space = COLOR_SPACE_BT2020;
                }
                if (i_flux > i_cont)
                    msg_Warn(p_dec, "dan HDR: containerul tace, fluxul spune HDR (tip %d) -> HDR inainte de alegerea drumului",
                             i_flux);
            }

            if (UpdateVout(p_dec) != VLC_SUCCESS)
            {
                msg_Err(p_dec, "Opaque Vout request failed");
                goto bailout;
            }
        }
    }
    else
    {
        p_sys->pf_on_new_block = Audio_OnNewBlock;
        p_sys->pf_on_flush = Audio_OnFlush;
        p_sys->pf_process_output = Audio_ProcessOutput;
        p_sys->audio.i_channels = p_dec->fmt_in.audio.i_channels;

        if ((p_sys->api.i_quirks & MC_API_AUDIO_QUIRKS_NEED_CHANNELS)
         && !p_sys->audio.i_channels)
        {
            msg_Warn(p_dec, "codec need a valid channel count");
            goto bailout;
        }

        p_dec->fmt_out.audio = p_dec->fmt_in.audio;
    }

    /* Dan (2026-11-21): fara ramasite de la filmul anterior - transferul din flux se
     * recitește la fiecare deschidere de decodor video (ParseExtra / SPS din flux). */
    if (p_dec->fmt_in.i_cat == VIDEO_ES)
        DanBsTransferPublish(p_dec, TRANSFER_FUNC_UNDEF);

    /* Try first to configure CSD */
    if (ParseExtra(p_dec) != VLC_SUCCESS)
        goto bailout;

    if ((p_sys->api.i_quirks & MC_API_QUIRKS_NEED_CSD) && !p_sys->i_csd_count
     && !p_sys->b_adaptive)
    {
        switch (p_dec->fmt_in.i_codec)
        {
        case VLC_CODEC_H264:
        case VLC_CODEC_HEVC:
            break; /* CSDs will come from hxxx_helper */
        default:
            msg_Warn(p_dec, "Not CSD found for %4.4s",
                     (const char *) &p_dec->fmt_in.i_codec);
            goto bailout;
        }
    }

    i_ret = StartMediaCodec(p_dec);
    if (i_ret != VLC_SUCCESS)
    {
        msg_Err(p_dec, "StartMediaCodec failed");
        goto bailout;
    }

    if (vlc_clone(&p_sys->out_thread, OutThread, p_dec,
                  VLC_THREAD_PRIORITY_LOW))
    {
        msg_Err(p_dec, "vlc_clone failed");
        vlc_mutex_unlock(&p_sys->lock);
        goto bailout;
    }

    p_dec->pf_decode = DecodeBlock;
    p_dec->pf_flush  = DecodeFlush;

    return VLC_SUCCESS;

bailout:
    CleanDecoder(p_dec);
    return VLC_EGENERIC;
}

static int OpenDecoderNdk(vlc_object_t *p_this)
{
    return OpenDecoder(p_this, MediaCodecNdk_Init);
}

static int OpenDecoderJni(vlc_object_t *p_this)
{
    return OpenDecoder(p_this, MediaCodecJni_Init);
}

static void AbortDecoderLocked(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    if (!p_sys->b_aborted)
    {
        p_sys->b_aborted = true;
        vlc_cancel(p_sys->out_thread);
    }
}

static void CleanDecoder(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    vlc_mutex_destroy(&p_sys->lock);
    vlc_cond_destroy(&p_sys->cond);
    vlc_cond_destroy(&p_sys->dec_cond);

    StopMediaCodec(p_dec);

    CSDFree(p_dec);
    p_sys->api.clean(&p_sys->api);

    if (p_dec->fmt_in.i_cat == VIDEO_ES)
    {
        if (p_dec->fmt_in.i_codec == VLC_CODEC_H264
         || p_dec->fmt_in.i_codec == VLC_CODEC_HEVC)
            hxxx_helper_clean(&p_sys->video.hh);

        if (p_sys->video.timestamp_fifo)
            timestamp_FifoRelease(p_sys->video.timestamp_fifo);
    }
    free(p_sys);
}

/*****************************************************************************
 * CloseDecoder: Close the decoder instance
 *****************************************************************************/
static void CloseDecoder(vlc_object_t *p_this)
{
    decoder_t *p_dec = (decoder_t *)p_this;
    decoder_sys_t *p_sys = p_dec->p_sys;

    vlc_mutex_lock(&p_sys->lock);
    /* Unblock output thread waiting in dequeue_out */
    DecodeFlushLocked(p_dec);
    /* Cancel the output thread */
    AbortDecoderLocked(p_dec);
    vlc_mutex_unlock(&p_sys->lock);

    vlc_join(p_sys->out_thread, NULL);

    CleanDecoder(p_dec);
}

/*****************************************************************************
 * vout callbacks
 *****************************************************************************/
static void ReleasePicture(decoder_t *p_dec, unsigned i_index, bool b_render)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    p_sys->api.release_out(&p_sys->api, i_index, b_render);
}

static void ReleasePictureTs(decoder_t *p_dec, unsigned i_index, vlc_tick_t i_ts)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    assert(p_sys->api.release_out_ts);

    p_sys->api.release_out_ts(&p_sys->api, i_index, i_ts * INT64_C(1000));
}

static void InvalidateAllPictures(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    for (unsigned int i = 0; i < p_sys->video.i_inflight_pictures; ++i)
        AndroidOpaquePicture_Release(p_sys->video.pp_inflight_pictures[i],
                                     false);
}

static int InsertInflightPicture(decoder_t *p_dec, picture_sys_t *p_picsys)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    if (!p_picsys->hw.p_dec)
    {
        p_picsys->hw.p_dec = p_dec;
        p_picsys->hw.pf_release = ReleasePicture;
        if (p_sys->api.release_out_ts)
            p_picsys->hw.pf_release_ts = ReleasePictureTs;
        TAB_APPEND_CAST((picture_sys_t **),
                        p_sys->video.i_inflight_pictures,
                        p_sys->video.pp_inflight_pictures,
                        p_picsys);
    } /* else already attached */
    return 0;
}

static void RemoveInflightPictures(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    for (unsigned int i = 0; i < p_sys->video.i_inflight_pictures; ++i)
        AndroidOpaquePicture_DetachDecoder(p_sys->video.pp_inflight_pictures[i]);
    TAB_CLEAN(p_sys->video.i_inflight_pictures,
              p_sys->video.pp_inflight_pictures);
}

static int Video_ProcessOutput(decoder_t *p_dec, mc_api_out *p_out,
                               picture_t **pp_out_pic, block_t **pp_out_block)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    (void) pp_out_block;
    assert(pp_out_pic);

    if (p_out->type == MC_OUT_TYPE_BUF)
    {
        picture_t *p_pic = NULL;

        /* If the oldest input block had no PTS, the timestamp of
         * the frame returned by MediaCodec might be wrong so we
         * overwrite it with the corresponding dts. Call FifoGet
         * first in order to avoid a gap if buffers are released
         * due to an invalid format or a preroll */
        int64_t forced_ts = timestamp_FifoGet(p_sys->video.timestamp_fifo);

        /* Dan (2026-12-05, H264): decodorul fortat a scos un cadru -> merge; tinut minte (data viitoare direct HW) */
        if (p_sys->b_dan_forced && !p_sys->b_dan_forced_ok)
        {
            p_sys->b_dan_forced_ok = true;
            DanHwProfileMemSet(VLC_OBJECT(p_dec->obj.libvlc), p_sys->api.psz_mime,
                               p_sys->i_dan_forced_profile, true);
            msg_Warn(p_dec, "dan profil nedeclarat: %s profil %d MERGE pe HW (%s) - tinut minte",
                     p_sys->api.psz_mime, p_sys->i_dan_forced_profile, p_sys->api.psz_name);
        }

        if (!p_sys->b_has_format) {
            msg_Warn(p_dec, "Buffers returned before output format is set, dropping frame");
            return p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false);
        }

        if (p_out->buf.i_ts <= p_sys->i_preroll_end)
            return p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false);

        if (!p_sys->api.b_direct_rendering && p_out->buf.p_ptr == NULL)
        {
            /* This can happen when receiving an EOS buffer */
            msg_Warn(p_dec, "Invalid buffer, dropping frame");
            return p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false);
        }

        p_pic = decoder_NewPicture(p_dec);
        if (!p_pic) {
            msg_Warn(p_dec, "NewPicture failed");
            return p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false);
        }

        if (forced_ts == VLC_TICK_INVALID)
            p_pic->date = p_out->buf.i_ts;
        else
            p_pic->date = forced_ts;
        p_pic->b_progressive = true;

        if (p_sys->api.b_direct_rendering)
        {
            /* Dan (2026-11-29): afisarea a mutat filmul pe alta suprafata (PIP pe TextureView si inapoi) - decodorul
             * se muta si el, FARA repornire (setOutputSurface). La esec: repornire clasica, ca inainte. */
            vlc_mutex_lock(&p_pic->p_sys->hw.lock);
            void *dan_surf = p_pic->p_sys->hw.p_surface;
            void *dan_jsurf = p_pic->p_sys->hw.p_jsurface;
            vlc_mutex_unlock(&p_pic->p_sys->hw.lock);
            if (dan_surf != NULL && dan_jsurf != NULL && dan_surf != p_sys->video.p_surface)
            {
                if (DanHdrNoteStale(p_dec))
                {
                    p_sys->video.p_surface = dan_surf;
                    p_sys->video.p_jsurface = dan_jsurf;
                    msg_Dbg(p_dec, "dan VP9 HDR: alt drum -> repornire MediaCodec");
                    p_sys->i_decode_flags |= DECODE_FLAG_RESTART;
                }
                else if (p_sys->api.set_output_surface(&p_sys->api, dan_surf, dan_jsurf) == 0)
                {
                    p_sys->video.p_surface = dan_surf;
                    p_sys->video.p_jsurface = dan_jsurf;
                    msg_Dbg(p_dec, "dan swap: decodorul mutat pe suprafata noua (fara repornire)");
                }
                else
                {
                    msg_Warn(p_dec, "dan swap: setOutputSurface a esuat -> repornire MediaCodec");
                    p_sys->i_decode_flags |= DECODE_FLAG_RESTART;
                }
            }
            p_pic->p_sys->hw.i_index = p_out->buf.i_index;
            InsertInflightPicture(p_dec, p_pic->p_sys);
        } else {
            unsigned int chroma_div;
            GetVlcChromaSizes(p_dec->fmt_out.i_codec,
                              p_dec->fmt_out.video.i_width,
                              p_dec->fmt_out.video.i_height,
                              NULL, NULL, &chroma_div);
            CopyOmxPicture(p_sys->video.i_pixel_format, p_pic,
                           p_sys->video.i_slice_height, p_sys->video.i_stride,
                           (uint8_t *)p_out->buf.p_ptr, chroma_div, NULL);

            if (p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false))
            {
                picture_Release(p_pic);
                return -1;
            }
        }
        assert(!(*pp_out_pic));
        *pp_out_pic = p_pic;
        return 1;
    } else {
        assert(p_out->type == MC_OUT_TYPE_CONF);
        p_sys->video.i_pixel_format = p_out->conf.video.pixel_format;

        const char *name = "unknown";
        if (!p_sys->api.b_direct_rendering
         && !GetVlcChromaFormat(p_sys->video.i_pixel_format,
                                &p_dec->fmt_out.i_codec, &name))
        {
            msg_Err(p_dec, "color-format not recognized");
            return -1;
        }

        msg_Err(p_dec, "output: %d %s, %dx%d stride %d %d, crop %d %d %d %d",
                p_sys->video.i_pixel_format, name,
                p_out->conf.video.width, p_out->conf.video.height,
                p_out->conf.video.stride, p_out->conf.video.slice_height,
                p_out->conf.video.crop_left, p_out->conf.video.crop_top,
                p_out->conf.video.crop_right, p_out->conf.video.crop_bottom);

        int i_width  = p_out->conf.video.crop_right + 1
                     - p_out->conf.video.crop_left;
        int i_height = p_out->conf.video.crop_bottom + 1
                     - p_out->conf.video.crop_top;
        if (i_width <= 1 || i_height <= 1)
        {
            /* Dan Player Universal: some vendor Codec2/CCodec HALs (seen on
             * MediaTek) never populate the crop-left/top/right/bottom keys,
             * leaving us with no way to tell the real visible picture size
             * from the raw padded/aligned output buffer size. Falling back
             * to the padded buffer size here (the old behaviour) reports a
             * completely wrong resolution/AR whenever padding is present.
             * Prefer the container-declared visible size instead, the same
             * source of truth already used for SAR by dan-universal-ar,
             * but only when it looks sane (non-zero and not larger than the
             * padded buffer we actually got, which crop can never exceed). */
            if (p_dec->fmt_in.video.i_visible_width > 0
             && p_dec->fmt_in.video.i_visible_height > 0
             && p_dec->fmt_in.video.i_visible_width <= (unsigned)p_out->conf.video.width
             && p_dec->fmt_in.video.i_visible_height <= (unsigned)p_out->conf.video.height)
            {
                i_width = p_dec->fmt_in.video.i_visible_width;
                i_height = p_dec->fmt_in.video.i_visible_height;
                msg_Dbg(p_dec, "Dan Player Universal: MediaCodec crop missing, "
                        "using container visible size %dx%d instead of padded buffer %dx%d",
                        i_width, i_height,
                        p_out->conf.video.width, p_out->conf.video.height);
            }
            else
            {
                i_width = p_out->conf.video.width;
                i_height = p_out->conf.video.height;
            }
        }

        if (!(p_sys->api.i_quirks & MC_API_VIDEO_QUIRKS_IGNORE_SIZE))
        {
            p_dec->fmt_out.video.i_visible_width =
            p_dec->fmt_out.video.i_width = i_width;
            p_dec->fmt_out.video.i_visible_height =
            p_dec->fmt_out.video.i_height = i_height;
        }
        else
        {
            p_dec->fmt_out.video.i_visible_width =
            p_dec->fmt_out.video.i_width = p_sys->video.i_input_width;
            p_dec->fmt_out.video.i_visible_height =
            p_dec->fmt_out.video.i_height = p_sys->video.i_input_height;
            msg_Dbg(p_dec, "video size ignored from MediaCodec");
        }

        p_sys->video.i_stride = p_out->conf.video.stride;
        p_sys->video.i_slice_height = p_out->conf.video.slice_height;
        if (p_sys->video.i_stride <= 0)
            p_sys->video.i_stride = p_out->conf.video.width;
        if (p_sys->video.i_slice_height <= 0)
            p_sys->video.i_slice_height = p_out->conf.video.height;

        if (p_sys->video.i_pixel_format == OMX_TI_COLOR_FormatYUV420PackedSemiPlanar)
            p_sys->video.i_slice_height -= p_out->conf.video.crop_top/2;
        if ((p_sys->api.i_quirks & MC_API_VIDEO_QUIRKS_IGNORE_PADDING))
        {
            p_sys->video.i_slice_height = 0;
            p_sys->video.i_stride = p_dec->fmt_out.video.i_width;
        }

        /* Dan: colorimetria REALA raportata de MediaCodec (din bitstream). Pe calea HW opaca
         * `dan_adjust` nu poate detecta HDR din tc->fmt cand containerul minte (MKV/MP4 cu tag
         * `Colour`/`colr` gresit). Publicam transferul real ca variabila pe libvlc; glconv-ul o
         * citeste live si decide HDR->SDR / protectie. Valoare = enum VLC video_transfer_func_t
         * (6=ST2084, 8=HLG, 0=altceva). Semnalul soseste dupa primele cadre - acceptabil. */
        {
            int i_vlc_transfer = 0;
            if (p_out->conf.video.color_transfer == MC_COLOR_TRANSFER_ST2084)
                i_vlc_transfer = TRANSFER_FUNC_SMPTE_ST2084;
            else if (p_out->conf.video.color_transfer == MC_COLOR_TRANSFER_HLG)
                i_vlc_transfer = TRANSFER_FUNC_HLG;
            vlc_object_t *p_root = VLC_OBJECT(p_dec->obj.libvlc);
            if (var_Type(p_root, "dan-mc-transfer") == 0)
                var_Create(p_root, "dan-mc-transfer", VLC_VAR_INTEGER);
            var_SetInteger(p_root, "dan-mc-transfer", i_vlc_transfer);
            if (i_vlc_transfer != 0)
                msg_Dbg(p_dec, "MediaCodec colorimetrie: color_transfer=%d color_standard=%d "
                               "-> HDR (VLC transfer=%d)",
                        p_out->conf.video.color_transfer, p_out->conf.video.color_standard,
                        i_vlc_transfer);

            /* Dan Player Universal - Grup 1: MediaCodec = ADEVARUL din bitstream (orice
             * codec). Mapam color_transfer/color_standard la enum VLC, clasificam, si
             * URCAM starea HDR daca e mai mare decat baseline-ul din container. NICIODATA
             * nu coboram (o raportare gresita SDR nu strica redarea HDR deja detectata). */
            {
                video_transfer_func_t mc_xfer =
                    (i_vlc_transfer != 0) ? (video_transfer_func_t) i_vlc_transfer
                  : (p_out->conf.video.color_transfer == 3 /* SDR_VIDEO */)
                        ? TRANSFER_FUNC_BT709 : TRANSFER_FUNC_UNDEF;
                video_color_primaries_t mc_prim =
                    (p_out->conf.video.color_standard == 6 /* BT2020 */)
                        ? COLOR_PRIMARIES_BT2020
                  : (p_out->conf.video.color_standard == 1 /* BT709 */)
                        ? COLOR_PRIMARIES_BT709 : COLOR_PRIMARIES_UNDEF;
                const int mc_kind = dan_hdr_classify(mc_xfer, mc_prim);
                if (var_Type(p_root, DAN_HDR_KIND_VAR) == 0)
                    var_Create(p_root, DAN_HDR_KIND_VAR, VLC_VAR_INTEGER);
                const int cur_kind = var_GetInteger(p_root, DAN_HDR_KIND_VAR);
                if (mc_kind > cur_kind)
                {
                    var_SetInteger(p_root, DAN_HDR_KIND_VAR, mc_kind);
                    msg_Dbg(p_dec, "dan HDR: MediaCodec urca starea %d -> %d "
                                   "(color_transfer=%d color_standard=%d)",
                            cur_kind, mc_kind,
                            p_out->conf.video.color_transfer,
                            p_out->conf.video.color_standard);

                    /* Grup 2 - renegociere vout. Cand HW image engine e activ si NU
                     * convertim, scriem colorimetria REALA in fmt_out ca
                     * decoder.c:vout_update_format sa refaca vout-ul -> Layer 1 re-decide
                     * -> android_display -> HDR passthrough. NU cand se converteste
                     * (--dan-tonemap): acolo gles2 e intentionat. */
                    const bool converting =
                           (var_InheritFloat(p_dec, "dan-tonemap-force") >= 0.5f)
                        || (var_InheritFloat(p_dec, "dan-tonemap") >= 0.5f);
                    /* Dan (2026-12-13): NU in fereastra PIP OpenGL - PIP-ul OpenGL e independent de setari (fara ele regula nu exista).
                     * Dan (2026-12-23, G1): si in fereastra PIP Suprafata (1) - acolo Setari imagine se aplica acum filmelor SDR,
                     * deci HDR-ul aflat aici trebuie sa refaca afisajul pe drumul protejat, ca pe ecranul intreg. */
                    if (var_InheritBool(p_dec, "dan-hw-adjust") && !converting
                     && dan_var_get_int(VLC_OBJECT(p_dec->obj.libvlc), "dan-pip-view-win", 0) != 2
                     && dan_hdr_kind_wide(mc_kind))
                    {
                        if (mc_xfer != TRANSFER_FUNC_UNDEF)
                            p_dec->fmt_out.video.transfer = mc_xfer;
                        if (mc_prim != COLOR_PRIMARIES_UNDEF)
                        {
                            p_dec->fmt_out.video.primaries = mc_prim;
                            if (mc_prim == COLOR_PRIMARIES_BT2020)
                                p_dec->fmt_out.video.space = COLOR_SPACE_BT2020;
                        }
                        msg_Warn(p_dec, "dan HDR: fmt_out corectat pt renegociere vout "
                                        "(transfer=%d primaries=%d)",
                                 (int)p_dec->fmt_out.video.transfer,
                                 (int)p_dec->fmt_out.video.primaries);
                    }
                }
            }
        }

        /* Dan (2026-12-16, varianta E): VP9 sigur SDR aflat din primul cadru-cheie, dar afisajul ferestrei PIP OpenGL s-a
         * deschis pe gles2 ("poate HDR") -> cerere de redecizie, O SINGURA DATA, consumata de decoder.c chiar in
         * UpdateVout de mai jos -> afisajul normal; suprafata noua e legata de MediaCodec mai jos (Grup 2, Pas 4). */
        if (p_sys->video.b_dan_vp9_sdr && !p_sys->video.b_dan_vp9_redecided
         && p_dec->fmt_out.i_codec == VLC_CODEC_ANDROID_OPAQUE
         && dan_var_get_int(VLC_OBJECT(p_dec->obj.libvlc), "dan-pip-view-win", 0) == 2
         && dan_var_get_int(VLC_OBJECT(p_dec->obj.libvlc), DAN_PIP_SEP_DIRECT_VAR, -1) == 0)
        {
            p_sys->video.b_dan_vp9_redecided = true;
            dan_var_set_int(VLC_OBJECT(p_dec->obj.libvlc), DAN_PIP_SEP_REDECIDE_VAR, 1);
            msg_Warn(p_dec, "dan pip sep: VP9 sigur SDR pe PIP OpenGL -> afisajul cerut din nou (drumul normal)");
        }

        void *dan_prev_surface = p_sys->video.p_surface;

        if (UpdateVout(p_dec) != VLC_SUCCESS)
        {
            msg_Err(p_dec, "UpdateVout failed");
            return -1;
        }

        /* Grup 2 - Pas 4: daca vout-ul s-a refacut (renegociere HDR), Surface-ul de
         * iesire s-a schimbat, iar MediaCodec e inca legat de cel vechi. Il re-legam
         * dinamic; la esec (JNI stub / driver vechi) -> restart complet MediaCodec cu
         * Surface-ul nou (fallback generic, tiparul upstream 3aff6aace9). */
        if (p_sys->api.b_direct_rendering
         && p_sys->video.p_surface != NULL && dan_prev_surface != NULL
         && p_sys->video.p_surface != dan_prev_surface)
        {
            if (DanHdrNoteStale(p_dec))
            {
                msg_Dbg(p_dec, "dan VP9 HDR: alt drum -> repornire MediaCodec");
                p_sys->i_decode_flags |= DECODE_FLAG_RESTART;
            }
            else if (p_sys->api.set_output_surface(&p_sys->api, p_sys->video.p_surface,
                                              p_sys->video.p_jsurface) != 0)
            {
                msg_Warn(p_dec, "dan HDR: setOutputSurface a esuat -> restart MediaCodec");
                p_sys->i_decode_flags |= DECODE_FLAG_RESTART;
            }
            else
                msg_Dbg(p_dec, "dan HDR: setOutputSurface OK (vout refacut)");
        }

        p_sys->b_has_format = true;
        return 0;
    }
}

/* samples will be in the following order: FL FR FC LFE BL BR BC SL SR */
static uint32_t pi_audio_order_src[] =
{
    AOUT_CHAN_LEFT, AOUT_CHAN_RIGHT, AOUT_CHAN_CENTER, AOUT_CHAN_LFE,
    AOUT_CHAN_REARLEFT, AOUT_CHAN_REARRIGHT, AOUT_CHAN_REARCENTER,
    AOUT_CHAN_MIDDLELEFT, AOUT_CHAN_MIDDLERIGHT,
};

static int Audio_ProcessOutput(decoder_t *p_dec, mc_api_out *p_out,
                               picture_t **pp_out_pic, block_t **pp_out_block)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    (void) pp_out_pic;
    assert(pp_out_block);

    if (p_out->type == MC_OUT_TYPE_BUF)
    {
        block_t *p_block = NULL;
        if (p_out->buf.p_ptr == NULL)
        {
            /* This can happen when receiving an EOS buffer */
            msg_Warn(p_dec, "Invalid buffer, dropping frame");
            return p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false);
        }

        if (!p_sys->b_has_format) {
            msg_Warn(p_dec, "Buffers returned before output format is set, dropping frame");
            return p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false);
        }

        p_block = block_Alloc(p_out->buf.i_size);
        if (!p_block)
            return -1;
        p_block->i_nb_samples = p_out->buf.i_size
                              / p_dec->fmt_out.audio.i_bytes_per_frame;

        if (p_sys->audio.b_extract)
        {
            aout_ChannelExtract(p_block->p_buffer,
                                p_dec->fmt_out.audio.i_channels,
                                p_out->buf.p_ptr, p_sys->audio.i_channels,
                                p_block->i_nb_samples, p_sys->audio.pi_extraction,
                                p_dec->fmt_out.audio.i_bitspersample);
        }
        else
            memcpy(p_block->p_buffer, p_out->buf.p_ptr, p_out->buf.i_size);

        if (p_out->buf.i_ts != 0
         && p_out->buf.i_ts != date_Get(&p_sys->audio.i_end_date))
            date_Set(&p_sys->audio.i_end_date, p_out->buf.i_ts);

        p_block->i_pts = date_Get(&p_sys->audio.i_end_date);
        p_block->i_length = date_Increment(&p_sys->audio.i_end_date,
                                           p_block->i_nb_samples)
                          - p_block->i_pts;

        if (p_sys->api.release_out(&p_sys->api, p_out->buf.i_index, false))
        {
            block_Release(p_block);
            return -1;
        }
        *pp_out_block = p_block;
        return 1;
    } else {
        uint32_t i_layout_dst;
        int      i_channels_dst;

        assert(p_out->type == MC_OUT_TYPE_CONF);

        if (p_out->conf.audio.channel_count <= 0
         || p_out->conf.audio.channel_count > 8
         || p_out->conf.audio.sample_rate <= 0)
        {
            msg_Warn(p_dec, "invalid audio properties channels count %d, sample rate %d",
                     p_out->conf.audio.channel_count,
                     p_out->conf.audio.sample_rate);
            return -1;
        }

        msg_Err(p_dec, "output: channel_count: %d, channel_mask: 0x%X, rate: %d",
                p_out->conf.audio.channel_count, p_out->conf.audio.channel_mask,
                p_out->conf.audio.sample_rate);

        p_dec->fmt_out.i_codec = VLC_CODEC_S16N;
        p_dec->fmt_out.audio.i_format = p_dec->fmt_out.i_codec;

        p_dec->fmt_out.audio.i_rate = p_out->conf.audio.sample_rate;
        date_Init(&p_sys->audio.i_end_date, p_out->conf.audio.sample_rate, 1);

        p_sys->audio.i_channels = p_out->conf.audio.channel_count;
        p_sys->audio.b_extract =
            aout_CheckChannelExtraction(p_sys->audio.pi_extraction,
                                        &i_layout_dst, &i_channels_dst,
                                        NULL, pi_audio_order_src,
                                        p_sys->audio.i_channels);

        if (p_sys->audio.b_extract)
            msg_Warn(p_dec, "need channel extraction: %d -> %d",
                     p_sys->audio.i_channels, i_channels_dst);

        p_dec->fmt_out.audio.i_physical_channels = i_layout_dst;
        aout_FormatPrepare(&p_dec->fmt_out.audio);

        if (decoder_UpdateAudioFormat(p_dec))
            return -1;

        p_sys->b_has_format = true;
        return 0;
    }
}

static void DecodeFlushLocked(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    bool b_had_input = p_sys->b_input_dequeued;

    /* Dan (2026-11-30): dupa golire decodorul o ia de la capat -> asteapta din nou cadrul-cheie */
    if (p_dec->fmt_in.i_cat == VIDEO_ES && p_sys->video.b_dan_kf_enabled)
    {
        p_sys->video.b_dan_wait_kf = true;
        p_sys->video.i_dan_kf_dropped = 0;
    }

    p_sys->b_input_dequeued = false;
    p_sys->b_flush_out = true;
    p_sys->i_preroll_end = 0;
    p_sys->b_output_ready = false;
    /* Resend CODEC_CONFIG buffer after a flush */
    p_sys->i_csd_send = 0;

    p_sys->pf_on_flush(p_dec);

    if (b_had_input && p_sys->api.flush(&p_sys->api) != VLC_SUCCESS)
    {
        AbortDecoderLocked(p_dec);
        return;
    }

    vlc_cond_broadcast(&p_sys->cond);

    while (!p_sys->b_aborted && p_sys->b_flush_out)
        vlc_cond_wait(&p_sys->dec_cond, &p_sys->lock);
}

static void DecodeFlush(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    vlc_mutex_lock(&p_sys->lock);
    DecodeFlushLocked(p_dec);
    vlc_mutex_unlock(&p_sys->lock);
}

static void *OutThread(void *data)
{
    decoder_t *p_dec = data;
    decoder_sys_t *p_sys = p_dec->p_sys;

    vlc_mutex_lock(&p_sys->lock);
    mutex_cleanup_push(&p_sys->lock);
    for (;;)
    {
        int i_index;

        /* Wait for output ready */
        while (!p_sys->b_flush_out && !p_sys->b_output_ready)
            vlc_cond_wait(&p_sys->cond, &p_sys->lock);

        if (p_sys->b_flush_out)
        {
            /* Acknowledge flushed state */
            p_sys->b_flush_out = false;
            vlc_cond_broadcast(&p_sys->dec_cond);
            continue;
        }

        int canc = vlc_savecancel();

        vlc_mutex_unlock(&p_sys->lock);

        /* Wait for an output buffer. This function returns when a new output
         * is available or if output is flushed. */
        i_index = p_sys->api.dequeue_out(&p_sys->api, -1);

        vlc_mutex_lock(&p_sys->lock);

        /* Ignore dequeue_out errors caused by flush */
        if (p_sys->b_flush_out)
        {
            /* If i_index >= 0, Release it. There is no way to know if i_index
             * is owned by us, so don't check the error. */
            if (i_index >= 0)
                p_sys->api.release_out(&p_sys->api, i_index, false);

            /* Parse output format/buffers even when we are flushing */
            if (i_index != MC_API_INFO_OUTPUT_FORMAT_CHANGED
             && i_index != MC_API_INFO_OUTPUT_BUFFERS_CHANGED)
            {
                vlc_restorecancel(canc);
                continue;
            }
        }

        /* Process output returned by dequeue_out */
        if (i_index >= 0 || i_index == MC_API_INFO_OUTPUT_FORMAT_CHANGED
         || i_index == MC_API_INFO_OUTPUT_BUFFERS_CHANGED)
        {
            struct mc_api_out out;
            int i_ret = p_sys->api.get_out(&p_sys->api, i_index, &out);

            if (i_ret == 1)
            {
                picture_t *p_pic = NULL;
                block_t *p_block = NULL;

                if (p_sys->pf_process_output(p_dec, &out, &p_pic,
                                             &p_block) == -1 && !out.b_eos)
                {
                    msg_Err(p_dec, "pf_process_output failed");
                    vlc_restorecancel(canc);
                    break;
                }
                if (p_pic)
                    decoder_QueueVideo(p_dec, p_pic);
                else if (p_block)
                    decoder_QueueAudio(p_dec, p_block);

                if (out.b_eos)
                {
                    msg_Warn(p_dec, "EOS received");
                    p_sys->b_drained = true;
                    vlc_cond_signal(&p_sys->dec_cond);
                }
            } else if (i_ret != 0)
            {
                msg_Err(p_dec, "get_out failed");
                vlc_restorecancel(canc);
                break;
            }
        }
        else
        {
            vlc_restorecancel(canc);
            break;
        }
        vlc_restorecancel(canc);
    }
    msg_Warn(p_dec, "OutThread stopped");

    /* Signal DecoderFlush that the output thread aborted */
    p_sys->b_aborted = true;
    vlc_cond_signal(&p_sys->dec_cond);

    vlc_cleanup_pop();
    vlc_mutex_unlock(&p_sys->lock);

    return NULL;
}

static block_t *GetNextBlock(decoder_sys_t *p_sys, block_t *p_block)
{
    if (p_sys->i_csd_send < p_sys->i_csd_count)
        return p_sys->pp_csd[p_sys->i_csd_send++];
    else
        return p_block;
}

static int QueueBlockLocked(decoder_t *p_dec, block_t *p_in_block,
                            bool b_drain)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    block_t *p_block = NULL;
    bool b_dequeue_timeout = false;

    assert(p_sys->api.b_started);

    if ((p_sys->api.i_quirks & MC_API_QUIRKS_NEED_CSD) && !p_sys->i_csd_count
     && !p_sys->b_adaptive)
        return VLC_EGENERIC; /* Wait for CSDs */

    /* Queue CSD blocks and input blocks */
    while (b_drain || (p_block = GetNextBlock(p_sys, p_in_block)))
    {
        int i_index;

        vlc_mutex_unlock(&p_sys->lock);
        /* Wait for an input buffer. This function returns when a new input
         * buffer is available or after 2secs of timeout. */
        i_index = p_sys->api.dequeue_in(&p_sys->api,
                                        p_sys->api.b_direct_rendering ?
                                        INT64_C(2000000) : -1);
        vlc_mutex_lock(&p_sys->lock);

        if (p_sys->b_aborted)
            return VLC_EGENERIC;

        bool b_config = false;
        vlc_tick_t i_ts = 0;
        p_sys->b_input_dequeued = true;
        const void *p_buf = NULL;
        size_t i_size = 0;

        if (i_index >= 0)
        {
            assert(b_drain || p_block != NULL);
            if (p_block != NULL)
            {
                b_config = (p_block->i_flags & BLOCK_FLAG_CSD);
                if (!b_config)
                {
                    i_ts = p_block->i_pts;
                    if (!i_ts && p_block->i_dts)
                        i_ts = p_block->i_dts;
                }
                p_buf = p_block->p_buffer;
                i_size = p_block->i_buffer;
            }

            if (p_sys->api.queue_in(&p_sys->api, i_index, p_buf, i_size,
                                    i_ts, b_config) == 0)
            {
                if (!b_config && p_block != NULL)
                {
                    if (p_block->i_flags & BLOCK_FLAG_PREROLL)
                        p_sys->i_preroll_end = i_ts;

                    /* Dan (2026-12-05, H264): ceasul de 3 s porneste la PRIMUL bloc trimis (nu la deschidere) */
                    if (p_sys->b_dan_forced && p_sys->i_dan_forced_t0 == 0)
                        p_sys->i_dan_forced_t0 = mdate();

                    /* One input buffer is queued, signal OutThread that will
                     * fetch output buffers */
                    p_sys->b_output_ready = true;
                    vlc_cond_broadcast(&p_sys->cond);

                    assert(p_block == p_in_block),
                    p_in_block = NULL;
                }
                b_dequeue_timeout = false;
                if (b_drain)
                    break;
            } else
            {
                msg_Err(p_dec, "queue_in failed");
                goto error;
            }
        }
        else if (i_index == MC_API_INFO_TRYAGAIN)
        {
            /* HACK: When direct rendering is enabled, there is a possible
             * deadlock between the Decoder and the Vout. It happens when the
             * Vout is paused and when the Decoder is flushing. In that case,
             * the Vout won't release any output buffers, therefore MediaCodec
             * won't dequeue any input buffers. To work around this issue,
             * release all output buffers if DecodeBlock is waiting more than
             * 2secs for a new input buffer. */
            if (!b_dequeue_timeout)
            {
                msg_Warn(p_dec, "Decoder stuck: invalidate all buffers");
                InvalidateAllPictures(p_dec);
                b_dequeue_timeout = true;
                continue;
            }
            else
            {
                msg_Err(p_dec, "dequeue_in timeout: no input available for 2secs");
                goto error;
            }
        }
        else
        {
            msg_Err(p_dec, "dequeue_in failed");
            goto error;
        }
    }

    if (b_drain)
    {
        msg_Warn(p_dec, "EOS sent, waiting for OutThread");

        /* Wait for the OutThread to stop (and process all remaining output
         * frames. Use a timeout here since we can't know if all decoders will
         * behave correctly. */
        vlc_tick_t deadline = mdate() + INT64_C(3000000);
        while (!p_sys->b_aborted && !p_sys->b_drained
            && vlc_cond_timedwait(&p_sys->dec_cond, &p_sys->lock, deadline) == 0);

        if (!p_sys->b_drained)
        {
            msg_Err(p_dec, "OutThread timed out");
            AbortDecoderLocked(p_dec);
        }
        p_sys->b_drained = false;
    }

    return VLC_SUCCESS;

error:
    AbortDecoderLocked(p_dec);
    return VLC_EGENERIC;
}

static int DecodeBlock(decoder_t *p_dec, block_t *p_in_block)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    int i_ret;

    vlc_mutex_lock(&p_sys->lock);

    /* Dan (2026-12-05, H264): decodorul HW fortat (profil nedeclarat) - eroare oricand (si dupa cadre, unde
     * altfel imaginea ar ramane blocata) sau niciun cadru in 3 s de la primul bloc -> SW + tinut minte. */
    if (p_sys->b_dan_forced && !p_sys->b_dan_forced_ok
     && (p_sys->b_aborted
      || (p_sys->i_dan_forced_t0 != 0 && mdate() - p_sys->i_dan_forced_t0 > INT64_C(3000000))))
    {
        msg_Warn(p_dec, "dan profil nedeclarat: %s profil %d NU merge pe HW (%s) -> SW, tinut minte",
                 p_sys->api.psz_mime, p_sys->i_dan_forced_profile,
                 p_sys->b_aborted ? "eroare" : "niciun cadru in 3 s");
        DanHwProfileMemSet(VLC_OBJECT(p_dec->obj.libvlc), p_sys->api.psz_mime,
                           p_sys->i_dan_forced_profile, false);
        goto reload;
    }
    if (p_sys->b_dan_forced && p_sys->b_aborted)
    {   /* a mers, apoi eroare: SW in loc de imagine blocata (doar la decodorul fortat) */
        msg_Warn(p_dec, "dan profil nedeclarat: eroare dupa cadre -> SW");
        goto reload;
    }

    if (p_sys->b_aborted)
    {
        if (p_sys->b_has_format)
            goto end;
        else
            goto reload;
    }

    if (p_in_block == NULL)
    {
        /* No input block, decoder is draining */
        msg_Err(p_dec, "Decoder is draining");

        if (p_sys->b_output_ready)
            QueueBlockLocked(p_dec, NULL, true);
        goto end;
    }

    if (p_in_block->i_flags & (BLOCK_FLAG_DISCONTINUITY|BLOCK_FLAG_CORRUPTED))
    {
        if (p_sys->b_output_ready)
            QueueBlockLocked(p_dec, NULL, true);
        DecodeFlushLocked(p_dec);
        if (p_sys->b_aborted)
            goto end;
        if (p_in_block->i_flags & BLOCK_FLAG_CORRUPTED)
            goto end;
    }

    if (p_in_block->i_flags & BLOCK_FLAG_INTERLACED_MASK
     && !(p_sys->api.i_quirks & MC_API_VIDEO_QUIRKS_SUPPORT_INTERLACED))
    {
        /* Before Android 21 and depending on the vendor, MediaCodec can
         * crash or be in an inconsistent state when decoding interlaced
         * videos. See OMXCodec_GetQuirks() for a white list of decoders
         * that supported interlaced videos before Android 21. */
        msg_Warn(p_dec, "codec doesn't support interlaced videos");
        goto reload;
    }

    /* Dan (2026-11-30): asteptarea cadrului-cheie dupa pornire / golire (vezi DanBlockIsKey). Inainte de pf_on_new_block,
     * ca un bloc aruncat sa nu lase urme (stampile de timp, CSD). Blocul aruncat e eliberat la "end", fara eroare. */
    if (p_dec->fmt_in.i_cat == VIDEO_ES && p_sys->video.b_dan_wait_kf)
    {
        const int i_key = DanBlockIsKey(p_dec, p_in_block);
        if (i_key == 0 && p_sys->video.i_dan_kf_dropped < DAN_KF_MAX_DROP)
        {
            if (p_sys->video.i_dan_kf_dropped++ == 0)
                msg_Dbg(p_dec, "dan kf: pornit la mijlocul filmului - astept cadrul-cheie");
            goto end;
        }
        if (i_key == 0)
            msg_Warn(p_dec, "dan kf: niciun cadru-cheie in %u blocuri - se trimite fara asteptare",
                     p_sys->video.i_dan_kf_dropped);
        else if (i_key < 0)
            msg_Dbg(p_dec, "dan kf: cadru nerecunoscut (%4.4s) - fara asteptare", (const char *)&p_dec->fmt_in.i_codec);
        else if (p_sys->video.i_dan_kf_dropped)
            msg_Dbg(p_dec, "dan kf: cadru-cheie dupa %u blocuri aruncate", p_sys->video.i_dan_kf_dropped);
        p_sys->video.b_dan_wait_kf = false;
        p_sys->video.i_dan_kf_dropped = 0;
    }

    /* Dan (2026-12-16, varianta E): fereastra PIP OpenGL decide la deschiderea afisajului, inainte de orice cadru. La VP9
     * fara culori in container decizia e "poate HDR" (PIP OpenGL). Primul cadru-cheie spune sigur (aceeasi regula ca
     * Nr.99, dan_vp9_hdr.h): 8 biti sau alt spatiu decat BT.2020 = SIGUR SDR -> semnalul "sigur SDR" se aprinde, iar la
     * formatul de iesire (Video_ProcessOutput) afisajul e cerut din nou -> afisajul normal, ca la orice film SDR.
     * DOAR in fereastra PIP OpenGL ("dan-pip-view-win" = 2); ecranul intreg si celelalte moduri neatinse. */
    if (p_dec->fmt_in.i_cat == VIDEO_ES && p_dec->fmt_in.i_codec == VLC_CODEC_VP9
     && !p_sys->video.b_dan_vp9_checked
     && dan_var_get_int(VLC_OBJECT(p_dec->obj.libvlc), "dan-pip-view-win", 0) == 2)
    {
        vlc_object_t *p_lib = VLC_OBJECT(p_dec->obj.libvlc);
        const video_format_t *v = &p_dec->fmt_in.video;
        if (!DanXpsIsSdr(v->primaries, v->transfer) || dan_var_get_int(p_lib, DAN_SRC_SDR_VAR, 0) == 1)
            p_sys->video.b_dan_vp9_checked = true;   /* containerul a spus deja (HDR sau sigur SDR) */
        else
        {
            const int i_hdr = dan_vp9_keyframe_hdr(p_in_block->p_buffer, p_in_block->i_buffer);
            if (i_hdr >= 0)
            {
                p_sys->video.b_dan_vp9_checked = true;
                if (i_hdr == 0)
                {
                    p_sys->video.b_dan_vp9_sdr = true;
                    dan_var_set_int(p_lib, DAN_SRC_SDR_VAR, 1);
                    msg_Warn(p_dec, "dan pip sep: VP9 sigur SDR din flux (primul cadru-cheie)");
                }
                else
                    msg_Dbg(p_dec, "dan pip sep: VP9 HDR posibil din flux (10 biti + BT.2020 / necunoscut)");
            }
        }
    }

    /* Dan (2026-12-23, G3): VP9 fara culori in container cu Setari imagine HW (fara conversie), in afara ferestrei PIP
     * OpenGL: primul cadru-cheie (dan_vp9_hdr.h - date din flux, aceleasi pe orice procesor) spune 10 biti + BT.2020
     * -> primariile BT.2020 scrise in formatul de iesire INAINTE de primul format MediaCodec ->
     * UpdateVout reface afisajul -> protectia HDR (opengl/display.c, converter_android_adjust.c: BT.2020 fara transfer
     * = HDR) il trimite pe drumul protejat. Nu depinde de ce raporteaza driverul. 8 biti / alt spatiu = neatins. */
    if (p_dec->fmt_in.i_cat == VIDEO_ES && p_dec->fmt_in.i_codec == VLC_CODEC_VP9
     && !p_sys->video.b_dan_vp9_hdr_checked)
    {
        vlc_object_t *p_lib = VLC_OBJECT(p_dec->obj.libvlc);
        const video_format_t *v = &p_dec->fmt_in.video;
        const bool converting = (var_InheritFloat(p_dec, "dan-tonemap-force") >= 0.5f)
                             || (var_InheritFloat(p_dec, "dan-tonemap") >= 0.5f);
        if (!var_InheritBool(p_dec, "dan-hw-adjust") || converting
         || dan_var_get_int(p_lib, "dan-pip-view-win", 0) == 2
         || !DanXpsIsSdr(v->primaries, v->transfer) || dan_var_get_int(p_lib, DAN_SRC_SDR_VAR, 0) == 1)
            p_sys->video.b_dan_vp9_hdr_checked = true;   /* nu e cazul / containerul a spus deja */
        else
        {
            const int i_hdr = dan_vp9_keyframe_hdr(p_in_block->p_buffer, p_in_block->i_buffer);
            if (i_hdr >= 0)
            {
                p_sys->video.b_dan_vp9_hdr_checked = true;
                if (i_hdr == 1)
                {
                    p_dec->fmt_out.video.primaries = COLOR_PRIMARIES_BT2020;
                    p_dec->fmt_out.video.space = COLOR_SPACE_BT2020;
                    msg_Warn(p_dec, "dan HDR: VP9 HDR din flux (primul cadru-cheie) -> afisajul refacut pe drumul protejat");
                }
                else
                    msg_Dbg(p_dec, "dan HDR: VP9 SDR din flux (primul cadru-cheie)");
            }
        }
    }

    /* Parse input block */
    if ((i_ret = p_sys->pf_on_new_block(p_dec, &p_in_block)) != 1)
    {
        if (i_ret != 0)
        {
            AbortDecoderLocked(p_dec);
            msg_Err(p_dec, "pf_on_new_block failed");
        }
        goto end;
    }
    if (p_sys->i_decode_flags & (DECODE_FLAG_DRAIN|DECODE_FLAG_RESTART))
    {
        msg_Warn(p_dec, "Draining from DecodeBlock");
        const bool b_restart = p_sys->i_decode_flags & DECODE_FLAG_RESTART;
        p_sys->i_decode_flags = 0;

        /* Drain and flush before restart to unblock OutThread */
        if (p_sys->b_output_ready)
            QueueBlockLocked(p_dec, NULL, true);
        DecodeFlushLocked(p_dec);
        if (p_sys->b_aborted)
            goto end;

        if (b_restart)
        {
            StopMediaCodec(p_dec);

            int i_ret = StartMediaCodec(p_dec);
            switch (i_ret)
            {
            case VLC_SUCCESS:
                msg_Warn(p_dec, "Restarted from DecodeBlock");
                break;
            case VLC_ENOOBJ:
                break;
            default:
                msg_Err(p_dec, "StartMediaCodec failed");
                AbortDecoderLocked(p_dec);
                goto end;
            }
        }
    }

    /* Abort if MediaCodec is not yet started */
    if (p_sys->api.b_started)
        QueueBlockLocked(p_dec, p_in_block, false);

end:
    if (p_in_block)
        block_Release(p_in_block);
    /* Too late to reload here, we already modified/released the input block,
     * do it next time. */
    int ret = p_sys->b_aborted && p_sys->b_has_format ? VLCDEC_ECRITICAL
                                                      : VLCDEC_SUCCESS;
    vlc_mutex_unlock(&p_sys->lock);
    return ret;

reload:
    vlc_mutex_unlock(&p_sys->lock);
    /* Add an empty variable so that mediacodec won't be loaded again
     * for this ES */
    var_Create(p_dec, "mediacodec-failed", VLC_VAR_VOID);
    return VLCDEC_RELOAD;
}

static int Video_OnNewBlock(decoder_t *p_dec, block_t **pp_block)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    block_t *p_block = *pp_block;

    timestamp_FifoPut(p_sys->video.timestamp_fifo,
                      p_block->i_pts ? VLC_TICK_INVALID : p_block->i_dts);

    return 1;
}

/* Dan (2026-11-22): filtrarea cadrului HEVC (Annex B) inainte de decodor, dovedita prin teste pe
 * Sony + streamer (GOAT, From Beyond):
 *  - NAL 62/63 (Dolby Vision RPU/EL) - eliminate: playerul nu are decodor DV (trimite "video/hevc"),
 *    reda baza HDR10; pachetele DV nu folosesc la nimic;
 *  - SEI prefix (NAL 39): se PASTREAZA DOAR mesajele 137 (masterizare) si 144 (MaxCLL/MaxFALL),
 *    restul mesajelor SEI se elimina.
 *    De ce: pe streamer, mesajele SEI ramase (informatii HDR dinamice - "per frame metadata blob")
 *    erau refuzate de sistemul de afisare cand combina filmul cu meniu/PIP -> clipire la 1-10 s;
 *    pe Sony, FARA 137/144 decodorul se bloca ("buffer deadlock" / rebufferizare la ~5 s).
 *    Teste 22.11: tot SEI scos -> Sony blocat; doar 137/144 scoase -> Sony blocat + streamer clipea;
 *    DOAR 137/144 pastrate -> Sony 0 blocaje, streamer fara clipire (confirmat de Dan).
 * Fara NAL 62/63/39 -> cadru neatins, fara copiere (o singura trecere de cautare). */

/* urmatorul NAL Annex B incepand de la i_pos: i_start = codul de start (cu zeroul din fata, daca e
 * pe 4 octeti), i_hdr = antetul NAL, i_end = sfarsitul (inaintea codului de start urmator).
 * false = nu mai exista cod de start. */
typedef struct { size_t i_start, i_hdr, i_end; } dan_nal_t;

static bool DanNextNal(const uint8_t *p, size_t i_size, size_t i_pos, dan_nal_t *n)
{
    size_t i = i_pos;
    while (i + 3 <= i_size && !(p[i] == 0 && p[i+1] == 0 && p[i+2] == 1))
        i++;
    if (i + 3 > i_size)
        return false;
    n->i_start = (i > i_pos && p[i-1] == 0) ? i - 1 : i;
    n->i_hdr = i + 3;
    size_t j = n->i_hdr;
    while (j + 3 <= i_size && !(p[j] == 0 && p[j+1] == 0 && p[j+2] == 1))
        j++;
    if (j + 3 > i_size)
        j = i_size;
    else if (j > n->i_hdr && p[j-1] == 0)
        j--; /* zeroul apartine codului de start pe 4 octeti urmator */
    n->i_end = j;
    return true;
}

/* Rescrie un SEI prefix pastrand DOAR mesajele 137/144. Intoarce: -1 = neatins (nimic de scos sau
 * nu se poate citi sigur), 0 = SEI ramas gol (se elimina tot), >0 = lungimea scrisa in out
 * (antet + RBSP refacut si re-protejat). out are loc pentru 2*len + 8. */
static ssize_t DanSeiWithoutHdr(const uint8_t *nal, size_t len, uint8_t *out)
{
    if (len < 3)
        return -1;
    uint8_t *rbsp = malloc(len);
    if (!rbsp)
        return -1;
    /* scoate octetii de protectie 0x03 (00 00 03) */
    size_t n = 0, z = 0;
    for (size_t i = 2; i < len; i++)
    {
        if (z >= 2 && nal[i] == 0x03) { z = 0; continue; }
        z = (nal[i] == 0) ? z + 1 : 0;
        rbsp[n++] = nal[i];
    }
    /* parcurge mesajele; pastreaza intervalele celor care NU sunt 137/144 */
    uint8_t *kept = malloc(n + 8);
    if (!kept) { free(rbsp); return -1; }
    size_t pos = 0, k = 0;
    bool b_removed = false, b_ok = true;
    while (pos < n && !(pos == n - 1 && rbsp[pos] == 0x80))
    {
        size_t msg_start = pos;
        unsigned type = 0, size = 0;
        while (pos < n && rbsp[pos] == 0xFF) { type += 255; pos++; }
        if (pos >= n) { b_ok = false; break; }
        type += rbsp[pos++];
        while (pos < n && rbsp[pos] == 0xFF) { size += 255; pos++; }
        if (pos >= n) { b_ok = false; break; }
        size += rbsp[pos++];
        if (pos + size > n) { b_ok = false; break; }
        pos += size;
        if (type != 137 && type != 144) /* se elimina tot ce NU e 137/144 */
            b_removed = true;
        else
        {
            memcpy(&kept[k], &rbsp[msg_start], pos - msg_start);
            k += pos - msg_start;
        }
    }
    free(rbsp);
    if (!b_ok || !b_removed) { free(kept); return -1; }
    if (k == 0) { free(kept); return 0; }
    kept[k++] = 0x80; /* rbsp_trailing_bits */
    /* antetul NAL + RBSP re-protejat (00 00 0x, x<=3 -> 00 00 03 0x) */
    size_t o = 0;
    out[o++] = nal[0];
    out[o++] = nal[1];
    z = 0;
    for (size_t i = 0; i < k; i++)
    {
        if (z >= 2 && kept[i] <= 3) { out[o++] = 0x03; z = 0; }
        out[o++] = kept[i];
        z = (kept[i] == 0) ? z + 1 : 0;
    }
    free(kept);
    return (ssize_t)o;
}

/* Intoarce cadrul filtrat (alt bloc daca s-a schimbat ceva, altfel acelasi). *pb_changed = true
 * daca s-a eliminat ceva. */
static block_t *DanFilterHevcNals(block_t *p_block, bool *pb_changed)
{
    const uint8_t *p = p_block->p_buffer;
    const size_t i_size = p_block->i_buffer;
    dan_nal_t nal;
    *pb_changed = false;

    /* trecerea 1: e ceva de facut? (cazul obisnuit: nu -> cadru neatins, fara copiere) */
    bool b_work = false;
    for (size_t i = 0; !b_work && DanNextNal(p, i_size, i, &nal); i = nal.i_end)
    {
        if (nal.i_hdr < nal.i_end)
        {
            const unsigned t = (p[nal.i_hdr] >> 1) & 0x3f;
            if (t == 62 || t == 63 || t == 39)
                b_work = true;
        }
        if (nal.i_end >= i_size)
            break;
    }
    if (!b_work)
        return p_block;

    /* trecerea 2: construieste cadrul nou */
    block_t *p_out = block_Alloc(2 * i_size + 64);
    if (!p_out)
        return p_block;
    uint8_t *o = p_out->p_buffer;
    size_t w = 0;
    bool b_changed = false, b_any = false;
    size_t i = 0;
    if (!DanNextNal(p, i_size, 0, &nal))
    {
        block_Release(p_out);
        return p_block;
    }
    /* ce e inainte de primul cod de start ramane neatins */
    memcpy(o, p, nal.i_start);
    w = nal.i_start;
    for (i = nal.i_start; DanNextNal(p, i_size, i, &nal); i = nal.i_end)
    {
        const size_t whole = nal.i_end - nal.i_start;
        const unsigned t = (nal.i_hdr < nal.i_end) ? ((p[nal.i_hdr] >> 1) & 0x3f) : 0xff;
        if (t == 62 || t == 63)
            b_changed = true;                       /* Dolby Vision: eliminat */
        else if (t == 39)
        {
            memcpy(&o[w], "\x00\x00\x00\x01", 4);
            ssize_t r = DanSeiWithoutHdr(&p[nal.i_hdr], nal.i_end - nal.i_hdr, &o[w + 4]);
            if (r < 0)
            {   /* fara 137/144 (sau necitibil) -> SEI neatins */
                memcpy(&o[w], &p[nal.i_start], whole);
                w += whole;
                b_any = true;
            }
            else
            {
                b_changed = true;
                if (r > 0) { w += 4 + (size_t)r; b_any = true; }
            }
        }
        else
        {
            memcpy(&o[w], &p[nal.i_start], whole);
            w += whole;
            b_any = true;
        }
        if (nal.i_end >= i_size)
            break;
    }
    if (!b_changed || !b_any)
    {
        block_Release(p_out);
        return p_block;
    }
    p_out->i_buffer = w;
    block_CopyProperties(p_out, p_block);
    block_Release(p_block);
    *pb_changed = true;
    return p_out;
}

static int VideoHXXX_OnNewBlock(decoder_t *p_dec, block_t **pp_block)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    struct hxxx_helper *hh = &p_sys->video.hh;
    bool b_config_changed = false;
    bool *p_config_changed = p_sys->b_adaptive ? NULL : &b_config_changed;

    *pp_block = hh->pf_process_block(hh, *pp_block, p_config_changed);
    if (!*pp_block)
        return 0;
    if (p_dec->fmt_in.i_codec == VLC_CODEC_HEVC)
    {
        bool b_changed;
        *pp_block = DanFilterHevcNals(*pp_block, &b_changed);
        if (b_changed && !p_sys->video.b_dan_dv_stripped)
        {
            p_sys->video.b_dan_dv_stripped = true;
            msg_Dbg(p_dec, "dan HEVC: eliminate pachete Dolby Vision si mesajele SEI in afara de 137/144");
        }
    }
    if (b_config_changed)
    {
        bool b_size_changed;
        int i_ret;
        switch (p_dec->fmt_in.i_codec)
        {
        case VLC_CODEC_H264:
            if (hh->h264.i_sps_count > 0 || hh->h264.i_pps_count > 0)
                i_ret = H264SetCSD(p_dec, &b_size_changed);
            else
                i_ret = VLC_EGENERIC;
            break;
        case VLC_CODEC_HEVC:
            if (hh->hevc.i_vps_count > 0 || hh->hevc.i_sps_count > 0 ||
                hh->hevc.i_pps_count > 0 )
                i_ret = HEVCSetCSD(p_dec, &b_size_changed);
            else
                i_ret = VLC_EGENERIC;
            break;
        }
        if (i_ret != VLC_SUCCESS)
            return i_ret;
        if (b_size_changed || !p_sys->api.b_started)
        {
            if (p_sys->api.b_started)
                msg_Err(p_dec, "SPS/PPS changed during playback and "
                        "video size are different. Restart it !");
            p_sys->i_decode_flags |= DECODE_FLAG_RESTART;
        } else
        {
            msg_Err(p_dec, "SPS/PPS changed during playback. Drain it");
            p_sys->i_decode_flags |= DECODE_FLAG_DRAIN;
        }
    }

    return Video_OnNewBlock(p_dec, pp_block);
}

static int VideoMPEG2_OnNewBlock(decoder_t *p_dec, block_t **pp_block)
{
    if (pp_block == NULL || (*pp_block)->i_buffer <= 7)
        return 1;

    decoder_sys_t *p_sys = p_dec->p_sys;
    const int startcode = (*pp_block)->p_buffer[3];

    /* DAR aspect ratio from the DVD MPEG2 standard */
    static const int mpeg2_aspect[16][2] =
    {
        {0,0}, /* reserved */
        {0,0}, /* DAR = 0:0 will result in SAR = 1:1 */
        {4,3}, {16,9}, {221,100},
        /* reserved */
        {0,0}, {0,0}, {0,0}, {0,0}, {0,0}, {0,0}, {0,0}, {0,0}, {0,0},
        {0,0}, {0,0}
    };

    if (startcode == 0xB3 /* SEQUENCE_HEADER_STARTCODE */)
    {
        int mpeg_dar_code = (*pp_block)->p_buffer[7] >> 4;

        if (mpeg_dar_code >= 16)
            return 0;

        p_sys->video.i_mpeg_dar_num = mpeg2_aspect[mpeg_dar_code][0];
        p_sys->video.i_mpeg_dar_den = mpeg2_aspect[mpeg_dar_code][1];
    }

    return 1;
}

static int VideoVC1_OnNewBlock(decoder_t *p_dec, block_t **pp_block)
{
    block_t *p_block = *pp_block;

    /* Adding frame start code */
    p_block = *pp_block = block_Realloc(p_block, 4, p_block->i_buffer);
    if (p_block == NULL)
        return VLC_ENOMEM;
    p_block->p_buffer[0] = 0x00;
    p_block->p_buffer[1] = 0x00;
    p_block->p_buffer[2] = 0x01;
    p_block->p_buffer[3] = 0x0d;

    return Video_OnNewBlock(p_dec, pp_block);
}

static void Video_OnFlush(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    timestamp_FifoEmpty(p_sys->video.timestamp_fifo);
    /* Invalidate all pictures that are currently in flight
     * since flushing make all previous indices returned by
     * MediaCodec invalid. */
    if (p_sys->api.b_direct_rendering)
        InvalidateAllPictures(p_dec);
}

static int Audio_OnNewBlock(decoder_t *p_dec, block_t **pp_block)
{
    decoder_sys_t *p_sys = p_dec->p_sys;
    block_t *p_block = *pp_block;

    /* We've just started the stream, wait for the first PTS. */
    if (!date_Get(&p_sys->audio.i_end_date))
    {
        if (p_block->i_pts <= VLC_TICK_INVALID)
            return 0;
        date_Set(&p_sys->audio.i_end_date, p_block->i_pts);
    }

    return 1;
}

static void Audio_OnFlush(decoder_t *p_dec)
{
    decoder_sys_t *p_sys = p_dec->p_sys;

    date_Set(&p_sys->audio.i_end_date, VLC_TICK_INVALID);
}
