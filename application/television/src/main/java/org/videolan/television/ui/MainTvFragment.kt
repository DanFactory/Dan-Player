/*
 * *************************************************************************
 *  MainTvFragment.kt
 * **************************************************************************
 *  Copyright © 2018-2019 VLC authors and VideoLAN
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

package org.videolan.television.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.leanback.app.BackgroundManager
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.DummyItem
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.ACTIVITY_RESULT_PREFERENCES
import org.videolan.resources.AndroidDevices
import org.videolan.resources.CATEGORY
import org.videolan.resources.CATEGORY_NOW_PLAYING
import org.videolan.resources.CATEGORY_NOW_PLAYING_PAUSED
import org.videolan.resources.CATEGORY_NOW_PLAYING_PIP
import org.videolan.resources.CATEGORY_NOW_PLAYING_PIP_PAUSED
import org.videolan.resources.HEADER_CATEGORIES
import org.videolan.resources.HEADER_HISTORY
import org.videolan.resources.HEADER_MISC
import org.videolan.resources.HEADER_NETWORK
import org.videolan.resources.HEADER_PERMISSION
import org.videolan.resources.ID_PIN_LOCK
import org.videolan.resources.ID_REFRESH
import org.videolan.resources.ID_REMOTE_ACCESS
import org.videolan.resources.ID_SETTINGS
import org.videolan.television.ui.TvUtil.diffCallback
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.television.ui.browser.VerticalGridActivity
import org.videolan.television.ui.preferences.PreferencesActivity
import org.videolan.television.viewmodel.MainTvModel
import org.videolan.television.viewmodel.MainTvModel.Companion.getMainTvModel
import org.videolan.tools.AppScope
import org.videolan.tools.Settings
import org.videolan.tools.dp
import org.videolan.tools.putSingle
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.RecommendationsService
import org.videolan.vlc.StartActivity
import org.videolan.vlc.gui.helpers.hf.PinCodeDelegate
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.reloadLibrary
import org.videolan.vlc.util.Permissions

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "VLC/MainTvFragment"
private const val ID_INCOGNITO = 100L

class MainTvFragment : BrowseSupportFragment(), OnItemViewSelectedListener, OnItemViewClickedListener,
        View.OnClickListener, PlaybackService.Callback {

    private var backgroundManager: BackgroundManager? = null
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var browserAdapter: ArrayObjectAdapter
    private lateinit var historyAdapter: ArrayObjectAdapter
    private lateinit var browsersRow: ListRow
    private lateinit var historyRow: ListRow
    private var selectedItem: Any? = null
    internal lateinit var model: MainTvModel
    var service: PlaybackService? = null
    
    private var displayHistory = false
    private var updateJob: Job? = null

    private val browserDiffCallback = object : DiffCallback<Any>() {
        override fun areItemsTheSame(oldItem: Any, newItem: Any): Boolean {
            if (oldItem is MediaLibraryItem && newItem is MediaLibraryItem) {
                return oldItem.id == newItem.id && oldItem.itemType == newItem.itemType
            }
            if (oldItem is GenericCardItem && newItem is GenericCardItem) {
                return oldItem.id == newItem.id
            }
            return oldItem == newItem
        }

        @SuppressLint("DiffUtilEquals")
        override fun areContentsTheSame(oldItem: Any, newItem: Any): Boolean {
            if (oldItem is GenericCardItem && newItem is GenericCardItem) {
                return oldItem == newItem
            }
            if (oldItem is MediaLibraryItem && newItem is MediaLibraryItem) {
                return oldItem.title == newItem.title && oldItem.description == newItem.description
            }
            return oldItem == newItem
        }
    }

    private val updateBrowsingRow = {
        updateJob?.cancel()
        updateJob = lifecycleScope.launch {
            delay(300) // 300ms delay to prevent flicker
            val browsers = model.browsers.value
            val favorites = model.favoritesList.value
            
            if (browsers != null || favorites != null) {
                val newItems = ArrayList<Any>()
                favorites?.let { newItems.addAll(it) }
                browsers?.let { newItems.addAll(it) }

                val lockItem = GenericCardItem(ID_PIN_LOCK, getString(R.string.lock_with_pin_short), "", R.drawable.ic_pin_lock_big, R.color.tv_card_content_dark)
                val settingsItem = GenericCardItem(ID_SETTINGS, getString(R.string.preferences), "", R.drawable.ic_settings_big, R.color.tv_card_content_dark)
                val refreshItem = GenericCardItem(ID_REFRESH, getString(R.string.refresh), "", R.drawable.ic_scan_big, R.color.tv_card_content_dark)
                
                val incognitoTint = if (Settings.incognitoMode) R.color.grey600 else R.color.white
                val incognitoItem = GenericCardItem(ID_INCOGNITO, getString(R.string.incognito_mode), "", R.drawable.ic_incognito, R.color.tv_card_content_dark, incognitoTint)
                val remoteAccessCard = GenericCardItem(ID_REMOTE_ACCESS, getString(R.string.remote_access), "", R.drawable.ic_remote_access_big, R.color.tv_card_content_dark)

                if (PinCodeDelegate.pinUnlocked.value == true) newItems.add(lockItem)
                newItems.add(settingsItem)
                if (Settings.remoteAccessEnabled.value == true) newItems.add(remoteAccessCard)
                if (Permissions.canReadStorage(requireActivity())) newItems.add(refreshItem)
                newItems.add(incognitoItem)

                browserAdapter.setItems(newItems, browserDiffCallback)
            }
        }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Set display parameters for the BrowseFragment
        headersState = HEADERS_DISABLED
        // Hide title and icon by setting them to null or empty
        title = ""
        badgeDrawable = null

        //Disable search feature
        setOnSearchClickedListener(null)

        brandColor = ContextCompat.getColor(requireContext(), R.color.orange900)
        backgroundManager = BackgroundManager.getInstance(requireActivity()).apply { attach(requireActivity().window) }
        model = getMainTvModel()
        PlaybackService.serviceFlow.onEach { onServiceChanged(it) }
            .onCompletion {
                service?.removeCallback(this@MainTvFragment)
            }
            .launchIn(AppScope)
    }

    private fun onServiceChanged(service: PlaybackService?) {
        if (service !== null) {
            this.service = service
            service.addCallback(this)
        } else this.service?.let {
            it.removeCallback(this)
            this.service = null
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireActivity()
        
        // Reduced margins (Half of standard)
        val hp = (TvUtil.getOverscanHorizontal(requireContext()) / 2)
        val vp = (TvUtil.getOverscanVertical(requireContext()) / 2)
        
        // Simmetric background padding, shifted left by 1/5 of card width (20dp) + 4 pixels
        view.setPadding(hp - 20.dp - 4, vp, hp, vp)

        rowsAdapter = ArrayObjectAdapter(ListRowPresenter())

        // 1. History section (Top)
        historyAdapter = ArrayObjectAdapter(CardPresenter(ctx, fromHistory = true))
        val historyHeader = HeaderItem(HEADER_HISTORY, getString(R.string.history))
        historyRow = ListRow(historyHeader, historyAdapter)
        // Only added if not empty by resetLines
        
        // 2. Browsing section (Bottom)
        val presenterSelector = ClassPresenterSelector()
        presenterSelector.addClassPresenter(MediaLibraryItem::class.java, CardPresenter(ctx))
        presenterSelector.addClassPresenter(GenericCardItem::class.java, GenericCardPresenter(ctx))
        browserAdapter = ArrayObjectAdapter(presenterSelector)
        
        val browserHeader = HeaderItem(HEADER_NETWORK, getString(R.string.browsing))
        browsersRow = ListRow(browserHeader, browserAdapter)
        rowsAdapter.add(browsersRow)

        model.history.observe(requireActivity()) {
            displayHistory = it.isNotEmpty()
            historyAdapter.setItems(it, diffCallback)
            resetLines()
        }
        model.browsers.observe(requireActivity()) { updateBrowsingRow() }
        model.favoritesList.observe(requireActivity()) { updateBrowsingRow() }
        Settings.remoteAccessEnabled.observe(requireActivity()) { updateBrowsingRow() }
        PinCodeDelegate.pinUnlocked.observe(requireActivity()) { updateBrowsingRow() }

        adapter = rowsAdapter
        onItemViewClickedListener = this
        onItemViewSelectedListener = this
    }

    private fun resetLines() {
        val adapters = ArrayList<ListRow>()
        if (displayHistory) adapters.add(historyRow)
        adapters.add(browsersRow)
        
        rowsAdapter.setItems(adapters, TvUtil.listDiffCallback)
    }

    override fun onResume() {
        super.onResume()
    }

    override fun onStart() {
        super.onStart()
        if (selectedItem is MediaWrapper) lifecycleScope.updateBackground(requireActivity(), backgroundManager, selectedItem)
        model.refresh()
    }

    override fun onStop() {
        super.onStop()
        if (AndroidDevices.isAndroidTv && !AndroidUtil.isOOrLater) requireActivity().startService(Intent(requireActivity(), RecommendationsService::class.java))
    }

    override fun onClick(v: View?) = requireActivity().startActivity(Intent(requireContext(), SearchActivity::class.java))

    fun showDetails(): Boolean {
        val media = selectedItem as? MediaWrapper ?: return false
        if (media.type != MediaWrapper.TYPE_DIR) return false
        val intent = Intent(requireActivity(), DetailsActivity::class.java)
        intent.putExtra(EXTRA_MEDIA, media)
        intent.putExtra(EXTRA_ITEM, MediaItemDetails(media.title, media.artistName, media.albumName, media.location, media.artworkURL))
        startActivity(intent)
        return true
    }

    override fun onItemClicked(itemViewHolder: Presenter.ViewHolder?, item: Any?, rowViewHolder: RowPresenter.ViewHolder?, row: Row?) {
        val activity = requireActivity()
        when (row?.id) {
            HEADER_NETWORK -> {
                if (item is MediaLibraryItem) {
                    model.open(activity, item)
                } else if (item is GenericCardItem) {
                    when (item.id) {
                        ID_SETTINGS -> activity.startActivityForResult(Intent(activity, PreferencesActivity::class.java), ACTIVITY_RESULT_PREFERENCES)
                        ID_REFRESH -> if (!Medialibrary.getInstance().isWorking) requireActivity().reloadLibrary()
                        ID_PIN_LOCK -> PinCodeDelegate.pinUnlocked.postValue(false)
                        ID_REMOTE_ACCESS -> requireActivity().startActivity(Intent(activity, StartActivity::class.java).apply { action = "vlc.remoteaccess.share" })
                    ID_INCOGNITO -> {
                        Settings.incognitoMode = !Settings.incognitoMode
                        Settings.getInstance(activity).putSingle(org.videolan.tools.KEY_INCOGNITO, Settings.incognitoMode)
                        updateBrowsingRow()
                    }
                    }
                }
            }
        }
    }

    override fun onItemSelected(itemViewHolder: Presenter.ViewHolder?, item: Any?, rowViewHolder: RowPresenter.ViewHolder?, row: Row?) {
        selectedItem = item
        lifecycleScope.updateBackground(requireActivity(), backgroundManager, item)
    }

    override fun update() {}

    override fun onMediaEvent(event: IMedia.Event) {}

    override fun onMediaPlayerEvent(event: MediaPlayer.Event) {
        if (event.type != MediaPlayer.Event.Paused) model.updateNowPlaying()
        if (event.type != MediaPlayer.Event.Playing) model.updateNowPlaying()
    }
}
