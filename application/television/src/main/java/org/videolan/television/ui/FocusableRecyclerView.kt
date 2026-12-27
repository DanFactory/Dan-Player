package org.videolan.television.ui

import android.content.Context
import android.util.AttributeSet
import android.view.SoundEffectConstants
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.videolan.resources.interfaces.FocusListener
import org.videolan.resources.util.findActivity
import org.videolan.television.R
import org.videolan.vlc.util.getScreenHeight

/**
 * Recyclerview that scrolls the right amount in order to have the focused item always in the middle of the screen
 */

private const val DPAD_CONTAINMENT_NONE = 0
private const val DPAD_CONTAINMENT_BLOCK = 1
private const val DPAD_CONTAINMENT_PASSTHROUGH = 2

class FocusableRecyclerView : RecyclerView {
    private var focusListener: FocusListener? = null

    private var screenHeight: Int = 0
    private var dpadContainment: Int = DPAD_CONTAINMENT_NONE

    // Hook opt-in, implicit null = comportamentul existent neschimbat (scrollToPosition simplu).
    // Cand setat, inlocuieste scrollToPosition() pentru itemul-tinta reciclat/in afara ecranului
    // (vezi focusSearch() mai jos) - folosit de DanTvFragment.browseList ca sa mute fereastra
    // vizibila cu un singur card, simetric, in loc de sarit direct la itemul tinta (care ar
    // deplasa fereastra cu mai mult de un card deodata).
    var offScreenScrollOverride: ((targetPos: Int, forward: Boolean) -> Unit)? = null

    // Dan (2026-11-25): durata centrarii animate dupa focus (ms); null sau <= 0 = durata Android (neschimbat).
    // Setat doar de file manager, carduri mari (BaseBrowserTvFragment) - centrare rapida la navigare.
    var danCenterScrollMs: (() -> Int)? = null

