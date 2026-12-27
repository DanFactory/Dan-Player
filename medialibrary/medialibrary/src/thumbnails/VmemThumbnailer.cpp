/*****************************************************************************
 * Media Library
 *****************************************************************************
 * Copyright (C) 2015-2018 Hugo Beauzée-Luyssen, Videolabs, VideoLAN
 *
 * Authors: Hugo Beauzée-Luyssen <hugo@beauzee.fr>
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

#include "VmemThumbnailer.h"
#include <cctype> /* Dan (2026-12-20): tolower / isdigit */

#include "Media.h"
#include "Thumbnail.h"
#include "utils/VLCInstance.h"
#include "metadata_services/vlc/Common.hpp"
#ifdef HAVE_JPEG
#include "imagecompressors/JpegCompressor.h"
#else
#error No image compressor available
#endif

namespace medialibrary
{

VmemThumbnailer::VmemThumbnailer()
    : m_prevSize( 0 )
{
#ifdef HAVE_JPEG
    m_compressor.reset( new JpegCompressor );
#endif
}

bool VmemThumbnailer::generate( const IMedia& media, const std::string& mrl,
                                uint32_t desiredWidth, uint32_t desiredHeight,
                                float position, const std::string& dest )
{
    VLC::Media vlcMedia = VLC::Media( VLCInstance::get(), mrl,
                                      VLC::Media::FromType::FromLocation );
    vlcMedia.addOption( ":no-audio" );
    vlcMedia.addOption( ":no-osd" );
    vlcMedia.addOption( ":no-spu" );
    vlcMedia.addOption( ":input-fast-seek" );
    vlcMedia.addOption( ":avcodec-hw=none" );
    vlcMedia.addOption( ":no-mkv-preload-local-dir" );
    vlcMedia.addOption( ":no-interact" );
    /* Dan (2026-12-19): playerul de miniaturi incetinit (1/5) - pentru o poza nu conteaza timpul real; cadrele grele
     * (4K software, Wi-Fi) nu mai sunt aruncate ca intarziate. Primul cadru nu e intarziat de viteza (es_out: tamponul se
     * masoara in timp de film, ceasul porneste dupa primul cadru decodat). */
    vlcMedia.addOption( ":rate=0.2" );
    /* Dan (2026-12-19): decodorul playerului de miniaturi nu arunca bucati cand intarzie (vlc decoder.c) - altfel
     * referinte lipsa -> poza cu artefacte (4K software, Wi-Fi, film pornit in paralel). Redarea normala neatinsa. */
    vlcMedia.addOption( ":dan-thumb-no-drop" );
#if defined(__APPLE__)
    vlcMedia.addOption( ":no-videotoolbox" );
#endif
    /* Dan (2026-12-20): ISO (.iso) si bucatile de film DVD (VTS_xx_N.VOB): fara "porneste de la minutul X" - cititorul lor
     * nu poate sari dupa timp la pornire (ISO: ramane pe meniu) iar durata stiuta e a filmului intreg (DVD lipit), nu a
     * fisierului. Se face ca la prima deschidere: salt pe procent din fisier (seekAhead). Celelalte fisiere neschimbate. */
    std::string danName = mrl.substr( mrl.find_last_of( '/' ) + 1 );
    for ( auto& c : danName ) c = (char)tolower( (unsigned char)c );
    const bool danDisc = ( danName.size() > 4 && danName.compare( danName.size() - 4, 4, ".iso" ) == 0 ) ||
        ( danName.size() == 12 && danName.compare( 0, 4, "vts_" ) == 0 && isdigit( (unsigned char)danName[4] ) &&
          isdigit( (unsigned char)danName[5] ) && danName[6] == '_' && danName[7] >= '1' && danName[7] <= '9' &&
          danName.compare( 8, 4, ".vob" ) == 0 );
    auto duration = danDisc ? 0 : media.duration();
    if ( duration > 0 )
    {
        std::ostringstream ss;
        // Duration is in ms, start-time in seconds, and we're aiming at 1/4th of the media
        ss << ":start-time=" << position * duration / 1000;
        vlcMedia.addOption( ss.str() );
    }

    Task task{ mrl, desiredWidth, desiredHeight };

    task.mp = VLC::MediaPlayer( vlcMedia );

    setupVout( task );

    auto res = MetadataCommon::startPlayback( vlcMedia, task.mp, task.mutex,
                                              task.cond );
    if ( res == false )
    {
        LOG_WARN( "Failed to generate ", mrl, " thumbnail: Can't start playback" );
        return false;
    }

    if ( duration <= 0 )
    {
        // Seek ahead to have a significant preview
        res = seekAhead( task, position );
        if ( res == false )
        {
            LOG_WARN( "Failed to generate ", mrl, " thumbnail: Failed to seek ahead" );
            return false;
        }
    }
    return takeThumbnail( task, dest );
}

bool VmemThumbnailer::seekAhead( Task& task, float position )
{
    float newPos = .0f;
    auto event = task.mp.eventManager().onPositionChanged([&task, &newPos](float p) {
        std::unique_lock<compat::Mutex> lock( task.mutex );
        newPos = p;
        task.cond.notify_all();
    });
    auto success = false;
    {
        task.mp.setPosition( position );
        std::unique_lock<compat::Mutex> lock( task.mutex );
        // While seeking, we might land on a position that is slightly before what
        // we asked for
        auto expectedPos = position * 0.70;
        success = task.cond.wait_for( lock, std::chrono::seconds( 6 ), [&newPos, expectedPos]() {
            return newPos >= expectedPos;
        });
    }
    // Since we're locking a mutex for each position changed, let's unregister ASAP
    event->unregister();
    return success;
}

void VmemThumbnailer::setupVout( Task& task )
{
    task.mp.setVideoFormatCallbacks(
        // Setup
        [this, &task](char* chroma, unsigned int* width, unsigned int *height,
                    unsigned int *pitches, unsigned int *lines) {
            strcpy( chroma, m_compressor->fourCC() );

            const float inputAR = (float)*width / *height;

            if ( task.desiredWidth == 0 && task.desiredHeight == 0 )
            {
                task.desiredWidth = *width;
                task.desiredHeight = *height;
            }
            else if ( task.desiredHeight == 0 )
            {
                task.desiredHeight = (float)task.desiredWidth / inputAR;
            }
            else if ( task.desiredWidth == 0 )
            {
                task.desiredWidth = (float)task.desiredHeight * inputAR;
            }
            task.width = task.desiredWidth;
            task.height = (float)task.width / inputAR + 1;
            if ( task.height < task.desiredHeight )
            {
                // Avoid downscaling too much for really wide pictures
                task.width = inputAR * task.desiredHeight;
                task.height = task.desiredHeight;
            }
            auto size = task.width * task.height * m_compressor->bpp();
            // If our buffer isn't enough anymore, reallocate a new one.
            if ( size > m_prevSize )
            {
                m_buff.reset( new uint8_t[size] );
                m_prevSize = size;
            }
            *width = task.width;
            *height = task.height;
            *pitches = task.width * m_compressor->bpp();
            *lines = task.height;
            return 1;
        },
        // Cleanup
        nullptr);
    task.mp.setVideoCallbacks(
        // Lock
        [this](void** pp_buff) {
            *pp_buff = m_buff.get();
            return nullptr;
        },
        //unlock
        nullptr,

        //display
        [this, &task](void*) {
            /* Dan (2026-12-19): luminozitatea cadrului primit (niciun apel catre player din acest fir) */
            {
                const uint8_t* b = m_buff.get();
                const uint32_t bpp = m_compressor->bpp();
                const uint64_t n = (uint64_t)task.width * task.height;
                uint64_t sum = 0, cnt = 0;
                for ( uint64_t i = 0; b != nullptr && bpp >= 3 && i < n; i += 97, cnt++ )
                    sum += ( 2 * b[i * bpp] + 5 * b[i * bpp + 1] + b[i * bpp + 2] ) / 8;
                const uint64_t luma = cnt ? sum / cnt : 0;
                /* cadru negru (ex. inceputul filmului, de dinainte de salt): se asteapta urmatorul; daca in 15 s nu vine
                 * altul, nicio poza - cartonas generic (vezi takeThumbnail) */
                const bool black = luma < 8;
                if ( black )
                    return;
            }
            bool expected = true;
            if ( task.thumbnailRequired.compare_exchange_strong( expected, false ) )
            {
                task.cond.notify_all();
            }
        }
    );
}

bool VmemThumbnailer::takeThumbnail( Task& task, const std::string& dest )
{
    // lock, signal that we want a thumbnail, and wait.
    {
        std::unique_lock<compat::Mutex> lock( task.mutex );
        task.thumbnailRequired = true;
        bool success = task.cond.wait_for( lock, std::chrono::seconds( 15 ), [&task]() {
            // Keep waiting if the vmem thread hasn't restored m_thumbnailRequired to false
            return task.thumbnailRequired == false;
        });
        if ( success == false )
        {
            /* Dan (2026-12-19): niciun cadru bun in 15 s - nicio poza (cartonas generic), nu un cadru negru */
            task.thumbnailRequired = false;
            LOG_WARN( "Timed out while computing ", task.mrl, " snapshot" );
            return false;
        }
    }
    task.mp.stop();
    return compress( task, dest );
}

bool VmemThumbnailer::compress( const Task& task, const std::string& dest )
{
    auto hOffset = task.width > task.desiredWidth ? ( task.width - task.desiredWidth ) / 2 : 0;
    auto vOffset = task.height > task.desiredHeight ? ( task.height - task.desiredHeight ) / 2 : 0;

    return m_compressor->compress( m_buff.get(), dest, task.width, task.height,
                                   task.desiredWidth, task.desiredHeight,
                                   hOffset, vOffset );
}

void VmemThumbnailer::stop()
{
    // Not implemented
}

VmemThumbnailer::Task::Task( std::string mrl, uint32_t desiredWidth,
                             uint32_t desiredHeight )
    : mrl( std::move( mrl ) )
    , width( 0 )
    , height( 0 )
    , thumbnailRequired( false )
    , desiredWidth( desiredWidth )
    , desiredHeight( desiredHeight )
{
}

}
