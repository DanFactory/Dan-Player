/*
 * ************************************************************************
 *  EventTools.java
 * *************************************************************************
 * Copyright © 2023 VLC authors and VideoLAN
 * Author: Nicolas POMEPUY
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
 * **************************************************************************
 *
 *
 */

package org.videolan.medialibrary;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import org.videolan.medialibrary.interfaces.media.MediaWrapper;

public final class EventTools {
    /** Dan (2026-11-27): log TEMPORAR "DIAG_ART" - copertele audio (cereri de poza, rezultate, tip media). */
    public static final boolean DAN_DIAG_ART = false;

    /** Dan (2026-11-27): carduri negre - verificarea pozei facute de biblioteca INAINTE sa fie anuntata.
     *  Intoarce true = nu se anunta inca (programul a cerut alt cadru). */
    public interface DanThumbResultHook { boolean onThumbResult(org.videolan.medialibrary.interfaces.media.MediaWrapper media, boolean success); }
    public static volatile DanThumbResultHook danThumbResultHook;
    private static EventTools sInstance;
    public final LiveData<MediaWrapper> lastThumb = new SingleEvent<>();
    // Dan: lastThumb e un SingleEvent (un singur consumator ii "fura" valoarea - pe TV,
    // TvChannels.updateNextProgramAfterThumbnailGeneration il consuma des). thumbReady e o
    // LiveData normala, cu mai multi observatori posibili (fiecare primeste fiecare valoare),
    // pentru randul de istoric de pe Home sa afle si el cand un thumbnail e gata, fara sa
    // concureze cu niciun consumator existent.
    public final MutableLiveData<MediaWrapper> thumbReady = new MutableLiveData<>();
    // Dan: id-urile pieselor pentru care generarea thumbnail-ului a esuat in sesiunea curenta.
    // Consumat de ThumbnailsProvider.getVideoThumbnail ca sa NU mai ceara la nesfarsit un thumbnail
    // care oricum esueaza ("scaneaza piese la infinit" - ThumbnailerWorker::generateThumbnail
    // nativ nu are nicio garda pe statusul Failure, doar pe Missing -> fara memorie a rezultatelor,
    // fiecare bind reintra pe requestThumbnail). Golit la (re)pornirea medialibrary-ului
    // (MedialibraryImpl.start()), ca un esec cauzat doar de oprirea ML sa nu ramana permanent.
    public final java.util.Set<Long> failedThumbnailMediaIds =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Long>());

    // Dan (2026-11-23): momentul esecului, ca blocajul de mai sus sa EXPIRE dupa 5 minute in loc
    // sa tina pana la repornirea programului (un timp depasit pe SMB lasa altfel cardul pe
    // pictograma generica toata sesiunea).
    private final java.util.concurrent.ConcurrentHashMap<Long, Long> failedThumbnailAt =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long THUMB_FAILURE_EXPIRY_MS = 5 * 60 * 1000L;

    public void markThumbnailFailed(long mediaId) {
        failedThumbnailMediaIds.add(mediaId);
        failedThumbnailAt.put(mediaId, android.os.SystemClock.elapsedRealtime());
    }

    public void clearThumbnailFailed(long mediaId) {
        failedThumbnailMediaIds.remove(mediaId);
        failedThumbnailAt.remove(mediaId);
    }

    public void clearAllThumbnailFailures() {
        failedThumbnailMediaIds.clear();
        failedThumbnailAt.clear();
    }

    /** true = a esuat de curand (sub 5 minute); dupa expirare, piesa are dreptul la o noua incercare. */
    public boolean isThumbnailFailedRecently(long mediaId) {
        if (!failedThumbnailMediaIds.contains(mediaId)) return false;
        final Long at = failedThumbnailAt.get(mediaId);
        if (at == null || android.os.SystemClock.elapsedRealtime() - at > THUMB_FAILURE_EXPIRY_MS) {
            clearThumbnailFailed(mediaId);
            return false;
        }
        return true;
    }


    /* Dan (2026-11-23): anunt DIRECT (pe firul bibliotecii, fara comasare) ca poza unui element
     * tocmai a fost refacuta - ThumbnailsProvider scoate din memorie varianta veche, ca sa nu se
     * mai arate poza mica dupa ce s-a refacut peste ea (acelasi fisier, alt continut). */
    public interface ThumbnailRefreshedListener { void onThumbnailRefreshed(MediaWrapper media); }
    public volatile ThumbnailRefreshedListener thumbnailRefreshedListener;

    public static EventTools getInstance() {
        if (sInstance == null) {
            sInstance = new EventTools();
        }
        return sInstance;
    }

}