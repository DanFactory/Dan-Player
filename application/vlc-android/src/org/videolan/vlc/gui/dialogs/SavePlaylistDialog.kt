/*
 * *************************************************************************
 *  SavePlaylist.java
 * **************************************************************************
 *  Copyright © 2015 VLC authors and VideoLAN
 *  Author: Geoffrey Métais
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, write to the Free Software
 *  Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *  ***************************************************************************
 */

package org.videolan.vlc.gui.dialogs

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.Extensions
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.VLCInstance
import org.videolan.resources.util.parcelableArray
import org.videolan.tools.AppScope
import org.videolan.tools.CoroutineContextProvider
import org.videolan.tools.DependencyProvider
import org.videolan.tools.KEY_PLAYLIST_DURATION_MODE
import org.videolan.tools.PLAYLIST_REPLACE
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.tools.setGone
import org.videolan.tools.setVisible
import org.videolan.vlc.R
import org.videolan.vlc.databinding.DialogPlaylistBinding
import org.videolan.vlc.gui.SimpleAdapter
import org.videolan.vlc.gui.dialogs.DuplicationWarningDialog.Companion.ADD_ALL
import org.videolan.vlc.gui.dialogs.DuplicationWarningDialog.Companion.ADD_NEW
import org.videolan.vlc.gui.dialogs.DuplicationWarningDialog.Companion.CANCEL
import org.videolan.vlc.gui.dialogs.DuplicationWarningDialog.Companion.NO_OPTION
import org.videolan.vlc.gui.dialogs.DuplicationWarningDialog.Companion.OPTION_KEY
import org.videolan.vlc.gui.dialogs.DuplicationWarningDialog.Companion.REQUEST_KEY
import org.videolan.vlc.gui.helpers.UiTools
import org.videolan.vlc.gui.helpers.UiTools.showPinIfNeeded
import org.videolan.vlc.providers.FileBrowserProvider
import org.videolan.vlc.util.isSchemeNetwork
import org.videolan.vlc.util.isSchemeStreaming
import org.videolan.vlc.util.onAnyChange
import org.videolan.vlc.viewmodels.browser.TYPE_FILE
import org.videolan.vlc.viewmodels.browser.getBrowserModel
import java.util.LinkedList
import java.util.concurrent.atomic.AtomicBoolean

