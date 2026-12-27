/*
 * *************************************************************************
 *  BasePreferenceFragment.java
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

import android.content.Intent
import android.os.Bundle
import androidx.leanback.preference.LeanbackPreferenceFragment
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceDialogFragment
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import org.videolan.television.ui.dialogs.ConfirmationTvActivity
import org.videolan.tools.Settings
import org.videolan.vlc.gui.preferences.PreferenceVisibilityManager

const val RESTART_CODE = 10001
abstract class BasePreferenceFragment : LeanbackPreferenceFragment() {

    protected abstract fun getXml(): Int
    protected abstract fun getTitleId(): Int

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings.getInstance(activity)
        PreferenceVisibilityManager.manageVisibility(settings, preferenceScreen, true)
    }
    override fun onCreatePreferences(bundle: Bundle?, s: String?) {
        addPreferencesFromResource(getXml())
    }

    /**
     * Dan - pe TV, pe o preferinta DEZACTIVATA (gri, prin android:dependency cu master-ul
     * oprit) focusul D-pad ateriza dar NU se vedea: [Preference.onBindViewHolder] apeleaza
     * setEnabledStateOnViews(itemView, false) -> fundalul randului nu mai randeaza
     * state_focused -> navigare "oarba" pe randurile gri.
     *
     * Vrem: sa se poata naviga cu D-pad si pe randurile gri, cu focus VIZIBIL + sunet, dar
     * sa ramana NE-setabile. Fix: readucem itemView-ul la enabled=true (focus vizibil pe
     * fundal); copiii (titlu/summary) raman gri de la super. Focalizabilitatea o pastreaza
     * super ([Preference] o leaga de isSelectable, nu de isEnabled). Click pe un rand
     * dezactivat = no-op ([Preference.performClick] verifica isEnabled). Global, toate
     * ecranele de setari TV.
     */
    override fun onCreateAdapter(preferenceScreen: PreferenceScreen): RecyclerView.Adapter<*> {
        return object : PreferenceGroupAdapter(preferenceScreen) {
            override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                val pref = getItem(position) ?: return
                if (pref.isSelectable && !pref.isEnabled) holder.itemView.isEnabled = true
            }
        }
    }

    /** Dan (2026-12-27): nota de sub titlu spune limita de acum: 1080p, sau rezolutia glisorului cu bifa "Activeaza pana la 4K" (SW / HW) pornita. */
    protected fun danForce4kNote(key: String, noteId: Int, hw: Boolean) {
        val pref = preferenceScreen.sharedPreferences ?: return
        val note = getString(noteId)
        val p = org.videolan.tools.danMaxRes(pref, hw)
        findPreference<Preference>(key)?.parent?.summary = note.replace("1080p", if (p >= 2160) "4K" else "${p}p")
        // glisorul de sub bifa: treapta aleasa se vede in titlu
        val steps = org.videolan.tools.DAN_MAX_RES
        val slider = findPreference<androidx.preference.SeekBarPreference>(if (hw) org.videolan.tools.KEY_HW_MAX_RES else org.videolan.tools.KEY_SW_MAX_RES) ?: return
        slider.title = getString(org.videolan.resources.R.string.dan_max_res_title, "${steps[slider.value.coerceIn(0, steps.lastIndex)]}p")
    }

    /** Dan (2026-12-27): lista "Maxim" a claritatii se termina la limita glisorului (cu bifa oprita: 1080p); o alegere mai mare coboara la ea. */
    protected fun danFillSharpenMax(list: androidx.preference.ListPreference, hw: Boolean) {
        val p = org.videolan.tools.danMaxRes(preferenceScreen.sharedPreferences ?: return, hw)
        val push = org.videolan.vlc.util.DanImagePush
        val cap = push.framePx(p)
        val saved = list.value?.toLongOrNull() ?: 0L
        if (saved > cap) list.value = cap.toString()
        val res = org.videolan.resources.R.string.dan_codec_thr_1080
        val rows = sortedMapOf<Long, String>(-1L to getString(org.videolan.resources.R.string.dan_sharpen_max_off),
                102240L to getString(org.videolan.resources.R.string.dan_codec_thr_240),
                409920L to getString(org.videolan.resources.R.string.dan_codec_thr_480),
                921600L to getString(org.videolan.resources.R.string.dan_codec_thr_720),
                push.SHARPEN_CAP_PX to getString(res))
        if (p >= 1440) rows[push.framePx(1440)] = getString(org.videolan.resources.R.string.dan_codec_thr_1440)
        if (p >= 2160) rows[push.framePx(2160)] = getString(org.videolan.resources.R.string.dan_codec_thr_2160)
        // + limita glisorului si alegerea salvata, cand nu sunt in lista de baza (1200 / 1300 / 1600 / 1800)
        for (s in org.videolan.tools.DAN_MAX_RES) {
            val px = push.framePx(s)
            if (px !in rows && (s == p || (px == saved && s <= p))) rows[px] = danResLabel(s, px)
        }
        list.entries = rows.values.toTypedArray()
        list.entryValues = rows.keys.map { it.toString() }.toTypedArray()
        list.title = getString(org.videolan.resources.R.string.dan_sharpen_max_title, list.entry ?: getString(res))
        list.summary = null
    }

    /** "1300p (3.004.444 pixeli)" - textul tradus de la 1440p, cu aceiasi separatori de mii */
    private fun danResLabel(p: Int, px: Long): String {
        val digits = px.toString()
        val label = getString(org.videolan.resources.R.string.dan_codec_thr_1440).replace("1440p", "${p}p")
        return Regex("3(\\D?)6(\\D?)8(\\D?)6(\\D?)4(\\D?)0(\\D?)0").replace(label) { m ->
            digits.mapIndexed { i, c -> c + (m.groupValues.getOrNull(i + 1) ?: "") }.joinToString("")
        }
    }

    /** Dan (2026-12-27): glisorul "Rezolutia maxima" - schimbarea se aplica o singura data, cand cursorul pleaca de pe el ([onLeave]), nu la fiecare treapta. */
    @android.annotation.SuppressLint("RestrictedApi")
    protected fun danOnSliderLeft(rv: androidx.recyclerview.widget.RecyclerView, key: String, onLeave: () -> Unit) {
        (rv as? androidx.leanback.widget.BaseGridView)?.addOnChildViewHolderSelectedListener(object : androidx.leanback.widget.OnChildViewHolderSelectedListener() {
            override fun onChildViewHolderSelected(parent: androidx.recyclerview.widget.RecyclerView, child: androidx.recyclerview.widget.RecyclerView.ViewHolder?, position: Int, subposition: Int) {
                val adapter = parent.adapter as? androidx.preference.PreferenceGroupAdapter ?: return
                if (position in 0 until adapter.itemCount && adapter.getItem(position)?.key != key) parent.post { onLeave() }
            }
        })
    }

    protected fun buildPreferenceDialogFragment(preference: Preference): PreferenceDialogFragment? {
        return if (preference is EditTextPreference) {
            CustomEditTextPreferenceDialogFragment.newInstance(preference.key).apply {
                setTargetFragment(this@BasePreferenceFragment, 0)
                show(this@BasePreferenceFragment.fragmentManager, DIALOG_FRAGMENT_TAG)
            }
        } else null
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RESTART_CODE) {
            if (resultCode == ConfirmationTvActivity.ACTION_ID_POSITIVE) {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    companion object {
        private const val DIALOG_FRAGMENT_TAG = "androidx.preference.PreferenceFragment.DIALOG"
    }
}
