package org.videolan.television.ui.details

import android.annotation.TargetApi
import android.os.Build
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.constraintlayout.widget.ConstraintLayout
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.interfaces.FocusListener
import org.videolan.television.R
import org.videolan.television.databinding.ActivityMediaListTvItemBinding
import org.videolan.television.ui.TvFocusableAdapter
import org.videolan.television.ui.TvUtil
import org.videolan.tools.Settings
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.gui.DiffUtilAdapter
import org.videolan.vlc.gui.helpers.SelectorViewHolder
import org.videolan.vlc.gui.helpers.setupDpadClickable
import org.videolan.vlc.interfaces.ITVEventsHandler
import org.videolan.vlc.util.ModelsHelper.getDiscNumberString

class MediaListAdapter(private val type: Int, private val listener: ITVEventsHandler) : DiffUtilAdapter<MediaWrapper, MediaListAdapter.MediaListViewHolder>(), TvFocusableAdapter {

    private var focusListener: FocusListener? = null
    private var nowPlayingId = -1L
    private var positionToFocus = -1
    private var pendingInitialFocus = false

    override fun setOnFocusChangeListener(focusListener: FocusListener?) {
        this.focusListener = focusListener
    }

    fun setNowPlayingId(id: Long) {
        if (nowPlayingId == id) return
        val oldId = nowPlayingId
        nowPlayingId = id
        for (i in 0 until itemCount) {
            // Dan: pe liste mari (PagedList cu enablePlaceholders=true), pozitiile inca
            // neincarcate din DB sunt null - fara acest null-check crapa aici (NPE reprodus
            // pe playlist imens la intrare in ecran).
            val item = getItem(i) ?: continue
            if (item.id == oldId || item.id == id) notifyItemChanged(i)
        }
    }

    /**
     * Dan (2026-09-25): pozitia unei piese dupa id, sau -1 daca nu e in lista. Acelasi null-check
     * ca mai sus: pe liste mari, pozitiile neincarcate inca din baza de date sunt null.
     */
    fun getItemPosition(id: Long): Int {
        if (id == -1L) return -1
        for (i in 0 until itemCount) if (getItem(i)?.id == id) return i
        return -1
    }

    fun focusItem(position: Int) {
        positionToFocus = position
        if (position in 0 until itemCount) notifyItemChanged(position)
        else if (position == 0) pendingInitialFocus = true
    }

    /** Dan (2026-12-08): chemat dupa ce lista ceruta a fost aplicata pe ecran (update-ul e asincron - diff in fundal).
     *  Ecranul de playlist pune aici focusul pe piesa care se reda, ca butonul "du-ma la piesa care canta". */
    var danAfterUpdate: (() -> Unit)? = null
    /** Dan (2026-12-10): unde duce STANGA din rand (implicit lupa din XML; 0 = ca in XML). */
    var danLeftTarget: Int = 0

    override fun onUpdateFinished() {
        danAfterUpdate?.invoke()
        if (pendingInitialFocus && itemCount > 0) {
            pendingInitialFocus = false
            positionToFocus = 0
            // No need to notifyItemChanged here as it might trigger another bind cycle
            // and we are already in a post-update state. 
            // Instead, we let the next bind or an immediate request handle it.
            notifyItemChanged(0)
        }
    }


    var lastMovedItemFrom = -1
    var lastMovedItemTo = -1
    /**
     * Dan (2026-12-01): sacadarea la derulare in playlist. La fiecare schimbare de focus, butoanele randului pornesc o
     * animatie de 0,3 s; cat ruleaza, Android marcheaza randul "ocupat" (transient state). Tinand apasat, randul parasit
     * de focus iese de pe ecran inainte sa se termine animatia -> implicit (false) e ARUNCAT, iar fiecare rand care intra
     * pe ecran se construia de la zero (masurat pe Nokia: 84 refuzate / 91 construite in 18 s). Animatia se opreste,
     * butoanele se pun unde ajungea ea, randul intra in rezerva. Doar TV - pe telefon/tableta randul n-are animatii.
     */
    override fun onFailedToRecycleView(holder: MediaListViewHolder): Boolean {
        if (!Settings.device.isTv) return super.onFailedToRecycleView(holder)
        holder.danEndFadeNow()
        return true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaListViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = ActivityMediaListTvItemBinding.inflate(inflater, parent, false)
        DanTouchPlaylist.shrinkRow(binding)   // telefon/tableta; pe TV nu face nimic
        return MediaListViewHolder(binding, type)
    }

