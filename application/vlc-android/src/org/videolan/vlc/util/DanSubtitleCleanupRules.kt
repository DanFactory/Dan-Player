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

package org.videolan.vlc.util

/** Dan (2026-12-28): regulile curatarii subtitrarilor descarcate - fara Android, ca sa poata fi probate separat. */
object DanSubtitleCleanupRules {

    /** O subtitrare descarcata: calea filmului (fara server), id-ul ei, fisierul ei. */
    data class Sub(val mediaPath: String, val id: String, val file: String)

    /** Media gasita in istoric / playlist / biblioteca. missing = discul sau serverul ei lipseste acum. */
    data class Item(val path: String?, val name: String?, val missing: Boolean)

    /** Media de pe un disc scos nu mai are cale ("missing://"), doar nume. */
    fun matches(mediaPath: String, items: Collection<Item>) = items.any {
        if (it.missing) !it.name.isNullOrEmpty() && it.name == mediaPath.substringAfterLast('/')
        else it.path == mediaPath
    }

    /** Se sterge doar ce a IESIT din istoric / playlist: vazut acolo candva (seen) sau istoricul tocmai sters. */
    fun toDelete(subs: List<Sub>, kept: Set<String>, seen: Set<String>, cleared: Boolean) =
            subs.filter { it.mediaPath !in kept && (cleared || it.mediaPath in seen) }

    /** Fisierul dispare numai daca nu-l mai foloseste nicio alta subtitrare ramasa sau legata de mana de un film. */
    fun fileUnused(file: String, remaining: List<Sub>, linked: Set<String>) = remaining.none { it.file == file } && file !in linked
}
