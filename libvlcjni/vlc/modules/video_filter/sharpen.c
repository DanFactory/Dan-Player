/*****************************************************************************
 * sharpen.c: Sharpen video filter
 *****************************************************************************
 * Copyright (C) 2003-2007 VLC authors and VideoLAN
 * $Id$
 *
 * Author: Jérémy DEMEULE <dj_mulder at djduron dot no-ip dot org>
 *         Jean-Baptiste Kempf <jb at videolan dot org>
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

/* The sharpen filter. */
/*
 * static int filter[] = { -1, -1, -1,
 *                         -1,  8, -1,
 *                         -1, -1, -1 };
 */

/*****************************************************************************
 * Preamble
 *****************************************************************************/

#ifdef HAVE_CONFIG_H
# include "config.h"
#endif

#include <assert.h>
#include <vlc_common.h>
#include <vlc_atomic.h>
#include <vlc_threads.h>
#include <vlc_plugin.h>
#include <vlc_filter.h>
#include <vlc_picture.h>
#include "filter_picture.h"

#define SIG_TEXT N_("Sharpen strength (0-2)")
#define SIG_LONGTEXT N_("Set the Sharpen strength, between 0 and 2. Defaults to 0.05.")

/*****************************************************************************
 * Local prototypes
 *****************************************************************************/
static int  Create    ( vlc_object_t * );
static void Destroy   ( vlc_object_t * );

static picture_t *Filter( filter_t *, picture_t * );

/* Dan - min/max intregi pt soft-clamp-ul Sigma. */
static inline int dan_imin(int a, int b) { return a < b ? a : b; }
static inline int dan_imax(int a, int b) { return a > b ? a : b; }

static int SharpenCallback( vlc_object_t *, char const *,
                            vlc_value_t, vlc_value_t, void * );
/* Dan - callback separat pt "sharpen-ls" (amount LumaSharpen, mode 1). Optiune nativa
 * proprie ca sa NU largim range-ul lui "sharpen-sigma" (Sigma, mode 0). */
static int LsCallback( vlc_object_t *, char const *,
                       vlc_value_t, vlc_value_t, void * );

#define SHARPEN_HELP N_("Augment contrast between contours.")
#define FILTER_PREFIX "sharpen-"

/* Dan - 2-thread pe calea SW 8-bit NEON (Sigma + LumaSharpen): cadrul se imparte in 2 benzi
 * orizontale, un worker persistent + thread-ul apelant. Doar pe ARM/NEON (Streamer = arm32);
 * 10-bit si scalarul non-NEON raman single-thread, neatinse. */
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
# define DAN_SHARPEN_THREADED 1
/* Sub cate linii interioare nu merita overhead-ul de thread -> single-thread. */
# define DAN_SHARPEN_MT_MIN_LINES 64
static void *SharpenWorker( void * );   /* definit mai jos, in blocul NEON */
#endif

/*****************************************************************************
 * Module descriptor
 *****************************************************************************/
vlc_module_begin ()
    set_description( N_("Sharpen video filter") )
    set_shortname( N_("Sharpen") )
    set_help(SHARPEN_HELP)
    set_category( CAT_VIDEO )
    set_subcategory( SUBCAT_VIDEO_VFILTER )
    set_capability( "video filter", 0 )
    add_float_with_range( FILTER_PREFIX "sigma", 0.05, 0.0, 2.0,
        SIG_TEXT, SIG_LONGTEXT, false )
    change_safe()
    /* Dan Player Universal: algoritm claritate. 0 = Sigma (implementarea originala
     * VLC, neatinsa), 1 = LumaSharpen (unsharp mask uniform pe luma). */
    add_integer_with_range( FILTER_PREFIX "mode", 0, 0, 1,
        "Sharpen algorithm", NULL, false )
    change_safe()
    /* Dan Player Universal: amount pt LumaSharpen (mode 1). Optiune nativa SEPARATA de
     * "sigma" (mode 0) - range 0..4.0 ca sliderul dublat sa nu fie plafonat de clamp-ul
     * lui "sigma" (0..2.0). Nefolosita cand mode == 0. */
    add_float_with_range( FILTER_PREFIX "ls", 0.0, 0.0, 4.0,
        "LumaSharpen amount (0-4)", NULL, false )
    change_safe()
    add_shortcut( "sharpen" )
    set_callbacks( Create, Destroy )
vlc_module_end ()

static const char *const ppsz_filter_options[] = {
    "sigma", "mode", "ls", NULL
};

/* Dan - LumaSharpen (mode 1): unsharp mask uniform pe luma, lumina liniara aproximata
 * prin c*c / sqrt, deadzone ~1 LSB. Ramura mode 0 (Sigma) = implementarea originala VLC. */
#define IS_YUV_420_10BITS(fmt) (fmt == VLC_CODEC_I420_10L ||    \
                                fmt == VLC_CODEC_I420_10B)

/*****************************************************************************
 * filter_sys_t: Sharpen video filter descriptor
 *****************************************************************************
 * This structure is part of the video output thread descriptor.
 * It describes the Sharpen specific properties of an output thread.
 *****************************************************************************/

struct filter_sys_t
{
    atomic_int sigma;      /* Sigma (mode 0), fixed-point << 20 ; clamp la 0..2.0 */
    atomic_int ls_sigma;   /* Dan: LumaSharpen amount (mode 1), fixed-point << 20 ; clamp la 0..4.0 */
    int mode;   /* Dan Pas 2: 0 = Sigma (Laplacian), 1 = LumaSharpen (unsharp uniform pe luma) */

#ifdef DAN_SHARPEN_THREADED
    /* Dan - 1 worker persistent pt banda de jos a cadrului (banda de sus o face apelantul). */
    vlc_thread_t worker;
    bool         b_worker;      /* worker-ul chiar a pornit (altfel: single-thread) */
    vlc_sem_t    sem_work;      /* apelant -> worker: exista o banda de procesat */
    vlc_sem_t    sem_done;      /* worker -> apelant: banda gata */
    atomic_bool  b_exit;        /* Destroy: cere worker-ului sa iasa din bucla */
    /* job pt worker, rescris de Filter() la fiecare cadru inainte de sem_post(sem_work) */
    uint8_t       *job_dst;
    const uint8_t *job_src;
    int            job_ss, job_os;
    unsigned       job_y0, job_y1, job_width;
    int            job_coeff, job_mode;
    bool           job_is16;   /* Dan: 0 = calea 8-bit NEON, 1 = calea 10-bit (16-bit) NEON */
#endif
};

/*****************************************************************************
 * Create: allocates Sharpen video thread output method
 *****************************************************************************
 * This function allocates and initializes a Sharpen vout method.
 *****************************************************************************/
