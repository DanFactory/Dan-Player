/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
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
 */

/*****************************************************************************
 * dan_pip_sdr_color.c: "PIP SDR 2" - rescrierea culorilor din antetul fluxului
 *****************************************************************************
 * Dan (2026-12-04). Pachet SEPARAT, folosit DOAR de decodorul-copie dan_pip_sdr
 * (dan_pip_sdr.c), DOAR la filmele HDR din fereastra PIP SDR 2.
 *
 * Decodorul hardware afla ca filmul e HDR din antetul fluxului video:
 *  - HEVC: SPS -> VUI -> colour_primaries / transfer_characteristics / matrix_coeffs
 *  - AV1:  sequence header -> color_config -> color_primaries / transfer / matrix
 * Aici aceste trei valori se rescriu in BT.709 (1/1/1) inainte ca fluxul sa ajunga
 * la cip, ca decodorul sa CITEASCA filmul ca SDR (cadre etichetate SDR, televizorul
 * ramane pe SDR; imaginea e spalacita - nu exista conversie).
 *
 * Parserul HEVC e COPIAT din packetizer/hevc_nal.c (functii statice, neatinse acolo),
 * cu o singura adaugire: pozitia bitului unde incep culorile. Motorul original nu
 * foloseste nimic din acest fisier.
 *****************************************************************************/

#ifdef HAVE_CONFIG_H
# include "config.h"
#endif

#include <vlc_common.h>
#include <vlc_bits.h>
#include <limits.h>

#include "../../packetizer/hevc_nal.h"
#include "../../packetizer/hxxx_nal.h"
#include "../../packetizer/av1_obu.h"
#include <vlc_es.h>
#include "dan_pip_sdr_color.h"

/* pozitia (in biti, in RBSP) a lui colour_primaries; -1 = fara descriere de culoare */
static int dan_colour_bitpos = -1;

typedef uint8_t  nal_u1_t;
typedef uint8_t  nal_u2_t;
typedef uint8_t  nal_u3_t;
typedef uint8_t  nal_u4_t;
typedef uint8_t  nal_u5_t;
typedef uint8_t  nal_u6_t;
typedef uint8_t  nal_u7_t;
typedef uint8_t  nal_u8_t;
typedef int32_t  nal_se_t;
typedef uint32_t nal_ue_t;

typedef struct
{
    nal_u2_t profile_space;
    nal_u1_t tier_flag;
    nal_u5_t profile_idc;
    uint32_t profile_compatibility_flag; /* nal_u1_t * 32 */
    nal_u1_t progressive_source_flag;
    nal_u1_t interlaced_source_flag;
    nal_u1_t non_packed_constraint_flag;
    nal_u1_t frame_only_constraint_flag;
    struct
    {
        nal_u1_t max_12bit_constraint_flag;
        nal_u1_t max_10bit_constraint_flag;
        nal_u1_t max_8bit_constraint_flag;
        nal_u1_t max_422chroma_constraint_flag;
        nal_u1_t max_420chroma_constraint_flag;
        nal_u1_t max_monochrome_constraint_flag;
        nal_u1_t intra_constraint_flag;
        nal_u1_t one_picture_only_constraint_flag;
        nal_u1_t lower_bit_rate_constraint_flag;
    } idc4to7;
    struct
    {
        nal_u1_t inbld_flag;
    } idc1to5;
} hevc_inner_profile_tier_level_t;

#define HEVC_MAX_SUBLAYERS 8
typedef struct
{
    hevc_inner_profile_tier_level_t general;
    nal_u8_t general_level_idc;
    uint8_t  sublayer_profile_present_flag;  /* nal_u1_t * 8 */
    uint8_t  sublayer_level_present_flag;    /* nal_u1_t * 8 */
    hevc_inner_profile_tier_level_t sub_layer[HEVC_MAX_SUBLAYERS];
    nal_u8_t sub_layer_level_idc[HEVC_MAX_SUBLAYERS];
} hevc_profile_tier_level_t;

#define HEVC_MAX_SHORT_TERM_REF_PIC_SET 65
#define HEVC_MAX_LONG_TERM_REF_PIC_SET 33

typedef struct
{
    unsigned num_delta_pocs;
} hevc_short_term_ref_pic_set_t;

typedef struct
{
    nal_u1_t aspect_ratio_info_present_flag;
    struct
    {
        nal_u8_t aspect_ratio_idc;
        uint16_t sar_width;
        uint16_t sar_height;
    } ar;
    nal_u1_t overscan_info_present_flag;
    nal_u1_t overscan_appropriate_flag;

    nal_u1_t video_signal_type_present_flag;
    struct
    {
        nal_u3_t video_format;
        nal_u1_t video_full_range_flag;
        nal_u1_t colour_description_present_flag;
        struct
        {
            nal_u8_t colour_primaries;
            nal_u8_t transfer_characteristics;
            nal_u8_t matrix_coeffs;
        } colour;
    } vs;

    nal_u1_t chroma_loc_info_present_flag;
    struct
    {
        nal_ue_t sample_loc_type_top_field;
        nal_ue_t sample_loc_type_bottom_field;
    } chroma;

    nal_u1_t neutral_chroma_indication_flag;
    nal_u1_t field_seq_flag;
    nal_u1_t frame_field_info_present_flag;

    nal_u1_t default_display_window_flag;
    struct
    {
        nal_ue_t win_left_offset;
        nal_ue_t win_right_offset;
        nal_ue_t win_top_offset;
        nal_ue_t win_bottom_offset;
    } def_disp;

    nal_u1_t vui_timing_info_present_flag;
    struct
    {
        uint32_t vui_num_units_in_tick;
        uint32_t vui_time_scale;
        /* incomplete */
    } timing;

    /* incomplete */
} hevc_vui_parameters_t;

struct hevc_video_parameter_set_t
{
    nal_u4_t vps_video_parameter_set_id;
    nal_u1_t vps_base_layer_internal_flag;
    nal_u1_t vps_base_layer_available_flag;
    nal_u6_t vps_max_layers_minus1;
    nal_u3_t vps_max_sub_layers_minus1;
    nal_u1_t vps_temporal_id_nesting_flag;

    hevc_profile_tier_level_t profile_tier_level;

    nal_u1_t vps_sub_layer_ordering_info_present_flag;
    struct
    {
        nal_ue_t dec_pic_buffering_minus1;
        nal_ue_t num_reorder_pics;
        nal_ue_t max_latency_increase_plus1;
    } vps_max[1 + HEVC_MAX_SUBLAYERS];

    nal_u6_t vps_max_layer_id;
    nal_ue_t vps_num_layer_set_minus1;
    // layer_id_included_flag; read but discarded

    nal_u1_t vps_timing_info_present_flag;
    uint32_t vps_num_units_in_tick;
    uint32_t vps_time_scale;

    /* incomplete */
};

struct hevc_sequence_parameter_set_t
{
    nal_u4_t sps_video_parameter_set_id;
    nal_u3_t sps_max_sub_layers_minus1;
    nal_u1_t sps_temporal_id_nesting_flag;

    hevc_profile_tier_level_t profile_tier_level;

    nal_ue_t sps_seq_parameter_set_id;
    nal_ue_t chroma_format_idc;
    nal_u1_t separate_colour_plane_flag;

    nal_ue_t pic_width_in_luma_samples;
    nal_ue_t pic_height_in_luma_samples;

    nal_u1_t conformance_window_flag;
    struct
    {
    nal_ue_t left_offset;
    nal_ue_t right_offset;
    nal_ue_t top_offset;
    nal_ue_t bottom_offset;
    } conf_win;

    nal_ue_t bit_depth_luma_minus8;
    nal_ue_t bit_depth_chroma_minus8;
    nal_ue_t log2_max_pic_order_cnt_lsb_minus4;

    nal_u1_t sps_sub_layer_ordering_info_present_flag;
    struct
    {
    nal_ue_t dec_pic_buffering_minus1;
    nal_ue_t num_reorder_pics;
    nal_ue_t latency_increase_plus1;
    } sps_max[1 + HEVC_MAX_SUBLAYERS];

