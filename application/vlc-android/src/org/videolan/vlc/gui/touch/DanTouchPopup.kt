package org.videolan.vlc.gui.touch

import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import org.videolan.tools.Settings
import org.videolan.tools.dp
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.view.PopupLayout

/**
 * Dan (2026-12-29): DOAR TELEFON / TABLETA - marimea si locul ferestrei PIP. Pe TV obiectul nu exista (PopupLayout.danTouch = null).
 * Marimea = cardul din History x scale (cel putin 1), cu raportul cardului; filmul se incadreaza inauntru. In program: fixa, la
 * locul paginii, la intrare mereu cat cardul. In afara programului: se muta cu degetul, iar locul si marimea se tin minte.
 */
internal class DanTouchPopup(private val w: PopupLayout) {
    private var cardW = 0
    private var cardH = 0
    private var scale = 1f
    private var outside = false
    private var fixStep = 0
    private val fix: Runnable = Runnable { fixNow() }

    /** in program nu se trage cu degetul */
    val fixed get() = !outside

    fun setCard(width: Int, height: Int) {
        cardW = width
        cardH = height
        resize()
    }

    fun setAnchor(mode: Int, topPx: Int, leftPx: Int, bottomEdgePx: Int) {
        w.anchorMode = mode
        w.anchorTopPx = topPx
        w.anchorLeftPx = leftPx
        w.anchorBottomEdgePx = bottomEdgePx
        if (!outside) w.applyAnchor(false)
    }

    private fun maxScale() = ((w.screenWidth - w.chromeW).toFloat() / cardW)
            .coerceAtMost((w.screenHeight - w.chromeH).toFloat() / cardH)

    private fun resize() {
        if (cardW <= 0 || cardH <= 0) return
        w.updateWindowSize()
        val s = scale.coerceAtMost(maxScale()).coerceAtLeast(1f)
        w.fixedVideoArea = true
        w.baseWindowWidth = Math.round(cardW * s) + w.chromeW
        w.baseWindowHeight = Math.round(cardH * s) + w.chromeH
        w.applyLayout()
    }

    /** Dubla atingere, in program: 1x cardul -> 1,5x -> 2x (cat incape) -> 1x. In afara: OUTSIDE_STEPS marimi cu pas egal, de la card
     *  pana la latimea ecranului in portret, apoi iar cardul. */
    fun nextSize() {
        if (cardW <= 0 || cardH <= 0) return
        w.updateWindowSize()
        val max = maxScale()
        val now = scale.coerceAtMost(max).coerceAtLeast(1f)
        scale = if (outside) {
            val top = ((minOf(w.screenWidth, w.screenHeight) - w.chromeW).toFloat() / cardW).coerceAtMost(max).coerceAtLeast(1f)
            (0 until OUTSIDE_STEPS).map { 1f + (top - 1f) * it / (OUTSIDE_STEPS - 1) }.firstOrNull { it > now + 0.05f } ?: 1f
        } else SIZES.firstOrNull { it > now + 0.05f && it <= max } ?: 1f
        saveScale()
        resize()
    }

    /** cu doua degete */
    fun scaled(factor: Double) {
        scale = (scale * factor.toFloat()).coerceIn(1f, 4f)
        saveScale()
        resize()
    }

    private fun saveScale() {
        if (outside) Settings.getInstance(w.context).putSingle(KEY_OUTSIDE_SCALE, scale)
    }

    fun pageEntered() {
        outside = false
        scale = 1f
        resize()
    }

    /** Iesire din program: marimea si locul lasate ultima data in afara; prima data coltul dreapta-jos. */
    fun leave() {
        outside = true
        scale = Settings.getInstance(w.context).getFloat(KEY_OUTSIDE_SCALE, 1f)
        resize()
        val lp = w.mLayoutParams
        lp.x = if (outsideX >= 0) outsideX else PopupLayout.CORNER_SIDE_MARGIN
        lp.y = if (outsideY >= 0) outsideY else PopupLayout.FRAME_BOTTOM_BAND
        w.containInScreen(lp.width, lp.height)
        w.danApply()
    }

    /** degetul ridicat: locul din afara programului */
    fun released() {
        if (!outside) return
        outsideX = w.mLayoutParams.x
        outsideY = w.mLayoutParams.y
    }

