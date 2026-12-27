package org.videolan.television.ui

import android.util.Log
import android.view.FocusFinder
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Dan (2026-12-18): Home - la capatul unui rand orizontal (butoane, History), cand apesi stanga / dreapta SPRE capat si
 * focusul nu mai are unde merge in rand, elementul selectat creste cu 10% (cu tot cu chenarul de focus) in 160 ms si
 * RAMANE marit cat tii tasta apasata; la eliberarea tastei revine lent (400 ms). O apasare scurta = creste si revine.
 * Capatul = in rand nu mai exista niciun element focusabil in directia apasata (FocusFinder), iar focusul a ramas pe loc.
 * Apelat din MainTvActivity.dispatchKeyEvent.
 */
object DanEdgePulse {
    // DAN_EDGEDIAG (2026-12-18): jurnal TEMPORAR pentru butoanele ramase marite - de scos dupa diagnostic
    private const val DIAG = false   // Dan (2026-12-23): build curat - jurnal oprit
    private fun d(msg: String) { if (DIAG) Log.w("DAN_EDGEDIAG", msg) }
    private fun id(v: View): String { val rv = v.parent as? RecyclerView; val p = rv?.getChildAdapterPosition(v) ?: -9; return "box=${Integer.toHexString(System.identityHashCode(v))} pos=$p sx=${"%.3f".format(v.scaleX)}" }
    fun diagKey(what: String, key: Int, focused: View?) {
        if (!DIAG) return
        var rv: RecyclerView? = null; var x: View? = focused
        while (x != null) { val p = x.parent; if (p is RecyclerView && (p.layoutManager as? LinearLayoutManager)?.orientation == LinearLayoutManager.HORIZONTAL) { rv = p; break }; x = p as? View }
        val mari = rv?.let { r -> (0 until r.childCount).map { r.getChildAt(it) }.filter { kotlin.math.abs(it.scaleX - 1f) > 0.001f }.joinToString { id(it) } }
        if (DIAG) d("$what key=$key held=${held?.let { id(it) }} downKey=$downKey growDone=$growDone focus=${x?.let { id(it) }} mariInRand=[$mari]")
    }
    private const val SCALE = 1.10f
    private const val GROW_MS = 160L   // Dan (2026-12-18): marirea un pic mai lenta (era 100)
    private const val BACK_MS = 280L   // Dan (2026-12-19): revenirea mai rapida (era 400)

    private var downKey = 0           // tasta stanga/dreapta apasata acum (0 = niciuna)
    private var heldKey = 0           // tasta pentru care elementul e marit
    private var held: View? = null
    private var growDone = false
    private var releasePending = false

    /** true = elementul e deja marit pentru tasta asta (repetarile tastei tinute nu mai fac nimic) */
    fun isHeld(key: Int) = heldKey == key && held != null

    fun onDown(key: Int) { downKey = key }

    /** Dan (2026-12-18): INAINTE de tasta - elementul e chiar primul / ultimul din rand -> mareste pe loc, fara nicio
     *  asteptare (verificarea de dupa tasta astepta un cadru si derularea randului = intarzierea vazuta). */
    fun growNowIfLast(focused: View, key: Int, left: Boolean): Boolean {
        if (held != null) return false
        var item: View = focused
        val rv: RecyclerView
        while (true) {
            val p = item.parent as? View ?: return false
            if (p is RecyclerView) {
                val lm = p.layoutManager as? LinearLayoutManager ?: return false
                if (lm.orientation != LinearLayoutManager.HORIZONTAL) return false
                rv = p
                break
            }
            item = p
        }
        val pos = rv.getChildAdapterPosition(item)
        val count = rv.adapter?.itemCount ?: return false
        if (pos == RecyclerView.NO_POSITION || (if (left) pos != 0 else pos != count - 1)) return false
        startGrow(item, key)
        return true
    }