    nal_ue_t log2_min_luma_coding_block_size_minus3;
    nal_ue_t log2_diff_max_min_luma_coding_block_size;
    nal_ue_t log2_min_luma_transform_block_size_minus2;
    nal_ue_t log2_diff_max_min_luma_transform_block_size;

    /* incomplete */
    nal_ue_t max_transform_hierarchy_depth_inter;
    nal_ue_t max_transform_hierarchy_depth_intra;
    nal_u1_t scaling_list_enabled;
    nal_u1_t sps_scaling_list_data_present_flag;
    // scaling_list_data; read but discarded

    nal_u1_t amp_enabled_flag;
    nal_u1_t sample_adaptive_offset_enabled_flag;

    nal_u1_t pcm_enabled_flag;
    nal_u4_t pcm_sample_bit_depth_luma_minus1;
    nal_u4_t pcm_sample_bit_depth_chroma_minus1;
    nal_ue_t log2_min_pcm_luma_coding_block_size_minus3;
    nal_ue_t log2_diff_max_min_pcm_luma_coding_block_size;
    nal_u1_t pcm_loop_filter_disabled_flag;

    nal_ue_t num_short_term_ref_pic_sets;
    // st_ref_pic_set

    nal_u1_t long_term_ref_pics_present_flag;
    nal_ue_t num_long_term_ref_pics_sps;
    //

    nal_u1_t sps_temporal_mvp_enabled_flag;
    nal_u1_t strong_intra_smoothing_enabled_flag;

    nal_u1_t vui_parameters_present_flag;
    hevc_vui_parameters_t vui;
    /* incomplete */
};

struct hevc_picture_parameter_set_t
{
    nal_ue_t pps_pic_parameter_set_id;
    nal_ue_t pps_seq_parameter_set_id;
    nal_u1_t dependent_slice_segments_enabled_flag;
    nal_u1_t output_flag_present_flag;
    nal_u3_t num_extra_slice_header_bits;
    nal_u1_t sign_data_hiding_enabled_flag;
    nal_u1_t cabac_init_present_flag;
    nal_ue_t num_ref_idx_l0_default_active_minus1;
    nal_ue_t num_ref_idx_l1_default_active_minus1;
    nal_se_t init_qp_minus26;
    nal_u1_t constrained_intra_pred_flag;
    nal_u1_t transform_skip_enabled_flag;

    nal_u1_t cu_qp_delta_enabled_flag;
    nal_ue_t diff_cu_qp_delta_depth;

    nal_se_t pps_cb_qp_offset;
    nal_se_t pps_cr_qp_offset;
    nal_u1_t pic_slice_level_chroma_qp_offsets_present_flag;
    nal_u1_t weighted_pred_flag;
    nal_u1_t weighted_bipred_flag;
    nal_u1_t transquant_bypass_enable_flag;

    nal_u1_t tiles_enabled_flag;
    nal_u1_t entropy_coding_sync_enabled_flag;
    nal_ue_t num_tile_columns_minus1;
    nal_ue_t num_tile_rows_minus1;
    nal_u1_t uniform_spacing_flag;
    // nal_ue_t *p_column_width_minus1; read but discarded
    // nal_ue_t *p_row_height_minus1; read but discarded
    nal_u1_t loop_filter_across_tiles_enabled_flag;

    nal_u1_t pps_loop_filter_across_slices_enabled_flag;

    nal_u1_t deblocking_filter_control_present_flag;
    nal_u1_t deblocking_filter_override_enabled_flag;
    nal_u1_t pps_deblocking_filter_disabled_flag;
    nal_se_t pps_beta_offset_div2;
    nal_se_t pps_tc_offset_div2;

    nal_u1_t scaling_list_data_present_flag;
    // scaling_list_data; read but discarded

    nal_u1_t lists_modification_present_flag;
    nal_ue_t log2_parallel_merge_level_minus2;
    nal_u1_t slice_header_extension_present_flag;

    nal_u1_t pps_extension_present_flag;
    nal_u1_t pps_range_extension_flag;
    nal_u1_t pps_multilayer_extension_flag;
    nal_u1_t pps_3d_extension_flag;
    nal_u5_t pps_extension_5bits;
    /* incomplete */

};

struct hevc_slice_segment_header_t
{
    nal_u6_t nal_type;
    nal_u6_t nuh_layer_id;
    nal_u3_t temporal_id_plus1;
    nal_u1_t first_slice_segment_in_pic_flag;
    nal_u1_t no_output_of_prior_pics_flag;
    nal_ue_t slice_pic_parameter_set_id;
    nal_u1_t dependent_slice_segment_flag;
    // slice_segment_address; read but discarded
    nal_ue_t slice_type;
    nal_u1_t pic_output_flag;

    uint32_t pic_order_cnt_lsb;
    /* incomplete */

};

static bool hevc_parse_scaling_list_rbsp( bs_t *p_bs )
{
    if( bs_remain( p_bs ) < 16 )
        return false;

    for( int i=0; i<4; i++ )
    {
        for( int j=0; j<6; j += (i == 3) ? 3 : 1 )
        {
            if( bs_read1( p_bs ) == 0 )
                bs_read_ue( p_bs );
            else
            {
                unsigned nextCoef = 8;
                unsigned coefNum = __MIN( 64, (1 << (4 + (i << 1))));
                if( i > 1 )
                {
                    nextCoef = bs_read_se( p_bs ) + 8;
                }
                for( unsigned k=0; k<coefNum; k++ )
                {
                    nextCoef = ( nextCoef + bs_read_se( p_bs ) + 256 ) % 256;
                }
            }
        }
    }

    return true;
}

static bool hevc_parse_vui_parameters_rbsp( bs_t *p_bs, hevc_vui_parameters_t *p_vui,
                                            bool b_broken )
{
    if( bs_remain( p_bs ) < 10 )
        return false;

    p_vui->aspect_ratio_info_present_flag = bs_read1( p_bs );
    if( p_vui->aspect_ratio_info_present_flag )
    {
        p_vui->ar.aspect_ratio_idc = bs_read( p_bs, 8 );
        if( p_vui->ar.aspect_ratio_idc == 0xFF ) //HEVC_SAR__IDC_EXTENDED_SAR )
        {
            p_vui->ar.sar_width = bs_read( p_bs, 16 );
            p_vui->ar.sar_height = bs_read( p_bs, 16 );
        }
    }

    p_vui->overscan_info_present_flag = bs_read1( p_bs );
    if( p_vui->overscan_info_present_flag )
        p_vui->overscan_appropriate_flag = bs_read1( p_bs );

    p_vui->video_signal_type_present_flag = bs_read1( p_bs );
    if( p_vui->video_signal_type_present_flag )
    {
        p_vui->vs.video_format = bs_read( p_bs, 3 );
        p_vui->vs.video_full_range_flag = bs_read1( p_bs );
        p_vui->vs.colour_description_present_flag = bs_read1( p_bs );
        if( p_vui->vs.colour_description_present_flag )
        {
            dan_colour_bitpos = bs_pos( p_bs );   /* Dan: aici incep cele 3 valori de culoare */
            p_vui->vs.colour.colour_primaries = bs_read( p_bs, 8 );
            p_vui->vs.colour.transfer_characteristics = bs_read( p_bs, 8 );
            p_vui->vs.colour.matrix_coeffs = bs_read( p_bs, 8 );
        }
        else
        {
            p_vui->vs.colour.colour_primaries = HXXX_PRIMARIES_UNSPECIFIED;
            p_vui->vs.colour.transfer_characteristics = HXXX_TRANSFER_UNSPECIFIED;
            p_vui->vs.colour.matrix_coeffs = HXXX_MATRIX_UNSPECIFIED;
        }
    }

    p_vui->chroma_loc_info_present_flag = bs_read1( p_bs );
    if( p_vui->chroma_loc_info_present_flag )
    {
        p_vui->chroma.sample_loc_type_top_field = bs_read_ue( p_bs );
        p_vui->chroma.sample_loc_type_bottom_field = bs_read_ue( p_bs );
    }

    p_vui->neutral_chroma_indication_flag = bs_read1( p_bs );
    p_vui->field_seq_flag = bs_read1( p_bs );
    p_vui->frame_field_info_present_flag = bs_read1( p_bs );

    p_vui->default_display_window_flag = !b_broken && bs_read1( p_bs );
    if( p_vui->default_display_window_flag )
    {
        p_vui->def_disp.win_left_offset = bs_read_ue( p_bs );
        p_vui->def_disp.win_right_offset = bs_read_ue( p_bs );
        p_vui->def_disp.win_top_offset = bs_read_ue( p_bs );
        p_vui->def_disp.win_bottom_offset = bs_read_ue( p_bs );
    }

    p_vui->vui_timing_info_present_flag = bs_read1( p_bs );
    if( p_vui->vui_timing_info_present_flag )
    {
        p_vui->timing.vui_num_units_in_tick =  bs_read( p_bs, 32 );
        p_vui->timing.vui_time_scale =  bs_read( p_bs, 32 );

        if( bs_remain( p_bs ) < 3 )
            return false;
    }
    /* incomplete */

    if( bs_remain( p_bs ) < 1 ) /* late fail */
        return false;

    return true;
}

