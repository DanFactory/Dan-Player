/*****************************************************************************
 * SearchFragment.kt
 *
 * Copyright © 2014-2018 VLC authors, VideoLAN and VideoLabs
 * Author: Geoffrey Métais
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
 */
package org.videolan.television.ui

import android.annotation.TargetApi
import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.leanback.app.SearchSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.util.getFromMl
import org.videolan.tools.Settings
import org.videolan.vlc.R

private const val TAG = "SearchFragment"
private const val REQUEST_SPEECH = 1

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class SearchFragment : SearchSupportFragment(), SearchSupportFragment.SearchResultProvider {

    // Dan (2026-12-12): rezultatele ca LISTA (DanSearchList.kt) - titlu de sectiune + cate un rand pe rezultat
    private val rowsAdapter = ArrayObjectAdapter(androidx.leanback.widget.ClassPresenterSelector().apply {
        addClassPresenter(ListRow::class.java, ListRowPresenter())
        addClassPresenter(DanSearchEntry::class.java, DanSearchEntryPresenter { item -> danOpen(item) })
    })

    /** Dan (2026-12-24): cautare dintr-o lista izolabila - piesa aleasa se intoarce la lista, care o reda in lista. */
    private fun danReturnPick(item: Any?): Boolean {
        val act = requireActivity()
        if (item !is MediaWrapper || !act.intent.getBooleanExtra(DAN_RETURN_PICK, false)) return false
        act.setResult(android.app.Activity.RESULT_OK, android.content.Intent()
                .putExtra(DAN_PICK_ID, item.id).putExtra(DAN_PICK_URI, item.uri?.toString()))
        act.finish()
        return true
    }

    /** Dan (2026-12-25): redare pornita din cautare - vezi DanCenterSearch.resultOpened */
    private fun danMarkOpened(item: Any?) {
        if (item is MediaWrapper && item.type != MediaWrapper.TYPE_DIR) DanCenterSearch.resultOpened(requireActivity(), item.title)
    }

    private fun danOpen(item: MediaLibraryItem) {
        if (danReturnPick(item)) return
        danMarkOpened(item)
        if (item is MediaWrapper) TvUtil.openMedia(requireActivity(), item)
        else TvUtil.openAudioCategory(requireActivity(), item)
        requireActivity().finish()
    }
    private val defaultItemClickedListener: OnItemViewClickedListener
        get() = OnItemViewClickedListener { _, item, _, _ ->
            if (danReturnPick(item)) return@OnItemViewClickedListener
            danMarkOpened(item)
            if (item is MediaWrapper) TvUtil.openMedia(requireActivity(), item)
            else TvUtil.openAudioCategory(requireActivity(), item as MediaLibraryItem)
            requireActivity().finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setSearchResultProvider(this)
        setOnItemViewClickedListener(defaultItemClickedListener)
        val intent = requireActivity().intent
        if (Intent.ACTION_SEARCH == intent.action || "com.google.android.gms.actions.SEARCH_ACTION" == intent.action)
            intent.getStringExtra(SearchManager.QUERY)?.let { onQueryTextSubmit(it) }
    }

    override fun getResultsAdapter() = rowsAdapter

    private fun queryByWords(words: String?) {
        if (words == null || words.isEmpty()) return
        rowsAdapter.clear()
        if (words.isNotEmpty()) loadRows(words)
    }

    override fun onQueryTextChange(newQuery: String) = false

    override fun onQueryTextSubmit(query: String): Boolean {
        queryByWords(query)
        return true
    }

    /** Dan (2026-12-10): cautare DOAR intr-un playlist (lupa din ecranul playlistului); 0 = cautarea generala. */
    private val danPlaylistId: Long by lazy { requireActivity().intent.getLongExtra(DAN_PLAYLIST_ID, 0L) }
    // Dan (2026-12-11): lista care nu e playlist ("media", album) - cautare doar in piesele ei, dupa nume
    @Suppress("DEPRECATION")
    private val danScopeItem: MediaLibraryItem? by lazy { requireActivity().intent.getParcelableExtra<android.os.Parcelable>(DAN_SCOPE_ITEM) as? MediaLibraryItem }

    private fun loadRows(query: String?): kotlinx.coroutines.Job = lifecycleScope.launch {
        if (query == null || query.isEmpty()) return@launch
        val searchAggregate = if (danPlaylistId > 0L || danScopeItem != null) null else context?.getFromMl { search(query, Settings.includeMissing, false) }
        // Dan: cauta si prin piesele din playlisturi. search() nativ filtreaza import_type=Internal,
        // deci rateaza tot ce e doar in playlist (retea inclusiv); playlist.searchTracks() nu are
        // filtrul asta. Rezultatele se unesc + deduplic cu cele din search(). Restul (artisti/
        // albume/genuri) ramane ca acum.
        val scope = danScopeItem
        val playlistTracks = if (scope != null) context?.getFromMl {
            scope.tracks.filter { mw -> (mw.title ?: "").contains(query, true) || (mw.fileName ?: "").contains(query, true) }
        } ?: emptyList() else context?.getFromMl {
            val out = LinkedHashMap<String, MediaWrapper>()
            val lists = if (danPlaylistId > 0L) listOfNotNull(getPlaylist(danPlaylistId, false, false)) else getPlaylists(Playlist.Type.All, false).toList()
            for (pl in lists) {
                val cnt = pl.searchTracksCount(query)
                if (cnt <= 0) continue
                pl.searchTracks(query, Medialibrary.SORT_DEFAULT, false, Settings.includeMissing, false, cnt, 0)
                        ?.forEach { mw ->
                            val k = if (mw.id != 0L) "id:${mw.id}" else "uri:${mw.uri}"
                            if (!out.containsKey(k)) out[k] = mw
                        }
            }
            out.values.toList()
        } ?: emptyList()

        val aggEmpty = searchAggregate == null || searchAggregate.isEmpty
        val empty = aggEmpty && playlistTracks.isEmpty()
        // Dan (2026-12-30): mai multe cuvinte si nimic gasit -> se cauta doar primul cuvant
        if (empty) {
            val words = query.split(Regex("\\s+")).filter { w -> w.any { it.isLetterOrDigit() } }
            if (words.size > 1) {
                loadRows(words[0])
                return@launch
            }
        }
        updateEmtyView(empty)
        if (empty) return@launch

        val cp = CardPresenter(requireActivity())
        val seen = HashSet<String>()
        fun key(mw: MediaWrapper) = if (mw.id != 0L) "id:${mw.id}" else "uri:${mw.uri}"

        val videoAdapter = ArrayObjectAdapter(cp)
        val songsAdapter = ArrayObjectAdapter(cp)
        searchAggregate?.videos?.forEach { if (seen.add(key(it))) videoAdapter.add(it) }
        searchAggregate?.tracks?.forEach { if (seen.add(key(it))) songsAdapter.add(it) }
        playlistTracks.forEach { mw ->
            if (seen.add(key(mw))) {
                if (mw.type == MediaWrapper.TYPE_VIDEO) videoAdapter.add(mw) else songsAdapter.add(mw)
            }
        }

        val artistsAdapter = ArrayObjectAdapter(cp)
        if (!aggEmpty) searchAggregate?.artists?.let { artistsAdapter.addAll(0, listOf(*it)) }
        val albumsAdapter = ArrayObjectAdapter(cp)
        if (!aggEmpty) searchAggregate?.albums?.let { albumsAdapter.addAll(0, listOf(*it)) }
        val genresAdapter = ArrayObjectAdapter(cp)
        if (!aggEmpty) searchAggregate?.genres?.let { genresAdapter.addAll(0, listOf(*it)) }

        // Dan (2026-12-12): LISTA - titlul grupei, apoi cate un rand pe rezultat (titlul intreg)
        // Dan (2026-12-30): fiecare grupa in ordine alfabetica, indiferent de unde vine rezultatul (biblioteca, orice playlist)
        val collator = java.text.Collator.getInstance()
        fun danAddGroup(titleRes: Int, a: ArrayObjectAdapter) {
            if (a.size() == 0) return
            val danTitle = resources.getString(titleRes)
            (0 until a.size()).mapNotNull { a.get(it) as? MediaLibraryItem }
                    .sortedWith { x, y -> collator.compare(x.title ?: "", y.title ?: "") }
                    .forEachIndexed { i, item -> rowsAdapter.add(DanSearchEntry(item, if (i == 0) danTitle else null)) }
        }
        danAddGroup(R.string.videos, videoAdapter)
        danAddGroup(R.string.songs, songsAdapter)
        danAddGroup(R.string.artists, artistsAdapter)
        danAddGroup(R.string.albums, albumsAdapter)
        danAddGroup(R.string.genres, genresAdapter)
    }

    private fun updateEmtyView(empty: Boolean) {
        (activity as? SearchActivity)?.updateEmptyView(empty)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_SPEECH && resultCode == Activity.RESULT_OK) setSearchQuery(data, true)
    }

    companion object {
        /** Dan (2026-12-10): id-ul playlistului in care se cauta (lupa din playlist). */
        const val DAN_PLAYLIST_ID = "dan_playlist_id"
        const val DAN_RETURN_PICK = "dan_return_pick"
        const val DAN_PICK_ID = "dan_pick_id"
        const val DAN_PICK_URI = "dan_pick_uri"
        const val DAN_SCOPE_ITEM = "dan_scope_item"
    }
}