static int Create( vlc_object_t *p_this )
{
    filter_t *p_filter = (filter_t *)p_this;

    const vlc_fourcc_t fourcc = p_filter->fmt_in.video.i_chroma;
    const vlc_chroma_description_t *p_chroma = vlc_fourcc_GetChromaDescription( fourcc );
    if( !p_chroma || p_chroma->plane_count != 3 ||
        (p_chroma->pixel_size != 1 &&
         p_filter->fmt_in.video.i_chroma != VLC_CODEC_I420_10L &&
         p_filter->fmt_in.video.i_chroma != VLC_CODEC_I420_10B)) {
        msg_Dbg( p_filter, "Unsupported chroma (%4.4s)", (char*)&fourcc );
        return VLC_EGENERIC;
    }

    /* Allocate structure */
    p_filter->p_sys = malloc( sizeof( filter_sys_t ) );
    if( p_filter->p_sys == NULL )
        return VLC_ENOMEM;

    p_filter->pf_video_filter = Filter;

    config_ChainParse( p_filter, FILTER_PREFIX, ppsz_filter_options,
                   p_filter->p_cfg );

    atomic_init(&p_filter->p_sys->sigma,
                var_CreateGetFloatCommand(p_filter, FILTER_PREFIX "sigma")
                * (1 << 20));

    /* Dan: amount LumaSharpen (mode 1), optiune nativa separata de "sigma". */
    atomic_init(&p_filter->p_sys->ls_sigma,
                var_CreateGetFloatCommand(p_filter, FILTER_PREFIX "ls")
                * (1 << 20));

    /* Dan: algoritm claritate. 0 = Sigma (original VLC), 1 = LumaSharpen. */
    p_filter->p_sys->mode =
        var_CreateGetIntegerCommand(p_filter, FILTER_PREFIX "mode") ? 1 : 0;

    var_AddCallback( p_filter, FILTER_PREFIX "sigma",
                     SharpenCallback, p_filter->p_sys );
    var_AddCallback( p_filter, FILTER_PREFIX "ls",
                     LsCallback, p_filter->p_sys );

#ifdef DAN_SHARPEN_THREADED
    /* Worker persistent pt banda de jos. Daca pornirea lui esueaza -> single-thread. */
    vlc_sem_init( &p_filter->p_sys->sem_work, 0 );
    vlc_sem_init( &p_filter->p_sys->sem_done, 0 );
    atomic_init( &p_filter->p_sys->b_exit, false );
    p_filter->p_sys->b_worker =
        ( vlc_clone( &p_filter->p_sys->worker, SharpenWorker, p_filter->p_sys,
                     VLC_THREAD_PRIORITY_VIDEO ) == 0 );
#endif

    return VLC_SUCCESS;
}


/*****************************************************************************
 * Destroy: destroy Sharpen video thread output method
 *****************************************************************************
 * Terminate an output method created by SharpenCreateOutputMethod
 *****************************************************************************/
static void Destroy( vlc_object_t *p_this )
{
    filter_t *p_filter = (filter_t *)p_this;
    filter_sys_t *p_sys = p_filter->p_sys;

    var_DelCallback( p_filter, FILTER_PREFIX "sigma", SharpenCallback, p_sys );
    var_DelCallback( p_filter, FILTER_PREFIX "ls", LsCallback, p_sys );

#ifdef DAN_SHARPEN_THREADED
    if( p_sys->b_worker )
    {
        atomic_store( &p_sys->b_exit, true );
        vlc_sem_post( &p_sys->sem_work );   /* trezeste worker-ul ca sa vada b_exit */
        vlc_join( p_sys->worker, NULL );
    }
    vlc_sem_destroy( &p_sys->sem_work );
    vlc_sem_destroy( &p_sys->sem_done );
#endif

    free( p_sys );
}

/*****************************************************************************
 * Render: displays previously rendered output
 *****************************************************************************
 * This function send the currently rendered image to Invert image, waits
 * until it is displayed and switch the two rendering buffers, preparing next
 * frame.
 *****************************************************************************/

#define SHARPEN_FRAME(maxval, data_t)                                   \
    do                                                                  \
    {                                                                   \
        assert((maxval) >= 0);                                          \
        data_t *restrict p_src = (data_t *)p_pic->p[Y_PLANE].p_pixels;  \
        data_t *restrict p_out = (data_t *)p_outpic->p[Y_PLANE].p_pixels; \
        const unsigned data_sz = sizeof(data_t);                        \
        const int i_src_line_len = p_outpic->p[Y_PLANE].i_pitch / data_sz; \
        const int i_out_line_len = p_pic->p[Y_PLANE].i_pitch / data_sz; \
        const int sigma = atomic_load(&p_filter->p_sys->sigma);         \
        const int ls = atomic_load(&p_filter->p_sys->ls_sigma);         \
        const int mode = p_filter->p_sys->mode;                         \
                                                                        \
        memcpy(p_out, p_src, i_visible_pitch);                          \
                                                                        \
        for( unsigned i = 1; i < i_visible_lines - 1; i++ )             \
        {                                                               \
            p_out[i * i_out_line_len] = p_src[i * i_src_line_len];      \
                                                                        \
            for( unsigned j = data_sz; j < i_visible_pitch - 1; j++ )   \
            {                                                           \
                const int line_idx_1 = (i - 1) * i_src_line_len;        \
                const int line_idx_2 = i * i_src_line_len;              \
                const int line_idx_3 = (i + 1) * i_src_line_len;        \
                const int a0 = p_src[line_idx_1 + j - 1];               \
                const int a1 = p_src[line_idx_1 + j    ];               \
                const int a2 = p_src[line_idx_1 + j + 1];               \
                const int a3 = p_src[line_idx_2 + j - 1];               \
                const int c  = p_src[line_idx_2 + j    ];               \
                const int a4 = p_src[line_idx_2 + j + 1];               \
                const int a5 = p_src[line_idx_3 + j - 1];               \
                const int a6 = p_src[line_idx_3 + j    ];               \
                const int a7 = p_src[line_idx_3 + j + 1];               \
              if (mode == 0) {                                          \
                /* Sigma: Laplacian 8-vecini (expresia originala VLC) + soft-clamp cu     */  \
                /* toleranta 0.25*(mx-mn) + deadzone ~1 LSB pe Laplacian.                 */  \
                int pix = (c << v2)                                     \
                    - (a0 + a1 + a2 + a3 + a4 + a5 + a6 + a7);          \
                const int dz = ((maxval) + 1) >> 5;                     \
                if (pix > -dz && pix < dz) pix = 0;                     \
                pix = (VLC_CLIP(pix, -(maxval), maxval) * sigma) >> 20; \
                const int mn = dan_imin(c, dan_imin(dan_imin(a0, a1),   \
                    dan_imin(dan_imin(a2, a3), dan_imin(dan_imin(a4, a5), \
                    dan_imin(a6, a7)))));                               \
                const int mx = dan_imax(c, dan_imax(dan_imax(a0, a1),   \
                    dan_imax(dan_imax(a2, a3), dan_imax(dan_imax(a4, a5), \
                    dan_imax(a6, a7)))));                               \
                const int o = (mx - mn) >> 2;                           \
                p_out[i * i_out_line_len + j] = VLC_CLIP(               \
                    VLC_CLIP(c + pix, mn - o, mx + o), 0, (maxval) );   \
              } else {                                                  \
                /* LumaSharpen: unsharp mask uniform pe luma, blur gaussian 3x3  */  \
                /* [1 2 1;2 4 2;1 2 1]/16, high-pass in linear aproximat (c*c)   */  \
                /* si sqrt inapoi. Deadzone ~1 LSB pe detaliu; fara clamp local. */  \
                const int blur = ( a0 + 2*a1 + a2                       \
                                 + 2*a3 + 4*c + 2*a4                    \
                                 + a5 + 2*a6 + a7 + 8 ) >> 4;           \
                int detail = c - blur;                                  \
                const int dz1 = ((maxval) + 1) >> 8;  /* ~1 LSB @8-bit, ~4 @10-bit */ \
                if (detail > -dz1 && detail < dz1) detail = 0;          \
                /* hpLin = c*c - blur*blur = detail * (c + blur)        */          \
                const long long hpLin = (long long)detail * (c + blur); \
                long long newLin = (long long)c * c                     \
                    + (((long long)ls * hpLin) >> 20);                  \
                if (newLin < 0) newLin = 0;                             \
                int outc = (int)(__builtin_sqrtf((float)newLin) + 0.5f); \
                p_out[i * i_out_line_len + j] = VLC_CLIP( outc, 0, (maxval) ); \
              }                                                        \
            }                                                           \
            p_out[i * i_out_line_len + i_visible_pitch / data_sz - 1] = \
                p_src[i * i_src_line_len + i_visible_pitch / data_sz - 1];  \
        }                                                               \
        memcpy(&p_out[(i_visible_lines - 1) * i_out_line_len],          \
               &p_src[(i_visible_lines - 1) * i_src_line_len],          \
               i_visible_pitch);                                        \
    } while (0)

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>