static bool hevc_parse_inner_profile_tier_level_rbsp( bs_t *p_bs,
                                                      hevc_inner_profile_tier_level_t *p_in )
{
    if( bs_remain( p_bs ) < 88 )
        return false;

    p_in->profile_space = bs_read( p_bs, 2 );
    p_in->tier_flag = bs_read1( p_bs );
    p_in->profile_idc = bs_read( p_bs, 5 );
    p_in->profile_compatibility_flag = bs_read( p_bs, 32 );
    p_in->progressive_source_flag = bs_read1( p_bs );
    p_in->interlaced_source_flag = bs_read1( p_bs );
    p_in->non_packed_constraint_flag = bs_read1( p_bs );
    p_in->frame_only_constraint_flag = bs_read1( p_bs );

    if( ( p_in->profile_idc >= 4 && p_in->profile_idc <= 7 ) ||
        ( p_in->profile_compatibility_flag & 0x0F000000 ) )
    {
        p_in->idc4to7.max_12bit_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.max_10bit_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.max_8bit_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.max_422chroma_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.max_420chroma_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.max_monochrome_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.intra_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.one_picture_only_constraint_flag = bs_read1( p_bs );
        p_in->idc4to7.lower_bit_rate_constraint_flag = bs_read1( p_bs );
        (void) bs_read( p_bs, 2 );
    }
    else
    {
        (void) bs_read( p_bs, 11 );
    }
    (void) bs_read( p_bs, 32 );

    if( ( p_in->profile_idc >= 1 && p_in->profile_idc <= 5 ) ||
        ( p_in->profile_compatibility_flag & 0x7C000000 ) )
        p_in->idc1to5.inbld_flag = bs_read1( p_bs );
    else
        (void) bs_read1( p_bs );

    return true;
}

static bool hevc_parse_profile_tier_level_rbsp( bs_t *p_bs, bool profile_present,
                                                uint8_t max_num_sub_layers_minus1,
                                                hevc_profile_tier_level_t *p_ptl )
{
    if( profile_present && !hevc_parse_inner_profile_tier_level_rbsp( p_bs, &p_ptl->general ) )
        return false;

    if( bs_remain( p_bs ) < 8)
        return false;

    p_ptl->general_level_idc = bs_read( p_bs, 8 );

    if( max_num_sub_layers_minus1 > 0 )
    {
        if( bs_remain( p_bs ) < 16 )
            return false;

        for( uint8_t i=0; i< 8; i++ )
        {
            if( i < max_num_sub_layers_minus1 )
            {
                if( bs_read1( p_bs ) )
                    p_ptl->sublayer_profile_present_flag |= (0x80 >> i);
                if( bs_read1( p_bs ) )
                    p_ptl->sublayer_level_present_flag |= (0x80 >> i);
            }
            else
                bs_read( p_bs, 2 );
        }

        for( uint8_t i=0; i < max_num_sub_layers_minus1; i++ )
        {
            if( ( p_ptl->sublayer_profile_present_flag & (0x80 >> i) ) &&
                ! hevc_parse_inner_profile_tier_level_rbsp( p_bs, &p_ptl->sub_layer[i] ) )
                return false;

            if( p_ptl->sublayer_profile_present_flag & (0x80 >> i) )
            {
                if( bs_remain( p_bs ) < 8 )
                    return false;
                p_ptl->sub_layer_level_idc[i] = bs_read( p_bs, 8 );
            }
        }
    }

    return true;
}

static bool hevc_parse_st_ref_pic_set( bs_t *p_bs, unsigned stRpsIdx,
                                       unsigned num_short_term_ref_pic_sets,
                                       hevc_short_term_ref_pic_set_t *p_sets )
{
    if( stRpsIdx && bs_read1( p_bs ) ) /* Interref pic set prediction flag */
    {
        nal_ue_t delta_idx_minus_1 = 0;
        if( stRpsIdx == num_short_term_ref_pic_sets )
        {
            delta_idx_minus_1 = bs_read_ue( p_bs );
            if( delta_idx_minus_1 >= stRpsIdx )
                return false;
        }
        if(delta_idx_minus_1 == stRpsIdx)
            return false;

        nal_u1_t delta_rps_sign = bs_read1( p_bs );
        nal_ue_t abs_delta_rps_minus1 = bs_read_ue( p_bs );
        unsigned RefRpsIdx = stRpsIdx - delta_idx_minus_1 - 1;
        int deltaRps = ( 1 - ( delta_rps_sign << 1 ) ) * ( abs_delta_rps_minus1 + 1 );
        VLC_UNUSED(deltaRps);

        unsigned numDeltaPocs = p_sets[RefRpsIdx].num_delta_pocs;
        p_sets[stRpsIdx].num_delta_pocs = 0;
        for( unsigned j=0; j<= numDeltaPocs; j++ )
        {
            if( ! bs_read1( p_bs ) ) /* used_by_curr_pic_flag */
            {
                if( bs_read1( p_bs ) ) /* use_delta_flag */
                    p_sets[stRpsIdx].num_delta_pocs++;
            }
            else
                p_sets[stRpsIdx].num_delta_pocs++;
        }
    }
    else
    {
        nal_ue_t num_negative_pics = bs_read_ue( p_bs );
        nal_ue_t num_positive_pics = bs_read_ue( p_bs );
        if( bs_remain( p_bs ) < ((int64_t)num_negative_pics + num_positive_pics) * 2 )
            return false;
        for(unsigned int i=0; i<num_negative_pics; i++)
        {
            (void) bs_read_ue( p_bs ); /* delta_poc_s0_minus1 */
            (void) bs_read1( p_bs ); /* used_by_current_pic_s0_flag */
        }
        for(unsigned int i=0; i<num_positive_pics; i++)
        {
            (void) bs_read_ue( p_bs ); /* delta_poc_s1_minus1 */
            (void) bs_read1( p_bs ); /* used_by_current_pic_s1_flag */
        }
        p_sets[stRpsIdx].num_delta_pocs = num_positive_pics + num_negative_pics;
    }

    return true;
}

