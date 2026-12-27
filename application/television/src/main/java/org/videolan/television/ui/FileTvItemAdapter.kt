package org.videolan.television.ui

import android.annotation.TargetApi
import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.databinding.ViewDataBinding
import androidx.fragment.app.Fragment
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.UPDATE_PAYLOAD
import org.videolan.resources.interfaces.FocusListener
import org.videolan.television.R
import org.videolan.television.databinding.MediaBrowserTvItemBinding
import org.videolan.television.databinding.MediaBrowserTvItemListBinding
import org.videolan.television.ui.browser.TvAdapterUtils
import org.videolan.tools.KEY_MEDIA_SEEN
import org.videolan.tools.Settings
import org.videolan.vlc.VlcMigrationHelper
import org.videolan.vlc.gui.DiffUtilAdapter
import org.videolan.vlc.gui.helpers.getBitmapFromDrawable
import org.videolan.vlc.gui.helpers.getMediaIconDrawable
import org.videolan.vlc.gui.view.FastScroller
import org.videolan.vlc.interfaces.IEventsHandler
import org.videolan.vlc.util.generateResolutionClass

/** Dan (2026-11-25): durata maririi cardului cu focus in file manager (carduri mari); pasul de navigare tinand
 * apasat asteapta cel putin atat, ca marirea sa se vada la fiecare pas (BaseBrowserTvFragment). */
const val DAN_FM_ZOOM_MS = 150L

/** Dan (2026-11-25): durata centrarii animate a listei in file manager (carduri mari), in loc de ~0,25-0,5 s. */
const val DAN_FM_CENTER_MS = 200

class FileTvItemAdapter(private val eventsHandler: IEventsHandler<MediaLibraryItem>, var itemSize: Int, private val showProtocol: Boolean, private var inGrid: Boolean = true) : DiffUtilAdapter<MediaWrapper, MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding>>(), FastScroller.SeparatedAdapter, TvItemAdapter {

    override fun submitList(pagedList: Any?) {
        if (pagedList is List<*>) {
            @Suppress("UNCHECKED_CAST")
            update(pagedList as List<MediaWrapper>)
        }
    }

    /** Dan (2026-11-26): lista folderului e EFECTIV in adaptor (diferenta se calculeaza in fundal) - aici porneste preincarcarea. */
    var danOnUpdateFinished: (() -> Unit)? = null
    override fun onUpdateFinished() {
        super.onUpdateFinished()
        danOnUpdateFinished?.invoke()
    }

    /*
     * Dan (2026-11-27): FOCUSUL din file manager - vezi danFocusOutline (pata de selectie). Istoric: contur verde desenat
     * PESTE marginile cardului, aparut instant. Fara marire, fara animatie, fara suprapunere peste vecini.
     * Din 27.11 si lista (MediaItemTVListViewHolder) foloseste aceeasi selectie.
     */