/* Dan - NEON pentru Sigma 8-bit (mode 0). Identic cu bucla scalara mode 0:
 *   pix = 8*c - suma(8 vecini)
 *   deadzone: if |pix| < 8 -> pix = 0            (~1 LSB in domeniul Laplacian, gain x8)
 *   pix = clip(pix, -255, 255) * sigma >> 20     (shift aritmetic)
 *   mn/mx = min/max(c, 8 vecini);  o = (mx - mn) >> 2
 *   out = clip( clip(c + pix, mn - o, mx + o), 0, 255 )   (soft-clamp toleranta 0.25)
 * NDK r21+ activeaza NEON implicit pe armeabi-v7a. Restul (10-bit, margini) ramane scalar.
 * Proceseaza rANDurile de iesire [y_start, y_end); margininile (rand 0, rand i_lines-1) le
 * face apelantul. y_start/y_end permit impartirea in benzi pentru 2-thread. */
static void sharpen_neon_u8( uint8_t *restrict p_out, const uint8_t *restrict p_src,
                             int i_src_stride, int i_out_stride,
                             unsigned y_start, unsigned y_end, unsigned i_width, int sigma )
{
    const int16x8_t k255 = vdupq_n_s16( 255 );
    const int16x8_t kdz  = vdupq_n_s16( 8 );            /* deadzone (Laplacian) */
    const int32x4_t ksig = vdupq_n_s32( sigma );
    const int32x4_t kzero = vdupq_n_s32( 0 );
    const int32x4_t k255i = vdupq_n_s32( 255 );

    for( unsigned i = y_start; i < y_end; i++ )
    {
        const uint8_t *r0 = p_src + (int)(i - 1) * i_src_stride;
        const uint8_t *r1 = p_src + (int) i      * i_src_stride;
        const uint8_t *r2 = p_src + (int)(i + 1) * i_src_stride;
        uint8_t       *o  = p_out + (int) i      * i_out_stride;

        o[0] = r1[0];                                   /* prima coloana */

        unsigned j = 1;
        for( ; j + 8 < i_width; j += 8 )                /* iesiri j..j+7, citim pana la j+8 */
        {
            uint16x8_t tl = vmovl_u8( vld1_u8( r0 + j - 1 ) );
            uint16x8_t tm = vmovl_u8( vld1_u8( r0 + j     ) );
            uint16x8_t tr = vmovl_u8( vld1_u8( r0 + j + 1 ) );
            uint16x8_t ml = vmovl_u8( vld1_u8( r1 + j - 1 ) );
            uint16x8_t mc = vmovl_u8( vld1_u8( r1 + j     ) );   /* centru */
            uint16x8_t mr = vmovl_u8( vld1_u8( r1 + j + 1 ) );
            uint16x8_t bl = vmovl_u8( vld1_u8( r2 + j - 1 ) );
            uint16x8_t bm = vmovl_u8( vld1_u8( r2 + j     ) );
            uint16x8_t br = vmovl_u8( vld1_u8( r2 + j + 1 ) );

            uint16x8_t s = vaddq_u16( tl, tm );
            s = vaddq_u16( s, tr ); s = vaddq_u16( s, ml ); s = vaddq_u16( s, mr );
            s = vaddq_u16( s, bl ); s = vaddq_u16( s, bm ); s = vaddq_u16( s, br );

            int16x8_t c   = vreinterpretq_s16_u16( mc );
            int16x8_t pix = vsubq_s16( vshlq_n_s16( c, 3 ),
                                       vreinterpretq_s16_u16( s ) );   /* 8*c - suma */

            /* deadzone: pastreaza pix doar unde |pix| >= 8 */
            uint16x8_t keep = vcgeq_s16( vabsq_s16( pix ), kdz );
            pix = vandq_s16( pix, vreinterpretq_s16_u16( keep ) );

            pix = vminq_s16( vmaxq_s16( pix, vnegq_s16( k255 ) ), k255 );  /* clip ±255 */

            int32x4_t plo = vshrq_n_s32( vmulq_s32( vmovl_s16( vget_low_s16 ( pix ) ), ksig ), 20 );
            int32x4_t phi = vshrq_n_s32( vmulq_s32( vmovl_s16( vget_high_s16( pix ) ), ksig ), 20 );

            /* mn / mx peste centru + 8 vecini */
            uint16x8_t mn = vminq_u16( mc, vminq_u16(
                vminq_u16( vminq_u16( tl, tm ), vminq_u16( tr, ml ) ),
                vminq_u16( vminq_u16( mr, bl ), vminq_u16( bm, br ) ) ) );
            uint16x8_t mx = vmaxq_u16( mc, vmaxq_u16(
                vmaxq_u16( vmaxq_u16( tl, tm ), vmaxq_u16( tr, ml ) ),
                vmaxq_u16( vmaxq_u16( mr, bl ), vmaxq_u16( bm, br ) ) ) );
            uint16x8_t ou = vshrq_n_u16( vsubq_u16( mx, mn ), 2 );        /* o = (mx-mn)>>2 */

            int32x4_t clo = vaddq_s32( vmovl_s16( vget_low_s16 ( c ) ), plo );
            int32x4_t chi = vaddq_s32( vmovl_s16( vget_high_s16( c ) ), phi );

            int32x4_t o_lo = vreinterpretq_s32_u32( vmovl_u16( vget_low_u16 ( ou ) ) );
            int32x4_t o_hi = vreinterpretq_s32_u32( vmovl_u16( vget_high_u16( ou ) ) );
            int32x4_t mn_lo = vreinterpretq_s32_u32( vmovl_u16( vget_low_u16 ( mn ) ) );
            int32x4_t mn_hi = vreinterpretq_s32_u32( vmovl_u16( vget_high_u16( mn ) ) );
            int32x4_t mx_lo = vreinterpretq_s32_u32( vmovl_u16( vget_low_u16 ( mx ) ) );
            int32x4_t mx_hi = vreinterpretq_s32_u32( vmovl_u16( vget_high_u16( mx ) ) );

            /* soft-clamp la [mn-o, mx+o], apoi range [0,255] */
            clo = vminq_s32( vmaxq_s32( clo, vsubq_s32( mn_lo, o_lo ) ), vaddq_s32( mx_lo, o_lo ) );
            chi = vminq_s32( vmaxq_s32( chi, vsubq_s32( mn_hi, o_hi ) ), vaddq_s32( mx_hi, o_hi ) );
            clo = vminq_s32( vmaxq_s32( clo, kzero ), k255i );
            chi = vminq_s32( vmaxq_s32( chi, kzero ), k255i );

            uint16x8_t o16 = vcombine_u16( vmovn_u32( vreinterpretq_u32_s32( clo ) ),
                                           vmovn_u32( vreinterpretq_u32_s32( chi ) ) );
            vst1_u8( o + j, vmovn_u16( o16 ) );
        }

        for( ; j + 1 < i_width; j++ )                   /* rest scalar, identic cu bucla mode 0 */
        {
            const int a0=r0[j-1], a1=r0[j], a2=r0[j+1];
            const int a3=r1[j-1], cc=r1[j], a4=r1[j+1];
            const int a5=r2[j-1], a6=r2[j], a7=r2[j+1];
            int pix = ( cc << 3 ) - ( a0+a1+a2+a3+a4+a5+a6+a7 );
            if ( pix > -8 && pix < 8 ) pix = 0;
            pix = ( VLC_CLIP( pix, -255, 255 ) * sigma ) >> 20;
            const int mn = dan_imin(cc, dan_imin(dan_imin(a0,a1), dan_imin(dan_imin(a2,a3),
                dan_imin(dan_imin(a4,a5), dan_imin(a6,a7)))));
            const int mx = dan_imax(cc, dan_imax(dan_imax(a0,a1), dan_imax(dan_imax(a2,a3),
                dan_imax(dan_imax(a4,a5), dan_imax(a6,a7)))));
            const int oo = (mx - mn) >> 2;
            o[j] = VLC_CLIP( VLC_CLIP( cc + pix, mn - oo, mx + oo ), 0, 255 );
        }

        o[i_width - 1] = r1[i_width - 1];               /* ultima coloana */
    }
}