static bool hevc_parse_sequence_parameter_set_rbsp( bs_t *p_bs,
                                                    hevc_sequence_parameter_set_t *p_sps )
{
    p_sps->sps_video_parameter_set_id = bs_read( p_bs, 4 );
    p_sps->sps_max_sub_layers_minus1 = bs_read( p_bs, 3 );
    p_sps->sps_temporal_id_nesting_flag = bs_read1( p_bs );
    if( !hevc_parse_profile_tier_level_rbsp( p_bs, true, p_sps->sps_max_sub_layers_minus1,
                                            &p_sps->profile_tier_level ) )
        return false;

    if( bs_remain( p_bs ) < 1 )
        return false;

    p_sps->sps_seq_parameter_set_id = bs_read_ue( p_bs );
    if( p_sps->sps_seq_parameter_set_id > HEVC_SPS_ID_MAX )
        return false;

    p_sps->chroma_format_idc = bs_read_ue( p_bs );
    if( p_sps->chroma_format_idc == 3 )
        p_sps->separate_colour_plane_flag = bs_read1( p_bs );
    p_sps->pic_width_in_luma_samples = bs_read_ue( p_bs );
    p_sps->pic_height_in_luma_samples = bs_read_ue( p_bs );
    if( !p_sps->pic_width_in_luma_samples || !p_sps->pic_height_in_luma_samples )
        return false;

    p_sps->conformance_window_flag = bs_read1( p_bs );
    if( p_sps->conformance_window_flag )
    {
        p_sps->conf_win.left_offset = bs_read_ue( p_bs );
        p_sps->conf_win.right_offset = bs_read_ue( p_bs );
        p_sps->conf_win.top_offset = bs_read_ue( p_bs );
        p_sps->conf_win.bottom_offset = bs_read_ue( p_bs );
    }

    p_sps->bit_depth_luma_minus8 = bs_read_ue( p_bs );
    p_sps->bit_depth_chroma_minus8 = bs_read_ue( p_bs );
    p_sps->log2_max_pic_order_cnt_lsb_minus4 = bs_read_ue( p_bs );

    p_sps->sps_sub_layer_ordering_info_present_flag = bs_read1( p_bs );
    for( uint8_t i=(p_sps->sps_sub_layer_ordering_info_present_flag ? 0 : p_sps->sps_max_sub_layers_minus1);
         i <= p_sps->sps_max_sub_layers_minus1; i++ )
    {
        p_sps->sps_max[i].dec_pic_buffering_minus1 = bs_read_ue( p_bs );
        p_sps->sps_max[i].num_reorder_pics = bs_read_ue( p_bs );
        p_sps->sps_max[i].latency_increase_plus1 = bs_read_ue( p_bs );
    }

    if( bs_remain( p_bs ) < 4 )
        return false;

    p_sps->log2_min_luma_coding_block_size_minus3 = bs_read_ue( p_bs );
    p_sps->log2_diff_max_min_luma_coding_block_size = bs_read_ue( p_bs );
    p_sps->log2_min_luma_transform_block_size_minus2 = bs_read_ue( p_bs );
    if( bs_remain( p_bs ) < 1 ) /* last late fail check */
        return false;
    p_sps->log2_diff_max_min_luma_transform_block_size = bs_read_ue( p_bs );

    /* parsing incomplete */

    p_sps->max_transform_hierarchy_depth_inter = bs_read_ue( p_bs );
    p_sps->max_transform_hierarchy_depth_intra = bs_read_ue( p_bs );
    p_sps->scaling_list_enabled = bs_read1( p_bs );
    if( p_sps->scaling_list_enabled )
    {
        p_sps->sps_scaling_list_data_present_flag = bs_read1( p_bs );
        if( p_sps->sps_scaling_list_data_present_flag &&
            ! hevc_parse_scaling_list_rbsp( p_bs ) )
        {
            return false;
        }
    }

    p_sps->amp_enabled_flag = bs_read1( p_bs );
    p_sps->sample_adaptive_offset_enabled_flag = bs_read1( p_bs );

    p_sps->pcm_enabled_flag = bs_read1( p_bs );
    if( p_sps->pcm_enabled_flag )
    {
        p_sps->pcm_sample_bit_depth_luma_minus1 = bs_read( p_bs, 4 );
        p_sps->pcm_sample_bit_depth_chroma_minus1 = bs_read( p_bs, 4 );
        p_sps->log2_min_pcm_luma_coding_block_size_minus3 = bs_read_ue( p_bs );
        p_sps->log2_diff_max_min_pcm_luma_coding_block_size = bs_read_ue( p_bs );
        p_sps->pcm_loop_filter_disabled_flag = bs_read1( p_bs );
    }

    p_sps->num_short_term_ref_pic_sets = bs_read_ue( p_bs );
    if( p_sps->num_short_term_ref_pic_sets > HEVC_MAX_SHORT_TERM_REF_PIC_SET )
        return false;

    hevc_short_term_ref_pic_set_t sets[HEVC_MAX_SHORT_TERM_REF_PIC_SET];
    memset(&sets, 0, sizeof(hevc_short_term_ref_pic_set_t) * HEVC_MAX_SHORT_TERM_REF_PIC_SET);
    for( unsigned int i=0; i<p_sps->num_short_term_ref_pic_sets; i++ )
    {
        if( !hevc_parse_st_ref_pic_set( p_bs, i, p_sps->num_short_term_ref_pic_sets, sets ) )
            return false;
    }

    p_sps->long_term_ref_pics_present_flag = bs_read1( p_bs );
    if( p_sps->long_term_ref_pics_present_flag )
    {
        p_sps->num_long_term_ref_pics_sps = bs_read_ue( p_bs );
        if( p_sps->num_long_term_ref_pics_sps > HEVC_MAX_LONG_TERM_REF_PIC_SET )
            return false;
        for( unsigned int i=0; i< p_sps->num_long_term_ref_pics_sps; i++ )
        {
             /* lt_ref_pic_poc_lsb_sps */
            bs_skip( p_bs, p_sps->log2_max_pic_order_cnt_lsb_minus4 + 4 );
             /* used_by_curr_pic_lt_sps_flag */
            bs_skip( p_bs, 1 );
        }
    }

    p_sps->sps_temporal_mvp_enabled_flag = bs_read1( p_bs );
    p_sps->strong_intra_smoothing_enabled_flag = bs_read1( p_bs );

    if( bs_remain( p_bs ) < 1 ) /* late fail */
        return false;

    p_sps->vui_parameters_present_flag = bs_read1( p_bs );
    if( p_sps->vui_parameters_present_flag )
    {
        bs_t rollbackpoint = *p_bs;
        if( !hevc_parse_vui_parameters_rbsp( p_bs, &p_sps->vui, false ) &&
            p_sps->vui.default_display_window_flag &&
            bs_remain( p_bs ) < 66 )
        {
            /* Broken MKV SPS vui bitstreams with missing display_window bits.
             * Forced to accept it since some decided to accept it...
             * see https://trac.ffmpeg.org/ticket/6644
             * Might break decoders since cropping & clock rate have totally
             * funky values when decoded properly */
            *p_bs = rollbackpoint;
            memset( &p_sps->vui, 0, sizeof(p_sps->vui) );
            if( !hevc_parse_vui_parameters_rbsp( p_bs, &p_sps->vui, true ) )
                return false;
        }
    }

    /* incomplete */

    return true;
}

/* ---------------------------------------------------------------------------
 * AV1 - copiat din packetizer/av1_obu.c (functii statice), plus pozitia culorilor
 * ------------------------------------------------------------------------- */
typedef uint8_t  obu_u1_t;
typedef uint8_t  obu_u2_t;
typedef uint8_t  obu_u3_t;
typedef uint8_t  obu_u4_t;
typedef uint8_t  obu_u5_t;
typedef uint8_t  obu_u6_t;
typedef uint8_t  obu_u7_t;
typedef uint8_t  obu_u8_t;
typedef uint16_t obu_u12_t;
typedef uint32_t obu_u32_t;
typedef uint32_t obu_uvlc_t;

#define SELECT_SCREEN_CONTENT_TOOLS 2
#define SELECT_INTEGER_MV 2


#define AV1_OPERATING_POINTS_COUNT 32
/*
 * Header
 */
struct av1_header_info_s
{
    obu_u4_t obu_type;
    obu_u3_t temporal_id;
    obu_u2_t spatial_id;
};

static bool av1_read_header(bs_t *p_bs, struct av1_header_info_s *p_hdr)
{
    if(bs_read1(p_bs))
        return false;
    p_hdr->obu_type = bs_read(p_bs, 4);
    const obu_u1_t obu_extension_flag = bs_read1(p_bs);
    const obu_u1_t obu_has_size_field = bs_read1(p_bs);
    if(bs_read1(p_bs))
        return false;
    if(obu_extension_flag)
    {
        if(bs_remain(p_bs) < 8)
            return false;
        p_hdr->temporal_id = bs_read(p_bs, 3);
        p_hdr->spatial_id = bs_read(p_bs, 2);
        bs_skip(p_bs, 3);
    }
    if(obu_has_size_field)
    {
        for (uint8_t i = 0; i < 8; i++)
        {
            if(bs_remain(p_bs) < 8)
                return false;
            uint8_t v = bs_read(p_bs, 8);
            if (!(v & 0x80))
                break;
            if(i == 7)
                return false;
        }
    }
    return true;
}

