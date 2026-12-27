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

package org.videolan.television.ui.preferences

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.leanback.preference.LeanbackSettingsFragment
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.RootsEventsCb
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.medialibrary.media.Storage
import org.videolan.television.R
import org.videolan.tools.KEY_INCOGNITO
import org.videolan.tools.KEY_INCOGNITO_DNO
import org.videolan.tools.KEY_INCOGNITO_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE
import org.videolan.tools.KEY_INCOGNITO_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE
import org.videolan.tools.KEY_MEDIALIBRARY_SCAN
import org.videolan.tools.ML_SCAN_ON
import org.videolan.tools.Settings
import org.videolan.tools.containsPath
import org.videolan.tools.putSingle
import org.videolan.tools.removeFileScheme
import org.videolan.tools.sanitizePath
import org.videolan.vlc.gui.helpers.MedialibraryUtils
import org.videolan.vlc.util.Permissions
import org.videolan.vlc.util.isSchemeFile
import org.videolan.vlc.viewmodels.browser.BrowserModel
import org.videolan.vlc.viewmodels.browser.NetworkModel
import org.videolan.vlc.viewmodels.browser.TYPE_STORAGE
import java.io.File

/**
 * Dan (2026-12-23): Setari -> "Directoarele bibliotecii media" pe banda din dreapta (ca meniul HDR), in locul ecranului
 * de telefon (SecondaryActivity / MLStorageBrowserFragment), unde pe TV bifa randului nu primea focus.
 *
 * Prima pagina: bifa Incognito (incognito global, scris ca in PreferencesIncognito), "Adaugare cale personalizata"
 * (randul de scris standard, ca "Network caching"), apoi stocarile locale si partajarile smb din retea (ca pana acum).
 * Fiecare rand: [nume] [bifa in dreapta, bifa standard ca la Incognito]. OK pe nume = intra in folder; OK pe bifa = logica ecranului vechi:
 *  - starea = StorageBrowserAdapter: interzis -> gol; adaugat sau inclus prin parinte -> bifat; subfolder adaugat -> partial;
 *  - bifare (din gol sau partial) = StorageFragmentDelegate.checkBoxAction: addDir + ml_scan; debifare = removeDir;
 *  - singura diferenta (Dan): un subfolder inclus prin parinte se DEBIFEAZA = excluderea de la apasarea lunga din ecranul
 *    vechi (BrowserModel.toggleBanState); bifat din nou = revine.
 * Lista se actualizeaza pe loc (randurile existente raman, ca adapter.update din ecranul vechi) - fara suprapuneri.
 */
class PreferencesMediaDirectories : BasePreferenceFragment(), RootsEventsCb {
    override fun getXml() = if (arguments?.getString(ARG_URL) == null) R.xml.preferences_media_directories else R.xml.preferences_media_directories_folder
    override fun getTitleId() = org.videolan.resources.R.string.medialibrary_directories

    private val scope = MainScope()
    private val vmStore = ViewModelStore()
    private val url: String? get() = arguments?.getString(ARG_URL)

    private var storageModel: BrowserModel? = null
    private var networkModel: NetworkModel? = null
    private var storageObserver: Observer<MutableList<MediaLibraryItem>>? = null
    private var networkObserver: Observer<MutableList<MediaLibraryItem>>? = null

    private var foldersCat: PreferenceCategory? = null
    private var networkCat: PreferenceCategory? = null
    private var incognitoPref: CheckBoxPreference? = null
    private val rows = HashMap<PreferenceCategory, LinkedHashMap<String, DanDirRowPref>>()
    private var defaultButton: android.graphics.drawable.Drawable.ConstantState? = null   // desenul bifei standard (pt. revenire din "partial")