    fun rotated() {
        if (outside && w.windowManager != null) w.post { if (w.windowManager != null && outside) resize() }
    }

    /** fereastra aparuta cu programul in fundal (ex. filmul urmator) */
    fun created() {
        if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            w.post { if (w.windowManager != null) leave() }
    }

    /** marimea s-a schimbat: locul paginii se aplica din nou */
    fun afterLayout() {
        if (w.anchorApplied && !outside) w.applyAnchor(false)
    }

    /** ascunsa = nici atingerile nu se opresc in ea */
    fun setTouchable(on: Boolean) {
        val lp = w.mLayoutParams
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        w.danApply()
    }

    /** locul real pe ecran, cu barele sistemului */
    fun screenRect(): Rect? {
        if (!w.isLaidOut || w.windowManager == null) return null
        val at = IntArray(2).also { w.getLocationOnScreen(it) }
        return Rect(at[0], at[1] + w.topDecorH, at[0] + w.width, at[1] + w.height)
    }

    /** Peste primul card: x / y sunt deja puse; se adauga corectia barelor sistemului. false = alt loc, drumul obisnuit. */
    fun placeOnCard(): Boolean {
        if (w.anchorMode != PopupLayout.ANCHOR_HISTORY_CARD || w.anchorTopPx <= 0) return false
        val land = if (w.screenWidth > w.screenHeight) 1 else 0
        seedFix(land)
        w.mLayoutParams.x += fixX[land]
        w.mLayoutParams.y += fixY[land]
        w.danApply()
        w.removeCallbacks(fix)
        fixStep = 0
        w.postDelayed(fix, 120)
        return true
    }

    /** Locul cerut e in coordonate de ecran; Android pune fereastra fata de zona fara barele lui -> diferenta se masoara dupa
     *  asezare. De mai multe ori: la iesirea din player barele reapar abia dupa prima masurare. */
    private fun fixNow() {
        if (w.windowManager == null || outside || w.anchorMode != PopupLayout.ANCHOR_HISTORY_CARD || w.anchorTopPx <= 0) return
        if (fixStep < FIX_DELAYS.size) w.postDelayed(fix, FIX_DELAYS[fixStep++])
        val at = IntArray(2).also { w.getLocationOnScreen(it) }
        val dx = (w.anchorLeftPx - PopupLayout.FRAME_SIDE) - at[0]
        val dy = (w.anchorTopPx - PopupLayout.FRAME_SIDE) - at[1]
        if (dx == 0 && dy == 0) return
        if (kotlin.math.abs(dx) > 150.dp || kotlin.math.abs(dy) > 150.dp) return
        val land = if (w.screenWidth > w.screenHeight) 1 else 0
        fixX[land] -= dx
        fixY[land] -= dy
        w.mLayoutParams.x -= dx
        w.mLayoutParams.y -= dy
        w.danApply()
    }

    /** Prima corectie se calculeaza din barele sistemului, ca fereastra sa apara direct la locul ei. */
    private fun seedFix(land: Int) {
        if (fixSeeded[land] || android.os.Build.VERSION.SDK_INT < 30) return
        fixSeeded[land] = true
        try {
            val m = w.windowManager!!.maximumWindowMetrics
            val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val x = m.bounds.width() - i.right - w.screenWidth
            val y = m.bounds.height() - i.bottom - w.screenHeight
            if (x in 0..150.dp) fixX[land] = x
            if (y in 0..150.dp) fixY[land] = y
        } catch (e: Exception) {
            android.util.Log.w("VLC/DanTouchPopup", "barele sistemului nu s-au putut citi", e)
        }
    }

    companion object {
        private val SIZES = floatArrayOf(1f, 1.5f, 2f)
        private const val OUTSIDE_STEPS = 6
        private const val KEY_OUTSIDE_SCALE = "dan_pip_outside_scale"
        private var outsideX = -1
        private var outsideY = -1
        private val FIX_DELAYS = longArrayOf(250, 500, 900)
        private val fixSeeded = BooleanArray(2)
        private val fixX = IntArray(2)   // [portret, landscape]
        private val fixY = IntArray(2)
    }
}
