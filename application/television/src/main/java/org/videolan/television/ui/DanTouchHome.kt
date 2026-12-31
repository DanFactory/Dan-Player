package org.videolan.television.ui

import android.content.Context
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.videolan.television.R

/* Dan (2026-12-29): tot ce tine DOAR de TELEFON / TABLETA in prima pagina. Pe TV: DanTouchGrid.isGrid = false, iar oprirea fixa
 * (DanStartSnap) nu se leaga. */

/** Dan (2026-12-29): telefon/tableta - lista se opreste mereu cu un element INTREG la inceput (stanga / sus), nu pe bucati. */
internal class DanStartSnap : androidx.recyclerview.widget.LinearSnapHelper() {
    private fun toStart(lm: RecyclerView.LayoutManager, v: View) =
            if (lm.canScrollVertically()) lm.getDecoratedTop(v) - lm.paddingTop else lm.getDecoratedLeft(v) - lm.paddingLeft

    override fun calculateDistanceToFinalSnap(lm: RecyclerView.LayoutManager, target: View) =
            toStart(lm, target).let { if (lm.canScrollVertically()) intArrayOf(0, it) else intArrayOf(it, 0) }

    override fun findSnapView(lm: RecyclerView.LayoutManager?): View? {
        lm ?: return null
        return (0 until lm.childCount).mapNotNull { lm.getChildAt(it) }.minByOrNull { kotlin.math.abs(toStart(lm, it)) }
    }
}

/** PORTRET: cardurile History cate 2 pe rand, cu derulare sus-jos. */
internal object DanTouchGrid {

    fun isGrid(context: Context) = !org.videolan.tools.Settings.device.isTv &&
            context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT

    private fun dim(context: Context, id: Int) = context.resources.getDimensionPixelSize(id)

    private fun cellExtraPx(context: Context) = dim(context, R.dimen.dan_history_focus_border_width) -
            dim(context, R.dimen.dan_history_card_width) + dim(context, R.dimen.dan_history_card_padding_start) +
            dim(context, R.dimen.dan_history_card_padding_end)

    /** cardul se strange doar cat sa incapa 2 pe rand */
    fun cardWidthPx(context: Context) = minOf(dim(context, R.dimen.dan_history_card_width),
            context.resources.displayMetrics.widthPixels / 2 - cellExtraPx(context))

    fun cardHeightPx(context: Context) = dim(context, R.dimen.dan_history_card_height) * cardWidthPx(context) /
            dim(context, R.dimen.dan_history_card_width)

    fun cellWidthPx(context: Context) = cardWidthPx(context) + cellExtraPx(context)

    fun listStartPaddingPx(context: Context) = ((context.resources.displayMetrics.widthPixels - 2 * cellWidthPx(context)) / 2 +
            (cellExtraPx(context) - 2 * HistoryRowMetrics.cardOffsetXPx(context)) / 2).coerceAtLeast(0)

    /** cardul din xml, strans la marimea de portret */
    fun shrinkCard(view: View) {
        val ctx = view.context
        val w = cardWidthPx(ctx)
        val cut = dim(ctx, R.dimen.dan_history_card_width) - w
        val cutH = dim(ctx, R.dimen.dan_history_card_height) - cardHeightPx(ctx)
        if (cut <= 0) return
        view.findViewById<View>(R.id.card_container).layoutParams.apply { width -= cut; height -= cutH }
        view.findViewById<View>(R.id.focus_border).layoutParams.apply { width -= cut; height -= cutH }
        view.findViewById<View>(R.id.history_title).layoutParams.width = w
    }