/*
 * Sequence sub sections readers
 */

struct av1_timing_info_s
{
    obu_u32_t num_units_in_display_tick;
    obu_u32_t time_scale;
    obu_u1_t equal_picture_interval;
    obu_uvlc_t num_ticks_per_picture_minus_1;
};

static bool av1_parse_timing_info(bs_t *p_bs, struct av1_timing_info_s *p_ti)
{
    p_ti->num_units_in_display_tick = bs_read(p_bs, 32);
    p_ti->time_scale = bs_read(p_bs, 32);
    p_ti->equal_picture_interval = bs_read1(p_bs);
    if(p_ti->equal_picture_interval)
        p_ti->num_ticks_per_picture_minus_1 = bs_read_ue(p_bs);
    return true;
}

struct av1_decoder_model_info_s
{
    obu_u5_t buffer_delay_length_minus_1;
    obu_u32_t num_units_in_decoding_tick;
    obu_u5_t buffer_removal_time_length_minus_1;
    obu_u5_t frame_presentation_time_length_minus_1;
};

static bool av1_parse_decoder_model_info(bs_t *p_bs, struct av1_decoder_model_info_s *p_dm)
{
    p_dm->buffer_delay_length_minus_1 = bs_read(p_bs, 5);
    p_dm->num_units_in_decoding_tick = bs_read(p_bs, 32);
    p_dm->buffer_removal_time_length_minus_1 = bs_read(p_bs, 5);
    p_dm->frame_presentation_time_length_minus_1 = bs_read(p_bs, 5);
    return true;
}

struct av1_operating_parameters_info_s
{
    obu_u32_t decoder_buffer_delay;
    obu_u32_t encoder_buffer_delay;
    obu_u1_t low_delay_mode_flag;
};

static bool av1_parse_operating_parameters_info(bs_t *p_bs,
                                                struct av1_operating_parameters_info_s *p_op,
                                                obu_u8_t buffer_delay_length_minus_1)
{
    p_op->decoder_buffer_delay = bs_read(p_bs, 1 + buffer_delay_length_minus_1);
    p_op->encoder_buffer_delay = bs_read(p_bs, 1 + buffer_delay_length_minus_1);
    p_op->low_delay_mode_flag = bs_read1(p_bs);
    return true;
}

struct av1_color_config_s
{
    obu_u1_t high_bitdepth;
    obu_u1_t twelve_bit;
    obu_u1_t mono_chrome;
    obu_u1_t color_description_present_flag;
    obu_u8_t color_primaries;
    obu_u8_t transfer_characteristics;
    obu_u8_t matrix_coefficients;
    obu_u1_t color_range;
    obu_u1_t subsampling_x;
    obu_u1_t subsampling_y;
    obu_u2_t chroma_sample_position;
    obu_u1_t separate_uv_delta_q;

    vlc_fourcc_t i_chroma;
};

static bool av1_parse_color_config(bs_t *p_bs,
                                   struct av1_color_config_s *p_cc,
                                   obu_u3_t seq_profile)
{
    p_cc->high_bitdepth = bs_read1(p_bs);
    if (seq_profile == 2 && p_cc->high_bitdepth)
        p_cc->twelve_bit = bs_read1(p_bs);
    if (seq_profile != 1)
        p_cc->mono_chrome = bs_read1(p_bs);
    const uint8_t BitDepth = p_cc->twelve_bit ? 12 : ((p_cc->high_bitdepth) ? 10 : 8);

    p_cc->color_description_present_flag = bs_read1(p_bs);
    if(p_cc->color_description_present_flag)
    {
        dan_colour_bitpos = bs_pos(p_bs);   /* Dan: aici incep cele 3 valori de culoare */
        p_cc->color_primaries = bs_read(p_bs, 8);
        p_cc->transfer_characteristics = bs_read(p_bs, 8);
        p_cc->matrix_coefficients = bs_read(p_bs, 8);
    }
    else
    {
        p_cc->color_primaries = 2;
        p_cc->transfer_characteristics = 2;
        p_cc->matrix_coefficients = 2;
    }

    if(p_cc->mono_chrome)
    {
        p_cc->color_range = bs_read1(p_bs);
        p_cc->i_chroma = VLC_CODEC_GREY;
        p_cc->subsampling_x = 1;
        p_cc->subsampling_y = 1;
    }
    else if( p_cc->color_primaries == 1 &&
             p_cc->transfer_characteristics == 13 &&
             p_cc->matrix_coefficients == 0 )
    {
        p_cc->color_range = 1;
        p_cc->i_chroma = VLC_CODEC_I444;
        p_cc->subsampling_x = 0;
        p_cc->subsampling_y = 0;
    }
    else
    {
        p_cc->color_range = bs_read1(p_bs);
        if(seq_profile > 1)
        {
            if(BitDepth == 12)
            {
                p_cc->subsampling_x = bs_read1(p_bs);
                p_cc->subsampling_y = p_cc->subsampling_x ? bs_read1(p_bs) : 0;
            }
            else
            {
                p_cc->subsampling_x = 1;
                p_cc->subsampling_y = 0;
            }
            p_cc->i_chroma = p_cc->subsampling_x ?
                             p_cc->subsampling_y ? VLC_CODEC_I420 :
                                                   VLC_CODEC_I422 :
                                                   VLC_CODEC_I444;
        }
        else if(seq_profile == 1)
        {
            p_cc->i_chroma = VLC_CODEC_I444;
            p_cc->subsampling_x = 0;
            p_cc->subsampling_y = 0;
        }
        else
        {
            p_cc->i_chroma = VLC_CODEC_I420;
            p_cc->subsampling_x = 1;
            p_cc->subsampling_y = 1;
        }

        if(p_cc->subsampling_x && p_cc->subsampling_y)
            p_cc->chroma_sample_position = bs_read(p_bs, 2);
    }

    p_cc->separate_uv_delta_q = bs_read1(p_bs);

    return true;
}

/*
 * OBU readers
 */

struct av1_OBU_sequence_header_t
{
    struct av1_header_info_s obu_header;
    obu_u3_t seq_profile;
    obu_u1_t still_picture;
    obu_u1_t reduced_still_picture_header;
    obu_u1_t timing_info_present_flag;
    struct av1_timing_info_s timing_info;
    obu_u1_t decoder_model_info_present_flag;
    struct av1_decoder_model_info_s decoder_model_info;
    obu_u1_t initial_display_delay_present_flag;
    obu_u1_t operating_points_cnt_minus_1;
    struct
    {
        obu_u12_t operating_point_idc;
        obu_u5_t seq_level_idx;
        obu_u1_t seq_tier;
        obu_u1_t decoder_model_present_for_this_op;
        struct av1_operating_parameters_info_s operating_parameters_info;
        obu_u1_t initial_display_delay_present_for_this_op;
        obu_u4_t initial_display_delay_minus_1;
    } operating_points[AV1_OPERATING_POINTS_COUNT];
    obu_u32_t max_frame_width_minus_1;
    obu_u32_t max_frame_height_minus_1;
    obu_u1_t frame_id_numbers_present_flag;
    obu_u4_t delta_frame_id_length_minus_2;
    obu_u3_t additional_frame_id_length_minus_1;
    obu_u1_t use_128x128_superblock;
    obu_u1_t enable_filter_intra;
    obu_u1_t enable_intra_edge_filter;

    obu_u1_t enable_interintra_compound;
    obu_u1_t enable_masked_compound;
    obu_u1_t enable_warped_motion;
    obu_u1_t enable_dual_filter;
    obu_u1_t enable_order_hint;
    obu_u1_t enable_jnt_comp;
    obu_u1_t enable_ref_frame_mvs;
    obu_u2_t seq_force_screen_content_tools;
    obu_u2_t seq_force_integer_mv;
    obu_u3_t order_hint_bits_minus_1;

    obu_u1_t enable_superres;
    obu_u1_t enable_cdef;
    obu_u1_t enable_restoration;
    struct av1_color_config_s color_config;
    obu_u1_t film_grain_params_present;
};