    constructor(context: Context) : super(context) {
        init(context, null)
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        init(context, attrs)
    }

    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle) {
        init(context, attrs)
    }

    private fun init(context: Context, attrs: AttributeSet?) {
        screenHeight = context.findActivity()?.getScreenHeight() ?: 0

        if (attrs != null) {
            val a = context.theme.obtainStyledAttributes(attrs, R.styleable.FocusableRecyclerView, 0, 0)
            try {
                dpadContainment = a.getInt(R.styleable.FocusableRecyclerView_dpadContainment, DPAD_CONTAINMENT_NONE)
            } finally {
                a.recycle()
            }
        }

        this.focusListener = object : FocusListener {
            override fun onFocusChanged(position: Int) {


                //Center current item on screen
                val originalPos = IntArray(2)

                val view = layoutManager!!.findViewByPosition(position)

                view?.let {
                    it.getLocationInWindow(originalPos)
                    val y = originalPos[1]

                    val dy = y - screenHeight / 2 + view.height / 2
                    val ms = danCenterScrollMs?.invoke() ?: -1
                    // Dan (2026-11-27): 0 = fara centrare (file manager carduri mari: lista curge ea insasi, focus pe randul central)
                    if (ms == 0) return
                    if (ms > 0) smoothScrollBy(0, dy, null, ms) else smoothScrollBy(0, dy)
                }


            }
        }
    }

    override fun setAdapter(adapter: Adapter<*>?) {

        if (adapter is TvItemAdapter) {
            adapter.setOnFocusChangeListener(focusListener)
        }

        super.setAdapter(adapter)
    }

    /**
     * Contains D-pad navigation to this list's own orientation instead of letting Android's default
     * FocusFinder pick the geometrically nearest focusable view outside this zone (e.g. jumping from
     * history_list to now_playing_container, or from media_list rows to the button bar above it).
     * Only the direction matching this RecyclerView's own scroll axis is intercepted; the
     * perpendicular direction (zone-to-zone navigation) always falls through to super.focusSearch().
     *
     * dpadContainment == NONE: no override at all, identical to plain RecyclerView (used implicitly
     * wherever the XML attribute isn't set, e.g. song_browser.xml).
     * dpadContainment == BLOCK: at the list boundary, focus stays on the current view - never escapes.
     * dpadContainment == PASSTHROUGH: at the list boundary, defers to super.focusSearch() so focus can
     * continue to a legitimate zone above/below (e.g. the playlist's button bar) - only the recycled
     * (not-yet-attached) mid-list case is corrected, boundaries are never blocked.
     */
    /*
     * Dan (2026-11-26): REGULA - focusul nu ajunge NICIODATA pe un card care nu e complet pe ecran.
     * Cardul ales pentru focus, daca e in aceasta lista si iese (macar partial) din zona vizibila, e adus
     * intai pe ecran (derulare instant, exact cat lipseste) si abia apoi primeste focusul. Inainte focusul
     * trecea pe carduri de sub ecran, iar la o saritura de derulare cardul cu focus era scos din lista ->
     * blocaj fara nimic selectat (log .253, file manager). Exceptie: listele cu offScreenScrollOverride
     * (randul History de pe Home) au deja derularea lor card cu card - neatinse.
     */
    override fun focusSearch(focused: View, direction: Int): View? {
        val result = danFocusSearchInner(focused, direction)
        if (result != null && result !== focused && offScreenScrollOverride == null) danBringFullyOnScreen(result)
        return result
    }

    private fun danBringFullyOnScreen(target: View) {
        val item = findItemView(target) ?: return
        val lm = layoutManager as? LinearLayoutManager ?: return
        if (lm.orientation == LinearLayoutManager.VERTICAL) {
            val top = paddingTop
            val bottom = height - paddingBottom
            val dy = when {
                item.top < top -> item.top - top
                item.bottom > bottom -> minOf(item.bottom - bottom, item.top - top)
                else -> 0
            }
            if (dy != 0) { stopScroll(); scrollBy(0, dy) }
        } else {
            val left = paddingLeft
            val right = width - paddingRight
            val dx = when {
                item.left < left -> item.left - left
                item.right > right -> minOf(item.right - right, item.left - left)
                else -> 0
            }
            if (dx != 0) { stopScroll(); scrollBy(dx, 0) }
        }
    }

    private fun danFocusSearchInner(focused: View, direction: Int): View? {
        if (dpadContainment == DPAD_CONTAINMENT_NONE) return super.focusSearch(focused, direction)
        val lm = layoutManager as? LinearLayoutManager ?: return super.focusSearch(focused, direction)
        val ownAxisDirection = if (lm.orientation == LinearLayoutManager.HORIZONTAL) {
            direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT
        } else {
            direction == View.FOCUS_UP || direction == View.FOCUS_DOWN
        }
        if (!ownAxisDirection) return super.focusSearch(focused, direction)

        val itemView = findItemView(focused) ?: return super.focusSearch(focused, direction)
        val currentPos = getChildAdapterPosition(itemView)
        if (currentPos == RecyclerView.NO_POSITION) return super.focusSearch(focused, direction)

        val forward = if (lm.orientation == LinearLayoutManager.HORIZONTAL) direction == View.FOCUS_RIGHT else direction == View.FOCUS_DOWN
        val targetPos = if (forward) currentPos + 1 else currentPos - 1
        val itemCount = adapter?.itemCount ?: 0
        if (targetPos < 0 || targetPos >= itemCount) {
            return if (dpadContainment == DPAD_CONTAINMENT_BLOCK) focused else super.focusSearch(focused, direction)
        }

        lm.findViewByPosition(targetPos)?.let { return resolveFocusTarget(it, focused) ?: focused }

        // Target row/item is recycled (off-screen) - scroll it into view and focus it once attached,
        // instead of letting FocusFinder fall back to the nearest view outside this zone right now.
        // Android normally plays the D-pad navigation sound itself when focusSearch() returns the
        // new view SYNCHRONOUSLY and the caller's own requestFocus() succeeds - since we return
        // the SAME view here and move focus ASYNCHRONOUSLY in post{} below, that automatic sound
        // never fires. Play it explicitly (playSoundEffect() already no-ops if sound effects are
        // disabled system-wide, same guard the framework would apply).
        playSoundEffect(SoundEffectConstants.getContantForFocusDirection(direction))
        val override = offScreenScrollOverride
        if (override != null) override(targetPos, forward) else scrollToPosition(targetPos)
        post {
            layoutManager?.findViewByPosition(targetPos)?.let { resolveFocusTarget(it, focused) }?.requestFocus()
        }
        return focused
    }

    /** Walks up from a (possibly nested) focused descendant to the direct RecyclerView item view. */
    private fun findItemView(view: View): View? {
        var current = view
        var parent = current.parent
        while (parent is View && parent !== this) {
            current = parent
            parent = current.parent
        }
        return if (parent === this) current else null
    }

    /** Same-column child in the target item view (e.g. same button id across playlist rows). */
    private fun resolveFocusTarget(container: View, focused: View): View? {
        val sameIdChild = if (focused.id != View.NO_ID) container.findViewById<View>(focused.id) else null
        return when {
            sameIdChild != null && sameIdChild.isFocusable -> sameIdChild
            container.isFocusable -> container
            else -> null
        }
    }


    /* Dan (2026-12-18, bug focus PIP): cand focusul INTRA in rand din afara lui (sus/jos, de pe butoane), un element
     * ascuns complet sub fereastra PIP (transparent, regula "cardul de sub fereastra" din History) nu poate fi ales -
     * altfel Android il alegea (era exact deasupra butonului), randul derula o celula ca sa-l scoata de sub fereastra
     * si se muta cu un card la dreapta. Android ia cel mai apropiat element VIZIBIL. Fara PIP / cu focusul deja in rand
     * (stanga-dreapta) nu se schimba nimic. Conditia cere AMBELE: transparent SI peste fereastra PIP. */
    override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
        val before = views.size
        super.addFocusables(views, direction, focusableMode)
        if (hasFocus() || views.size == before) return
        val popup = org.videolan.vlc.PlaybackService.instance?.takeIf { it.isPlayingPopup }?.getPopupScreenRect() ?: return
        val r = android.graphics.Rect()
        var i = views.size - 1
        while (i >= before) {
            var item: View = views[i]
            while (item.parent !== this && item.parent is View) item = item.parent as View
            if (item.parent === this && item.alpha == 0f && item.getGlobalVisibleRect(r) && android.graphics.Rect.intersects(r, popup)) {
                if (DanFocusDiag.ON) DanFocusDiag.d("ADD_FOCUSABLES exclus (ascuns sub PIP) ${DanFocusDiag.view(item)}")   // DAN_FOCUSDIAG
                views.removeAt(i)
            }
            i--
        }
    }
}