    /*
     * Dan (2026-11-27): SELECTIA (carduri mari SI lista) = PATA de culoare PESTE card, de forma cardului
     * (colturi 3 dp), culoarea de acum (dan_green - se va schimba din teme), transparenta 80% (se vede 20%).
     * Fara contur, fara marire, fara animatie: apare/dispare instant.
     */
    private fun danFocusOutline(container: FocusableConstraintLayout, hasFocus: Boolean) {
        container.animate().cancel()
        container.scaleX = 1f; container.scaleY = 1f; container.translationZ = 0f
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            container.foreground = if (hasFocus) (android.graphics.drawable.GradientDrawable().apply {
                val d = container.resources.displayMetrics.density
                val green = androidx.core.content.ContextCompat.getColor(container.context, org.videolan.resources.R.color.dan_green)
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(green, 51))   // 20% din 255 (transparenta 80%)
                cornerRadius = 3f * d   // raza cardului (tv_card_background, 3 dp)
            }) else null   // obiect propriu pe fiecare card (grila si lista au marimi diferite)
        }
        (container.background as? android.graphics.drawable.TransitionDrawable)?.let {
            if (hasFocus) it.startTransition(0) else it.resetTransition()
        }
    }

    override var focusNext = -1
    override fun displaySwitch(inGrid: Boolean) {
        this.inGrid = inGrid
    }

    private val defaultCover: BitmapDrawable?
    private var focusListener: FocusListener? = null
    private var seenMediaMarkerVisible: Boolean  =true

    init {
        val ctx = when (eventsHandler) {
            is Context -> eventsHandler
            is Fragment -> eventsHandler.context
            else -> null
        }
        defaultCover = ctx?.let { BitmapDrawable(it.resources, getBitmapFromDrawable(it, R.drawable.ic_unknown_big)) }
        seenMediaMarkerVisible = ctx?.let { Settings.getInstance(it).getBoolean(KEY_MEDIA_SEEN, true) } ?: true
    }

    @Suppress("UNCHECKED_CAST")
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding> {
        val inflater = LayoutInflater.from(parent.context)
        return if (inGrid)
            MediaItemTVViewHolder(MediaBrowserTvItemBinding.inflate(inflater, parent, false), eventsHandler, showProtocol) as MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding>
        else
            MediaItemTVListViewHolder(MediaBrowserTvItemListBinding.inflate(inflater, parent, false), eventsHandler, showProtocol) as MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding>
    }

    override fun getItemViewType(position: Int): Int {
        return if (inGrid) 0 else 1
    }

    override fun onBindViewHolder(holder: MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding>, position: Int) {
        if (position >= itemCount) return
        val item = getItem(position)
        holder.setItem(item)
        holder.binding.executePendingBindings()
        if (position == focusNext) {
            holder.binding.root.requestFocus()
            focusNext = -1
        }
    }

    override fun onBindViewHolder(holder: MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding>, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNullOrEmpty()) onBindViewHolder(holder, position)
        else for (payload in payloads) {
            when (holder.binding) {
                is MediaBrowserTvItemBinding -> if (payload is String) (holder.binding as MediaBrowserTvItemBinding).description =  payload else onBindViewHolder(holder, position)
                is MediaBrowserTvItemListBinding -> if (payload is String) (holder.binding as MediaBrowserTvItemListBinding).description = payload else onBindViewHolder(holder, position)
            }

        }
    }

    override fun onViewRecycled(holder: MediaTvItemAdapter.AbstractMediaItemViewHolder<ViewDataBinding>) {
        super.onViewRecycled(holder)
        holder.recycle()
    }

    override fun hasSections() = true

    override fun setOnFocusChangeListener(focusListener: FocusListener?) {
        this.focusListener = focusListener
    }

    override fun createCB(): DiffCallback<MediaWrapper> = object : DiffCallback<MediaWrapper>() {
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) = try {
            oldList[oldItemPosition] == newList[newItemPosition]
        } catch (e: IndexOutOfBoundsException) {
            false
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            return oldList[oldItemPosition].description == newList[newItemPosition].description
                    && oldList[oldItemPosition].title == newList[newItemPosition].title
        }

        override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int) = arrayListOf(UPDATE_PAYLOAD)
    }

    private fun getProtocol(media: MediaWrapper) = if (media.type != MediaWrapper.TYPE_DIR) null else media.uri.scheme

    // Dan: titlul nativ (item.title) are extensia scoasa la parsare (TitleAnalyzer.cpp, nativ,
    // peste tot in aplicatie). Aici, DOAR in file manager, o adaugam inapoi, luata direct din
    // calea fisierului - nu atinge titlul nativ/salvat, deci nu afecteaza History/cautare/altundeva.
    // Foldere (TYPE_DIR) raman fara extensie adaugata.
    private fun titleWithExtension(item: MediaLibraryItem?): String? {
        if (item !is MediaWrapper || item.type == MediaWrapper.TYPE_DIR) return null
        val ext = item.uri.lastPathSegment?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() }
        // Dan (2026-12-19): titlul poate avea deja extensia (regula VLC pastreaza numele intreg la disc/folder sau
        // titlu propriu - ex. ISO) -> nu o mai adaugam a doua oara ("DVD5.iso.iso"). Titlul nu se schimba.
        return ext?.let { if (item.title?.endsWith(".$it", ignoreCase = true) == true) item.title else "${item.title}.$it" }
    }

    @RequiresApi(Build.VERSION_CODES.M)
    inner class MediaItemTVViewHolder(
            binding: MediaBrowserTvItemBinding,
            @Suppress("UNUSED_PARAMETER") eventsHandler0: IEventsHandler<MediaLibraryItem>,
            @Suppress("UNUSED_PARAMETER") showProtocol0: Boolean
    ) : MediaTvItemAdapter.AbstractMediaItemViewHolder<MediaBrowserTvItemBinding>(binding)
    {
        // Dan (2026-12-01): rama vine din rezerva COMUNA a file managerului - poate fi construita in alt folder. Tot ce
        // tine de folder (lista, clic, focus, protocol) se ia de la folderul in care e afisata ACUM.
        private val cur: FileTvItemAdapter get() = (bindingAdapter as? FileTvItemAdapter) ?: this@FileTvItemAdapter
        override val eventsHandler: IEventsHandler<MediaLibraryItem> get() = cur.eventsHandler
        private val showProtocol: Boolean get() = cur.showProtocol

        override fun getItem(layoutPosition: Int) = cur.getItem(layoutPosition)

        override fun getView() = binding.container

        init {
            binding.holder = this
            binding.isPresent = true
            binding.scaleType = ImageView.ScaleType.CENTER_INSIDE
            defaultCover?.let { binding.cover = it }
            if (AndroidUtil.isMarshMallowOrLater)
                itemView.setOnContextClickListener { v ->
                    onMoreClick(v)
                    true
                }
            binding.container.layoutParams.width = itemSize
            // Dan (2026-12-01): grila mare - TOATA casuta (poza / cartonasul / simbolul folderului) la 85% din latimea
            // cardului, centrata; insignele si textul raman legate de ea.
            (binding.mediaCover.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)?.matchConstraintPercentWidth = 0.85f
            binding.container.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                binding.container.post {
                    // Dan (2026-11-27): carduri mari - focus = contur verde peste margini, instant, FARA marire/animatie
                    danFocusOutline(binding.container, hasFocus)
                    if (hasFocus && layoutPosition in cur.dataset.indices) {
                        eventsHandler.onItemFocused(binding.root, getItem(layoutPosition))
                        cur.focusListener?.onFocusChanged(layoutPosition)
                    }
                }
            }
            if (VlcMigrationHelper.isLolliPopOrLater) binding.container.clipToOutline = true
            // Dan (2026-11-27): carduri mari - fara caseta sub text (doar textul, fundal transparent, aceleasi colturi
            // de 3 dp pentru decupare) si fara umbra animata la focus (tv_recyclerview_item_pop)
            binding.container.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.TRANSPARENT)
                cornerRadius = 3 * binding.container.resources.displayMetrics.density
            }
            binding.container.stateListAnimator = null
            binding.container.elevation = 0f
            binding.showSeen = seenMediaMarkerVisible
        }

        override fun recycle() {
            defaultCover?.let { binding.cover = it }
            binding.title.text = ""
            binding.subtitle.text = ""
            binding.mediaCover.resetFade()
        }

        override fun setItem(item: MediaLibraryItem?) {
            // Dan (2026-12-01): latimea cardului si bifa "vazut" ale folderului curent (rama poate veni din alt folder)
            if (binding.container.layoutParams.width != cur.itemSize) { binding.container.layoutParams.width = cur.itemSize; binding.container.requestLayout() }
            binding.showSeen = cur.seenMediaMarkerVisible
            binding.item = item
            binding.titleOverride = titleWithExtension(item)
            var progress = 0
            var seen = 0L
            var description = item?.description
            var resolution = ""
            if (item is MediaWrapper) {
                if (item.type == MediaWrapper.TYPE_VIDEO) {
                    resolution = generateResolutionClass(item.width, item.height) ?: ""
                    description = when {
                        item.description?.isNotEmpty() == true -> item.description
                        item.time != 0L -> Tools.getProgressText(item)
                        item.time == 0L && item.length != 0L -> Tools.millisToString(item.length)
                        else -> ""

                    }
                    binding.badge = resolution
                    seen = item.seen
                    var max = 0

                    if (item.length > 0) {
                        val lastTime = item.displayTime
                        if (lastTime > 0) {
                            max = (item.length / 1000).toInt()
                            progress = (lastTime / 1000).toInt()
                        }
                    }
                    binding.max = max
                }
            }

            binding.progress = progress
            binding.isSquare = true
            binding.seen = seen
            binding.description = description
            if (showProtocol && item is MediaWrapper) binding.protocol = getProtocol(item)
            val cover = if (item is MediaWrapper) org.videolan.vlc.gui.helpers.danListCoverOrOriginal(binding.root.context, item) else defaultCover   /* Dan (2026-12-05): doar cele 4 miniaturi ale lui Dan din sursa comuna */
            cover?.let { binding.cover = it }
            binding.mlItemSeen.visibility = if (seen == 0L) View.GONE else View.VISIBLE
            binding.progressBar.visibility = if (progress <= 0L) View.GONE else View.VISIBLE
            binding.badgeTV.visibility = if (resolution.isBlank()) View.GONE else View.VISIBLE
        }

        override fun setCoverlay(selected: Boolean) {
        }
    }

    @TargetApi(Build.VERSION_CODES.M)
    inner class MediaItemTVListViewHolder(
            binding: MediaBrowserTvItemListBinding,
            @Suppress("UNUSED_PARAMETER") eventsHandler0: IEventsHandler<MediaLibraryItem>,
            @Suppress("UNUSED_PARAMETER") showProtocol0: Boolean
    ) : MediaTvItemAdapter.AbstractMediaItemViewHolder<MediaBrowserTvItemListBinding>(binding) {
        // Dan (2026-12-01): vezi MediaItemTVViewHolder - rama din rezerva comuna, folderul se ia la folosire
        private val cur: FileTvItemAdapter get() = (bindingAdapter as? FileTvItemAdapter) ?: this@FileTvItemAdapter
        override val eventsHandler: IEventsHandler<MediaLibraryItem> get() = cur.eventsHandler
        private val showProtocol: Boolean get() = cur.showProtocol

        override fun getItem(layoutPosition: Int) = cur.getItem(layoutPosition)

        override fun getView() = binding.container

        init {
            binding.holder = this
            binding.isPresent = true
            binding.scaleType = ImageView.ScaleType.CENTER_CROP   /* Dan (2026-12-05): modul lista umple patratul */
            defaultCover?.let { binding.cover = it }
            if (AndroidUtil.isMarshMallowOrLater)
                itemView.setOnContextClickListener { v ->
                    onMoreClick(v)
                    true
                }
//            binding.container.layoutParams.width = itemSize
            binding.container.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                // Dan (2026-11-27): randul din lista - aceeasi selectie ca la carduri (pata peste rand, fara animatie)
                danFocusOutline(binding.container, hasFocus)
                if (hasFocus && layoutPosition in cur.dataset.indices) {
                    eventsHandler.onItemFocused(binding.root, getItem(layoutPosition))
                    cur.focusListener?.onFocusChanged(layoutPosition)
                }
            }
            binding.container.clipToOutline = false   /* Dan (2026-12-05): randul din lista NU mai taie colturile (miniatura ramane dreapta) */
            // Dan (2026-11-27): fara culoarea de fundal animata si fara umbra la focus - doar pata
            binding.container.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.TRANSPARENT)
            }
            binding.container.stateListAnimator = null
            binding.container.elevation = 0f
            binding.showSeen = seenMediaMarkerVisible
        }

        override fun recycle() {
            defaultCover?.let { binding.cover = it }
            binding.title.text = ""
            binding.subtitle.text = ""
            binding.mediaCover.resetFade()
        }

        override fun setItem(item: MediaLibraryItem?) {
            binding.showSeen = cur.seenMediaMarkerVisible   // Dan (2026-12-01): al folderului curent
            binding.item = item
            binding.titleOverride = titleWithExtension(item)
            var isSquare = true
            var progress = 0
            var seen = 0L
            var description = item?.description
            var resolution = ""
            if (item is MediaWrapper) {
                if (item.type == MediaWrapper.TYPE_VIDEO) {
                    resolution = generateResolutionClass(item.width, item.height) ?: ""
                    isSquare = false
                    description = if (item.time == 0L) Tools.millisToString(item.length) else Tools.getProgressText(item)
                    binding.badge = resolution
                    seen = item.seen
                    var max = 0

                    if (item.length > 0) {
                        val lastTime = item.displayTime
                        if (lastTime > 0) {
                            max = (item.length / 1000).toInt()
                            progress = (lastTime / 1000).toInt()
                        }
                    }
                    binding.max = max
                }
            }

            binding.progress = progress
            binding.isSquare = isSquare
            binding.seen = seen
            binding.description = description
            if (showProtocol && item is MediaWrapper) binding.protocol = getProtocol(item)
            val cover = if (item is MediaWrapper) org.videolan.vlc.gui.helpers.danListCoverOrOriginal(binding.root.context, item) else defaultCover   /* Dan (2026-12-05): doar cele 4 miniaturi ale lui Dan din sursa comuna */
            cover?.let { binding.cover = it }
            binding.mlItemSeen.visibility = if (seen == 0L) View.GONE else View.VISIBLE
            binding.progressBar.visibility = if (progress <= 0L) View.GONE else View.VISIBLE
            binding.badgeTV.visibility = if (resolution.isBlank()) View.GONE else View.VISIBLE
        }

        override fun setCoverlay(selected: Boolean) {
        }
    }
}