    // starea bibliotecii (citita pe IO): radacinile din biblioteca + folderele interzise
    private var mediaDirs: List<String> = emptyList()
    private var bannedFolders: List<String> = emptyList()
    private var refreshJob: Job? = null
    private var stateLoaded = false   // ca in ecranul vechi (updateJob.join): bifele se pun abia dupa ce starea bibliotecii e citita

    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        super.onCreatePreferences(bundle, s)
        val ctx = preferenceManager.context
        if (url == null) {
            preferenceScreen.title = getString(getTitleId())
            incognitoPref = findPreference<CheckBoxPreference>("dan_dirs_incognito")?.apply {
                isChecked = Settings.getInstance(ctx).getBoolean(KEY_INCOGNITO, false)
                setOnPreferenceChangeListener { _, v -> setIncognito(ctx, v as Boolean); true }
            }
            findPreference<EditTextPreference>("dan_dirs_custom_path")?.setOnPreferenceChangeListener { _, v ->
                addCustomPath(v as? String ?: ""); false   // nu se salveaza - doar se adauga calea
            }
            foldersCat = findPreference("dan_dirs_storages")
            networkCat = findPreference("dan_dirs_network")
        } else {
            preferenceScreen.title = arguments?.getString(ARG_TITLE) ?: getString(getTitleId())
            foldersCat = findPreference("dan_dirs_folders")
        }
        startBrowsing(ctx)
        refreshState()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView?.itemAnimator = null   // randurile apar / se schimba pe loc, fara animatii care le suprapun
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        // aceeasi fereastra de scris ca la "Network caching" (Setari avansate)
        if (buildPreferenceDialogFragment(preference) != null) return
        super.onDisplayPreferenceDialog(preference)
    }

    private fun startBrowsing(ctx: Context) {
        val sm = ViewModelProvider(vmStore, BrowserModel.Factory(ctx, url, TYPE_STORAGE, showDummyCategory = false))[BrowserModel::class.java]
        storageModel = sm
        storageObserver = Observer<MutableList<MediaLibraryItem>> { list -> fillRows(foldersCat, list ?: mutableListOf()) }.also {
            sm.dataset.observeForever(it)
        }
        if (url == null) {
            sm.browseRoot()
            val nm = ViewModelProvider(vmStore, NetworkModel.Factory(ctx, null))[NetworkModel::class.java]
            networkModel = nm
            networkObserver = Observer<MutableList<MediaLibraryItem>> { list ->
                fillRows(networkCat, (list ?: mutableListOf()).filter { it is MediaWrapper && it.uri?.scheme == "smb" })
            }.also { nm.dataset.observeForever(it) }
            nm.browseRoot()
        }
    }

    private fun itemUri(item: MediaLibraryItem): Uri? = (item as? Storage)?.uri ?: (item as? MediaWrapper)?.uri

    /** pe loc: randurile existente raman (doar titlul / ordinea se actualizeaza), se adauga cele noi, se scot cele disparute */
    private fun fillRows(cat: PreferenceCategory?, items: List<MediaLibraryItem>) {
        cat ?: return
        if (!isAdded) return
        val ctx = preferenceManager.context   // contextul cu tema setarilor (leanback)
        val old = rows.getOrPut(cat) { LinkedHashMap() }
        val fresh = LinkedHashMap<String, DanDirRowPref>()
        items.forEachIndexed { i, item ->
            val uri = itemUri(item) ?: return@forEachIndexed
            val mrl = uri.toString()
            if (fresh.containsKey(mrl)) return@forEachIndexed
            val title = item.title?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: mrl
            val p = old.remove(mrl) ?: DanDirRowPref(ctx, mrl).also { it.isVisible = stateLoaded; cat.addPreference(it) }
            p.order = i
            p.rowTitle = title
            p.refresh()
            fresh[mrl] = p
        }
        old.values.forEach { cat.removePreference(it) }
        rows[cat] = fresh
    }

    private fun open(mrl: String, title: String) {
        (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesMediaDirectories().apply {
            arguments = bundleOf(ARG_URL to mrl, ARG_TITLE to title)
        })
    }

    // ---- starea bibliotecii, ca in StorageBrowserAdapter ----

    private fun storagePath(mrl: String): String {
        val uri = Uri.parse(mrl)
        var p = if (uri.scheme.isSchemeFile()) uri.path ?: "" else Uri.decode(mrl)
        if (!p.endsWith("/")) p += "/"
        return p
    }

    private enum class MlState { IN, PARENT, PARTIAL, BANNED, BANNED_PARENT, OUT }

    private fun stateOf(mrl: String): MlState {
        val path = storagePath(mrl)
        val uri = Uri.parse(mrl)
        return when {
            MedialibraryUtils.isBanned(uri, bannedFolders) ->
                if (MedialibraryUtils.isStrictlyBanned(uri, bannedFolders)) MlState.BANNED else MlState.BANNED_PARENT
            mediaDirs.containsPath(path) -> MlState.IN
            mediaDirs.any { d -> val dd = if (d.endsWith("/")) d else "$d/"; path.startsWith(dd) && dd.sanitizePath() != path.sanitizePath() } -> MlState.PARENT
            mediaDirs.any { it.startsWith(path) } -> MlState.PARTIAL
            else -> MlState.OUT
        }
    }

    private fun refreshState() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val (dirs, banned) = withContext(Dispatchers.IO) {
                val ml = Medialibrary.getInstance()
                val f = if (ml.isInitiated) ml.foldersList.map { Uri.decode(it.removeFileScheme()) } else emptyList()
                val b = try { ml.bannedFolders().toList() } catch (e: Exception) { emptyList<String>() }
                f to b
            }
            mediaDirs = dirs
            bannedFolders = banned
            stateLoaded = true
            rows.values.forEach { m -> m.values.forEach { it.busy = false; it.isVisible = true; it.refresh() } }
        }
    }

    // ---- bifa: logica ecranului vechi (StorageFragmentDelegate.checkBoxAction) + debifarea subfolderului = excludere ----

    private fun onCheck(row: DanDirRowPref) {
        val ctx = context ?: return
        val mrl = row.mrl
        when (stateOf(mrl)) {
            MlState.OUT, MlState.PARTIAL -> {
                if (mrl.contains("file://") && !Permissions.canReadStorage(ctx)) return
                MedialibraryUtils.addDir(mrl, ctx.applicationContext)
                val prefs = Settings.getInstance(ctx)
                if (prefs.getInt(KEY_MEDIALIBRARY_SCAN, -1) != ML_SCAN_ON) prefs.putSingle(KEY_MEDIALIBRARY_SCAN, ML_SCAN_ON)
            }
            MlState.IN -> MedialibraryUtils.removeDir(mrl)
            MlState.PARENT, MlState.BANNED -> {
                val path = Uri.parse(mrl).path ?: return
                val model = storageModel ?: return
                scope.launch { model.toggleBanState(path); refreshState() }
            }
            MlState.BANNED_PARENT -> {   // exclus prin parinte - se schimba din parinte
                Toast.makeText(ctx, org.videolan.resources.R.string.banned_parent, Toast.LENGTH_SHORT).show()
                return
            }
        }
        row.busy = true
        row.refresh()
        scope.launch { delay(3000); if (row.busy) refreshState() }   // daca biblioteca nu confirma
    }

    private fun setIncognito(ctx: Context, on: Boolean) {
        // ca in PreferencesIncognito (moduri exclusive: Incognito opreste DNO din confidentialitate); la oprire se sterg
        // vitezele de redare incognito, ca in UiTools.updateIncognitoMode
        val settings = Settings.getInstance(ctx)
        settings.putSingle(KEY_INCOGNITO, on)
        if (on) settings.putSingle(KEY_INCOGNITO_DNO, false)
        else settings.edit().remove(KEY_INCOGNITO_PLAYBACK_SPEED_VIDEO_GLOBAL_VALUE).remove(KEY_INCOGNITO_PLAYBACK_SPEED_AUDIO_GLOBAL_VALUE).apply()
        Settings.incognitoMode = on
    }

    private fun addCustomPath(raw: String) {
        val ctx = context ?: return
        val path = raw.trim { it <= ' ' }
        if (path.isEmpty()) return
        val f = File(path)
        if (!f.exists() || !f.isDirectory) {
            Toast.makeText(ctx, getString(org.videolan.resources.R.string.directorynotfound, path), Toast.LENGTH_LONG).show()
            return
        }
        val model = storageModel ?: return
        scope.launch {
            model.addCustomDirectory(f.canonicalPath).join()
            model.browseRoot()
        }
    }

    override fun onResume() {
        super.onResume()
        // inapoi dintr-un folder: starea bibliotecii recitita (randurile raman pe loc)
        incognitoPref?.isChecked = Settings.getInstance(activity).getBoolean(KEY_INCOGNITO, false)
        refreshState()
    }

    override fun onStart() {
        super.onStart()
        Medialibrary.getInstance().addRootsEventsCb(this)
    }

    override fun onStop() {
        Medialibrary.getInstance().removeRootsEventsCb(this)
        super.onStop()
    }

    override fun onDestroy() {
        storageObserver?.let { storageModel?.dataset?.removeObserver(it) }
        networkObserver?.let { networkModel?.dataset?.removeObserver(it) }
        vmStore.clear()
        scope.cancel()
        super.onDestroy()
    }

    // biblioteca confirma schimbarea -> starea recitita (callback-urile vin pe alt fir)
    override fun onRootBanned(root: String?, success: Boolean) { scope.launch { refreshState() } }
    override fun onRootUnbanned(root: String?, success: Boolean) { scope.launch { refreshState() } }
    override fun onRootAdded(root: String?, success: Boolean) { scope.launch { refreshState() } }
    override fun onRootRemoved(root: String?, success: Boolean) { scope.launch { refreshState() } }
    override fun onDiscoveryStarted() {}
    override fun onDiscoveryProgress(root: String?) {}
    override fun onDiscoveryCompleted() {}
    override fun onDiscoveryFailed(root: String?) {}

    /** [bifa] [nume]: doua zone selectabile, ca randurile din "Dispozitive suportate". */
    private inner class DanDirRowPref(ctx: Context, val mrl: String) : Preference(ctx) {
        var rowTitle: String = ""
        var busy = false   // bifa apasata, biblioteca inca n-a confirmat (bifa nu se mai apasa de doua ori)
        fun refresh() = notifyChanged()

        init {
            layoutResource = R.layout.dan_dir_row
            isPersistent = false
            isSelectable = false   // randul nu ia focus - doar zonele lui
            isIconSpaceReserved = false
        }

        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            holder.itemView.isFocusable = false
            val st = stateOf(mrl)
            // bifa standard a setarilor (ca Incognito); "partial" = acelasi patrat cu liniuta (dan_checkbox_partial)
            val cb = holder.findViewById(R.id.dan_dir_checkbox) as android.widget.CheckBox
            if (defaultButton == null) defaultButton = androidx.core.widget.CompoundButtonCompat.getButtonDrawable(cb)?.constantState
            if (st == MlState.PARTIAL) {
                cb.buttonDrawable = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.dan_checkbox_partial)
            } else {
                defaultButton?.let { cb.buttonDrawable = it.newDrawable(context.resources).mutate() }
                cb.isChecked = st == MlState.IN || st == MlState.PARENT
            }
            cb.jumpDrawablesToCurrentState()   // bifa pusa direct, fara animatia de bifare
            holder.findViewById(R.id.dan_dir_check).setOnClickListener { if (!busy) onCheck(this@DanDirRowPref) }
            (holder.findViewById(R.id.dan_dir_title) as TextView).text = rowTitle
            (holder.findViewById(R.id.dan_dir_summary) as TextView).apply {
                val sum = when (st) {
                    MlState.BANNED -> getString(org.videolan.resources.R.string.banned_tv)
                    MlState.BANNED_PARENT -> getString(org.videolan.resources.R.string.banned_parent)
                    else -> null
                }
                text = sum
                visibility = if (sum == null) View.GONE else View.VISIBLE
            }
            holder.findViewById(R.id.dan_dir_name).setOnClickListener { open(mrl, rowTitle) }
        }
    }

    companion object {
        private const val ARG_URL = "dan_dirs_url"
        private const val ARG_TITLE = "dan_dirs_title"
    }
}
