package org.videolan.vlc.gui.touch

import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
import androidx.constraintlayout.widget.Guideline
import org.videolan.tools.Settings
import org.videolan.tools.dp
import org.videolan.vlc.databinding.PlayerHudBinding
import org.videolan.vlc.databinding.PlayerHudRightBinding

/**
 * Dan (2026-12-29): DOAR TELEFON / TABLETA - titlul, ceasul si butoanele din player. Pe TV obiectul nu exista (create = null).
 * ATENTIE: conditia e aparatul real (Settings.device.isTv). player.isTv / Settings.showTvUi sunt "da" pe orice aparat.
 */
internal class DanTouchPlayer private constructor(private val res: Resources) {
    private val phone = res.configuration.smallestScreenWidthDp < 600
    private val portrait get() = res.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

    /** TELEFON: ceasul cat cel din prima pagina (television: dan_clock_text_size = 12sp), titlul cu aceleasi litere, cu 10% mai mari.
     *  Latimea si cele 2 randuri ale titlului raman ca in xml. Tableta ramane toata ca in xml. */
    fun titleText(b: PlayerHudRightBinding) {
        if (!phone) return
        b.clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        b.playerOverlayTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.2f)
        b.playerOverlayTitle.typeface = b.clock.typeface
    }

    private var original: Map<View, LayoutParams>? = null

    private fun buttons(b: PlayerHudBinding) = listOf<View>(b.playerOverlayTracks, b.playlistPrevious, b.playerOverlayPlay, b.playlistNext,
            b.playerResize, b.playerOverlayIncognito, b.playerOverlayRepeat, b.playerOverlayRewind, b.playerOverlayForward,
            b.playerHwSwToggle, b.playerOverlayAdvFunction)

    /** inainte de marginile obisnuite: asezarea din xml, pusa la loc exact */
    fun restoreButtons(b: PlayerHudBinding) {
        val saved = original
        if (saved == null) original = buttons(b).associateWith { LayoutParams(it.layoutParams as LayoutParams) }
        else saved.forEach { (v, lp) -> v.layoutParams = LayoutParams(lp) }
    }

    /** coloane fixe, simetrice fata de pauza: un buton ascuns nu le muta pe celelalte */
    private val columns = HashMap<Int, Guideline>()

    private fun column(b: PlayerHudBinding, fromCenter: Int, width: Int): Int {
        val line = columns.getOrPut(fromCenter) {
            Guideline(b.playerOverlayPlay.context).apply {
                id = View.generateViewId()
                (b.playerOverlayPlay.parent as ConstraintLayout).addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                        .apply { orientation = LayoutParams.VERTICAL; guidePercent = 0.5f })
            }
        }
        line.setGuidelinePercent(0.5f + fromCenter.toFloat() / width)
        return line.id
    }

    /**
     * dupa ele, in PORTRET: doua randuri, jos.
     * 1: subtitrari - anterior - PAUZA - urmator - aspect ratio; 2 (fiecare sub cel de sus, gol sub pauza): incognito - repetare -
     * HW/SW - meniul. Saltul de 10 s (oprit implicit) sta pe randul 2, de o parte si de alta a centrului.
     */
    fun arrangeButtons(b: PlayerHudBinding) {
        val saved = original ?: return
        if (!portrait) return
        val width = res.displayMetrics.widthPixels
        val near = 72.dp
        val far = width / 2 - 40.dp
        val seek = 26.dp
        fun place(v: View, fromCenter: Int, top: Boolean) {
            val o = saved.getValue(v)
            val anchor: View = if (top) b.playerOverlayPlay else b.playerOverlayAdvFunction
            val col = if (fromCenter == 0) LayoutParams.PARENT_ID else column(b, fromCenter, width)
            v.layoutParams = LayoutParams(o.width, o.height).apply {
                startToStart = col
                endToEnd = col
                if (v !== anchor) { topToTop = anchor.id; bottomToBottom = anchor.id }
                else if (top) { bottomToTop = b.playerOverlayAdvFunction.id; bottomMargin = 12.dp }
                else { bottomToBottom = LayoutParams.PARENT_ID; bottomMargin = 8.dp }
            }
        }
        place(b.playerOverlayTracks, -far, true)
        place(b.playlistPrevious, -near, true)
        place(b.playerOverlayPlay, 0, true)
        place(b.playlistNext, near, true)
        place(b.playerResize, far, true)
        place(b.playerOverlayIncognito, -far, false)
        place(b.playerOverlayRepeat, -near, false)
        place(b.playerOverlayRewind, -seek, false)
        place(b.playerOverlayForward, seek, false)
        place(b.playerHwSwToggle, near, false)
        place(b.playerOverlayAdvFunction, far, false)
    }

    companion object {
        fun create(res: Resources) = if (Settings.device.isTv) null else DanTouchPlayer(res)
    }
}