static bool dan_av1_seq_colour_pos(const uint8_t *p_data, size_t i_data, int *pi_pos)
{
    bs_t bs;
    bs_init(&bs, p_data, i_data);
    av1_OBU_sequence_header_t *p_seq = calloc(1, sizeof(*p_seq));
    if(!p_seq)
        return false;
    bool b_ok = false;
    dan_colour_bitpos = -1;
    if(!av1_read_header(&bs, &p_seq->obu_header))
        goto end;
    p_seq->seq_force_screen_content_tools = SELECT_SCREEN_CONTENT_TOOLS;
    p_seq->seq_force_integer_mv = SELECT_INTEGER_MV;


    p_seq->seq_profile = bs_read(&bs, 3);
    p_seq->still_picture = bs_read1(&bs);
    const obu_u1_t reduced_still_picture_header = bs_read1(&bs);
    if(reduced_still_picture_header)
    {
        p_seq->operating_points[0].seq_level_idx = bs_read(&bs, 5);
    }
    else
    {
        p_seq->timing_info_present_flag = bs_read1(&bs);
        if(p_seq->timing_info_present_flag)
        {
            av1_parse_timing_info(&bs, &p_seq->timing_info);
            p_seq->decoder_model_info_present_flag = bs_read1(&bs);
            if(p_seq->decoder_model_info_present_flag)
                av1_parse_decoder_model_info(&bs, &p_seq->decoder_model_info);
        }

        p_seq->initial_display_delay_present_flag = bs_read1(&bs);
        p_seq->operating_points_cnt_minus_1 = bs_read(&bs, 5);
        for(obu_u5_t i=0; i<=p_seq->operating_points_cnt_minus_1; i++)
        {
            p_seq->operating_points[i].operating_point_idc = bs_read(&bs, 12);
            p_seq->operating_points[i].seq_level_idx = bs_read(&bs, 5);
            if(p_seq->operating_points[i].seq_level_idx > 7)
                p_seq->operating_points[i].seq_tier = bs_read1(&bs);
            if(p_seq->decoder_model_info_present_flag)
            {
                p_seq->operating_points[i].decoder_model_present_for_this_op = bs_read1(&bs);
                if(p_seq->operating_points[i].decoder_model_present_for_this_op)
                    av1_parse_operating_parameters_info(&bs, &p_seq->operating_points[i].operating_parameters_info,
                                                  p_seq->decoder_model_info.buffer_delay_length_minus_1);
            }
            if(p_seq->initial_display_delay_present_flag)
            {
                p_seq->operating_points[i].initial_display_delay_present_for_this_op = bs_read1(&bs);
                if(p_seq->operating_points[i].initial_display_delay_present_for_this_op)
                {
                    p_seq->operating_points[i].initial_display_delay_minus_1 = bs_read(&bs, 4);
                }
            }
        }
    }
    const obu_u4_t frame_width_bits_minus_1 = bs_read(&bs, 4);
    const obu_u4_t frame_height_bits_minus_1 = bs_read(&bs, 4);
    p_seq->max_frame_width_minus_1 = bs_read(&bs, 1 + frame_width_bits_minus_1);
    p_seq->max_frame_height_minus_1 = bs_read(&bs, 1 + frame_height_bits_minus_1);
    if(!reduced_still_picture_header)
    {
        p_seq->frame_id_numbers_present_flag = bs_read1(&bs);
        if(p_seq->frame_id_numbers_present_flag)
        {
            p_seq->delta_frame_id_length_minus_2 = bs_read(&bs, 4);
            p_seq->additional_frame_id_length_minus_1 = bs_read(&bs, 3);
        }
    }
    p_seq->use_128x128_superblock = bs_read1(&bs);
    p_seq->enable_filter_intra = bs_read1(&bs);
    p_seq->enable_intra_edge_filter = bs_read1(&bs);
    if(!reduced_still_picture_header)
    {
        p_seq->enable_interintra_compound = bs_read1(&bs);
        p_seq->enable_masked_compound = bs_read1(&bs);
        p_seq->enable_warped_motion = bs_read1(&bs);
        p_seq->enable_dual_filter = bs_read1(&bs);
        p_seq->enable_order_hint = bs_read1(&bs);
        if(p_seq->enable_order_hint)
        {
            p_seq->enable_jnt_comp = bs_read1(&bs);
            p_seq->enable_ref_frame_mvs = bs_read1(&bs);
        }
        const obu_u1_t seq_choose_screen_content_tools = bs_read1(&bs);
        if(!seq_choose_screen_content_tools)
            p_seq->seq_force_screen_content_tools = bs_read1(&bs);

        if(p_seq->seq_force_screen_content_tools)
        {
            const obu_u1_t seq_choose_integer_mv = bs_read1(&bs);
            if(!seq_choose_integer_mv)
                p_seq->seq_force_integer_mv = bs_read1(&bs);
        }

        if(p_seq->enable_order_hint)
            p_seq->order_hint_bits_minus_1 = bs_read(&bs, 3);
    }
    p_seq->enable_superres = bs_read1(&bs);
    p_seq->enable_cdef = bs_read1(&bs);
    p_seq->enable_restoration = bs_read1(&bs);
    av1_parse_color_config(&bs, &p_seq->color_config, p_seq->seq_profile);
    b_ok = bs_remain(&bs) >= 1;
end:
    *pi_pos = dan_colour_bitpos;
    free(p_seq);
    return b_ok;
}

/* ---------------------------------------------------------------------------
 * Rescrierea propriu-zisa
 * ------------------------------------------------------------------------- */

/* scrie i_n biti (MSB primul) la pozitia i_bit */
static void dan_put_bits(uint8_t *p, int i_bit, unsigned v, int i_n)
{
    for (int k = 0; k < i_n; k++)
    {
        const int b = i_bit + k;
        const unsigned bit = (v >> (i_n - 1 - k)) & 1;
        if (bit) p[b >> 3] |=  (uint8_t)(0x80 >> (b & 7));
        else     p[b >> 3] &= (uint8_t)~(0x80 >> (b & 7));
    }
}

static unsigned dan_get_bits(const uint8_t *p, int i_bit, int i_n)
{
    unsigned v = 0;
    for (int k = 0; k < i_n; k++)
    {
        const int b = i_bit + k;
        v = (v << 1) | ((p[b >> 3] >> (7 - (b & 7))) & 1);
    }
    return v;
}

/* culori -> BT.709 (1/1/1). true daca s-a schimbat ceva */
static bool dan_colour_to_bt709(uint8_t *p, size_t i_size, int i_bit)
{
    if (i_bit < 0 || (size_t)(i_bit + 24 + 7) / 8 > i_size)
        return false;
    /* Dan (2026-12-05, TEST): curba de lumina = gamma 2.8 (H.273 cod 5, BT.470 BG) in loc de BT.709 (cod 1) - SDR,
     * mai mult contrast in umbre; culorile / matricea raman BT.709. */
    enum { DAN_TC = 5 };
    if (dan_get_bits(p, i_bit, 8) == 1 && dan_get_bits(p, i_bit + 8, 8) == DAN_TC
     && dan_get_bits(p, i_bit + 16, 8) == 1)
        return false;
    dan_put_bits(p, i_bit, 1, 8);        /* primaries: BT.709 */
    dan_put_bits(p, i_bit + 8, DAN_TC, 8); /* transfer: gamma 2.8 (SDR) */
    dan_put_bits(p, i_bit + 16, 1, 8);   /* matrix:    BT.709 */
    return true;
}

/* NAL -> RBSP (scoate octetii 0x03 de protectie). malloc, de eliberat */
static uint8_t *dan_unescape(const uint8_t *src, size_t n, size_t *pi_out)
{
    uint8_t *dst = malloc(n ? n : 1);
    if (!dst)
        return NULL;
    size_t o = 0;
    unsigned zeros = 0;
    for (size_t i = 0; i < n; i++)
    {
        if (zeros >= 2 && src[i] == 3)
        {
            zeros = 0;
            continue;
        }
        dst[o++] = src[i];
        zeros = src[i] == 0 ? zeros + 1 : 0;
    }
    *pi_out = o;
    return dst;
}

