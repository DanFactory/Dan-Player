package org.videolan.vlc.util

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.WindowManager
import androidx.core.view.doOnPreDraw

/**
 * Dan (2026-12-30): DOAR Android TV - "Fluxuri", "Adaugare server" si file manager-ul mic de la Wallpaper stau peste Home / Plus,
 * cu fereastra transparenta in jur. Cat sunt deschise, ecranul din spate isi ascunde tot in afara de wallpaper; asa se vede
 * wallpaper-ul deja incarcat de el, nu unul incarcat din nou (aparea la ~0,25 s dupa fereastra).
 * PlusMenuController pune [content] si EXTRA pe intent; fara EXTRA (deschis din alta parte, telefon / tableta) = ca inainte.
 */
object DanScreenBehind {
    const val EXTRA = "dan_over_home"

    /** ascunde (true) / arata (false) tot ce e pe ecranul din spate in afara de wallpaper */
    var content: ((Boolean) -> Unit)? = null

    fun isOver(activity: Activity) = activity.intent?.getBooleanExtra(EXTRA, false) == true && content != null

    fun prepare(activity: Activity) {
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        activity.window.setWindowAnimations(0)
    }

    fun transparentWindow(activity: Activity) = activity.window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

    /** Ascunde continutul din spate SI fereastra PIP chiar cand se deseneaza fereastra din fata. PIP-ul astepta focusul ferestrei,
     *  care vine cu 0,08-0,16 s mai tarziu (masurat pe Nokia) - ramanea singur peste wallpaper. */
    fun hideWhenDrawn(front: View) {
        front.doOnPreDraw {
            content?.let { hide ->
                hide(true)
                org.videolan.vlc.PlaybackService.instance?.let { if (it.isPlayingPopup) it.setPopupHiddenForMenu(true) }
            }
        }
    }

    fun show() {
        content?.invoke(false)
        content = null
    }
}
