package org.videolan.television.ui.preferences

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.SeekBarPreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.resources.VLCInstance
import org.videolan.resources.VLCOptions
import org.videolan.television.R
import org.videolan.television.ui.HistoryRowMetrics
import org.videolan.tools.Settings
import org.videolan.vlc.gui.helpers.restartMediaPlayer

/** Dan (2026-12-26): Setari avansate / Video -> "Calitate GLES": bifa "Incarcare usoara GLES", PIP si Full Screen (procent din fereastra). Optiuni de instanta VLC. */
class PreferencesGlesQuality : BasePreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener, CoroutineScope by MainScope() {

    private var pending: Job? = null

    override fun getXml() = R.xml.preferences_gles_quality

    override fun onCreate(savedInstanceState: Bundle?) {
        // glisorul porneste de la procentul ales in lista veche (inainte de incarcarea meniului)
        val pref = Settings.getInstance(activity)
        if (!pref.contains("dan_gles_pip_pct")) pref.edit().putInt("dan_gles_pip_pct", VLCOptions.danGlesPipPercent(pref)).remove("dan_gles_pip").apply()
        if (!pref.contains("dan_gles_full_pct")) pref.edit().putInt("dan_gles_full_pct", VLCOptions.danGlesFullPercent(activity, pref)).remove("dan_gles_full").apply()
        super.onCreate(savedInstanceState)
    }

    override fun getTitleId() = org.videolan.resources.R.string.dan_gles_quality_title

    override fun onStart() {
        super.onStart()
        showSizes()
        preferenceScreen.sharedPreferences!!.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStop() {
        super.onStop()
        preferenceScreen.sharedPreferences!!.unregisterOnSharedPreferenceChangeListener(this)
    }

    /** Rezolutia desenata, sub fiecare glisor (film 16:9). Aceleasi formule ca in motor: opengl/display.c, DanLightGeom / DanViewport. */
    private fun showSizes() {
        val pref = preferenceScreen.sharedPreferences ?: return
        val res = resources
        fun scaled(v: Int, pct: Int) = (v * pct + 50) / 100
        // filmul din fereastra PIP = marimea cardului din History (BaseTvActivity -> PopupLayout.setVideoAreaSize), incadrat 16:9
        val cardW = HistoryRowMetrics.cardWidthPx(activity)
        val cardH = HistoryRowMetrics.cardHeightPx(activity)
        val w = minOf(cardW, cardH * 16 / 9)
        val h = minOf(cardH, cardW * 9 / 16)
        val pct = pref.getInt("dan_gles_pip_pct", 99)
        findPreference<SeekBarPreference>("dan_gles_pip_pct")?.summary =
                "4K: ${scaled(w, pct) * 25 / 10}×${scaled(h, pct) * 25 / 10}"
        val low = pref.getInt("dan_gles_pip_low_pct", 90)
        val m = if (1920 * 1080 > w * h * 20) 25 else 10   // ca in DanLightGeom
        findPreference<SeekBarPreference>("dan_gles_pip_low_pct")?.summary =
                "1080p: ${scaled(w, low) * m / 10}×${scaled(h, low) * m / 10}"
        val full = pref.getInt("dan_gles_full_pct", 100)
        findPreference<SeekBarPreference>("dan_gles_full_pct")?.summary =
                "${scaled(res.displayMetrics.widthPixels, full)}×${scaled(res.displayMetrics.heightPixels, full)}"
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        showSizes()
        if (key == "dan_gles_light" || key == "dan_gles_pip_pct" || key == "dan_gles_pip_low_pct" || key == "dan_gles_full_pct") {
            pending?.cancel()
            pending = launch {
                // glisorul trimite fiecare pas: motorul reporneste o singura data, dupa ce cursorul sta
                if (key == "dan_gles_pip_pct" || key == "dan_gles_pip_low_pct" || key == "dan_gles_full_pct") delay(1200)
                withContext(NonCancellable) {   // repornirea inceputa se duce pana la capat
                    VLCInstance.restart()
                    // motorul e nou: cu fereastra PIP deschisa afla din nou ca filmul e in PIP (altfel procentul se aplica abia la PIP-ul urmator)
                    if (org.videolan.vlc.PlaybackService.instance?.isPlayingPopup == true)
                        (VLCInstance.getInstance(org.videolan.resources.AppContextProvider.appContext) as? org.videolan.libvlc.LibVLC)?.danSet709Pip(true)
                    restartMediaPlayer()
                }
            }
        }
    }
}