/* Dan - NEON pentru LumaSharpen 8-bit (mode 1). Aceeasi matematica ca bucla scalara mode 1:
 *   blur = gaussian 3x3 [1 2 1;2 4 2;1 2 1]/16
 *   detail = c - blur;  deadzone: if |detail| < 1 -> 0
 *   hpLin = detail * (c + blur)   (= c*c - blur*blur, aprox liniar)
 *   newLin = max( c*c + ((sigma * hpLin) >> 20), 0 )        (sigma*hpLin pe s64)
 *   out = clip( round(sqrt(newLin)), 0, 255 )               (sqrt: rsqrte + 2 Newton)
 * Diferente fata de scalar: doar rotunjirea sqrt (±1 LSB pe valori foarte rare langa
 * patrate perfecte, invizibil). Restul bit-identic.
 * Proceseaza rANDurile [y_start, y_end); margininile le face apelantul (vezi sharpen_neon_u8). */
static void lumasharpen_neon_u8( uint8_t *restrict p_out, const uint8_t *restrict p_src,
                                 int i_src_stride, int i_out_stride,
                                 unsigned y_start, unsigned y_end, unsigned i_width, int sigma )
{
    const int16x8_t kdz1 = vdupq_n_s16( 1 );
    const int32x2_t ksig = vdup_n_s32( sigma );

    for( unsigned i = y_start; i < y_end; i++ )
    {
        const uint8_t *r0 = p_src + (int)(i - 1) * i_src_stride;
        const uint8_t *r1 = p_src + (int) i      * i_src_stride;
        const uint8_t *r2 = p_src + (int)(i + 1) * i_src_stride;
        uint8_t       *o  = p_out + (int) i      * i_out_stride;

        o[0] = r1[0];

        unsigned j = 1;
        for( ; j + 8 < i_width; j += 8 )
        {
            uint16x8_t a0 = vmovl_u8( vld1_u8( r0 + j - 1 ) );
            uint16x8_t a1 = vmovl_u8( vld1_u8( r0 + j     ) );
            uint16x8_t a2 = vmovl_u8( vld1_u8( r0 + j + 1 ) );
            uint16x8_t a3 = vmovl_u8( vld1_u8( r1 + j - 1 ) );
            uint16x8_t c  = vmovl_u8( vld1_u8( r1 + j     ) );
            uint16x8_t a4 = vmovl_u8( vld1_u8( r1 + j + 1 ) );
            uint16x8_t a5 = vmovl_u8( vld1_u8( r2 + j - 1 ) );
            uint16x8_t a6 = vmovl_u8( vld1_u8( r2 + j     ) );
            uint16x8_t a7 = vmovl_u8( vld1_u8( r2 + j + 1 ) );

            /* blur = (a0 + 2a1 + a2 + 2a3 + 4c + 2a4 + a5 + 2a6 + a7 + 8) >> 4 */
            uint16x8_t w1 = vaddq_u16( vaddq_u16( a1, a3 ), vaddq_u16( a4, a6 ) ); /* a1+a3+a4+a6 */
            uint16x8_t blur = vaddq_u16( vaddq_u16( a0, a2 ), vaddq_u16( a5, a7 ) );
            blur = vaddq_u16( blur, vshlq_n_u16( w1, 1 ) );      /* + 2*(a1+a3+a4+a6) */
            blur = vaddq_u16( blur, vshlq_n_u16( c, 2 ) );       /* + 4*c */
            blur = vaddq_u16( blur, vdupq_n_u16( 8 ) );
            blur = vshrq_n_u16( blur, 4 );

            int16x8_t detail = vsubq_s16( vreinterpretq_s16_u16( c ),
                                          vreinterpretq_s16_u16( blur ) );
            uint16x8_t keep = vcgeq_s16( vabsq_s16( detail ), kdz1 );
            detail = vandq_s16( detail, vreinterpretq_s16_u16( keep ) );

            int16x8_t cpb = vreinterpretq_s16_u16( vaddq_u16( c, blur ) );  /* 0..510 */
            int32x4_t hp_lo = vmull_s16( vget_low_s16 ( detail ), vget_low_s16 ( cpb ) );
            int32x4_t hp_hi = vmull_s16( vget_high_s16( detail ), vget_high_s16( cpb ) );

            uint32x4_t cc_lo = vmull_u16( vget_low_u16 ( c ), vget_low_u16 ( c ) );
            uint32x4_t cc_hi = vmull_u16( vget_high_u16( c ), vget_high_u16( c ) );

            /* sigma * hpLin pe s64, >> 20, ingust la s32 */
            int64x2_t p0 = vshrq_n_s64( vmull_s32( vget_low_s32 ( hp_lo ), ksig ), 20 );
            int64x2_t p1 = vshrq_n_s64( vmull_s32( vget_high_s32( hp_lo ), ksig ), 20 );
            int64x2_t p2 = vshrq_n_s64( vmull_s32( vget_low_s32 ( hp_hi ), ksig ), 20 );
            int64x2_t p3 = vshrq_n_s64( vmull_s32( vget_high_s32( hp_hi ), ksig ), 20 );
            int32x4_t sh_lo = vcombine_s32( vmovn_s64( p0 ), vmovn_s64( p1 ) );
            int32x4_t sh_hi = vcombine_s32( vmovn_s64( p2 ), vmovn_s64( p3 ) );

            int32x4_t nl_lo = vmaxq_s32( vaddq_s32( vreinterpretq_s32_u32( cc_lo ), sh_lo ), vdupq_n_s32(0) );
            int32x4_t nl_hi = vmaxq_s32( vaddq_s32( vreinterpretq_s32_u32( cc_hi ), sh_hi ), vdupq_n_s32(0) );

            /* sqrt via rsqrt + 2 Newton; guard newLin==0 */
            float32x4_t f_lo = vcvtq_f32_s32( nl_lo );
            float32x4_t f_hi = vcvtq_f32_s32( nl_hi );
            float32x4_t g_lo = vmaxq_f32( f_lo, vdupq_n_f32( 1.0f ) );
            float32x4_t g_hi = vmaxq_f32( f_hi, vdupq_n_f32( 1.0f ) );
            float32x4_t r_lo = vrsqrteq_f32( g_lo );
            r_lo = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_lo, r_lo ), r_lo ), r_lo );
            r_lo = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_lo, r_lo ), r_lo ), r_lo );
            float32x4_t r_hi = vrsqrteq_f32( g_hi );
            r_hi = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_hi, r_hi ), r_hi ), r_hi );
            r_hi = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_hi, r_hi ), r_hi ), r_hi );
            int32x4_t q_lo = vcvtq_s32_f32( vaddq_f32( vmulq_f32( f_lo, r_lo ), vdupq_n_f32( 0.5f ) ) );
            int32x4_t q_hi = vcvtq_s32_f32( vaddq_f32( vmulq_f32( f_hi, r_hi ), vdupq_n_f32( 0.5f ) ) );
            q_lo = vminq_s32( vmaxq_s32( q_lo, vdupq_n_s32(0) ), vdupq_n_s32(255) );
            q_hi = vminq_s32( vmaxq_s32( q_hi, vdupq_n_s32(0) ), vdupq_n_s32(255) );

            uint16x8_t o16 = vcombine_u16( vmovn_u32( vreinterpretq_u32_s32( q_lo ) ),
                                           vmovn_u32( vreinterpretq_u32_s32( q_hi ) ) );
            vst1_u8( o + j, vmovn_u16( o16 ) );
        }

        for( ; j + 1 < i_width; j++ )                   /* rest scalar, identic cu bucla mode 1 */
        {
            const int a0=r0[j-1], a1=r0[j], a2=r0[j+1];
            const int a3=r1[j-1], cc=r1[j], a4=r1[j+1];
            const int a5=r2[j-1], a6=r2[j], a7=r2[j+1];
            const int blur = ( a0 + 2*a1 + a2 + 2*a3 + 4*cc + 2*a4 + a5 + 2*a6 + a7 + 8 ) >> 4;
            int detail = cc - blur;
            if ( detail > -1 && detail < 1 ) detail = 0;
            const long long hpLin = (long long)detail * (cc + blur);
            long long newLin = (long long)cc * cc + ((sigma * hpLin) >> 20);
            if ( newLin < 0 ) newLin = 0;
            int outc = (int)(__builtin_sqrtf((float)newLin) + 0.5f);
            o[j] = VLC_CLIP( outc, 0, 255 );
        }

        o[i_width - 1] = r1[i_width - 1];
    }
}

