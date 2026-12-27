/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

/*
 * Dan (2026-09-26): intrarea "media" din butonul "Liste de redare" - o lista de redare care nu e
 * facuta de utilizator: aduna tot ce e pe MEMORIA INTERNA a aparatului, video si audio, la fel pe
 * TV, pe telefon si pe tableta.
 *
 * De ce o clasa proprie: ecranul de Playlist (MediaListActivity) cere un MediaLibraryItem real,
 * primit ca Parcelable. Pentru listele facute de utilizator exista un obiect Playlist in
 * biblioteca; pentru "media" nu exista si NU trebuie sa existe - ar insemna randuri false scrise
 * in biblioteca, exact genul de intrare sintetica ce a produs regresii in lant in septembrie.
 * MediaLibraryItem e o clasa abstracta publica, cu constructori protejati, deci se poate extinde
 * din afara bibliotecii - acelasi tipar ca DummyItem.
 *
 * Obiectul nu duce lista cu el prin Parcel (ar fi mii de elemente): duce doar titlul, iar lista o
 * ridica din biblioteca DEJA indexata, acolo unde ajunge. Nu porneste nicio scanare noua.
 */
package org.videolan.television.ui

import android.os.Environment
import android.os.Parcel
import android.os.Parcelable
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem

class DanInternalMediaItem : MediaLibraryItem {

    constructor(title: String) : super(ID, title)

    private constructor(parcel: Parcel) : super(parcel)

    /* Ridicata o singura data pe instanta: MediaListActivity cere item.tracks de mai multe ori
     * (continut, durata totala, butonul de redare), iar fiecare apel e un query complet. */
    private var cached: Array<MediaWrapper>? = null

    override fun getTracks(): Array<MediaWrapper> {
        cached?.let { return it }
        // Dan (2026-12-11): aceeasi lista ca in player (DanInternalMedia) - o singura definitie
        val res = org.videolan.vlc.media.DanInternalMedia.tracks()
        if (res.isEmpty() && !Medialibrary.getInstance().isStarted) return res
        cached = res
        return res
    }

    /** Dan (2026-12-13): uita lista tinuta - urmatoarea cerere o reciteste din biblioteca (dupa o scanare noua). */
    fun refresh() { cached = null }

    override fun getTracksCount() = tracks.size

    override fun getItemType() = TYPE_DUMMY

    override fun setFavorite(favorite: Boolean) = false

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        super.writeToParcel(parcel, flags)
    }

    override fun equals(other: Any?) = other is DanInternalMediaItem

    override fun hashCode() = ID.toInt()

    companion object {
        /* Negativ, ca sa nu se ciocneasca niciodata cu un id real din biblioteca. */
        const val ID = -9001L

        /* Lista "media" (memoria interna) e definita in org.videolan.vlc.media.DanInternalMedia. */
        @JvmField
        val CREATOR: Parcelable.Creator<DanInternalMediaItem> = object : Parcelable.Creator<DanInternalMediaItem> {
            override fun createFromParcel(parcel: Parcel) = DanInternalMediaItem(parcel)
            override fun newArray(size: Int) = arrayOfNulls<DanInternalMediaItem>(size)
        }
    }
}
