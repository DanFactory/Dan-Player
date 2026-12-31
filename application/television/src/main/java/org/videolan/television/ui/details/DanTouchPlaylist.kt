package org.videolan.television.ui.details

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.Guideline
import org.videolan.television.databinding.ActivityMediaListTvBinding
import org.videolan.television.databinding.ActivityMediaListTvItemBinding
import org.videolan.television.ui.DanTouchGrid
import org.videolan.television.ui.HistoryRowMetrics
import org.videolan.tools.Settings

/** Dan (2026-12-30): ecranul de playlist, DOAR telefon / tableta - margini ca pe TV si totul micsorat. Pe TV: scale = 1, setup nu face nimic. */
internal object DanTouchPlaylist {

    /** TELEFON in portret: fara coloanele de mutare sus / jos, randuri mai inalte: +25%, apoi inca 5% (cerut de Dan) */
    fun phonePortrait(context: Context) = DanTouchGrid.isGrid(context) && context.resources.configuration.smallestScreenWidthDp < 600

    /** inaltimea reala a unui rand (pe TV: cei 48dp din xml) */
    fun rowHeightPx(context: Context) = Math.round(48 * context.resources.displayMetrics.density * scale(context) *
            (if (phonePortrait(context)) 1.25f * 1.05f else 1f))

    /** ecranul TV are 960dp latime; pe ecrane mai inguste randurile se micsoreaza */
    fun scale(context: Context): Float {
        if (Settings.device.isTv) return 1f
        val c = context.resources.configuration
        val min = if (phonePortrait(context)) 0.7f else 0.8f
        // toate cele 9 butoane de sus incap pe latime; randurile au aceeasi scara, ca sa cada pe aceleasi coloane
        val m = context.resources.displayMetrics
        val fit = (m.widthPixels - 2 * marginPx(context)) / (9 * 48 * m.density)
        return minOf((c.screenWidthDp / 960f).coerceIn(min, 1f), fit)
    }

    /** PORTRET: marginea primului card din Home; LANDSCAPE: un sfert din ea (cerut de Dan). Cel putin 12dp. */
    private fun marginPx(context: Context): Int {
        val card = HistoryRowMetrics.firstCardSelectionLeftPx(context)
        return maxOf(if (DanTouchGrid.isGrid(context)) card else card / 4, (12 * context.resources.displayMetrics.density).toInt())
    }

    fun setup(b: ActivityMediaListTvBinding) {
        val ctx = b.root.context
        if (Settings.device.isTv) return
        val margin = marginPx(ctx)
        // titlul, timpul si butoanele sunt legate de marginea din dreapta a listei
        b.mediaList.layoutParams = (b.mediaList.layoutParams as ViewGroup.MarginLayoutParams).apply { marginStart = margin; marginEnd = margin }
        val f = scale(ctx)
        listOf(b.albumTitle, b.albumSubtitle, b.albumTotalTime, b.horizontalScrollView).forEach { shrink(it, f) }
    }

    /** PORTRET: fereastra PIP ocupa jumatate din latime, deci randul de butoane sta sub ea, nu langa ea */
    fun buttonsRoomPx(context: Context) =
            if (DanTouchGrid.isGrid(context)) (48 * scale(context) * context.resources.displayMetrics.density).toInt() else 0

    fun shrinkRow(b: ActivityMediaListTvItemBinding) {
        val ctx = b.root.context
        val f = scale(ctx)
        if (Settings.device.isTv) return
        if (f < 1f) shrink(b.container, f)
        val h = rowHeightPx(ctx)
        b.container.layoutParams = b.container.layoutParams.apply { height = h }
        if (!phonePortrait(ctx)) return
        // poza si semnul de redare umplu randul mai inalt
        b.imCover.layoutParams = b.imCover.layoutParams.apply { height = h }
        b.itemPlay.layoutParams = b.itemPlay.layoutParams.apply { width = h; height = h }
    }

    private fun shrink(v: View, f: Float) {
        if (f >= 1f) return
        fun s(px: Int) = (px * f).toInt().coerceAtLeast(1)
        val lp = v.layoutParams
        if (v is Guideline) {
            v.setGuidelineBegin(s((lp as ConstraintLayout.LayoutParams).guideBegin))
            return
        }
        if (lp != null) {
            val icon = (v as? ImageView)?.drawable
            if (icon != null && lp.height < 0) {   // pictograma la marimea ei naturala -> marime data
                lp.width = s(icon.intrinsicWidth + v.paddingLeft + v.paddingRight)
                lp.height = s(icon.intrinsicHeight + v.paddingTop + v.paddingBottom)
                v.scaleType = ImageView.ScaleType.FIT_CENTER
            } else {
                if (lp.width > 0) lp.width = s(lp.width)
                if (lp.height > 0) lp.height = s(lp.height)
            }
            (lp as? ViewGroup.MarginLayoutParams)?.let {
                it.marginStart = (it.marginStart * f).toInt()
                it.marginEnd = (it.marginEnd * f).toInt()
                it.bottomMargin = (it.bottomMargin * f).toInt()
            }
            v.layoutParams = lp
        }
        v.setPadding((v.paddingLeft * f).toInt(), (v.paddingTop * f).toInt(), (v.paddingRight * f).toInt(), (v.paddingBottom * f).toInt())
        if (v is TextView) v.setTextSize(TypedValue.COMPLEX_UNIT_PX, v.textSize * f)
        if (v is ViewGroup) for (i in 0 until v.childCount) shrink(v.getChildAt(i), f)
    }
}