/* Dan - NEON pentru Sigma 10-bit (mode 0). Aceeasi matematica ca SHARPEN_FRAME(1023, uint16_t):
 *   pix = 8*c - suma(8 vecini);  deadzone: |pix| < 32 -> 0  ((1023+1)>>5, gain x8)
 *   pix = clip(pix, -1023, 1023) * sigma >> 20   (pe s64 - 1023*2^21 depaseste s32)
 *   mn/mx = min/max(c, 8 vecini);  o = (mx - mn) >> 2
 *   out = clip( clip(c + pix, mn - o, mx + o), 0, 1023 )
 * Strideuri in PIXELI (uint16), fiecare buffer cu al lui. */
static void sharpen_neon_u16( uint16_t *restrict p_out, const uint16_t *restrict p_src,
                              int i_src_stride, int i_out_stride,
                              unsigned y_start, unsigned y_end, unsigned i_width, int sigma )
{
    const int16x8_t k1023 = vdupq_n_s16( 1023 );
    const int16x8_t kdz   = vdupq_n_s16( 32 );
    const int32x2_t ksig  = vdup_n_s32( sigma );
    const int32x4_t kzero = vdupq_n_s32( 0 );
    const int32x4_t k1023i = vdupq_n_s32( 1023 );

    for( unsigned i = y_start; i < y_end; i++ )
    {
        const uint16_t *r0 = p_src + (int)(i - 1) * i_src_stride;
        const uint16_t *r1 = p_src + (int) i      * i_src_stride;
        const uint16_t *r2 = p_src + (int)(i + 1) * i_src_stride;
        uint16_t       *o  = p_out + (int) i      * i_out_stride;

        o[0] = r1[0];

        unsigned j = 1;
        for( ; j + 8 < i_width; j += 8 )
        {
            uint16x8_t tl = vld1q_u16( r0 + j - 1 );
            uint16x8_t tm = vld1q_u16( r0 + j     );
            uint16x8_t tr = vld1q_u16( r0 + j + 1 );
            uint16x8_t ml = vld1q_u16( r1 + j - 1 );
            uint16x8_t mc = vld1q_u16( r1 + j     );
            uint16x8_t mr = vld1q_u16( r1 + j + 1 );
            uint16x8_t bl = vld1q_u16( r2 + j - 1 );
            uint16x8_t bm = vld1q_u16( r2 + j     );
            uint16x8_t br = vld1q_u16( r2 + j + 1 );

            uint16x8_t s = vaddq_u16( tl, tm );
            s = vaddq_u16( s, tr ); s = vaddq_u16( s, ml ); s = vaddq_u16( s, mr );
            s = vaddq_u16( s, bl ); s = vaddq_u16( s, bm ); s = vaddq_u16( s, br );

            int16x8_t c   = vreinterpretq_s16_u16( mc );
            int16x8_t pix = vsubq_s16( vshlq_n_s16( c, 3 ),
                                       vreinterpretq_s16_u16( s ) );   /* 8*c - suma, fits s16 */

            uint16x8_t keep = vcgeq_s16( vabsq_s16( pix ), kdz );
            pix = vandq_s16( pix, vreinterpretq_s16_u16( keep ) );
            pix = vminq_s16( vmaxq_s16( pix, vnegq_s16( k1023 ) ), k1023 );  /* clip +-1023 */

            /* pix * sigma >> 20, pe s64 (1023 * 2^21 depaseste s32) */
            int32x4_t plo32 = vmovl_s16( vget_low_s16 ( pix ) );
            int32x4_t phi32 = vmovl_s16( vget_high_s16( pix ) );
            int32x4_t plo = vcombine_s32(
                vmovn_s64( vshrq_n_s64( vmull_s32( vget_low_s32 ( plo32 ), ksig ), 20 ) ),
                vmovn_s64( vshrq_n_s64( vmull_s32( vget_high_s32( plo32 ), ksig ), 20 ) ) );
            int32x4_t phi = vcombine_s32(
                vmovn_s64( vshrq_n_s64( vmull_s32( vget_low_s32 ( phi32 ), ksig ), 20 ) ),
                vmovn_s64( vshrq_n_s64( vmull_s32( vget_high_s32( phi32 ), ksig ), 20 ) ) );

            uint16x8_t mn = vminq_u16( mc, vminq_u16(
                vminq_u16( vminq_u16( tl, tm ), vminq_u16( tr, ml ) ),
                vminq_u16( vminq_u16( mr, bl ), vminq_u16( bm, br ) ) ) );
            uint16x8_t mx = vmaxq_u16( mc, vmaxq_u16(
                vmaxq_u16( vmaxq_u16( tl, tm ), vmaxq_u16( tr, ml ) ),
                vmaxq_u16( vmaxq_u16( mr, bl ), vmaxq_u16( bm, br ) ) ) );
            uint16x8_t ou = vshrq_n_u16( vsubq_u16( mx, mn ), 2 );

            int32x4_t clo = vaddq_s32( vmovl_s16( vget_low_s16 ( c ) ), plo );
            int32x4_t chi = vaddq_s32( vmovl_s16( vget_high_s16( c ) ), phi );

            int32x4_t o_lo  = vreinterpretq_s32_u32( vmovl_u16( vget_low_u16 ( ou ) ) );
            int32x4_t o_hi  = vreinterpretq_s32_u32( vmovl_u16( vget_high_u16( ou ) ) );
            int32x4_t mn_lo = vreinterpretq_s32_u32( vmovl_u16( vget_low_u16 ( mn ) ) );
            int32x4_t mn_hi = vreinterpretq_s32_u32( vmovl_u16( vget_high_u16( mn ) ) );
            int32x4_t mx_lo = vreinterpretq_s32_u32( vmovl_u16( vget_low_u16 ( mx ) ) );
            int32x4_t mx_hi = vreinterpretq_s32_u32( vmovl_u16( vget_high_u16( mx ) ) );

            clo = vminq_s32( vmaxq_s32( clo, vsubq_s32( mn_lo, o_lo ) ), vaddq_s32( mx_lo, o_lo ) );
            chi = vminq_s32( vmaxq_s32( chi, vsubq_s32( mn_hi, o_hi ) ), vaddq_s32( mx_hi, o_hi ) );
            clo = vminq_s32( vmaxq_s32( clo, kzero ), k1023i );
            chi = vminq_s32( vmaxq_s32( chi, kzero ), k1023i );

            vst1q_u16( o + j, vcombine_u16( vmovn_u32( vreinterpretq_u32_s32( clo ) ),
                                            vmovn_u32( vreinterpretq_u32_s32( chi ) ) ) );
        }

        for( ; j + 1 < i_width; j++ )
        {
            const int a0=r0[j-1], a1=r0[j], a2=r0[j+1];
            const int a3=r1[j-1], cc=r1[j], a4=r1[j+1];
            const int a5=r2[j-1], a6=r2[j], a7=r2[j+1];
            int pix = ( cc << 3 ) - ( a0+a1+a2+a3+a4+a5+a6+a7 );
            if ( pix > -32 && pix < 32 ) pix = 0;
            pix = (int)( ( (long long)VLC_CLIP( pix, -1023, 1023 ) * sigma ) >> 20 );
            const int mn = dan_imin(cc, dan_imin(dan_imin(a0,a1), dan_imin(dan_imin(a2,a3),
                dan_imin(dan_imin(a4,a5), dan_imin(a6,a7)))));
            const int mx = dan_imax(cc, dan_imax(dan_imax(a0,a1), dan_imax(dan_imax(a2,a3),
                dan_imax(dan_imax(a4,a5), dan_imax(a6,a7)))));
            const int oo = (mx - mn) >> 2;
            o[j] = VLC_CLIP( VLC_CLIP( cc + pix, mn - oo, mx + oo ), 0, 1023 );
        }

        o[i_width - 1] = r1[i_width - 1];
    }
}

