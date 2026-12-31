/*
 * *************************************************************************
 *  PreferencesFragment.java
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

package org.videolan.television.ui.preferences

import android.annotation.TargetApi
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.preference.CheckBoxPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragment
import androidx.preference.PreferenceScreen
import androidx.leanback.preference.LeanbackSettingsFragment
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.resources.AndroidDevices
import org.videolan.tools.AUDIO_RESUME_PLAYBACK
import org.videolan.tools.KEY_AUDIO_LAST_PLAYLIST
import org.videolan.tools.KEY_CURRENT_AUDIO
import org.videolan.tools.KEY_CURRENT_AUDIO_RESUME_ARTIST
import org.videolan.tools.KEY_CURRENT_AUDIO_RESUME_THUMB
import org.videolan.tools.KEY_CURRENT_AUDIO_RESUME_TITLE
import org.videolan.tools.KEY_CURRENT_MEDIA
import org.videolan.tools.KEY_CURRENT_MEDIA_RESUME
import org.videolan.tools.KEY_HARDWARE_ACCELERATION
import org.videolan.tools.KEY_MEDIA_LAST_PLAYLIST
import org.videolan.tools.KEY_MEDIA_LAST_PLAYLIST_RESUME
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_VIDEO_APP_SWITCH
import org.videolan.tools.KEY_VIDEO_RANGE_DUMMY
import org.videolan.tools.POPUP_FORCE_LEGACY
import org.videolan.tools.DAN_SURFACE_LAYER
import org.videolan.tools.PLAYBACK_HISTORY
import org.videolan.tools.RESULT_RESTART
import org.videolan.tools.Settings
import org.videolan.resources.VLCInstance
import org.videolan.vlc.gui.helpers.restartMediaPlayer
import kotlinx.coroutines.launch
import org.videolan.tools.Settings.isPinCodeSet
import org.videolan.tools.VIDEO_RESUME_PLAYBACK
import org.videolan.vlc.R
import org.videolan.vlc.gui.EqualizerSettingsActivity
import org.videolan.vlc.gui.PinCodeActivity
import org.videolan.vlc.gui.PinCodeReason
import org.videolan.vlc.gui.SecondaryActivity
import org.videolan.vlc.gui.dialogs.ConfirmPreferenceChangeDialog
import org.videolan.vlc.gui.dialogs.PermissionListDialog

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
class PreferencesFragment : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {

    override fun getXml() = R.xml.preferences

    override fun getTitleId() = org.videolan.resources.R.string.dan_settings_advanced   // Dan (2026-12-13): "Setari avansate"

    /** Dan (2026-11-29): Axioma 15 - numarul versiunii (DanBuild.NUMBER) pe linia titlului "Setari", in dreapta. */
    private fun danShowBuildNumber(view: View) {
        val title = view.findViewById<android.widget.TextView>(androidx.leanback.preference.R.id.decor_title) ?: return
        val container = title.parent as? android.widget.FrameLayout ?: return
        if (container.findViewWithTag<View>("dan_build_nr") != null) return
        val nr = android.widget.TextView(view.context).apply {
            tag = "dan_build_nr"
            text = org.videolan.tools.DanBuild.NUMBER
            setTextColor(title.currentTextColor)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, title.textSize * 0.6f)
        }
        val lp = android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL)
        lp.marginEnd = title.paddingStart.coerceAtLeast((24 * view.resources.displayMetrics.density).toInt())
        container.addView(nr, lp)
        // partea de jos a literelor pe aceeasi linie cu "Setari" (aliniere pe linia de baza, dupa asezare)
        nr.post {
            if (title.height > 0 && nr.height > 0)
                nr.translationY = ((title.top + title.baseline) - (nr.top + nr.baseline)).toFloat()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        danShowBuildNumber(view)
        updateCodecControlState()
        updateVideoAppSwitchOptions()
        (activity as? PreferencesActivity)?.extraEndPoint?.let { key ->
            view.post {
                if (key == "dan_pip_control_menu") {   // Dan (2026-12-31): butonul "PIP extern" -> Control; pagina sta in "Mod fundal/PIP"
                    (activity as? PreferencesActivity)?.extraEndPoint = null
                    (parentFragment as? LeanbackSettingsFragment)?.startPreferenceFragment(PreferencesPipControl())
                    return@post
                }
                findPreference<Preference>(key)?.let { pref ->
                    if (pref.fragment != null && parentFragment is LeanbackSettingsFragment) {
                        (parentFragment as LeanbackSettingsFragment).onPreferenceStartFragment(this, pref)
                    } else if (parentFragment is PreferenceFragment.OnPreferenceDisplayDialogCallback) {
                        (parentFragment as PreferenceFragment.OnPreferenceDisplayDialogCallback).onPreferenceDisplayDialog(this, pref)
                    } else {
                        onPreferenceTreeClick(pref)
                    }
                    (activity as? PreferencesActivity)?.extraEndPoint = null
                }
            }
        }
    }

    private fun updateCodecControlState() {
        val hwAccel = preferenceScreen.sharedPreferences?.getString(KEY_HARDWARE_ACCELERATION, "-1") ?: "-1"
        // Dan (2026-12-07): "Doar software" e acum IN ecranul criteriilor - ecranul ramane mereu accesibil
        findPreference<Preference>("codec_hw_control")?.isEnabled = true
    }

    // PIP/PIP2/Auto ("2"/"4"/"5") raman selectabile fara suport PIP nativ daca motorul propriu
    // (popup_force_legacy) e activ - il inlocuieste complet, independent de AndroidDevices.hasPiP.
    // Doar daca NICIUNUL dintre cele doua nu e disponibil (nici PIP nativ, nici motorul propriu)
    // se filtreaza din lista si se reseteaza automat la Stop ("0").
    private fun updateVideoAppSwitchOptions() {
        val pref = findPreference<ListPreference>(KEY_VIDEO_APP_SWITCH) ?: return
        val forceLegacy = Settings.getInstance(preferenceManager.context).getBoolean(POPUP_FORCE_LEGACY, true)
        if (AndroidDevices.hasPiP || forceLegacy) return
        val pipValues = setOf("2", "4", "5", "6")
        val allowedIndices = pref.entryValues.indices.filter { pref.entryValues[it] !in pipValues }
        pref.entries = allowedIndices.map { pref.entries[it] }.toTypedArray()
        pref.entryValues = allowedIndices.map { pref.entryValues[it] }.toTypedArray()
        if (pref.value in pipValues) pref.value = "0"
    }

    override fun onStart() {
        super.onStart()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
        // Dan (2026-12-12): sub "PIP View" - modul ales (ca la lista de pana acum)
        findPreference<Preference>("dan_pip_view_menu")?.let { p ->
            val ctx = p.context
            val i = ctx.resources.getStringArray(org.videolan.resources.R.array.dan_pip_view_values)
                    .indexOf(org.videolan.vlc.gui.video.PopupManager.pipView(ctx))
            p.summary = ctx.resources.getStringArray(org.videolan.resources.R.array.dan_pip_view_titles).getOrNull(i)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == Activity.RESULT_OK) {
            when (requestCode) {
                0 -> {
                    val preferenceScreen: PreferenceScreen? = findPreference("parental_control") as PreferenceScreen?
                    onPreferenceTreeClick(preferenceScreen!!)
                }
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        val context = activity ?: return false
        return when (preference.key) {
            // Dan (2026-12-06): "Dispozitive suportate" - tabelul box-urilor (nume, PIP View, HDR), doar afisare
            "dan_supported_devices" -> {
                // Dan (2026-12-06): pe banda de setari (ecran propriu), nu fereastra peste setari
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesSupportedDevices())
                true
            }
            // Dan (2026-12-12): meniul "PIP View" - modurile (radio) + comutatorul "Fara tranzitie"
            "dan_pip_view_menu" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesPipView())
                true
            }
            // Dan (2026-12-13): "Mod fundal/PIP" = meniu propriu (mod + fereastra personalizata + PIP View)
            "dan_background_pip_menu" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesBackgroundPip())
                true
            }
            // Dan (2026-12-07): "Despre Dan player" - versiune, origine, licenta
            "dan_about" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesAboutDan())
                true
            }
            // Dan (2026-12-20): "Resetare setari" - confirmarea in banda de setari (fara fereastra), ca la "Refa miniaturile"
            "dan_reset_settings" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesSettingsReset())
                true
            }
            "directories" -> {
                // Dan (2026-12-23): se deschide si in timpul scanarii (inainte: blocat cu "Biblioteca Media scaneaza...")
                // - altfel un folder bifat din greseala (ex. un server intreg) nu se mai putea debifa ca sa opreasca scanarea
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesMediaDirectories())
                activity.setResult(RESULT_RESTART)
                true
            }
            "parental_control" -> {
                if (!activity.isPinCodeSet()) {
                    val intent = PinCodeActivity.getIntent(activity, PinCodeReason.FIRST_CREATION)
                    startActivityForResult(intent, 0)
                    true
                } else super.onPreferenceTreeClick(preference)
            }
            "equalizer" -> {
                startActivity(Intent(context.applicationContext, EqualizerSettingsActivity::class.java))
                true
            }
            "image_category" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesImage())
                true
            }
            "image_category_hw" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesImageHw())
                true
            }
            "ar_alternate_category" -> {
                (parentFragment as LeanbackSettingsFragment).startPreferenceFragment(PreferencesAspectRatioAlternativ())
                true
            }
            AUDIO_RESUME_PLAYBACK -> {

                val audioResumePref = findPreference<CheckBoxPreference>(AUDIO_RESUME_PLAYBACK)
                if (audioResumePref?.isChecked == false) {
                    val dialog = ConfirmPreferenceChangeDialog()
                    dialog.show((activity as FragmentActivity).supportFragmentManager, ConfirmPreferenceChangeDialog::class.simpleName)
                    dialog.setListener {
                        Settings.getInstance(activity).edit()
                                .remove(KEY_AUDIO_LAST_PLAYLIST)
                                .remove(KEY_MEDIA_LAST_PLAYLIST_RESUME)
                                .remove(KEY_CURRENT_AUDIO_RESUME_TITLE)
                                .remove(KEY_CURRENT_AUDIO_RESUME_ARTIST)
                                .remove(KEY_CURRENT_AUDIO_RESUME_THUMB)
                                .remove(KEY_CURRENT_AUDIO)
                                .remove(KEY_CURRENT_MEDIA)
                                .remove(KEY_CURRENT_MEDIA_RESUME)
                                .apply()
                        activity.setResult(RESULT_RESTART)
                        audioResumePref.isChecked = false
                    }

                    audioResumePref.isChecked = true
                }
                return true
            }
            VIDEO_RESUME_PLAYBACK -> {
                Settings.getInstance(activity).edit()
                        .remove(KEY_MEDIA_LAST_PLAYLIST)
                        .remove(KEY_MEDIA_LAST_PLAYLIST_RESUME)
                        .remove(KEY_CURRENT_MEDIA_RESUME)
                        .remove(KEY_CURRENT_MEDIA)
                        .apply()
                val activity = activity
                activity?.setResult(RESULT_RESTART)
                return true
            }
            "permissions" -> {
                PermissionListDialog.newInstance().show((activity as FragmentActivity).supportFragmentManager, "PermissionListDialog")
                return true
            }
            else -> super.onPreferenceTreeClick(preference)
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            PLAYBACK_HISTORY -> {
                if (sharedPreferences!!.getBoolean(key, true)) {
                    findPreference<CheckBoxPreference>(AUDIO_RESUME_PLAYBACK)?.isChecked = true
                    findPreference<CheckBoxPreference>(VIDEO_RESUME_PLAYBACK)?.isChecked = true
                }
            }
            KEY_HARDWARE_ACCELERATION -> {
                updateCodecControlState()
            }
            org.videolan.tools.KEY_DAN_ANNOUNCE_PLAYBACK -> org.videolan.vlc.PlaybackService.instance?.danAnnounceChanged()   // Dan (2026-12-29)
            KEY_VIDEO_RANGE_DUMMY -> {
                // "SDR" -> motorul de conversie HDR->SDR pe calea HW (--dan-tonemap in VLCOptions,
                // optiune de INSTANTA) -> reface instanta LibVLC. Oglinda meniului PLUS -> HDR.
                AppScope.launch { VLCInstance.restart(); restartMediaPlayer() }
            }
        }
    }
}