/* RBSP -> NAL (adauga octetii 0x03 de protectie) */
static size_t dan_escape(const uint8_t *src, size_t n, uint8_t *dst)
{
    size_t o = 0;
    unsigned zeros = 0;
    for (size_t i = 0; i < n; i++)
    {
        if (zeros >= 2 && src[i] <= 3)
        {
            dst[o++] = 3;
            zeros = 0;
        }
        dst[o++] = src[i];
        zeros = src[i] == 0 ? zeros + 1 : 0;
    }
    return o;
}

/* HEVC Annex B: rescrie SPS-urile. Iesire noua (malloc) doar daca s-a schimbat ceva. */
static bool dan_rewrite_hevc(const uint8_t *p, size_t n, uint8_t **pp_out, size_t *pi_out)
{
    uint8_t *p_out = NULL;
    size_t o = 0, i = 0, last = 0;
    bool b_changed = false;

    while (i + 3 < n)
    {
        if (!(p[i] == 0 && p[i+1] == 0 && p[i+2] == 1)) { i++; continue; }
        const size_t nal = i + 3;
        size_t end = nal;
        while (end + 2 < n && !(p[end] == 0 && p[end+1] == 0 && (p[end+2] == 1 || p[end+2] == 0)))
            end++;
        if (end + 2 >= n) end = n;
        if (nal + 2 < end && ((p[nal] >> 1) & 0x3F) == 33) /* SPS */
        {
            size_t i_rbsp = 0;
            uint8_t *rbsp = dan_unescape(&p[nal + 2], end - nal - 2, &i_rbsp);
            if (rbsp)
            {
                hevc_sequence_parameter_set_t *p_sps = calloc(1, sizeof(*p_sps));
                if (p_sps)
                {
                    bs_t bs;
                    bs_init(&bs, rbsp, i_rbsp);
                    dan_colour_bitpos = -1;
                    hevc_parse_sequence_parameter_set_rbsp(&bs, p_sps);
                    const int i_pos = dan_colour_bitpos;
                    free(p_sps);
                    if (dan_colour_to_bt709(rbsp, i_rbsp, i_pos))
                    {
                        if (!p_out)
                        {
                            p_out = malloc(n * 2 + 64);
                            if (!p_out) { free(rbsp); return false; }
                        }
                        memcpy(&p_out[o], &p[last], nal + 2 - last);  /* tot pana la antetul NAL inclusiv */
                        o += nal + 2 - last;
                        o += dan_escape(rbsp, i_rbsp, &p_out[o]);
                        last = end;
                        b_changed = true;
                    }
                }
                free(rbsp);
            }
        }
        i = end;
    }
    if (!b_changed)
        return false;
    memcpy(&p_out[o], &p[last], n - last);
    o += n - last;
    *pp_out = p_out;
    *pi_out = o;
    return true;
}

/* Dan (2026-12-05): H.264 SPS (RBSP, fara antetul NAL) -> pozitia in biti a colour_primaries din VUI, sau -1.
 * Ordinea campurilor: ITU-T H.264 7.3.2.1.1 + E.1.1. */
static void dan_h264_skip_scaling_list(bs_t *bs, int i_size)
{
    int last = 8, next = 8;
    for (int j = 0; j < i_size; j++)
    {
        if (next != 0)
        {
            const int delta = bs_read_se(bs);
            next = (last + delta + 256) % 256;
        }
        last = next == 0 ? last : next;
    }
}

static int dan_h264_colour_pos(const uint8_t *rbsp, size_t n)
{
    if (n < 4)
        return -1;
    bs_t bs;
    bs_init(&bs, rbsp, n);
    const unsigned profile = bs_read(&bs, 8);
    bs_skip(&bs, 16);                     /* constraint flags + level_idc */
    bs_read_ue(&bs);                      /* seq_parameter_set_id */
    if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44
     || profile == 83 || profile == 86 || profile == 118 || profile == 128 || profile == 138
     || profile == 139 || profile == 134 || profile == 135)
    {
        const unsigned chroma = bs_read_ue(&bs);
        if (chroma == 3)
            bs_skip(&bs, 1);              /* separate_colour_plane_flag */
        bs_read_ue(&bs);                  /* bit_depth_luma_minus8 */
        bs_read_ue(&bs);                  /* bit_depth_chroma_minus8 */
        bs_skip(&bs, 1);                  /* qpprime_y_zero_transform_bypass_flag */
        if (bs_read1(&bs))                /* seq_scaling_matrix_present_flag */
        {
            const int i_lists = chroma != 3 ? 8 : 12;
            for (int i = 0; i < i_lists; i++)
                if (bs_read1(&bs))
                    dan_h264_skip_scaling_list(&bs, i < 6 ? 16 : 64);
        }
    }
    bs_read_ue(&bs);                      /* log2_max_frame_num_minus4 */
    const unsigned poc_type = bs_read_ue(&bs);
    if (poc_type == 0)
        bs_read_ue(&bs);                  /* log2_max_pic_order_cnt_lsb_minus4 */
    else if (poc_type == 1)
    {
        bs_skip(&bs, 1);
        bs_read_se(&bs);
        bs_read_se(&bs);
        const unsigned cycle = bs_read_ue(&bs);
        if (cycle > 255)
            return -1;
        for (unsigned i = 0; i < cycle; i++)
            bs_read_se(&bs);
    }
    bs_read_ue(&bs);                      /* max_num_ref_frames */
    bs_skip(&bs, 1);                      /* gaps_in_frame_num_value_allowed_flag */
    bs_read_ue(&bs);                      /* pic_width_in_mbs_minus1 */
    bs_read_ue(&bs);                      /* pic_height_in_map_units_minus1 */
    if (!bs_read1(&bs))                   /* frame_mbs_only_flag */
        bs_skip(&bs, 1);                  /* mb_adaptive_frame_field_flag */
    bs_skip(&bs, 1);                      /* direct_8x8_inference_flag */
    if (bs_read1(&bs))                    /* frame_cropping_flag */
    {
        bs_read_ue(&bs); bs_read_ue(&bs); bs_read_ue(&bs); bs_read_ue(&bs);
    }
    if (!bs_read1(&bs))                   /* vui_parameters_present_flag */
        return -1;
    if (bs_read1(&bs))                    /* aspect_ratio_info_present_flag */
    {
        if (bs_read(&bs, 8) == 255)       /* Extended_SAR */
            bs_skip(&bs, 32);
    }
    if (bs_read1(&bs))                    /* overscan_info_present_flag */
        bs_skip(&bs, 1);
    if (!bs_read1(&bs))                   /* video_signal_type_present_flag */
        return -1;
    bs_skip(&bs, 4);                      /* video_format + video_full_range_flag */
    if (!bs_read1(&bs))                   /* colour_description_present_flag */
        return -1;
    if (bs_eof(&bs))
        return -1;
    const int pos = bs_pos(&bs);
    if ((size_t)(pos + 24 + 7) / 8 > n)
        return -1;
    return pos;
}

/* H.264 Annex B: rescrie SPS-urile (NAL 7). Iesire noua (malloc) doar daca s-a schimbat ceva. */
static bool dan_rewrite_h264(const uint8_t *p, size_t n, uint8_t **pp_out, size_t *pi_out)
{
    uint8_t *p_out = NULL;
    size_t o = 0, i = 0, last = 0;
    bool b_changed = false;

    while (i + 3 < n)
    {
        if (!(p[i] == 0 && p[i+1] == 0 && p[i+2] == 1)) { i++; continue; }
        const size_t nal = i + 3;
        size_t end = nal;
        while (end + 2 < n && !(p[end] == 0 && p[end+1] == 0 && (p[end+2] == 1 || p[end+2] == 0)))
            end++;
        if (end + 2 >= n) end = n;
        if (nal + 1 < end && (p[nal] & 0x1F) == 7) /* SPS */
        {
            size_t i_rbsp = 0;
            uint8_t *rbsp = dan_unescape(&p[nal + 1], end - nal - 1, &i_rbsp);
            if (rbsp)
            {
                const int i_pos = dan_h264_colour_pos(rbsp, i_rbsp);
                if (dan_colour_to_bt709(rbsp, i_rbsp, i_pos))
                {
                    if (!p_out)
                    {
                        p_out = malloc(n * 2 + 64);
                        if (!p_out) { free(rbsp); return false; }
                    }
                    memcpy(&p_out[o], &p[last], nal + 1 - last);  /* pana la antetul NAL inclusiv */
                    o += nal + 1 - last;
                    o += dan_escape(rbsp, i_rbsp, &p_out[o]);
                    last = end;
                    b_changed = true;
                }
                free(rbsp);
            }
        }
        i = end;
    }
    if (!b_changed)
        return false;
    memcpy(&p_out[o], &p[last], n - last);
    o += n - last;
    *pp_out = p_out;
    *pi_out = o;
    return true;
}