/* Dan - NEON pentru LumaSharpen 10-bit (mode 1). Aceeasi matematica ca SHARPEN_FRAME(1023, uint16_t)
 * mode 1: blur gaussian 3x3, detail = c - blur (deadzone ~4), newLin = c*c + (sigma*hpLin)>>20,
 * out = clip(round(sqrt(newLin)), 0, 1023). sqrt: rsqrt + 2 Newton. */
static void lumasharpen_neon_u16( uint16_t *restrict p_out, const uint16_t *restrict p_src,
                                  int i_src_stride, int i_out_stride,
                                  unsigned y_start, unsigned y_end, unsigned i_width, int sigma )
{
    const int16x8_t kdz1 = vdupq_n_s16( 4 );   /* (1023+1) >> 8 */
    const int32x2_t ksig = vdup_n_s32( sigma );

    for( unsigned i = y_start; i < y_end; i++ )
    {
        const uint16_t *r0 = p_src + (int)(i - 1) * i_src_stride;
        const uint16_t *r1 = p_src + (int) i      * i_src_stride;
        const uint16_t *r2 = p_src + (int)(i + 1) * i_src_stride;
        uint16_t       *o  = p_out + (int) i      * i_out_stride;

        o[0] = r1[0];

        unsigned j = 1;
        for( ; j + 8 < i_width; j += 8 )
        {
            uint16x8_t a0 = vld1q_u16( r0 + j - 1 );
            uint16x8_t a1 = vld1q_u16( r0 + j     );
            uint16x8_t a2 = vld1q_u16( r0 + j + 1 );
            uint16x8_t a3 = vld1q_u16( r1 + j - 1 );
            uint16x8_t c  = vld1q_u16( r1 + j     );
            uint16x8_t a4 = vld1q_u16( r1 + j + 1 );
            uint16x8_t a5 = vld1q_u16( r2 + j - 1 );
            uint16x8_t a6 = vld1q_u16( r2 + j     );
            uint16x8_t a7 = vld1q_u16( r2 + j + 1 );

            uint16x8_t w1 = vaddq_u16( vaddq_u16( a1, a3 ), vaddq_u16( a4, a6 ) );
            uint16x8_t blur = vaddq_u16( vaddq_u16( a0, a2 ), vaddq_u16( a5, a7 ) );
            blur = vaddq_u16( blur, vshlq_n_u16( w1, 1 ) );
            blur = vaddq_u16( blur, vshlq_n_u16( c, 2 ) );
            blur = vaddq_u16( blur, vdupq_n_u16( 8 ) );
            blur = vshrq_n_u16( blur, 4 );

            int16x8_t detail = vsubq_s16( vreinterpretq_s16_u16( c ),
                                          vreinterpretq_s16_u16( blur ) );
            uint16x8_t keep = vcgeq_s16( vabsq_s16( detail ), kdz1 );
            detail = vandq_s16( detail, vreinterpretq_s16_u16( keep ) );

            int16x8_t cpb = vreinterpretq_s16_u16( vaddq_u16( c, blur ) );  /* 0..2046 */
            int32x4_t hp_lo = vmull_s16( vget_low_s16 ( detail ), vget_low_s16 ( cpb ) );
            int32x4_t hp_hi = vmull_s16( vget_high_s16( detail ), vget_high_s16( cpb ) );

            uint32x4_t cc_lo = vmull_u16( vget_low_u16 ( c ), vget_low_u16 ( c ) );
            uint32x4_t cc_hi = vmull_u16( vget_high_u16( c ), vget_high_u16( c ) );

            int64x2_t p0 = vshrq_n_s64( vmull_s32( vget_low_s32 ( hp_lo ), ksig ), 20 );
            int64x2_t p1 = vshrq_n_s64( vmull_s32( vget_high_s32( hp_lo ), ksig ), 20 );
            int64x2_t p2 = vshrq_n_s64( vmull_s32( vget_low_s32 ( hp_hi ), ksig ), 20 );
            int64x2_t p3 = vshrq_n_s64( vmull_s32( vget_high_s32( hp_hi ), ksig ), 20 );
            int32x4_t sh_lo = vcombine_s32( vmovn_s64( p0 ), vmovn_s64( p1 ) );
            int32x4_t sh_hi = vcombine_s32( vmovn_s64( p2 ), vmovn_s64( p3 ) );

            int32x4_t nl_lo = vmaxq_s32( vaddq_s32( vreinterpretq_s32_u32( cc_lo ), sh_lo ), vdupq_n_s32(0) );
            int32x4_t nl_hi = vmaxq_s32( vaddq_s32( vreinterpretq_s32_u32( cc_hi ), sh_hi ), vdupq_n_s32(0) );

            float32x4_t f_lo = vcvtq_f32_s32( nl_lo );
            float32x4_t f_hi = vcvtq_f32_s32( nl_hi );
            float32x4_t g_lo = vmaxq_f32( f_lo, vdupq_n_f32( 1.0f ) );
            float32x4_t g_hi = vmaxq_f32( f_hi, vdupq_n_f32( 1.0f ) );
            float32x4_t r_lo = vrsqrteq_f32( g_lo );
            r_lo = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_lo, r_lo ), r_lo ), r_lo );
            r_lo = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_lo, r_lo ), r_lo ), r_lo );
            float32x4_t r_hi = vrsqrteq_f32( g_hi );
            r_hi = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_hi, r_hi ), r_hi ), r_hi );
            r_hi = vmulq_f32( vrsqrtsq_f32( vmulq_f32( g_hi, r_hi ), r_hi ), r_hi );
            int32x4_t q_lo = vcvtq_s32_f32( vaddq_f32( vmulq_f32( f_lo, r_lo ), vdupq_n_f32( 0.5f ) ) );
            int32x4_t q_hi = vcvtq_s32_f32( vaddq_f32( vmulq_f32( f_hi, r_hi ), vdupq_n_f32( 0.5f ) ) );
            q_lo = vminq_s32( vmaxq_s32( q_lo, vdupq_n_s32(0) ), vdupq_n_s32(1023) );
            q_hi = vminq_s32( vmaxq_s32( q_hi, vdupq_n_s32(0) ), vdupq_n_s32(1023) );

            vst1q_u16( o + j, vcombine_u16( vmovn_u32( vreinterpretq_u32_s32( q_lo ) ),
                                            vmovn_u32( vreinterpretq_u32_s32( q_hi ) ) ) );
        }

        for( ; j + 1 < i_width; j++ )
        {
            const int a0=r0[j-1], a1=r0[j], a2=r0[j+1];
            const int a3=r1[j-1], cc=r1[j], a4=r1[j+1];
            const int a5=r2[j-1], a6=r2[j], a7=r2[j+1];
            const int blur = ( a0 + 2*a1 + a2 + 2*a3 + 4*cc + 2*a4 + a5 + 2*a6 + a7 + 8 ) >> 4;
            int detail = cc - blur;
            if ( detail > -4 && detail < 4 ) detail = 0;
            const long long hpLin = (long long)detail * (cc + blur);
            long long newLin = (long long)cc * cc + (((long long)sigma * hpLin) >> 20);
            if ( newLin < 0 ) newLin = 0;
            int outc = (int)(__builtin_sqrtf((float)newLin) + 0.5f);
            o[j] = VLC_CLIP( outc, 0, 1023 );
        }

        o[i_width - 1] = r1[i_width - 1];
    }
}

