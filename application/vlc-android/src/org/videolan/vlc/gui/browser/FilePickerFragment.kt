/*
 * *************************************************************************
 *  FilePickerFragment.java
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

package org.videolan.vlc.gui.browser

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.AndroidDevices
import org.videolan.resources.util.parcelable
import org.videolan.tools.removeFileScheme
import org.videolan.vlc.R
import org.videolan.vlc.gui.ContentActivity
import org.videolan.vlc.providers.PickerType
import org.videolan.vlc.repository.DirectoryRepository
import org.videolan.vlc.util.FileUtils
import org.videolan.vlc.viewmodels.browser.BrowserModel
import org.videolan.vlc.viewmodels.browser.TYPE_PICKER

const val EXTRA_MRL = "sub_mrl"
/** Dan (2026-12-18): limita copiei locale a unui fisier ales din retea (ca la pozele mari din retea). */
private const val DAN_PICKER_MAX_BYTES = 64L * 1024 * 1024

class FilePickerFragment : FileBrowserFragment(), BrowserContainer<MediaLibraryItem> {

    override var inCards: Boolean
        get() = false
        set(value) {}

    override fun createFragment(): Fragment {
        return FilePickerFragment()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requireActivity().intent?.parcelable<MediaWrapper>(KEY_MEDIA)?.let { media ->
            if (media.uri == null || media.uri.scheme == "http" || media.uri.scheme == "content" || media.uri.scheme == "fd") {
                activity?.intent = null
            }
        }
        requireActivity().intent?.getIntExtra(KEY_PICKER_TYPE, 0)?.let { pickerIndex ->
            pickerType = PickerType.entries.toTypedArray()[pickerIndex]
        } ?: PickerType.SUBTITLE
        super.onCreate(savedInstanceState)
        adapter = FilePickerAdapter(this)
    }

    override fun setupBrowser() {
        viewModel = ViewModelProvider(this, BrowserModel.Factory(requireContext(), mrl, TYPE_PICKER, false, pickerType = pickerType))[BrowserModel::class.java]
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.emptyLoading.emptyText = getString(R.string.no_subs_found)
    }

    override fun onStart() {
        super.onStart()
        if (activity !is ContentActivity || (activity as ContentActivity).displayTitle) activity?.title = getTitle()
        swipeRefreshLayout.isEnabled = false
    }

    override fun onClick(v: View, position: Int, item: MediaLibraryItem) {
        val media = item as MediaWrapper
        if (media.type == MediaWrapper.TYPE_DIR)
            browse(media, true)
        else
            pickFile(media)
    }

