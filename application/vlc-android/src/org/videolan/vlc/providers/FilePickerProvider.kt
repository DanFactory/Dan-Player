/*****************************************************************************
 * FilePickerProvider.kt
 *****************************************************************************
 * Copyright © 2018 VLC authors and VideoLAN
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *****************************************************************************/

package org.videolan.vlc.providers

import android.content.Context
import androidx.core.net.toUri
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.MediaBrowser
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.tools.livedata.LiveDataset
import org.videolan.vlc.util.isSettingsOrEq
import org.videolan.vlc.util.isSoundFont

class FilePickerProvider(context: Context, dataset: LiveDataset<MediaLibraryItem>, url: String?, showDummyCategory: Boolean = false, private val pickerType:PickerType = PickerType.SUBTITLE) : FileBrowserProvider(context, dataset, url, true, showDummyCategory, Medialibrary.SORT_FILENAME, false) {

    override fun getFlags(interact : Boolean) = if (interact) MediaBrowser.Flag.NoSlavesAutodetect
    else MediaBrowser.Flag.Interact or MediaBrowser.Flag.NoSlavesAutodetect

    override fun initBrowser() {
        super.initBrowser()
        if (pickerType != PickerType.WALLPAPER)
            mediabrowser?.setIgnoreFileTypes("db,nfo,ini,jpg,jpeg,ljpg,gif,png,pgm,pgmyuv,pbm,pam,tga,bmp,pnm,xpm,xcf,pcx,tif,tiff,lbm,sfv")
        else
            mediabrowser?.setIgnoreFileTypes("db,nfo,ini,sfv")
    }

    override suspend fun findMedia(media: IMedia) = MLServiceLocator.getAbstractMediaWrapper(media)?.takeIf { mw ->
        mw.type == MediaWrapper.TYPE_DIR || 
                (pickerType == PickerType.SUBTITLE && mw.type == MediaWrapper.TYPE_SUBTITLE) || 
                (pickerType == PickerType.SOUNDFONT && mw.uri.isSoundFont()) || 
                (pickerType == PickerType.SETTINGS && mw.uri.isSettingsOrEq()) || 
                (pickerType == PickerType.EQUALIZER && mw.uri.isSettingsOrEq()) ||
                // Dan (2026-12-14): wallpaper universal - si webp/gif (animate), heif/avif, svg (DanWallpaper verifica continutul)
                (pickerType == PickerType.WALLPAPER && (mw.uri.path?.lowercase()?.run { endsWith(".jpg") || endsWith(".jpeg") || endsWith(".png") || endsWith(".bmp") ||
                        endsWith(".webp") || endsWith(".gif") || endsWith(".heic") || endsWith(".heif") || endsWith(".avif") || endsWith(".svg") ||
                        endsWith(".json") || endsWith(".lottie") } == true))
    }

    // Dan (2026-12-18): "Retea locala" sub memorii, in TOATE folosirile file manager-ului mic. Intrarea in ea = serverele
    // gasite in retea (aceeasi descoperire ca "Retea locala" din Home); din ele se intra normal (smb://SERVER/...).
    // Fisierul ales din retea se copiaza local in FilePickerFragment.pickFile (in afara de subtitrari).
    override fun danExtraRootItems(): List<MediaLibraryItem> {
        return listOf(MLServiceLocator.getAbstractMediaWrapper(DAN_PICKER_NETWORK.toUri()).apply {
            type = MediaWrapper.TYPE_DIR
            setDisplayTitle(context.getString(org.videolan.vlc.R.string.network_browsing))
        })
    }

    private var danNetwork = false
    private var danOnTop = 0

    override fun addMedia(media: MediaLibraryItem) {
        if (danNetwork && org.videolan.vlc.util.DanNetworkServers.addFound(dataset, danOnTop, media)) return
        super.addMedia(media)
    }

    override fun browse(url: String?) {
        danNetwork = url == DAN_PICKER_NETWORK
        // lista serverelor = descoperire continua (fara capat), ca in NetworkProvider -> ramura "url null" din BrowserProvider
        if (danNetwork) {
            dataset.value = mutableListOf()
            danOnTop = 0
            // Dan (2026-12-20): exact ca file manager-ul mare - serverele adaugate ("Adaugare server") sus, apoi cele
            // gasite singure in retea; scurtaturile spre foldere NU (raman doar pe Home)
            launch {
                val saved = org.videolan.vlc.util.DanNetworkServers.saved(context)
                if (danNetwork) danOnTop = org.videolan.vlc.util.DanNetworkServers.putOnTop(dataset, saved)
            }
            super.browse(null)
        } else super.browse(url)
    }

    override suspend fun requestBrowsing(url: String?, eventListener: MediaBrowser.EventListener, interact : Boolean) {
        if (url == null && danNetwork) withContext(coroutineContextProvider.IO) {
            initBrowser()
            mediabrowser?.let {
                it.changeEventListener(eventListener)
                it.discoverNetworkShares()
            }
        } else super.requestBrowsing(url, eventListener, interact)
    }

    override fun computeHeaders(value: List<MediaLibraryItem>) {}

    override fun parseSubDirectories(list : List<MediaLibraryItem>?) {}
}


/** Dan (2026-12-18): adresa interna a randului "Retea locala" din file manager-ul mic. */
const val DAN_PICKER_NETWORK = "dan-network://"

enum class PickerType {
    SUBTITLE, SOUNDFONT, SETTINGS, EQUALIZER, WALLPAPER
}