#ifdef DAN_SHARPEN_THREADED
/* Worker persistent: asteapta un job (banda de jos), il face, semnaleaza gata. Iese la b_exit. */
static void *SharpenWorker( void *data )
{
    filter_sys_t *p_sys = data;
    for( ;; )
    {
        vlc_sem_wait( &p_sys->sem_work );
        if( atomic_load( &p_sys->b_exit ) )
            break;
        if( p_sys->job_is16 )
        {
            if( p_sys->job_mode == 0 )
                sharpen_neon_u16( (uint16_t *)p_sys->job_dst, (const uint16_t *)p_sys->job_src,
                                  p_sys->job_ss, p_sys->job_os,
                                  p_sys->job_y0, p_sys->job_y1, p_sys->job_width, p_sys->job_coeff );
            else
                lumasharpen_neon_u16( (uint16_t *)p_sys->job_dst, (const uint16_t *)p_sys->job_src,
                                      p_sys->job_ss, p_sys->job_os,
                                      p_sys->job_y0, p_sys->job_y1, p_sys->job_width, p_sys->job_coeff );
        }
        else if( p_sys->job_mode == 0 )
            sharpen_neon_u8( p_sys->job_dst, p_sys->job_src, p_sys->job_ss, p_sys->job_os,
                             p_sys->job_y0, p_sys->job_y1, p_sys->job_width, p_sys->job_coeff );
        else
            lumasharpen_neon_u8( p_sys->job_dst, p_sys->job_src, p_sys->job_ss, p_sys->job_os,
                                 p_sys->job_y0, p_sys->job_y1, p_sys->job_width, p_sys->job_coeff );
        vlc_sem_post( &p_sys->sem_done );
    }
    return NULL;
}
#endif
#endif