    /** lista History: 2 coloane, la locul calculat, cu locul ferestrei PIP inaintea cardurilor */
    fun setupList(list: RecyclerView, slot: DanPipSlotAdapter, cards: RecyclerView.Adapter<*>) {
        val ctx = list.context
        list.layoutManager = GridLayoutManager(ctx, 2)
        val start = listStartPaddingPx(ctx)
        val end = ctx.resources.displayMetrics.widthPixels - start - 2 * cellWidthPx(ctx)
        list.setPadding(start, 0, end.coerceAtLeast(0), 0)
        (list.layoutParams as ViewGroup.MarginLayoutParams).let {
            it.topMargin = gridTopPx(ctx)
            it.height = gridHeightPx(ctx)
            it.bottomMargin = 0
            list.layoutParams = it
        }
        // cardurile derulate nu se deseneaza peste restul paginii
        list.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.clipBounds = Rect(0, 0, v.width, v.height) }
        list.adapter = ConcatAdapter(slot, cards)
    }

    /**
     * randurile de butoane (Home, Plus, Liste de redare): butoanele glisate se taie la marginea primului / ultimului buton, inaintea
     * sagetilor. In PORTRET sageata sta in locul ramas pana la marginea ecranului (oricat de lat e telefonul).
     */
    fun setupButtonRow(list: RecyclerView, arrowLeft: View?, arrowRight: View?) {
        if (org.videolan.tools.Settings.device.isTv) return
        val ctx = list.context
        val density = ctx.resources.displayMetrics.density
        // de la marginea celulei la butonul desenat
        val inset = dim(ctx, R.dimen.dan_browse_card_padding_start) +
                (dim(ctx, R.dimen.dan_browse_focus_border_size) - dim(ctx, R.dimen.dan_browse_card_bg_size)) / 2
        list.addOnLayoutChangeListener { v, left, _, _, _, _, _, _, _ ->
            v.clipBounds = Rect(inset, 0, v.width - inset, v.height)
            if (isGrid(ctx)) {
                val free = left + inset                                     // marginea ecranului -> buton
                // telefon: lipita de marginea ecranului; tableta: langa buton
                val center = if (ctx.resources.configuration.smallestScreenWidthDp < 600) minOf(free / 2f, 6 * density)
                        else maxOf(free / 2f, free - 12 * density)
                val inXml = left - 16 * density                             // 6dp distanta + jumatate din 20dp
                arrowLeft?.translationX = center - inXml
                arrowRight?.translationX = inXml - center
            }
        }
    }

    /** fereastra PIP ocupa locul primului card, cardurile incep chiar langa ea */
    fun pipSlot(list: RecyclerView, slot: DanPipSlotAdapter, open: Boolean) {
        if (slot.shown == open) return
        val atStart = !list.canScrollVertically(-1)
        slot.shown = open
        if (atStart) list.scrollToPosition(0)
    }

    /**
     * Dan (2026-12-29): DOAR telefon/tableta, PORTRET - "Acum se reda" are fata de margini aceeasi distanta ca randul de butoane
     * (marginea primului buton -> marginea ultimului).
     */
    fun limitNowPlayingPortrait(title: android.widget.TextView) {
        val ctx = title.context
        val res = ctx.resources
        if (org.videolan.tools.Settings.device.isTv ||
                res.configuration.orientation != android.content.res.Configuration.ORIENTATION_PORTRAIT) return
        val button = res.getDimensionPixelSize(R.dimen.dan_browse_card_bg_size)
        val cell = res.getDimensionPixelSize(R.dimen.dan_browse_focus_border_size) +
                res.getDimensionPixelSize(R.dimen.dan_browse_card_padding_start) +
                res.getDimensionPixelSize(R.dimen.dan_browse_card_padding_end)
        val count = (res.displayMetrics.widthPixels / cell).coerceIn(1, 5)
        val used = res.getDimensionPixelSize(R.dimen.dan_now_playing_visualizer_size) +
                res.getDimensionPixelSize(R.dimen.dan_now_playing_title_margin_start) +
                2 * res.getDimensionPixelSize(R.dimen.dan_now_playing_container_padding)
        val span = count * cell - (cell - button)
        if (span > used) title.maxWidth = span - used
    }

    /** Dan (2026-12-29): telefon/tableta, PORTRET - "Acum se reda" mai mare si chiar deasupra cardurilor. */
    fun placeNowPlayingPortrait(title: android.widget.TextView) {
        val ctx = title.context
        if (!isGrid(ctx)) return
        val box = title.parent as? ViewGroup ?: return
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                ctx.resources.getDimension(R.dimen.dan_now_playing_title_text_size) * 1.3f)
        title.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val h = maxOf(title.measuredHeight, dim(ctx, R.dimen.dan_now_playing_visualizer_size)) +
                2 * dim(ctx, R.dimen.dan_now_playing_container_padding)
        // rama ferestrei PIP iese cu 3dp peste card, plus 8dp de aer
        val top = HistoryRowMetrics.cardImageTopPx(ctx) - (11 * ctx.resources.displayMetrics.density).toInt() - h
        (box.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.topMargin = top.coerceAtLeast(0); box.layoutParams = it }
    }

    /** inaltimea paginii, fara barele sistemului - aceeasi din prima clipa si cand playerul le-a ascuns */
    private fun pageHeightPx(context: Context): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val m = wm.currentWindowMetrics
            val i = m.windowInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            return m.bounds.height() - i.top - i.bottom
        }
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return res.displayMetrics.heightPixels - if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    private fun gridRowHeightPx(context: Context): Int {
        val probe = LayoutInflater.from(context).inflate(R.layout.dan_card_history, null, false)
        probe.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        return probe.measuredHeight - (dim(context, R.dimen.dan_history_card_height) - cardHeightPx(context))
    }

    private var gridKey = ""
    private var gridTop = 0
    private var gridHeight = 0

    /**
     * PORTRET: lista are exact 3 randuri intregi (mai putine doar daca nu incap) si se termina la butoane; se calculeaza de JOS
     * in sus, deci pozitiile sunt aceleasi la inceputul si la capatul listei. PIP-ul sta pe locul primului card.
     */
    private fun gridPlace(context: Context) {
        val m = context.resources.displayMetrics
        val page = pageHeightPx(context)
        val key = "$page|${m.widthPixels}|${m.density}|${m.scaledDensity}"
        if (key == gridKey) return
        val buttons = LayoutInflater.from(context).inflate(R.layout.dan_card_browse, null, false)
        buttons.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val bottom = page - dim(context, R.dimen.dan_home_browse_margin_bottom) - buttons.measuredHeight
        val row = gridRowHeightPx(context).coerceAtLeast(1)
        val rows = ((bottom - dim(context, R.dimen.dan_home_history_margin_top)) / row).coerceIn(1, 3)
        gridHeight = rows * row
        gridTop = (bottom - gridHeight).coerceAtLeast(0)
        gridKey = key
    }

    fun gridTopPx(context: Context): Int { gridPlace(context); return gridTop }
    fun gridHeightPx(context: Context): Int { gridPlace(context); return gridHeight }
}

/** Portret: locul liber de sub fereastra PIP - un card gol, cat unul obisnuit. */
internal class DanPipSlotAdapter(private val emptyCard: (ViewGroup) -> RecyclerView.ViewHolder) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var shown = false
        set(value) {
            if (field == value) return
            field = value
            if (value) notifyItemInserted(0) else notifyItemRemoved(0)
        }

    override fun getItemCount() = if (shown) 1 else 0
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = emptyCard(parent).also { it.itemView.visibility = View.INVISIBLE }
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
}