/* AV1: OBU-uri (cu sau fara av1C in fata). Lungimea nu se schimba -> pe loc. */
static bool dan_rewrite_av1(uint8_t *p, size_t n)
{
    size_t i = 0;
    bool b_changed = false;
    if (n >= 4 && p[0] == 0x81) /* av1C: 4 octeti, apoi configOBUs */
        i = 4;
    while (i < n)
    {
        const uint8_t h = p[i];
        const unsigned type = (h >> 3) & 0x0F;
        const bool ext = h & 0x04, has_size = h & 0x02;
        size_t hdr = 1 + (ext ? 1 : 0);
        uint64_t sz = 0;
        if (has_size)
        {
            unsigned k = 0;
            for (;; k++)
            {
                if (i + hdr + k >= n || k >= 8) return b_changed;
                const uint8_t b = p[i + hdr + k];
                sz |= (uint64_t)(b & 0x7F) << (7 * k);
                if (!(b & 0x80)) break;
            }
            hdr += k + 1;
        }
        else
            sz = n - i - hdr;
        if (i + hdr + sz > n) return b_changed;
        if (type == 1) /* OBU_SEQUENCE_HEADER */
        {
            int i_pos = -1;
            if (dan_av1_seq_colour_pos(&p[i], hdr + sz, &i_pos) && i_pos >= 0
             && dan_colour_to_bt709(&p[i], hdr + sz, i_pos))
                b_changed = true;
        }
        i += hdr + sz;
    }
    return b_changed;
}

/* Dan (2026-12-05): AV1 - OBU_METADATA (tip 5: HDR MDCV / CLL / HDR10+ T.35 ...) eliminate: PIP SDR 2 nu
 * transmite nicio informatie HDR. Iesire noua (malloc) doar daca exista ceva de scos. */
static bool dan_strip_av1_metadata(const uint8_t *p, size_t n, uint8_t **pp_out, size_t *pi_out)
{
    size_t i = 0, o = 0;
    uint8_t *p_out = NULL;
    if (n >= 4 && p[0] == 0x81)
        i = 4;
    while (i < n)
    {
        const uint8_t h = p[i];
        const unsigned type = (h >> 3) & 0x0F;
        const bool ext = h & 0x04, has_size = h & 0x02;
        size_t hdr = 1 + (ext ? 1 : 0);
        uint64_t sz = 0;
        if (has_size)
        {
            unsigned k = 0;
            for (;; k++)
            {
                if (i + hdr + k >= n || k >= 8) { free(p_out); return false; }
                const uint8_t b = p[i + hdr + k];
                sz |= (uint64_t)(b & 0x7F) << (7 * k);
                if (!(b & 0x80)) break;
            }
            hdr += k + 1;
        }
        else
            sz = n - i - hdr;
        if (i + hdr + sz > n) { free(p_out); return false; }
        const size_t whole = hdr + (size_t)sz;
        if (type == 5) /* OBU_METADATA */
        {
            if (!p_out)
            {
                p_out = malloc(n);
                if (!p_out) return false;
                memcpy(p_out, p, i);
                o = i;
            }
        }
        else if (p_out)
        {
            memcpy(&p_out[o], &p[i], whole);
            o += whole;
        }
        i += whole;
    }
    if (!p_out)
        return false;
    *pp_out = p_out;
    *pi_out = o;
    return true;
}

/* Dan (2026-12-05): VP9 - spatiul de culoare din antetul cadrelor cheie / intra_only (profil > 0),
 * BT.2020 (5) -> BT.709 (2). 3 biti, pe loc. Superframe: fiecare cadru din index. */
static bool dan_vp9_frame_bt709(uint8_t *p, size_t n)
{
    if (n < 2)
        return false;
    int b = 0;
    const int i_bits = (int)(n * 8);
#define VP9_BITS(k) (b + (k) <= i_bits ? (b += (k), (int)dan_get_bits(p, b - (k), (k))) : -1)
    if (VP9_BITS(2) != 2) return false;                  /* frame_marker */
    const int lo = VP9_BITS(1), hi = VP9_BITS(1);
    if (lo < 0 || hi < 0) return false;
    const int profile = (hi << 1) | lo;
    if (profile == 3 && VP9_BITS(1) != 0) return false;  /* reserved_zero */
    const int show_existing = VP9_BITS(1);
    if (show_existing != 0) return false;
    const int frame_type = VP9_BITS(1);
    const int show_frame = VP9_BITS(1);
    const int error_res = VP9_BITS(1);
    if (frame_type < 0 || show_frame < 0 || error_res < 0) return false;
    if (frame_type != 0)
    {
        int intra_only = 0;
        if (!show_frame)
            intra_only = VP9_BITS(1);
        if (intra_only != 1) return false;
        if (!error_res && VP9_BITS(2) < 0) return false; /* reset_frame_context */
        if (profile == 0) return false;
    }
    if (VP9_BITS(8) != 0x49 || VP9_BITS(8) != 0x83 || VP9_BITS(8) != 0x42)
        return false;                                    /* frame_sync_code */
    if (profile >= 2 && VP9_BITS(1) < 0) return false;   /* ten_or_twelve_bit */
    const int pos = b;
    const int cs = VP9_BITS(3);
#undef VP9_BITS
    if (cs != 5)
        return false;
    dan_put_bits(p, pos, 2, 3);                          /* CS_BT_709 */
    return true;
}

static bool dan_rewrite_vp9(uint8_t *p, size_t n)
{
    bool b_changed = false;
    const uint8_t last = p[n - 1];
    if ((last & 0xE0) == 0xC0)
    {
        const unsigned frames = (last & 0x07) + 1;
        const unsigned mag = ((last >> 3) & 0x03) + 1;
        const size_t idx = 2 + (size_t)mag * frames;
        if (n >= idx && p[n - idx] == last)
        {
            size_t off = 0;
            const uint8_t *q = &p[n - idx + 1];
            for (unsigned f = 0; f < frames; f++)
            {
                size_t sz = 0;
                for (unsigned k = 0; k < mag; k++)
                    sz |= (size_t)q[f * mag + k] << (8 * k);
                if (sz == 0 || off + sz > n - idx)
                    return b_changed;
                if (dan_vp9_frame_bt709(&p[off], sz))
                    b_changed = true;
                off += sz;
            }
            return b_changed;
        }
    }
    return dan_vp9_frame_bt709(p, n);
}

bool DanPipSdr_RewriteColour(vlc_fourcc_t i_codec, uint8_t *p, size_t n,
                             uint8_t **pp_out, size_t *pi_out)
{
    *pp_out = NULL;
    *pi_out = 0;
    if (!p || n < 4)
        return false;
    switch (i_codec)
    {
    case VLC_CODEC_HEVC:
        return dan_rewrite_hevc(p, n, pp_out, pi_out);
    case VLC_CODEC_H264:
        return dan_rewrite_h264(p, n, pp_out, pi_out);
    case VLC_CODEC_AV1:
    {
        const bool b_col = dan_rewrite_av1(p, n);   /* pe loc */
        const bool b_meta = dan_strip_av1_metadata(p, n, pp_out, pi_out);
        return b_col || b_meta;
    }
    case VLC_CODEC_VP9:
        return dan_rewrite_vp9(p, n);   /* pe loc */
    default:
        return false;
    }
}