    override fun backTo(tag: String) {
        if (tag == "root") {
            val supportFragmentManager = requireActivity().supportFragmentManager
            for (i in 0 until supportFragmentManager.backStackEntryCount) {
                supportFragmentManager.popBackStack(tag, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            }
            viewModel.setDestination(MLServiceLocator.getAbstractMediaWrapper(tag.toUri()))
            supportFragmentManager.beginTransaction().detach(this).attach(this).commit()
            return
        }
        super.backTo(tag)
    }

    override fun onImageClick(v: View, position: Int, item: MediaLibraryItem) {}

    private fun pickFile(mw: MediaWrapper) {
        val scheme = mw.uri?.scheme
        // Dan (2026-12-18): fisier din retea -> copiat intai local (o singura data, aici), ca wallpaper / setari /
        // egalizator / soundfont sa-l primeasca drept fisier de pe aparat. Subtitrarile raman din retea (VLC le citeste).
        if (pickerType != PickerType.SUBTITLE && scheme != null && scheme != "file" && scheme != "content") {
            val act = requireActivity()
            val app = act.applicationContext
            lifecycleScope.launch {
                val local = withContext(Dispatchers.IO) { danFetchLocal(app, mw) }
                danReturn(act, local ?: mw.location)
            }
            return
        }
        danReturn(requireActivity(), mw.location)
    }

    private fun danReturn(act: Activity, mrl: String) {
        if (act.isFinishing) return
        val i = Intent(Intent.ACTION_PICK)
        i.putExtra(EXTRA_MRL, mrl)
        act.setResult(Activity.RESULT_OK, i)
        act.finish()
    }

    /** Copia locala (cache/dan_picker/<nume>) prin VLC, care stie reteaua; null = nu s-a putut. */
    private fun danFetchLocal(ctx: android.content.Context, mw: MediaWrapper): String? = try {
        val libVlc = org.videolan.resources.VLCInstance.getInstance(ctx) as? org.videolan.libvlc.LibVLC
        val dir = java.io.File(ctx.cacheDir, "dan_picker").apply { deleteRecursively(); mkdirs() }
        val name = (mw.uri?.lastPathSegment ?: "fisier").substringAfterLast('/').ifEmpty { "fisier" }
        val dst = java.io.File(dir, name)
        if (libVlc != null && libVlc.fetchToFile(mw.location, dst.absolutePath, DAN_PICKER_MAX_BYTES) && dst.length() > 0)
            org.videolan.libvlc.util.AndroidUtil.PathToUri(dst.absolutePath).toString() else null
    } catch (e: Exception) { null }

    fun browseUp() {
        when {
            isRootDirectory -> requireActivity().finish()
            // Dan (2026-12-18): BACK din "Retea locala" -> pagina de start; din primul nivel al unui server -> "Retea locala"
            mrl == org.videolan.vlc.providers.DAN_PICKER_NETWORK -> danShowRoot()
            mrl?.let { danIsServerTop(it) } == true -> browse(MLServiceLocator.getAbstractMediaWrapper(org.videolan.vlc.providers.DAN_PICKER_NETWORK.toUri()).apply {
                type = MediaWrapper.TYPE_DIR
                setDisplayTitle(getString(R.string.network_browsing))
            }, false)
            // Dan (2026-12-18): din folderul principal al unei memorii (interna / USB) -> baza (memorii + "Retea locala").
            // Inainte: refresh() pe acelasi folder -> BACK ramanea blocat acolo.
            mrl?.removeFileScheme()?.trimEnd('/')?.let { p -> p == AndroidDevices.EXTERNAL_PUBLIC_DIRECTORY.trimEnd('/') ||
                runBlocking(Dispatchers.IO) { DirectoryRepository.getInstance(requireContext()).getMediaDirectories() }.any { it.trimEnd('/') == p } } == true -> danShowRoot()
            mrl != null -> {
                val mw = MLServiceLocator.getAbstractMediaWrapper(FileUtils.getParent(mrl)?.toUri())
                browse(mw, false)
            }
        }
    }

    /** Adresa de retea fara cale (smb://SERVER) = primul nivel al unui server. */
    private fun danIsServerTop(m: String): Boolean {
        if (m.startsWith("file") || m == org.videolan.vlc.providers.DAN_PICKER_NETWORK) return false
        val u = m.toUri()
        return u.scheme != null && (u.path.isNullOrEmpty() || u.path == "/")
    }

    /** Pagina de start a file manager-ului mic (memorii + "Retea locala"), indiferent de unde s-a pornit. */
    private fun danShowRoot() {
        parentFragmentManager.beginTransaction()
            .replace(R.id.fragment_placeholder, FilePickerFragment().apply { arguments = Bundle() }, "picker")
            .commit()
    }

    override fun defineIsRoot() = mrl?.run {
        if (startsWith("file")) {
            val path = removeFileScheme()
            val rootDirectories = runBlocking(Dispatchers.IO) { DirectoryRepository.getInstance(requireContext()).getMediaDirectories() }
            for (directory in rootDirectories) if (path.startsWith(directory)) return false
            return true
        } else length < 7
    } != false

    override fun containerActivity() = requireActivity()

    private lateinit var pickerType: PickerType
    override val isNetwork = false
    override val isFile = true
}
