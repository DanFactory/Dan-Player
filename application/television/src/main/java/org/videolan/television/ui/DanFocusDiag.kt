package org.videolan.television.ui

import android.app.Activity
import android.util.Log
import android.view.KeyEvent
import android.view.View
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.videolan.vlc.PlaybackService

/**
 * DAN_FOCUSDIAG (2026-12-18): jurnal TEMPORAR pentru 2 buguri de focus pe Home cu PIP deschis - de scos dupa diagnostic.
 *  (1) sus de pe un buton aflat sub PIP -> randul History se muta cu un card la dreapta;
 *  (2) dupa PIP -> ecran complet -> inapoi, cardul media redat ramane sub fereastra PIP.
 * Scrie: tastele, fiecare schimbare de focus (cine, unde pe ecran, in ce rand / pozitie), starea randului History
 * (margine, derulare, fiecare card: pozitie, x pe ecran, transparenta, focus) si fereastra PIP, la fiecare pas care
 * poate muta randul sau focusul.
 */
object DanFocusDiag {
    private const val TAG = "DAN_FOCUSDIAG"
    /** Dan (2026-12-23): build curat - jurnalul OPRIT la compilare (apelurile sunt sub if (ON), deci nu costa nimic). */
    const val ON = false
    fun d(msg: String) { Log.w(TAG, msg) }

    private fun pip(): String {
        val s = PlaybackService.instance ?: return "pip=fara-serviciu"
        if (!s.isPlayingPopup) return "pip=inchis"
        val r = s.getPopupScreenRect()
        return "pip=${r?.let { "${it.left},${it.top}-${it.right},${it.bottom}" } ?: "fara-rect"} inPiP=${s.isInPiPMode.value}"
    }

    fun view(v: View?): String {
        if (v == null) return "null"
        val name = try { if (v.id != View.NO_ID) v.resources.getResourceEntryName(v.id) else "-" } catch (e: Exception) { "?" }
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        var item: View = v
        var rvName = ""
        var pos = -9
        var p = v.parent
        while (p is View) {
            if (p is RecyclerView) {
                pos = p.getChildAdapterPosition(item)
                rvName = try { if (p.id != View.NO_ID) p.resources.getResourceEntryName(p.id) else "rv" } catch (e: Exception) { "rv" }
                break
            }
            item = p
            p = p.parent
        }
        val inRv = if (rvName.isNotEmpty()) " in=$rvName pos=$pos" else ""
        return "${v.javaClass.simpleName}#$name x=${loc[0]} y=${loc[1]} w=${v.width} a=${"%.2f".format(v.alpha)}$inRv"
    }

    /** starea randului History: margine, derulare, cardurile asezate */
    fun row(where: String, rv: RecyclerView?) {
        if (rv == null) { d("$where ROW=null"); return }
        val lm = rv.layoutManager as? LinearLayoutManager
        val sb = StringBuilder()
        val loc = IntArray(2)
        for (i in 0 until rv.childCount) {
            val c = rv.getChildAt(i)
            c.getLocationOnScreen(loc)
            val f = if (c.hasFocus()) "*F*" else ""
            sb.append(" [p${rv.getChildAdapterPosition(c)} x=${loc[0]} a=${"%.0f".format(c.alpha * 100)}$f]")
        }
        d("$where ROW padL=${rv.paddingLeft} padR=${rv.paddingRight} off=${rv.computeHorizontalScrollOffset()} canL=${rv.canScrollHorizontally(-1)} " +
                "first=${lm?.findFirstVisibleItemPosition()} firstFull=${lm?.findFirstCompletelyVisibleItemPosition()} count=${rv.adapter?.itemCount} " +
                "scrollState=${rv.scrollState} hasFocus=${rv.hasFocus()} ${pip()} |$sb")
    }

    fun key(e: KeyEvent, focus: View?) {
        val k = e.keyCode
        if (k != KeyEvent.KEYCODE_DPAD_UP && k != KeyEvent.KEYCODE_DPAD_DOWN && k != KeyEvent.KEYCODE_DPAD_LEFT &&
                k != KeyEvent.KEYCODE_DPAD_RIGHT && k != KeyEvent.KEYCODE_DPAD_CENTER && k != KeyEvent.KEYCODE_ENTER &&
                k != KeyEvent.KEYCODE_BACK) return
        d("KEY ${KeyEvent.keyCodeToString(k)} ${if (e.action == KeyEvent.ACTION_DOWN) "DOWN" else "UP"} rep=${e.repeatCount} focus=${view(focus)} ${pip()}")
    }

    fun install(activity: Activity, owner: LifecycleOwner) {
        activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            d("FOCUS ${view(old)}  ->  ${view(new)} ${pip()}")
        }
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(o: LifecycleOwner) { d("ACTIVITY onResume ${activity.javaClass.simpleName} focus=${view(activity.currentFocus)} ${pip()}") }
            override fun onPause(o: LifecycleOwner) { d("ACTIVITY onPause ${activity.javaClass.simpleName} focus=${view(activity.currentFocus)} ${pip()}") }
        })
    }
}