    /** Dan (2026-12-08): un rand din lista usoara (adresa "danlight://") a ajuns pe ecran - ecranul ii aduce datele complete. */
    var danLightBound: ((Long) -> Unit)? = null

    override fun onBindViewHolder(holder: MediaListViewHolder, position: Int) {
        val item = getItem(position)
        if (item.uri?.scheme == "danlight") danLightBound?.invoke(item.id)
        holder.binding.item = item
        holder.binding.holder = holder
        if (danLeftTarget != 0) holder.binding.itemSelector.nextFocusLeftId = danLeftTarget
        holder.binding.isNowPlaying = item.id == nowPlayingId
        // Dan (2026-11-27): HDR psihovizual - randul piesei inchis cu 50% cat e HDR
        // Dan (2026-12-21): griul inchis al ferestrei "Adaugare server" (fara legatura cu butoanele, deocamdata)
        // Dan (2026-12-25): FARA efectele temei (gradient / transparenta) - culoarea plina din "Culoare meniuri"
        holder.binding.container.context.let { c -> holder.binding.container.background =
                android.graphics.drawable.ColorDrawable(org.videolan.television.ui.DanButtonTheme.rowBgColor(c)) }
        // Dan (2026-11-27): HDR psihovizual - titlul portocaliu (piesa care canta) inchis 40%, selectia alba a
        // randului cu 40% mai transparenta. Legarea (culoarea titlului) se executa intai, apoi se suprascrie.
        // Dan (2026-12-08): numarul si subtitlul INAINTE de executePendingBindings - altfel apareau abia la cadrul urmator
        // (primul cadru al listei arata "0" pe toate randurile).
        holder.binding.number = position + 1
        holder.binding.subtitle = if (item.getDiscNumberString() != null) "${item.artistName} · ${item.getDiscNumberString()}" else item.artistName
        holder.binding.executePendingBindings()
        if (org.videolan.vlc.util.DanHdrUi.isDark() && item.id == nowPlayingId)
            holder.binding.title.setTextColor(org.videolan.vlc.util.DanHdrUi.dim(
                    androidx.core.content.ContextCompat.getColor(holder.binding.title.context, org.videolan.resources.R.color.orange500), 0.6f))
        holder.binding.itemSelector.background?.mutate()?.alpha = if (org.videolan.vlc.util.DanHdrUi.isDark()) 153 else 255

        val moveVisibility = if (type == MediaLibraryItem.TYPE_ALBUM) View.GONE else View.VISIBLE
        holder.binding.itemMoveDown.visibility = if (moveVisibility == View.VISIBLE && position == itemCount - 1) View.INVISIBLE else moveVisibility
        holder.binding.itemMoveUp.visibility = if (moveVisibility == View.VISIBLE && position == 0) View.INVISIBLE else moveVisibility
        if (DanTouchPlaylist.phonePortrait(holder.itemView.context)) {   // doar telefon, portret
            holder.binding.itemMoveUp.visibility = View.GONE
            holder.binding.itemMoveDown.visibility = View.GONE
        }
        holder.binding.itemRemove.visibility = moveVisibility
        holder.binding.itemSelector.contentDescription = holder.binding.itemSelector.context.getString(R.string.play_media, item.title)
        if (type == MediaLibraryItem.TYPE_ALBUM) (holder.binding.itemAddPlaylist.layoutParams as ConstraintLayout.LayoutParams).marginEnd = 0

        if (position == positionToFocus) {
            holder.binding.itemSelector.requestFocus()
            positionToFocus = -1
        }
    }

    override fun detectMoves() = true