static picture_t *Filter( filter_t *p_filter, picture_t *p_pic )
{
    picture_t *p_outpic;
#if !defined(__ARM_NEON) && !defined(__ARM_NEON__)
    const int v2 = 3; /* 2^3 = 8 ; folosit doar de SHARPEN_FRAME (calea scalara non-NEON) */
#endif
    const unsigned i_visible_lines = p_pic->p[Y_PLANE].i_visible_lines;
    const unsigned i_visible_pitch = p_pic->p[Y_PLANE].i_visible_pitch;

    p_outpic = filter_NewPicture( p_filter );
    if( !p_outpic )
    {
        picture_Release( p_pic );
        return NULL;
    }

    const bool b_10bit = IS_YUV_420_10BITS(p_pic->format.i_chroma);

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    if( !b_10bit )
    {
        /* stride-uri exact ca in SHARPEN_FRAME (data_sz==1); numele "ss"/"os" pastrate
         * ca in codul dinainte (i_src_stride ia pitch-ul out, i_out_stride pe cel in -
         * ambele imagini au acelasi pitch in practica). */
        filter_sys_t  *p_sys = p_filter->p_sys;
        uint8_t       *dst = (uint8_t *)p_outpic->p[Y_PLANE].p_pixels;
        const uint8_t *src = (const uint8_t *)p_pic->p[Y_PLANE].p_pixels;
        const int ss = p_outpic->p[Y_PLANE].i_pitch;
        const int os = p_pic->p[Y_PLANE].i_pitch;
        const int mode  = p_sys->mode;
        const int coeff = mode == 0 ? atomic_load(&p_sys->sigma)
                                    : atomic_load(&p_sys->ls_sigma);

        if( i_visible_lines < 3 )
        {
            for( unsigned i = 0; i < i_visible_lines; i++ )
                memcpy( dst + (size_t)i * os, src + (size_t)i * ss, i_visible_pitch );
        }
        else
        {
            /* margininile (rand 0 + rand i_visible_lines-1) = memcpy, o data aici. */
            memcpy( dst, src, i_visible_pitch );
            memcpy( dst + (size_t)(i_visible_lines - 1) * os,
                    src + (size_t)(i_visible_lines - 1) * ss, i_visible_pitch );

            const unsigned y_end = i_visible_lines - 1;   /* randuri interioare: [1, y_end) */
# ifdef DAN_SHARPEN_THREADED
            if( p_sys->b_worker && (i_visible_lines - 2) >= DAN_SHARPEN_MT_MIN_LINES )
            {
                const unsigned mid = 1 + (i_visible_lines - 2) / 2;
                /* banda de jos [mid, y_end) -> worker */
                p_sys->job_dst = dst;   p_sys->job_src = src;
                p_sys->job_ss  = ss;    p_sys->job_os  = os;
                p_sys->job_y0  = mid;   p_sys->job_y1  = y_end;
                p_sys->job_width = i_visible_pitch;
                p_sys->job_coeff = coeff; p_sys->job_mode = mode;
                p_sys->job_is16 = false;
                vlc_sem_post( &p_sys->sem_work );
                /* banda de sus [1, mid) -> thread-ul asta */
                if( mode == 0 )
                    sharpen_neon_u8( dst, src, ss, os, 1, mid, i_visible_pitch, coeff );
                else
                    lumasharpen_neon_u8( dst, src, ss, os, 1, mid, i_visible_pitch, coeff );
                vlc_sem_wait( &p_sys->sem_done );
            }
            else
# endif
            {
                if( mode == 0 )
                    sharpen_neon_u8( dst, src, ss, os, 1, y_end, i_visible_pitch, coeff );
                else
                    lumasharpen_neon_u8( dst, src, ss, os, 1, y_end, i_visible_pitch, coeff );
            }
        }
    }
    else
    {
        /* Dan - calea 10-bit (16-bit) NEON + 2-thread. Strideuri in PIXELI, fiecare buffer
         * cu al lui (nu mai presupun in==out pitch). i_visible_pitch e in OCTETI. */
        filter_sys_t   *p_sys = p_filter->p_sys;
        uint16_t       *dst = (uint16_t *)p_outpic->p[Y_PLANE].p_pixels;
        const uint16_t *src = (const uint16_t *)p_pic->p[Y_PLANE].p_pixels;
        const int out_px = p_outpic->p[Y_PLANE].i_pitch / 2;
        const int src_px = p_pic->p[Y_PLANE].i_pitch / 2;
        const unsigned width_px = i_visible_pitch / 2;
        const int mode  = p_sys->mode;
        const int coeff = mode == 0 ? atomic_load(&p_sys->sigma)
                                    : atomic_load(&p_sys->ls_sigma);

        if( i_visible_lines < 3 )
        {
            for( unsigned i = 0; i < i_visible_lines; i++ )
                memcpy( dst + (size_t)i * out_px, src + (size_t)i * src_px, i_visible_pitch );
        }
        else
        {
            memcpy( dst, src, i_visible_pitch );
            memcpy( dst + (size_t)(i_visible_lines - 1) * out_px,
                    src + (size_t)(i_visible_lines - 1) * src_px, i_visible_pitch );

            const unsigned y_end = i_visible_lines - 1;
# ifdef DAN_SHARPEN_THREADED
            if( p_sys->b_worker && (i_visible_lines - 2) >= DAN_SHARPEN_MT_MIN_LINES )
            {
                const unsigned mid = 1 + (i_visible_lines - 2) / 2;
                p_sys->job_dst = (uint8_t *)dst;   p_sys->job_src = (const uint8_t *)src;
                p_sys->job_ss  = src_px;           p_sys->job_os  = out_px;
                p_sys->job_y0  = mid;              p_sys->job_y1  = y_end;
                p_sys->job_width = width_px;
                p_sys->job_coeff = coeff;          p_sys->job_mode = mode;
                p_sys->job_is16 = true;
                vlc_sem_post( &p_sys->sem_work );
                if( mode == 0 )
                    sharpen_neon_u16( dst, src, src_px, out_px, 1, mid, width_px, coeff );
                else
                    lumasharpen_neon_u16( dst, src, src_px, out_px, 1, mid, width_px, coeff );
                vlc_sem_wait( &p_sys->sem_done );
            }
            else
# endif
            {
                if( mode == 0 )
                    sharpen_neon_u16( dst, src, src_px, out_px, 1, y_end, width_px, coeff );
                else
                    lumasharpen_neon_u16( dst, src, src_px, out_px, 1, y_end, width_px, coeff );
            }
        }
    }
#else
    if( !b_10bit )
        SHARPEN_FRAME(255, uint8_t);
    else
        SHARPEN_FRAME(1023, uint16_t);
#endif

    plane_CopyPixels( &p_outpic->p[U_PLANE], &p_pic->p[U_PLANE] );
    plane_CopyPixels( &p_outpic->p[V_PLANE], &p_pic->p[V_PLANE] );

    return CopyInfoAndRelease( p_outpic, p_pic );
}

static int SharpenCallback( vlc_object_t *p_this, char const *psz_var,
                            vlc_value_t oldval, vlc_value_t newval,
                            void *p_data )
{
    VLC_UNUSED(p_this); VLC_UNUSED(oldval); VLC_UNUSED(psz_var);
    filter_sys_t *p_sys = (filter_sys_t *)p_data;

    atomic_store(&p_sys->sigma,
                 VLC_CLIP(newval.f_float, 0.f, 2.f) * (1 << 20));

    return VLC_SUCCESS;
}

static int LsCallback( vlc_object_t *p_this, char const *psz_var,
                       vlc_value_t oldval, vlc_value_t newval,
                       void *p_data )
{
    VLC_UNUSED(p_this); VLC_UNUSED(oldval); VLC_UNUSED(psz_var);
    filter_sys_t *p_sys = (filter_sys_t *)p_data;

    atomic_store(&p_sys->ls_sigma,
                 VLC_CLIP(newval.f_float, 0.f, 4.f) * (1 << 20));

    return VLC_SUCCESS;
}
