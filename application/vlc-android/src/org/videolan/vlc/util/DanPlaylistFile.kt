package org.videolan.vlc.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.resources.VLCInstance
import kotlin.coroutines.resume

/**
 * Dan (2026-12-24): fisier de playlist (.m3u .m3u8 .pls .xspf .asx .wax .wpl .b4s .ram ...) -> piesele din el, citite de
 * VLC (aceeasi citire ca la redarea lui). Folosit la "Adaugare la playlist": playlistul primeste piesele, nu fisierul.
 * .ifo nu (un DVD nu e lista de piese). Biblioteca nu e atinsa aici.
 */
object DanPlaylistFile {
    private const val PARSE_TIMEOUT_MS = 15_000

    fun isPlaylistFile(mw: MediaWrapper): Boolean {
        val ext = (mw.uri?.lastPathSegment ?: mw.title ?: "").substringAfterLast('.', "").lowercase()
        return ext != "ifo" && ext in org.videolan.vlc.gui.helpers.DAN_PLAYLIST_FILE_EXTENSIONS
    }

    /** Piesele, in ordinea din fisier; lista goala daca citirea esueaza. */
    suspend fun tracks(context: Context, uri: Uri): List<MediaWrapper> = withContext(Dispatchers.IO) {
        val media = Media(VLCInstance.getInstance(context), uri)
        try {
            val done = suspendCancellableCoroutine<Boolean> { cont ->
                media.setEventListener { event ->
                    if (event.type == IMedia.Event.ParsedChanged && cont.isActive)
                        cont.resume(event.parsedStatus == IMedia.ParsedStatus.Done)
                }
                if (!media.parseAsync(IMedia.Parse.ParseNetwork, PARSE_TIMEOUT_MS) && cont.isActive) cont.resume(false)
            }
            media.setEventListener(null)
            if (!done) return@withContext emptyList()
            val result = ArrayList<MediaWrapper>()
            val list = media.subItems()
            for (i in 0 until list.count) {
                val sub = list.getMediaAt(i) ?: continue
                try { result.add(MLServiceLocator.getAbstractMediaWrapper(sub)) } catch (_: Exception) { }
                sub.release()
            }
            list.release()
            result
        } catch (e: Exception) {
            emptyList()
        } finally {
            media.release()
        }
    }
}