    override fun createCB(): DiffCallback<MediaWrapper> {
        return object : DiffCallback<MediaWrapper>() {
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (newItemPosition == lastMovedItemFrom) {
                    lastMovedItemFrom = -1
                    return false
                }
                if (newItemPosition == lastMovedItemTo) {
                    lastMovedItemTo = -1
                    return false
                }
                // Dan (2026-12-08): rand usor -> rand complet (aceeasi piesa) = continut diferit -> se reface (miniatura)
                if (oldList.getOrNull(oldItemPosition)?.uri?.scheme == "danlight"
                        && newList.getOrNull(newItemPosition)?.uri?.scheme != "danlight") return false
                // Dan: acelasi motiv - placeholder null pe liste mari inca neincarcate din DB.
                return oldList.getOrNull(oldItemPosition)?.length == newList.getOrNull(newItemPosition)?.length
            }
        }
    }

    @TargetApi(Build.VERSION_CODES.M)
    inner class MediaListViewHolder(binding: ActivityMediaListTvItemBinding, @Suppress("UNUSED_PARAMETER") type: Int) : SelectorViewHolder<ActivityMediaListTvItemBinding>(binding) {

        // Dan (2026-12-01): pastrate pe rand ca sa poata fi oprite in onFailedToRecycleView (vezi acolo)
        private val fadableViews = arrayOf(binding.itemMoveDown, binding.itemMoveUp, binding.itemAddPlaylist, binding.itemInsertNext, binding.itemAppend, binding.itemSelector, binding.itemRemove)

        /**
         * Dan (2026-12-01): rand iesit de pe ecran cu animatia butoanelor inca pornita (focusul tocmai a plecat de
         * pe el) - animatia se opreste si butoanele se pun direct unde ajungea ea (acelasi calcul ca in
         * focusChangeListener: vizibile doar pe randul cu focus, iconita de redare doar pe selectorul cu focus).
         */
        fun danEndFadeNow() {
            val rowFocus = binding.root.hasFocus()
            fadableViews.forEach { it.animate().cancel(); it.alpha = if (rowFocus) 1f else 0f }
            binding.itemPlay.animate().cancel()
            binding.itemPlay.alpha = if (binding.itemSelector.hasFocus()) 1f else 0f
        }

        init {
            if (Settings.device.isTv) {
                val focusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                    val alpha = if (!hasFocus) 0f else 1f
                    fadableViews.forEach { it.animate().alpha(alpha) }

                    val playAlpha = if (v == binding.itemSelector && hasFocus) 1f else 0f
                    binding.itemPlay.animate().alpha(playAlpha)
                    if (hasFocus) {
                        listener.onFocusChanged(getItem(layoutPosition))
                        focusListener?.onFocusChanged(layoutPosition)
                    }

                }

                fadableViews.forEach {
                    it.onFocusChangeListener = focusChangeListener
                }
                binding.itemPlay.onFocusChangeListener = focusChangeListener
            } else {
                // Pe touch nu exista "randul focusat" din D-pad, deci butoanele nu mai pot fi
                // aratate/ascunse pe baza de focus - raman vizibile permanent, la fel ca optiunile
                // aratate pe randul activ din TV. Toate cele 7 view-uri au focusableInTouchMode
                // in XML (pentru navigarea D-pad), ceea ce declanseaza View.onTouchEvent
                // (ACTION_UP): prima atingere doar cere focus in loc de click, a doua executa
                // click-ul. setupDpadClickable() scoate focusabilitatea pe toate, ca sa ramana
                // doar click nativ simplu, fara nicio interceptare/simulare de eveniment.
                binding.itemSelector.setupDpadClickable(*fadableViews, binding.itemPlay)
            }

            // Dan: apasare lunga pe piesa din playlist -> acelasi ecran de detalii folosit peste
            // tot in aplicatie (nu meniul filtrat la 2 actiuni al cardului de istoric - fromHistory
            // ramane false). Aditiv, nu atinge butoanele inline existente (Play/Muta/Sterge/Adauga).
            binding.itemSelector.setOnLongClickListener { v ->
                // Dan (2026-12-20): din playlist izolat -> si playlistul + pozitia ("Redare de la inceput" = playlistul)
                val listId = (v.context as? MediaListActivity)?.danIsolatedListId() ?: -1L
                TvUtil.showMediaDetail(v.context, getItem(layoutPosition), false, listId, layoutPosition)
                true
            }
        }

        fun onClickPlay(v: View) {
            listener.onClickPlay(v, layoutPosition)
        }

        fun onClickMoveDown(v: View) {
            lastMovedItemFrom = layoutPosition
            lastMovedItemTo = layoutPosition + 1
            if (BuildConfig.DEBUG) Log.d("MediaListAdapter", "From $lastMovedItemFrom to $lastMovedItemTo")
            listener.onClickMoveDown(v, layoutPosition)
        }

        fun onClickMoveUp(v: View) {
            lastMovedItemFrom = layoutPosition
            lastMovedItemTo = layoutPosition - 1
            if (BuildConfig.DEBUG) Log.d("MediaListAdapter", "From $lastMovedItemFrom to $lastMovedItemTo")
            listener.onClickMoveUp(v, layoutPosition)
        }

        fun onClickAppend(v: View) {
            listener.onClickAppend(v, layoutPosition)
        }

        fun onClickAddToPlaylist(v: View) {
            listener.onClickAddToPlaylist(v, layoutPosition)
        }

        fun onClickRemove(v: View) {
            listener.onClickRemove(v, layoutPosition)
        }

        fun onClickPlayNext(v: View) {
            listener.onClickPlayNext(v, layoutPosition)
        }
    }
}