class SavePlaylistDialog : VLCBottomSheetDialogFragment(), View.OnClickListener,
        TextView.OnEditorActionListener, SimpleAdapter.ClickHandler {
    override fun getDefaultState(): Int = STATE_EXPANDED

    override fun needToManageOrientation(): Boolean = false

    var selectedPlaylist: ArrayList<Playlist>? = null
    var nonDuplicateTracks: Array<MediaWrapper>? = null
    private lateinit var currentPlaylist: Playlist
    private lateinit var currentTracks: Array<MediaWrapper>
    private var lastAddedPlaylist: MediaLibraryItem? = null
    private var oldSelection: List<MediaLibraryItem>? = null

    private var isLoading: Boolean = false
        set(value) {
            field = value
            if (::binding.isInitialized) binding.isLoading = value
        }
    // Dan: separata de isLoading (aia e strict pentru scanarea unui folder, KEY_FOLDER mai jos) -
    // asta e pentru butoanele finale (Adauga/Salvare, Confirma inlocuirea), in savePlaylist().
    private var isSaving: Boolean = false
        set(value) {
            field = value
            if (::binding.isInitialized) binding.isSaving = value
        }
    private var filesText: String = ""
        set(value) {
            field = value
            if (::binding.isInitialized) binding.filesText = value
        }
    private lateinit var binding: DialogPlaylistBinding
    private lateinit var adapter: SimpleAdapter
    private lateinit var newTracks: Array<MediaWrapper>
    private lateinit var medialibrary: Medialibrary

    private var playlistIterator: Iterator<MediaLibraryItem>? = null
    private var currentItem: MediaLibraryItem? = null

    private val coroutineContextProvider: CoroutineContextProvider
    private val alreadyAdding = AtomicBoolean(false)
    private lateinit var dataObserver: RecyclerView.AdapterDataObserver

    override fun initialFocusedView(): View = binding.dialogPlaylistName.editText ?: binding.dialogPlaylistName

    init {
        registerCreator { CoroutineContextProvider() }
        coroutineContextProvider = get(0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch { if (requireActivity().showPinIfNeeded()) dismiss() }
        medialibrary = Medialibrary.getInstance()
        adapter = SimpleAdapter(this).apply { danRoundCheck = true }   // Dan (2026-12-13)
        dataObserver = adapter.onAnyChange {
            updateEmptyView()
            if (lastAddedPlaylist != null) {
                val newSelection = ArrayList(oldSelection ?: listOf()).apply {
                    add(lastAddedPlaylist)
                }
                lastAddedPlaylist = null
                adapter.multiSelectHelper.replaceSelection(newSelection.map { adapter.currentList.indexOf(it) })
                danShowSelection(adapter.multiSelectHelper.getSelection().size)   // Dan (2026-12-13): lista creata apare in "N liste selectate"
            }
        }
        adapter.defaultCover = UiTools.getDefaultPlaylistDrawable(requireActivity())
        newTracks = try {
            val tracks = requireArguments().parcelableArray<MediaWrapper>(KEY_NEW_TRACKS) as Array<MediaWrapper>
            filesText = resources.getQuantityString(R.plurals.media_quantity, tracks.size, tracks.size)
            tracks
        } catch (e: Exception) {
            try {
                requireArguments().getString(KEY_FOLDER)?.let { folder ->

                    isLoading = true
                    val viewModel = getBrowserModel(category = TYPE_FILE, url = folder)
                    if (requireArguments().getBoolean(KEY_SUB_FOLDERS, false)) {
                        // Dan (2026-12-13): listarea pornita O SINGURA DATA (inainte: repeatOnLifecycle(STARTED) o repornea de la
                        // zero la iesirea din protectia de ecran, iar cea veche continua in fundal -> contor resetat, server
                        // parcurs de doua ori). Se reporneste doar la schimbarea "Adancime cautare".
                        danFolder = folder
                        danProvider = viewModel.provider as FileBrowserProvider
                        danStartScan()
                    } else {
                        viewModel.dataset.observe(this) { mediaLibraryItems ->
                            newTracks = mediaLibraryItems.asSequence().map { it as MediaWrapper }.filter { it.isPlayableMedia() }.toList().toTypedArray()
                            isLoading = false
                            filesText = resources.getQuantityString(R.plurals.media_quantity, newTracks.size, newTracks.size)
                        }
                    }
                }
                emptyArray()
            } catch (e: Exception) {
                emptyArray()
            }
        }
        selectedPlaylist = savedInstanceState?.getSerializable(SELECTED_PLAYLIST) as ArrayList<Playlist>?
    }

    /**
     * A folder scan can misclassify a non-media file as audio/video (e.g. libVLC's demuxer
     * probing giving a false positive on a .db/thumbnail-cache file). Require the real file
     * extension to also be a known media extension, not just the parsed type.
     */
    /* Dan (2026-12-13): playlist din folder cu subfoldere - o singura listare (fara repornire la protectia de ecran),
     * adancimea aleasa (1 / infinit, tinuta minte), contorul "N subdosare · M fisiere media" langa cercul care se
     * invarte (de cel mult 2 ori pe secunda). */
    private var danFolder: String? = null
    private var danProvider: FileBrowserProvider? = null
    private var danScanJob: kotlinx.coroutines.Job? = null

    private fun danDepth(): Int = Settings.getInstance(requireContext()).getInt(KEY_DAN_PLAYLIST_DEPTH, Int.MAX_VALUE)

    private fun danStartScan() {
        val provider = danProvider ?: return
        val folder = danFolder ?: return
        danScanJob?.let { provider.danScanCancel = true; it.cancel() }   // listarea veche: se opreste dupa folderul curent
        isLoading = true
        provider.danMaxDepth = danDepth()
        var lastShown = 0L
        provider.danScanProgress = { folders, media ->
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastShown >= 500L) {
                lastShown = now
                lifecycleScope.launch(Dispatchers.Main) {
                    if (::binding.isInitialized && isLoading) {
                        binding.medias.visibility = View.VISIBLE
                        binding.medias.text = resources.getQuantityString(R.plurals.subfolders_quantity, folders, folders) +
                                " · " + resources.getQuantityString(R.plurals.media_quantity, media, media)
                    }
                }
            }
        }
        danScanJob = lifecycleScope.launch(Dispatchers.IO) {
            val tracks = provider.browseByUrl(folder).filter { it.isPlayableMedia() }.toTypedArray()
            withContext(Dispatchers.Main) {
                newTracks = tracks
                isLoading = false
                filesText = resources.getQuantityString(R.plurals.media_quantity, newTracks.size, newTracks.size)
            }
        }
    }

    private fun MediaWrapper.isPlayableMedia(): Boolean {
        if (type != MediaWrapper.TYPE_AUDIO && type != MediaWrapper.TYPE_VIDEO) return false
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() }?.let { ".${it.lowercase()}" }
                ?: return false
        return Extensions.VIDEO.contains(ext) || Extensions.AUDIO.contains(ext)
    }

    override fun onDestroy() {
        danProvider?.let { it.danScanCancel = true; it.danScanProgress = null }   // Dan (2026-12-13): fereastra inchisa -> listarea se opreste
        super.onDestroy()
        if (::dataObserver.isInitialized) adapter.unregisterAdapterDataObserver(dataObserver)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        binding = DialogPlaylistBinding.inflate(layoutInflater, container, false)
        binding.isLoading = isLoading
        binding.isSaving = isSaving
        binding.filesText = filesText
        binding.dialogPlaylistName.editText?.setText(requireArguments().getString(KEY_DEFAULT_TITLE) ?: "")
        // Dan (2026-12-13): playlist din folder - nota sub titlu + "Adancime cautare" 1 / 2 / infinit.
        if (danProvider != null) {
            binding.danDepthNote.visibility = View.VISIBLE
            binding.danDepthBox.visibility = View.VISIBLE
            binding.danDepthGroup.check(when (danDepth()) { 1 -> R.id.dan_depth_one; 2 -> R.id.dan_depth_two; else -> R.id.dan_depth_all })
            binding.danDepthGroup.setOnCheckedChangeListener { _, id ->
                val depth = when (id) { R.id.dan_depth_one -> 1; R.id.dan_depth_two -> 2; else -> Int.MAX_VALUE }
                if (depth == danDepth()) return@setOnCheckedChangeListener
                Settings.getInstance(requireContext()).edit().putInt(KEY_DAN_PLAYLIST_DEPTH, depth).apply()
                danStartScan()   // listarea veche se opreste, porneste una noua cu adancimea aleasa
            }
        }
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.dialogPlaylistSave.setOnClickListener(this)
        binding.dialogPlaylistCreate.setOnClickListener(this)
        binding.replacePlaylistConfirm.setOnClickListener(this)
        binding.replacePlaylistCancel.setOnClickListener(this)

        binding.dialogPlaylistName.editText!!.setOnEditorActionListener(this)
        // Dan (2026-12-13): UN SINGUR ascultator pe campul de nume (al doilea il inlocuia pe primul). OK = ca inainte.
        // Intr-un camp pe un rand, sus / jos muta CURSORUL, nu focusul -> parea stanga / dreapta. Acum:
        // jos = "Creeaza" (blocat cat se scaneaza -> primul playlist din lista); sus = cercul bifat de la "Adancime cautare".
        binding.dialogPlaylistName.editText!!.setOnKeyListener { _, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_ENTER -> {
                    addNewPlaylist()
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN && !binding.dialogPlaylistCreate.requestFocus())
                        binding.list.getChildAt(0)?.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (binding.danDepthBox.visibility != View.VISIBLE) false
                    else {
                        if (event.action == KeyEvent.ACTION_DOWN)
                            binding.danDepthGroup.findViewById<View>(binding.danDepthGroup.checkedRadioButtonId)?.requestFocus()
                        true
                    }
                }
                else -> false
            }
        }
        binding.list.layoutManager = LinearLayoutManager(view.context)
        binding.list.adapter = adapter
        adapter.submitList(listOf<MediaLibraryItem>(*medialibrary.getPlaylists(Playlist.Type.All, false).apply { forEach { it.description = resources.getQuantityString(R.plurals.media_quantity, it.tracksCount, it.tracksCount) } }))
        if (!Tools.isArrayEmpty(newTracks)) binding.dialogPlaylistSave.setText(R.string.save)
        updateEmptyView()
        parentFragmentManager.setFragmentResultListener(
                REQUEST_KEY,
                viewLifecycleOwner) { _: String, bundle: Bundle ->
            when (bundle.getInt(OPTION_KEY)) {
                ADD_ALL -> {
                    processNextItem(newTracks)
                }
                ADD_NEW -> {
                    processNextItem(nonDuplicateTracks!!)
                }
                CANCEL, NO_OPTION -> {
                    // do nothing, but let a fresh Save be started again
                    alreadyAdding.set(false)
                }
            }
        }
        // Dan (2026-12-13): "Inlocuieste lista de redare" scoasa - mereu nebifata (adaugarea intr-un playlist existent adauga la
        // final, nu sterge nimic), indiferent de alegerea veche salvata (PLAYLIST_REPLACE).
        binding.replaceSwitch.isChecked = false
        selectedPlaylist?.let {
            it.forEachIndexed { index, playlist ->
                adapter.multiSelectHelper.toggleSelection(index)
            }
            if (it.size > 0){
                danShowSelection(it.size)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedPlaylist = adapter.multiSelectHelper.getSelection() as ArrayList<Playlist>
        outState.putSerializable(SELECTED_PLAYLIST, selectedPlaylist)
    }

    private fun updateEmptyView() {
        binding.empty.visibility = if (adapter.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onClick(v: View) {
        when (v.id) {
            R.id.dialog_playlist_save -> {
                if (adapter.multiSelectHelper.getSelection().isNotEmpty() && !alreadyAdding.getAndSet(true)) {
                    val selectedItems = adapter.multiSelectHelper.getSelection()
                    playlistIterator = selectedItems.iterator()
                    saveToExistingPlaylists(selectedItems)
                }
            }

            R.id.dialog_playlist_create -> addNewPlaylist()
            R.id.replace_playlist_cancel -> {
                alreadyAdding.set(false)
                binding.dialogPlaylistSave.setVisible()
                binding.playlistReplaceContainer.setGone()
                binding.dialogListContainer.setVisible()
                // Dan (2026-11-17): inapoi pe butonul de unde s-a pornit (Adauga).
                binding.dialogPlaylistSave.requestFocus()
            }
            R.id.replace_playlist_confirm -> savePlaylist(currentPlaylist, currentTracks, true)

        }
    }

    private fun processNextItem(tracks: Array<MediaWrapper>) {
        if (playlistIterator != null && playlistIterator!!.hasNext()) {
            val item = playlistIterator!!.next()
            currentItem = item
            savePlaylist(item as Playlist, tracks)
        } else {
            playlistIterator = null
            currentItem = null
            alreadyAdding.set(false)
            dismiss()
        }
    }

    override fun onEditorAction(v: TextView, actionId: Int, event: KeyEvent?): Boolean {
        if (actionId == EditorInfo.IME_ACTION_SEND) addNewPlaylist()
        return false
    }

    private fun addNewPlaylist() {
        if (alreadyAdding.getAndSet(true)) return
        val name = binding.dialogPlaylistName.editText?.text?.toString()?.trim { it <= ' ' }
                ?: return
        UiTools.setKeyboardVisibility(binding.dialogPlaylistName, false)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { medialibrary.getPlaylistByName(name) }?.let {
                binding.dialogPlaylistName.error = getString(R.string.playlist_existing, it.title)
                alreadyAdding.set(false)
                return@launch
            }
            val playlist = medialibrary.createPlaylist(name, Settings.includeMissing, false)
            binding.dialogPlaylistName.editText?.text?.clear()
            oldSelection = adapter.multiSelectHelper.getSelection()
            val newList = listOf<MediaLibraryItem>(
                *medialibrary.getPlaylists(Playlist.Type.All, false).apply { forEach { it.description = resources.getQuantityString(R.plurals.media_quantity, it.tracksCount, it.tracksCount) } })
            adapter.submitList(newList)
            lastAddedPlaylist = playlist
            alreadyAdding.set(false)
            binding.dialogPlaylistName.error = null

        }
    }

    /**
     * Parses a media's real metadata (without playback) to determine its duration.
     * Mirrors the pattern already used for network parsing without playback in
     * [org.videolan.vlc.util.directopen.CandidateMatcher.existsOnServer] - a [Media] is parsed
     * with [IMedia.Parse.ParseNetwork]/[IMedia.Parse.ParseLocal] (never [IMedia.Parse.DoInteract],
     * so no authentication prompt is ever triggered), and released once the [IMedia.Event.ParsedChanged]
     * event fires or the native parse timeout elapses.
     *
     * @return the real duration in milliseconds, or null if parsing didn't complete successfully
     * (failed/timed out/skipped, or couldn't be started) - callers must keep their existing -1L fallback.
     *
     * [context] must be an application context captured before entering the [AppScope] coroutine
     * (which outlives this fragment) - never [requireContext]/[getContext] here, since this suspends
     * across a native parse timeout and the fragment may be detached by the time it resumes.
     */
    private suspend fun parseDurationWithoutPlayback(context: android.content.Context, uri: android.net.Uri, network: Boolean): Long? = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val media = Media(VLCInstance.getInstance(context), uri)
            var finished = false
            fun finish(duration: Long?) {
                if (finished) return
                finished = true
                media.setEventListener(null)
                media.release()
                if (cont.isActive) cont.resume(duration) { }
            }
            media.setEventListener { event ->
                if (event.type == IMedia.Event.ParsedChanged) {
                    val done = event.parsedStatus == IMedia.ParsedStatus.Done
                    finish(if (done && media.duration > 0) media.duration else null)
                }
            }
            val flags = if (network) IMedia.Parse.ParseNetwork else (IMedia.Parse.ParseLocal or IMedia.Parse.FetchLocal)
            val started = media.parseAsync(flags, 3000)
            if (!started) finish(null)
            cont.invokeOnCancellation {
                if (!finished) {
                    finished = true
                    media.setEventListener(null)
                    media.release()
                }
            }
        }
    }

    private fun savePlaylist(playlist: Playlist, tracks: Array<MediaWrapper>, confirmed:Boolean = false) {
        // Captured here, while the fragment is guaranteed attached (this runs synchronously as a
        // reaction to the user's click) - never call requireContext()/context inside the AppScope
        // coroutine below, which outlives this fragment and may run after it's detached.
        val appContext = requireContext().applicationContext
        // Dan: rotitele de la butoanele finale (Adauga/Salvare, Confirma inlocuirea - copii ale
        // celei de sus in dialog_playlist.xml) - pornite aici, la inceputul muncii reale (poate
        // dura la multe piese, vezi parseDurationWithoutPlayback per piesa mai jos).
        isSaving = true
        AppScope.launch(coroutineContextProvider.IO) {
            if (tracks.isEmpty()) {
                withContext(coroutineContextProvider.Main) { isSaving = false }
                return@launch
            }
            // Settings -> Interfață -> Modul calcul timp Playlist. "b" (implicit, comportament
            // neschimbat față de dinainte de această setare) = parseDurationWithoutPlayback()
            // rulează ca azi, per piesă. "a" = sărit - durata rămâne necunoscută (afișată cu "+"
            // în agregatul din Medialibrary) până se redă piesa o dată, exact ca la
            // PlaylistManager.kt (mw.length = player.getLength(); medialibrary.setDuration(...)).
            val durationModeB = Settings.getInstance(appContext).getString(KEY_PLAYLIST_DURATION_MODE, "b") == "b"
            val ids = LinkedList<Long>()
            for (mw in tracks) {
                val id = mw.id
                if (id == 0L) {
                    var media = medialibrary.getMedia(mw.uri)
                    if (media != null) {
                        ids.add(media.id)
                        media.title = mw.title
                        if (media.length <= 0 && durationModeB) {
                            parseDurationWithoutPlayback(appContext, mw.uri, mw.uri.scheme.isSchemeNetwork())?.let {
                                medialibrary.setDuration(media.id, it)
                            }
                        }
                    } else {
                        media = if (isSchemeStreaming(mw.location))
                            medialibrary.addStream(mw.location, mw.title)
                        else {
                            val duration = if (durationModeB) parseDurationWithoutPlayback(appContext, mw.uri, mw.uri.scheme.isSchemeNetwork()) else null
                            medialibrary.addMedia(mw.location, duration ?: -1L)
                        }
                        if (media != null) ids.add(media.id)
                    }
                } else
                    ids.add(id)
            }
            var resume = true
            if (binding.replaceSwitch.isChecked) {
                if (confirmed) {
                    val name = playlist.title
                    playlist.delete()
                    org.videolan.vlc.media.MediaUtils.danPlaylistDeleted(playlist.id)
                    val newPlaylist = medialibrary.createPlaylist(name, Settings.includeMissing, false)
                    newPlaylist.append(ids)
                } else {
                    resume = false
                    withContext(coroutineContextProvider.Main) {
                        isSaving = false
                        binding.playlistReplaceContainer.setVisible()
                        binding.dialogPlaylistSave.setGone()
                        binding.replacePlaylistText.text = getString(R.string.confirm_replace_playlist, playlist.title)
                        binding.dialogListContainer.setGone()
                        binding.replaceSwitch.setGone()
                        currentPlaylist = playlist
                        currentTracks = tracks
                        // Dan (2026-11-17): butonul cu focus (Adauga) tocmai s-a ascuns - focusul
                        // merge pe Renuntare, nu sus pe "Creaza". Pe touch nu are efect.
                        binding.replacePlaylistCancel.requestFocus()
                    }
                }
            } else playlist.append(ids)
            if (resume) withContext(coroutineContextProvider.Main) {
                if (playlistIterator == null) {
                    isSaving = false
                    dismiss()
                } else processNextItem(tracks)
            }
        }
    }

    private fun saveToExistingPlaylists(items: List<MediaLibraryItem>) {
        val highlightedItemsCounts = newTracks.size
        var shouldShowThreeOptions = false
        val titles : ArrayList<String> = ArrayList()
        val duplicationMessages = items.filter { playlist ->
            nonDuplicateTracks = getNonDuplicateTracks(playlist.tracks, newTracks)
            val duplicateItemsCount = newTracks.size - nonDuplicateTracks!!.size
            duplicateItemsCount != 0
        }.mapIndexed { index, playlist ->
            nonDuplicateTracks = getNonDuplicateTracks(playlist.tracks, newTracks)
            val duplicateItemsCount = newTracks.size - nonDuplicateTracks!!.size
            val pluralSecondary: Int
            val secondaryMessage: String
            titles.add(playlist.title)
            if(duplicateItemsCount < highlightedItemsCounts){
                shouldShowThreeOptions = true
                pluralSecondary = R.plurals.duplicate_three_options_secondary
                secondaryMessage = if (duplicateItemsCount == 1)
                    resources.getQuantityString(pluralSecondary, duplicateItemsCount,playlist.title)
                else
                    resources.getQuantityString(pluralSecondary, duplicateItemsCount, duplicateItemsCount, playlist.title)
                secondaryMessage
            }else{
                pluralSecondary = R.plurals.duplicate_two_options_secondary
                secondaryMessage = resources.getQuantityString(pluralSecondary, duplicateItemsCount, playlist.title)
                secondaryMessage
            }
        }

        if (duplicationMessages.isEmpty() || binding.replaceSwitch.isChecked) {
            processNextItem(newTracks)
        } else {
            val warningDialog = DuplicationWarningDialog.newInstance(shouldShowThreeOptions,titles, ArrayList(duplicationMessages))
            warningDialog.show(requireActivity().supportFragmentManager, "duplicationWarningDialog")
        }
    }

    override fun onClick(position: Int) {
        adapter.multiSelectHelper.toggleSelection(position)
        danShowSelection(adapter.multiSelectHelper.getSelection().size)
    }

    /** Dan (2026-12-13): "N liste selectate" cu portocaliu, doar cand e ceva selectat (altfel ascuns). */
    private fun danShowSelection(count: Int) {
        if (!::binding.isInitialized) return
        binding.selectedPlaylistCount.text = resources.getQuantityString(R.plurals.dan_playlists_selected, count, count)
        binding.selectedPlaylistCount.visibility = if (count > 0) View.VISIBLE else View.GONE
    }

    private fun getNonDuplicateTracks(currentTracks: Array<MediaWrapper>, newTracks: Array<MediaWrapper>): Array<MediaWrapper> {
        return newTracks.filter { newItem ->
            currentTracks.all { currentItem ->
                !currentItem.equals(newItem)
            }
        }.toTypedArray()
    }

    companion object : DependencyProvider<Any>() {

        const val TAG = "VLC/SavePlaylistDialog"

        const val KEY_NEW_TRACKS = "PLAYLIST_NEW_TRACKS"
        const val KEY_FOLDER = "PLAYLIST_FROM_FOLDER"
        const val KEY_SUB_FOLDERS = "PLAYLIST_FOLDER_ADD_SUBFOLDERS"
        /* Dan (2026-12-13): "Adancime cautare" la playlist din folder: 1 = folderul + subfolderele directe; 2 = inca un nivel; MAX = infinit */
        const val KEY_DAN_PLAYLIST_DEPTH = "dan_playlist_folder_depth"
        const val KEY_DEFAULT_TITLE = "DEFAULT_TITLE"

        const val SELECTED_PLAYLIST = "SELECTED_PLAYLIST"
    }
}

fun Medialibrary.getPlaylistByName(name: String) = getPlaylists(Playlist.Type.All, false).firstOrNull { it.title == name }