    /** dupa ce tasta a fost procesata (un cadru mai tarziu): daca focusul a ramas pe [focused] si e la capat, mareste */
    fun growIfAtEdge(focused: View, key: Int, left: Boolean) {
        if (held != null) return
        var item: View = focused
        val rv: RecyclerView
        while (true) {
            val p = item.parent as? View ?: return
            if (p is RecyclerView) {
                val lm = p.layoutManager as? LinearLayoutManager ?: return
                if (lm.orientation != LinearLayoutManager.HORIZONTAL) return
                rv = p
                break
            }
            item = p
        }
        if (FocusFinder.getInstance().findNextFocus(rv, focused, if (left) View.FOCUS_LEFT else View.FOCUS_RIGHT) != null) return
        // capatul ADEVARAT al listei: dupa element (in directia apasata) nu mai exista nicio pozitie, sau doar pozitii
        // deja asezate pe ecran si nefocusabile (spatiu gol). O pozitie neasezata inca = randul continua (derulare in curs).
        val pos = rv.getChildAdapterPosition(item)
        val count = rv.adapter?.itemCount ?: return
        if (pos == RecyclerView.NO_POSITION) return
        val rest = if (left) (0 until pos) else (pos + 1 until count)
        for (p in rest) {
            val v = rv.findViewHolderForAdapterPosition(p)?.itemView ?: return
            if (v.isFocusable || (v is android.view.ViewGroup && v.descendantFocusability != android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS && v.hasFocusable())) return
        }
        startGrow(item, key)
    }

    /* Dan (2026-12-18, buton ramas marit / alt buton marit): (1) marimea normala e FIXA 1.0 - nu se mai citeste marimea
     * butonului la apasare (o apasare in timpul revenirii lua ex. 1.03 drept "normal" si butonul ramanea marit);
     * (2) cat butonul e marit sau revine, daca randul il scoate de pe ecran (cutia se refoloseste pentru alt buton),
     * revine PE LOC la 1.0 - altfel cutia ducea marimea pe alt buton. Pe Home nimic altceva nu schimba marimea. */
    private const val NORMAL = 1f
    private val onDetach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {}
        override fun onViewDetachedFromWindow(v: View) {
            if (DIAG) d("detach ${id(v)} -> 1.0 pe loc")
            v.animate().cancel()
            v.scaleX = NORMAL
            v.scaleY = NORMAL
            v.removeOnAttachStateChangeListener(this)
            if (held === v) { held = null; heldKey = 0; releasePending = false }
        }
    }

    private fun startGrow(item: View, key: Int) {
        if (DIAG) d("startGrow ${id(item)} pornire=${"%.3f".format(item.scaleX)} tinta=${"%.3f".format(NORMAL * SCALE)}")
        held = item
        heldKey = key
        growDone = false
        releasePending = downKey != key   // apasare scurta: tasta deja eliberata -> revine imediat dupa crestere
        item.removeOnAttachStateChangeListener(onDetach)
        item.addOnAttachStateChangeListener(onDetach)
        item.animate().cancel()
        item.animate().scaleX(NORMAL * SCALE).scaleY(NORMAL * SCALE).setDuration(GROW_MS)
                .setInterpolator(DecelerateInterpolator()).withEndAction {   // Dan (2026-12-18): porneste din prima clipa (AccelerateDecelerate pornea lent = parea intarziere)
                    growDone = true
                    if (DIAG) d("growEnd ${id(item)} releasePending=$releasePending")
                    if (releasePending) back()
                }.start()
    }

    /** ACTION_UP: tasta eliberata -> elementul marit revine lent (dupa ce a terminat de crescut) */
    fun release(key: Int) {
        if (DIAG) d("release key=$key held=${held?.let { id(it) }} growDone=$growDone")
        if (downKey == key) downKey = 0
        if (heldKey != key || held == null) return
        if (growDone) back() else releasePending = true
    }

    private fun back() {
        val v = held ?: return
        if (DIAG) d("back ${id(v)} spre=${"%.3f".format(NORMAL)}")
        held = null
        heldKey = 0
        releasePending = false
        v.animate().scaleX(NORMAL).scaleY(NORMAL).setDuration(BACK_MS).setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (DIAG) d("backEnd ${id(v)}")
                    if (held !== v) v.removeOnAttachStateChangeListener(onDetach)
                }.start()
    }
}
