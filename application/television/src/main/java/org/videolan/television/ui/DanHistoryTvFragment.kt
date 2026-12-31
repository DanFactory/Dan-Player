/*
 * Dan player
 * Copyright (C) 2026 Daniel Iorga
 *
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 */

package org.videolan.television.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.graphics.drawable.toDrawable
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.Playlist
import org.videolan.medialibrary.media.DummyItem
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.television.R
import org.videolan.television.ui.browser.TVActivity
import org.videolan.television.ui.browser.VerticalGridActivity
import org.videolan.television.ui.preferences.PreferencesActivity
import org.videolan.television.viewmodel.MainTvModel
import org.videolan.television.viewmodel.MainTvModel.Companion.getMainTvModel
import org.videolan.tools.BitmapCache
import org.videolan.tools.Settings
import org.videolan.tools.dp
import org.videolan.tools.putSingle
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.browser.FilePickerActivity
import org.videolan.vlc.gui.browser.KEY_PICKER_TYPE
import org.videolan.vlc.providers.PickerType
import org.videolan.medialibrary.EventTools
import org.videolan.tools.KEY_DAN_IMAGES_ENABLED
import org.videolan.vlc.gui.helpers.danGenericCardRes
import org.videolan.vlc.gui.helpers.getTvIconRes
import org.videolan.vlc.gui.helpers.setupDpadClickable
import org.videolan.vlc.util.DanHistoryThumbs
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaylistManager
import org.videolan.vlc.reloadLibrary
import org.videolan.vlc.util.FileUtils
import java.io.File
import java.io.FileOutputStream

import org.videolan.vlc.gui.browser.EXTRA_MRL
import org.videolan.libvlc.util.AndroidUtil
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.gui.view.MiniVisualizer
import org.videolan.television.ui.audioplayer.AudioPlayerActivity
import org.videolan.vlc.gui.video.VideoPlayerActivity

/**
 * Dan (2026-09-26): randul History, intr-un SINGUR loc, folosit de ambele ecrane care il arata -
 * Home (DanTvFragment) si Plus (PlusTvFragment). Inainte traia doar in Home; cand Dan a cerut
 * acelasi rand si pe Plus, alegerea a fost intre a-l copia si a-l face unul singur. S-a ales unul
 * singur, ca o reparatie sa nu trebuiasca facuta in doua locuri - zona asta a fost reglata mult
 * (cardurile de sub fereastra PIP, estomparea titlurilor, modul "Sageti", focusul initial) si o
 * copie ar fi ramas in urma la prima modificare.
 *
 * Ce e specific unui ecran ramane in ecran: aici sunt doar randul History si regulile lui.
 */
abstract class DanHistoryTvFragment : Fragment() {

    protected lateinit var model: MainTvModel
    protected var historyList: RecyclerView? = null
    protected lateinit var historyAdapter: HistoryAdapter
    // Focus explicit pe primul card din History, o singură dată, la prima listă nevidă -
    // independent de poziționarea browse_list.
    protected var initialHistoryFocusApplied = false


    /**
     * Dan (2026-09-20, corectat): fereastra PIP sta peste PRIMUL CARD DE PE ECRAN, nu peste
     * primul din lista - deci un card fantoma pe pozitia 0 nu ajuta cand lista e derulata.
     * In schimb, cat timp fereastra e deschisa, randul primeste in stanga un spatiu suplimentar
     * exact cat o celula, iar continutul e TAIAT la marginea lui (clipToPadding), deci nicio
     * piesa nu intra sub fereastra, nici in repaus, nici la derulare. La inchidere se revine.
     */

    /**
     * Dan (2026-11-27): in LANDSCAPE textul "Acum se reda" nu mai merge pana la marginile ecranului - zona
     * lui = latimea celor 3 carduri History centrate (marginea primului -> marginea celui de-al treilea).
     */
    protected fun danLimitNowPlayingWidth(title: TextView) {
        DanTouchGrid.limitNowPlayingPortrait(title)   // Dan (2026-12-29): telefon/tableta, portret
        DanTouchGrid.placeNowPlayingPortrait(title)
        if (resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) return
        val ctx = requireContext()
        val span = 2 * HistoryRowMetrics.cellWidthPx(ctx) + HistoryRowMetrics.cardWidthPx(ctx)
        val used = resources.getDimensionPixelSize(R.dimen.dan_now_playing_visualizer_size) +
                resources.getDimensionPixelSize(R.dimen.dan_now_playing_title_margin_start) +
                2 * resources.getDimensionPixelSize(R.dimen.dan_now_playing_container_padding)
        if (span > used) title.maxWidth = span - used
    }

    /** Dan (2026-11-27): cardul History focusat acum isi reia conturul (inchis/normal) la schimbarea HDR. */
    protected fun danRefreshFocusedHistoryBorder() {
        val list = historyList ?: return
        val ctx = context ?: return
        for (i in 0 until list.childCount) {
            val border = list.getChildAt(i).findViewById<View>(R.id.focus_border) ?: continue
            if (border.visibility == View.VISIBLE) border.background = org.videolan.vlc.util.DanHdrUi.dim(
                    androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.dan_card_focus_border), org.videolan.vlc.util.DanHdrUi.SELECTION)
            if (border.visibility == View.VISIBLE) DanButtonTheme.tintButtonFocus(ctx, border)   // Dan (2026-12-22): + "Focus"; (2026-12-18): tema albastra
        }
    }

    /**
     * Dan (2026-09-20): cardul acoperit de fereastra PIP se ascunde COMPLET (imagine si text) -
     * altfel textul lui, aflat sub imagine, iesea de sub banda ferestrei. Se compara dreptunghiul
     * fiecarui card vizibil cu cel al ferestrei. Cand fereastra se inchide, totul revine.
     */
    /**
     * Dan (2026-09-20): cardul cu FOCUS nu are voie sa ramana in zona ferestrei PIP. Paddingul
     * singur nu ajunge: la apasare CONTINUA pe directie, lista deruleaza rapid si focusul se
     * opreste pe cardul care se nimereste, inclusiv sub fereastra. Aici, dupa fiecare schimbare
     * de focus, daca View-ul cu focus intra in zona ferestrei, lista mai deruleaza exact cat
     * trebuie ca el sa iasa complet din ea.
     * Se aplica DOAR cat timp fereastra e deschisa; cand va exista "pozitia unica" (focus chiar
     * pe fereastra), aceasta regula va fi legata de mod.
     */
    /* Dan (2026-09-21), metoda B: focusul nu se mai impinge afara din zona ferestrei. */
    private fun keepFocusOutOfPip(historyList: RecyclerView) {}

    protected fun updateHistoryCoveredCards(historyList: RecyclerView) {
        // Dan (2026-09-22): un card se ascunde DOAR cand e acoperit COMPLET de fereastra, si
        // reapare instant cand iese de sub ea. Amandoua prin alfa, deci un singur cadru (~16ms):
        // alfa nu declanseaza masurare, asezare sau reincarcarea pozei, deci nu poate provoca
        // albul de la legarea cardurilor.
        // De ce se compara IMAGINEA cardului si nu celula: celula (564x393) e mai mare decat
        // fereastra (520x352), deci n-ar fi niciodata acoperita complet si regula n-ar porni
        // niciodata. Imaginea (508x288) incape complet.
        // Acoperire completa inseamna ca oricum nu se vedea nimic din card - deci ascunderea lui
        // nu poate lasa o zona alba, problema care a stricat toate variantele anterioare.
        val popupRect = PlaybackService.instance?.takeIf { it.isPlayingPopup }?.getPopupScreenRect()
        val imgRect = android.graphics.Rect()
        for (i in 0 until historyList.childCount) {
            val child = historyList.getChildAt(i) ?: continue
            if (popupRect == null) {
                child.alpha = 1f
                // Dan (2026-09-22, fix regresie): fara asta, titlurile stinse de regula dupa
                // directie ramaneau stinse dupa inchiderea ferestrei - se reseta doar cardul.
                child.findViewById<View>(R.id.history_title)?.alpha = 1f
                continue
            }
            val image = child.findViewById<View>(R.id.card_container)
            if (image == null || !image.getGlobalVisibleRect(imgRect)) {
                child.alpha = 1f
                child.findViewById<View>(R.id.history_title)?.alpha = 1f
                continue
            }
            child.alpha = if (popupRect.contains(imgRect)) 0f else 1f
            updateHistoryTitleAlpha(child, imgRect, popupRect)
        }
    }

    /**
     * Dan (2026-09-22): TITLUL cardului are regula lui, dupa DIRECTIE - asa cerute amandoua:
     *   - cardul INTRA sub fereastra  -> textul dispare de la prima atingere;
     *   - cardul IESE de sub fereastra -> textul reapare abia cand aproape a iesit complet.
     * Cu praguri simple cele doua s-ar contrazice intre 0 si 20% si textul ar palpai; tinand cont
     * de sensul in care se schimba suprapunerea, nu exista banda de conflict.
     * Se retine ultima suprapunere per card, dupa pozitia lui in lista.
     */
    private val historyTitleOverlap = HashMap<Int, Int>()

    private fun updateHistoryTitleAlpha(child: View, imgRect: android.graphics.Rect,
                                        popupRect: android.graphics.Rect) {
        val title = child.findViewById<View>(R.id.history_title) ?: return
        val pos = (child.parent as? RecyclerView)?.getChildAdapterPosition(child) ?: return
        val inter = android.graphics.Rect(popupRect)
        val overlap = if (inter.intersect(imgRect)) inter.width() else 0
        val previous = historyTitleOverlap.put(pos, overlap) ?: 0
        val width = imgRect.width().coerceAtLeast(1)
        title.alpha = when {
            overlap == 0 -> 1f                                   // complet afara
            overlap >= previous -> 0f                            // intra sub fereastra
            overlap * 100 / width <= TITLE_SHOW_PERCENT -> 1f    // iese, aproape complet
            else -> 0f
        }
    }

    private fun updateHistoryCoveredCardsVechi(historyList: RecyclerView) {
        val popupRect = PlaybackService.instance?.takeIf { it.isPlayingPopup }?.getPopupScreenRect()
        val cardRect = android.graphics.Rect()
        for (i in 0 until historyList.childCount) {
            val child = historyList.getChildAt(i) ?: continue
            if (popupRect == null) {
                child.alpha = 1f
                continue
            }
            child.getGlobalVisibleRect(cardRect)
            val hide = android.graphics.Rect.intersects(popupRect, cardRect)
            child.alpha = if (hide) 0f else 1f
        }
    }

    protected fun applyPipGap(historyList: RecyclerView, pipOpenOverride: Boolean? = null) {
        danPipSlot?.let {   // Dan (2026-12-29): telefon/tableta, portret; pe TV null
            DanTouchGrid.pipSlot(historyList, it, pipOpenOverride ?: (PlaybackService.instance?.isPlayingPopup == true))
            return
        }
        if (resources.configuration.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE) return
        val basePadding = HistoryRowMetrics.listStartPaddingPx(requireContext())
        if (basePadding <= 0) return
        // Dan (fix): starea vine de la observator cand exista - la inchidere, isPlayingPopup e
        // inca true in momentul in care isInPiPMode devine false (referinta la fereastra se
        // sterge dupa), deci interogarea directa lasa golul agatat: ramaneau doar 2 carduri.
        val pipOpen = pipOpenOverride ?: (PlaybackService.instance?.isPlayingPopup == true)
        val extra = if (pipOpen) HistoryRowMetrics.cellWidthPx(requireContext()) else 0
        // Dan (2026-12-23): modul "Sageti" scos din cod - fara taiere la margini (modul normal, ca pana acum).
        historyList.clipBounds = null
        historyList.clipToPadding = false
        if (DanFocusDiag.ON) DanFocusDiag.d("APPLY_GAP pipOpen=$pipOpen padL ${historyList.paddingLeft} -> ${basePadding + extra} focus=${DanFocusDiag.view(historyList.findFocus())}")   // DAN_FOCUSDIAG
        // Dan (2026-12-18, bug "cardul redat sub PIP"): golul se pune cu focusul pe un card din rand -> Android tinea
        // cardul cu focus pe loc (sub fereastra) si randul nu mai parea "la inceput", deci nu se mai readucea. Daca randul
        // ERA la inceput inainte de gol, se readuce la inceput imediat dupa. Doar la deschiderea ferestrei.
        val danWasAtStart = extra > 0 && !historyList.canScrollHorizontally(-1)
        historyList.setPadding(basePadding + extra, historyList.paddingTop,
                historyList.paddingEnd, historyList.paddingBottom)
        if (danWasAtStart) {
            if (DanFocusDiag.ON) DanFocusDiag.d("APPLY_GAP randul era la inceput -> scrollToPosition(0)")   // DAN_FOCUSDIAG
            historyList.scrollToPosition(0)
        }
    }

    /** Dan (2026-12-29): DOAR telefon/tableta in portret - locul ferestrei PIP din lista; pe TV null */
    private var danPipSlot: DanPipSlotAdapter? = null

    data class HistoryEntry(val media: MediaWrapper, val playlistId: Long, val playlistName: String, val thumbMedia: MediaWrapper? = null)

    /** Dan (2026-12-01): identitatea unui card History (playlist dupa id, altfel media dupa id / adresa). */
    private fun danHistoryKey(e: HistoryEntry): String =
            if (e.playlistId > 0L) "p:${e.playlistId}" else if (e.media.id > 0L) "m:${e.media.id}" else "u:${e.media.uri}"

    inner class HistoryAdapter(private val onClick: (MediaWrapper) -> Unit) : ListAdapter<HistoryEntry, HistoryAdapter.ViewHolder>(HistoryDiffCallback()) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.dan_card_history, parent, false)
            if (DanTouchGrid.isGrid(parent.context)) DanTouchGrid.shrinkCard(view)   // Dan (2026-12-29): telefon/tableta, cate 2 pe rand
            return ViewHolder(view)
        }

        /** Dan (2026-11-29): "Derulare" = Alternativ -> titlul prin DanTitleScroller (nu rescrie titlul cardului care
         *  se deruleaza, cand e legat din nou pentru poza); Original / Oprit -> exact ca inainte. */
        private fun danSetCardTitle(tv: TextView, text: CharSequence) {
            if (DanTitleScroller.mode(tv.context) == DanTitleScroller.MODE_ALT)
                DanTitleScroller.setTitle(tv, text)
            else tv.text = text
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val entry = getItem(position)
            val media = entry.media
            // Dan (2026-09-20, fix confirmat pe log): View-urile reciclate pastrau alfa 0 pusa de
            // regula "cardul acoperit de fereastra PIP se ascunde". Daca dupa reciclare nu urma o
            // derulare, nimic nu o mai reseta si cardul ramanea invizibil. Alfa corecta se
            // recalculeaza oricum imediat dupa, in updateHistoryCoveredCards().
            holder.itemView.alpha = 1f
            // Dan (2026-09-22, fix regresie): acelasi motiv pentru titlu - un View reciclat putea
            // veni cu titlul stins de regula de sub fereastra si ramanea asa.
            holder.title.alpha = 1f
            if (entry.playlistId > 0L) {
                danSetCardTitle(holder.title, "Playlist \"${entry.playlistName}\"")
                // Dan: fundal roz transparent pe numele cardurilor de playlist - ca sa se
                // sesizeze dintr-o privire care card e playlist, fata de fundalul alb transparent
                // obisnuit al cardurilor normale.
                holder.title.setBackgroundResource(R.drawable.dan_text_bg_rounded_playlist)
            } else {
                danSetCardTitle(holder.title, historyCardTitle(media))
                holder.title.setBackgroundResource(R.drawable.dan_text_bg_rounded)
            }
            // Dan (2026-11-28): "Derulare alternativa" - titlul pregatit la legare (nu la focus), ca prima derulare
            // sa nu fie brusca; Original -> textul derulant original; Oprit (implicit, 29.11) -> pe loc, taiat cu "...".
            when (DanTitleScroller.mode(holder.itemView.context)) {
                DanTitleScroller.MODE_ALT -> DanTitleScroller.prepare(holder.title)
                DanTitleScroller.MODE_ORIGINAL -> DanTitleScroller.restoreOriginal(holder.title)
                else -> DanTitleScroller.setStill(holder.title)
            }
            // Dan (2026-11-23): poza cardului vine din nivelul PROPRIU al randului History
            // (DanHistoryThumbs, latimea din Setari -> Video -> "Rezolutie carduri"), independent
            // de file manager / playlist.
            bindHistoryThumb(holder, entry)
            holder.itemView.setOnClickListener {
                if (entry.playlistId > 0L) {
                    TvUtil.armPlaylistAutoPiP(requireContext(), entry.thumbMedia)
                    MediaUtils.openPlaylist(requireContext(), entry.playlistId, 0, resumeLast = true)   // Dan (2026-12-12): de la ultima piesa salvata
                } else onClick(media)
            }
            holder.itemView.setOnLongClickListener { v ->
                TvUtil.showMediaDetail(v.context, media, true)
                true
            }

            holder.itemView.setupDpadClickable(onFocus = { hasFocus ->
                // Dan (2026-11-29): "Derulare" - Alternativ -> titlul pe bucati (DanTitleScroller); Original -> textul
                // derulant original, neatins; Oprit -> nimic, titlul sta pe loc.
                when (DanTitleScroller.mode(holder.itemView.context)) {
                    DanTitleScroller.MODE_ALT ->
                        if (hasFocus) DanTitleScroller.start(holder.title) else DanTitleScroller.stop(holder.title)
                    DanTitleScroller.MODE_ORIGINAL -> holder.title.isSelected = hasFocus
                    else -> {}
                }
                // Dan (2026-11-27): HDR psihovizual - selectia (conturul) inchisa cu 30% cat e HDR
                if (hasFocus) holder.focusBorder.background = org.videolan.vlc.util.DanHdrUi.dim(
                        androidx.core.content.ContextCompat.getDrawable(holder.itemView.context, R.drawable.dan_card_focus_border), org.videolan.vlc.util.DanHdrUi.SELECTION)
                if (hasFocus) DanButtonTheme.tintButtonFocus(holder.itemView.context, holder.focusBorder)   // Dan (2026-12-22): + "Focus"; (2026-12-18): tema albastra - selectia bleu
                holder.focusBorder.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                holder.itemView.z = if (hasFocus) 20f else 0f
            })
            if (!Settings.device.isTv) holder.focusBorder.visibility = View.INVISIBLE
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.history_title)
            val thumbnail: ImageView = view.findViewById(R.id.history_thumbnail)
            val focusBorder: View = view.findViewById(R.id.focus_border)
            val playlistMark: View = view.findViewById(R.id.playlist_mark)
            // Dan (2026-11-23): cheia elementului a carui POZA (nu pictograma generica) e afisata
            // acum pe card - la o noua legare a ACELUIASI card, poza ramane pana vine una mai buna.
            // Dan (2026-12-30): poza unui playlist ("p:") -> semnul auriu din colt; cardul generic il are deja desenat
            var shownKey: String? = null
                set(value) {
                    field = value
                    playlistMark.visibility = if (Settings.device.isTv && value?.startsWith("p:") == true) View.VISIBLE else View.GONE
                }
        }
    }

    /* Dan (2026-11-23): id-urile (film sau piesa-sursa a unui playlist) ale caror carduri asteapta
     * poza bibliotecii. La orice eveniment "poza gata" (chiar si al altui fisier - evenimentele se
     * pot comasa) se reface DOAR cardul respectiv; cardul isi verifica singur din nou poza. */
    private val pendingHistoryThumbIds = HashSet<Long>()

    /**
     * Dan (2026-11-23, regula lui Dan): pictograma generica DOAR cand elementul nu are nicio poza.
     * O poza afisata nu se mai intoarce la generica - la o noua legare a aceluiasi card ramane pe
     * loc pana vine una mai buna (poza History la latimea din Setari). Cat se asteapta poza History,
     * se arata imediat poza existenta, de orice marime. Fara asta, cardul de playlist palpaia
     * intre poza veche si cea generica la fiecare poza facuta in program.
     */
    /**
     * Dan (2026-11-27): cartonasul generic din History la rezolutia aleasa pentru History (DanHistoryThumbs.width(),
     * 400/600/700/800), nu la 1536x1024 / 6 MB. Pictogramele vectoriale raman cum erau.
     */
    /* Dan (2026-11-30): bifa "Carduri History vectoriale" - bifat = vectorul direct, debifat = vectorul desenat o data
     * intr-o poza la "Rezolutie carduri", tinuta in cache. Acelasi cartonas deja pus nu se mai pune din nou. */
    private fun danSetGeneric(iv: ImageView, res: Int) {
        val vector = Settings.getInstance(iv.context).getBoolean(org.videolan.tools.KEY_DAN_VECTOR_HISTORY_CARDS, false)   // Dan (2026-12-18): implicit debifat
        val small = org.videolan.vlc.gui.helpers.danSmallGenericBitmap(iv.context, res, org.videolan.vlc.util.DanHistoryThumbs.width(), vector)
        org.videolan.vlc.gui.helpers.danApplyGeneric(iv, res, small)
    }

    private fun bindHistoryThumb(holder: HistoryAdapter.ViewHolder, entry: HistoryEntry) {
        val iv = holder.thumbnail
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        val media = entry.media
        val pid = entry.playlistId
        val isPlaylist = pid > 0L
        val key = if (isPlaylist) "p:$pid" else "m:${media.id}"
        val sameCardShowing = holder.shownKey == key
        iv.tag = key
        // Dan (2026-11-28): log TEMPORAR DIAG_HIST - cardul legat in timpul derularii are poza in memorie?
        if (org.videolan.tools.DanDiag.HIST) android.util.Log.i("DIAG_HIST", "bind '${media.title}' " +
                "inRAM=${DanHistoryThumbs.danInRam(isPlaylist, if (isPlaylist) pid else media.id)} acelasiCard=$sameCardShowing")

        if (!isPlaylist) {
            // Cartonasul generic definitiv (subtitrari; imagini cu bifa oprita; filme fara miniaturi)
            // - aceeasi regula ca in file manager (ImageLoader.danGenericCardRes).
            val generic = danGenericCardRes(media)
            val fixedRes = when {
                generic == R.drawable.dan_card_subtitle -> generic
                generic == R.drawable.dan_card_playlist_file -> generic   // Dan (2026-12-24): fisier de playlist - cartonasul rosu, definitiv
                // Dan (2026-12-19): pozele NU mai raman la cartonasul generic cand bifa "Imagini in istoric" e debifata - bifa decide doar daca intra in istoric
                !Settings.showVideoThumbs && media.type == MediaWrapper.TYPE_VIDEO -> getTvIconRes(media)
                else -> null
            }
            if (fixedRes != null) { danSetGeneric(iv, fixedRes); holder.shownKey = null; return }
        }

        val finalBmp = if (isPlaylist) DanHistoryThumbs.cachedPlaylist(pid) else DanHistoryThumbs.cachedMedia(media.id)
        if (finalBmp != null) { iv.setImageBitmap(finalBmp); holder.shownKey = key; return }
        // Dan (2026-11-24): la cardurile de FILM nu se mai arata poza mica provizorie - cardul trece
        // direct la poza History (ca toate celelalte).
        // Dan (2026-11-27): la fel si cardul de PLAYLIST - o singura poza, cea clara (la latimea History);
        // pana atunci cartonasul generic de playlist, fara poza neclara intre ele.
        if (!sameCardShowing) {
            danSetGeneric(iv, if (isPlaylist) R.drawable.dan_card_playlist else danGenericCardRes(media) ?: getTvIconRes(media))
            holder.shownKey = null
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                if (isPlaylist) DanHistoryThumbs.playlistThumbnail(pid) else DanHistoryThumbs.mediaThumbnail(media)
            }
            // Holder-ul putea fi reciclat pentru alt card cat timp se pregatea poza.
            if (iv.tag != key) return@launch
            if (bmp != null) { iv.setImageBitmap(bmp); holder.shownKey = key; return@launch }
            val waitId = if (isPlaylist) DanHistoryThumbs.playlistSourceId(pid) else media.id
            if (waitId > 0L && DanHistoryThumbs.isWaiting(waitId)) pendingHistoryThumbIds.add(waitId)
        }
    }

    /**
     * Dan (2026-11-24): redeseneaza cardurile VIZIBILE care nu arata inca poza finala - exact ce face
     * derularea in afara ecranului si inapoi. Un card desenat inainte ca poza lui sa existe (playlist
     * pornit dupa desenare, Reset) nu afla altfel: lista il socoteste neschimbat. La redesenare cardul
     * gaseste poza sau incepe s-o astepte, ca orice card nou. Cardurile cu poza nu se ating.
     */
    private fun refreshVisibleCardsWithoutPicture() {
        val list = historyList ?: return
        if (!::historyAdapter.isInitialized) return
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstVisibleItemPosition()
        val last = lm.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last < first) return
        var changed = false
        for (pos in first..last) {
            val index = pos - (danPipSlot?.itemCount ?: 0)
            val entry = historyAdapter.currentList.getOrNull(index) ?: continue
            val finalBmp = if (entry.playlistId > 0L) DanHistoryThumbs.cachedPlaylist(entry.playlistId)
                           else DanHistoryThumbs.cachedMedia(entry.media.id)
            val holder = list.findViewHolderForAdapterPosition(pos) as? HistoryAdapter.ViewHolder
            val shown = (holder?.thumbnail?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            if (finalBmp != null && shown === finalBmp) continue   // arata deja poza finala
            historyAdapter.notifyItemChanged(index)
            changed = true
        }
        if (changed) list.post { updateHistoryCoveredCards(list) }
    }

    /**
     * Dan (2026-11-28): BACK tinut apasat -> randul History derulat la STANGA (primul card). Daca focusul e
     * in rand, trece pe primul card; altfel ramane unde e (doar randul se intoarce la inceput).
     */
    fun danScrollHistoryToStart() {
        val list = historyList ?: return
        val focusInRow = list.hasFocus()
        if (DanFocusDiag.ON) DanFocusDiag.row("SCROLL_TO_START focusInRow=$focusInRow", list)   // DAN_FOCUSDIAG
        list.stopScroll()
        list.scrollToPosition(0)
        if (focusInRow) list.post {
            list.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }

    override fun onResume() {
        super.onResume()
        scheduleCardsRefresh()
        if (org.videolan.tools.DanDiag.HIST) danWatchFrames()
    }

    /** Dan (2026-11-28): log TEMPORAR DIAG_HIST - 60 s dupa afisare, orice cadru al interfetei care
     *  intarzie peste 50 ms (firul principal ocupat -> derularea se opreste). */
    private fun danWatchFrames() {
        val start = android.os.SystemClock.uptimeMillis()
        var last = 0L
        val cb = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val now = frameTimeNanos / 1_000_000
                if (last != 0L && now - last > 50) android.util.Log.i("DIAG_HIST", "cadru intarziat: ${now - last} ms")
                last = now
                if (isResumed && android.os.SystemClock.uptimeMillis() - start < 60_000)
                    android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }
        android.view.Choreographer.getInstance().postFrameCallback(cb)
    }

    /* Cel mult o redesenare la 300 ms - evenimentele "poza gata" vin in rafale la scanarea bibliotecii. */
    private var cardsRefreshJob: kotlinx.coroutines.Job? = null
    private fun scheduleCardsRefresh() {
        if (historyList == null || view == null || cardsRefreshJob?.isActive == true) return
        cardsRefreshJob = viewLifecycleOwner.lifecycleScope.launch {
            kotlinx.coroutines.delay(300L)
            refreshVisibleCardsWithoutPicture()
        }
    }

    /** Reface doar cardurile care asteptau poza bibliotecii. */
    private fun refreshPendingHistoryThumbs() {
        if (pendingHistoryThumbIds.isEmpty() || !::historyAdapter.isInitialized) return
        val ids = HashSet(pendingHistoryThumbIds)
        pendingHistoryThumbIds.clear()
        historyAdapter.currentList.forEachIndexed { pos, entry ->
            val key = if (entry.playlistId > 0L) DanHistoryThumbs.playlistSourceId(entry.playlistId) else entry.media.id
            if (key in ids) historyAdapter.notifyItemChanged(pos)
        }
        // Legarea din nou pune alfa 1 - regula "cardul de sub fereastra PIP" se reaplica imediat.
        historyList?.let { list -> list.post { updateHistoryCoveredCards(list) } }
    }

    class HistoryDiffCallback : DiffUtil.ItemCallback<HistoryEntry>() {


        // Dan (2026-11-29, cauza dovedita in jurnal): cardul unui PLAYLIST e legat de piesa care se reda; la piesa urmatoare
        // id-ul piesei se schimba si cardul era luat drept STERS + unul nou -> cardul cu focus era scos din rand si
        // focusul cadea pe "Now playing". Cardul de playlist e acelasi card cat e acelasi playlist.
        override fun areItemsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry): Boolean =
            if (oldItem.playlistId > 0L || newItem.playlistId > 0L) oldItem.playlistId == newItem.playlistId
            else oldItem.media.id == newItem.media.id


        override fun areContentsTheSame(oldItem: HistoryEntry, newItem: HistoryEntry): Boolean =
            oldItem.media.title == newItem.media.title && oldItem.media.artworkURL == newItem.media.artworkURL &&
            oldItem.playlistId == newItem.playlistId && oldItem.playlistName == newItem.playlistName &&
            oldItem.thumbMedia?.id == newItem.thumbMedia?.id && oldItem.thumbMedia?.artworkURL == newItem.thumbMedia?.artworkURL
    }

    /** Asezarea randului - se cheama din onViewCreated-ul ecranului care il arata. */
    protected fun setupHistoryRow(view: View) {
        historyAdapter = HistoryAdapter { media ->
            // Dan (2026-11-27): PIP2 ("4") si pentru o piesa audio din History - vezi TvUtil.danAudioPip2.
            if (media.type == MediaWrapper.TYPE_AUDIO && TvUtil.danAudioPip2(requireContext()))
                PlaylistManager.autoPiPPlaylistSession = true
            MediaUtils.openMedia(requireContext(), media)
        }
        // Dan (2026-11-24): pozele History se tin in memorie la marimea reala a cardului.
        DanHistoryThumbs.setDisplayWidth(resources.getDimensionPixelSize(R.dimen.dan_history_card_width))
        // Doar cat esti in program; in fundal (inclusiv PIP peste Home-ul sistemului) se elibereaza.
        DanHistoryThumbs.installLifecycle()
        val historyList = view.findViewById<RecyclerView>(R.id.history_list)
        this.historyList = historyList
        // Dan (2026-11-21): alunecarea la mutarea focusului dureaza 0,3 s in loc de ~0,39 s
        // (standardul). Acelasi calcul ca RecyclerView (cat trebuie derulat ca bucata ceruta sa
        // intre pe ecran), doar durata e fixata.
        historyList.layoutManager = object : LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false) {
            override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: android.graphics.Rect,
                                                       immediate: Boolean, focusedChildVisible: Boolean): Boolean {
                val parentLeft = paddingLeft
                val parentRight = width - paddingRight
                val childLeft = child.left + rect.left - child.scrollX
                val childRight = childLeft + rect.width()
                val offScreenLeft = minOf(0, childLeft - parentLeft)
                val offScreenRight = maxOf(0, childRight - parentRight)
                val dx = if (offScreenLeft != 0) offScreenLeft else minOf(childLeft - parentLeft, offScreenRight)
                if (DanFocusDiag.ON) DanFocusDiag.d("RECT_ON_SCREEN ${DanFocusDiag.view(child)} childLeft=$childLeft parentLeft=$parentLeft childRight=$childRight parentRight=$parentRight dx=$dx immediate=$immediate")   // DAN_FOCUSDIAG
                if (dx == 0) return false
                if (immediate) parent.scrollBy(dx, 0) else parent.smoothScrollBy(dx, 0, null, HISTORY_SCROLL_MS)
                return true
            }
        }
        if (DanTouchGrid.isGrid(requireContext())) {   // Dan (2026-12-29): telefon/tableta, portret
            danPipSlot = DanPipSlotAdapter { historyAdapter.onCreateViewHolder(it, 0) }
            DanTouchGrid.setupList(historyList, danPipSlot!!, historyAdapter)
        } else {
            danPipSlot = null
            historyList.adapter = historyAdapter
        }
        if (!org.videolan.tools.Settings.device.isTv) DanStartSnap().attachToRecyclerView(historyList)
        // Dan: fara animatie de "change" pe carduri - ex. tranzitia nume fisier -> "Playlist \"...\""
        // cand markerul de playlist izolat apare la reimprospatarea istoricului (acelasi item, alt text).
        // Dan (2026-09-26): initial doar animatia de "change" era oprita (ex. tranzitia nume fisier
        // -> "Playlist \"...\"" la reimprospatarea istoricului); acum niciuna, ca peste tot.
        historyList.itemAnimator = null

        // Dan (2026-09-20): cardul din MIJLOC al randului History exact in centrul ecranului.
        // Un card poate fi centrat doar daca numarul de carduri intregi afisate e IMPAR (la un
        // numar par, centrul ecranului cade INTRE doua carduri), deci se ia cel mai mare numar
        // impar care incape. Inainte, paddingul era fix in XML (48dp/64dp) => cardul 2 era
        // descentrat cu 15dp pe TV.
        // ATENTIE (masurat pe device cu uiautomator, corectie 2026-09-20): cardul NU e centrat in
        // propria celula - celula are 564px pe TV, cardul vizibil incepe la +24px (padding 8dp +
        // margine 4dp) si se termina cu 32px inainte de capat, pentru ca RAMA DE FOCUS (262dp) e
        // mai lata decat cardul cu margine (258dp) si ea dicteaza latimea celulei. Un padding egal
        // centreaza CELULELE, nu CARDURILE, si lasa cardul din mijloc cu 4px la stanga (masurat:
        // centru 956 fata de 960 la butoanele din browse_list). Deci paddingul se calculeaza din
        // pozitia REALA a cardului in celula, nu din celula.
        // Aceeasi metoda ca la browse_list (probeCard + displayMetrics, vezi
        // updateDynamicBrowseItems) - nu introducem un al doilea mecanism in acelasi ecran.
        // Paddingul NU limiteaza derularea: pe telefon/tableta cardurile raman complet libere la
        // atingere, centrarea e doar pozitia de repaus (ce vezi cand intri in pagina).
        // Doar landscape/TV - portretul ramane neatins (tema separata).
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            // Formula traieste in HistoryRowMetrics (jos in fisier) - o folosesc si BaseTvActivity
            // (pozitia/marimea ferestrei PIP peste primul card), ca sa nu fie scrisa de doua ori.
            val startPaddingPx = HistoryRowMetrics.listStartPaddingPx(requireContext())
            if (startPaddingPx > 0) {
                val cellWidthPx = HistoryRowMetrics.cellWidthPx(requireContext())
                val screenWidthPx = resources.displayMetrics.widthPixels
                var visibleCards = screenWidthPx / cellWidthPx
                if (visibleCards % 2 == 0) visibleCards -= 1
                val endPaddingPx = (screenWidthPx - startPaddingPx - visibleCards * cellWidthPx)
                        .coerceAtLeast(0)
                historyList.setPadding(startPaddingPx, historyList.paddingTop, endPaddingPx, historyList.paddingBottom)
            }
        }
        // Dan (2026-09-20): daca fereastra PIP e deja deschisa cand intri pe Home, randul incepe
        // direct dupa ea - vezi applyPipGap().
        applyPipGap(historyList)

        historyList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // Dan (2026-09-22): ascunderea se face SINCRON, nu amanata cu un cadru. La
                // apasare continua randul se misca la fiecare cadru, iar cu post{} textul
                // apuca sa fie desenat o data inainte sa se aplice regula - exact intarzierea
                // de ascundere semnalata de Dan. Restul (sageti) ramane amanat: nu deseneaza
                // nimic peste carduri si citeste pozitii care trebuie sa fie deja asezate.
                if (DanFocusDiag.ON) DanFocusDiag.d("SCROLLED dx=$dx off=${recyclerView.computeHorizontalScrollOffset()}")   // DAN_FOCUSDIAG
                updateHistoryCoveredCards(recyclerView)
                recyclerView.post {
                    keepFocusOutOfPip(recyclerView)
                }
            }
        })
        historyList.post { updateHistoryCoveredCards(historyList) }
    }

    /**
     * Dan (2026-09-20): cand fereastra PIP se deschide sau se inchide, randul se reaseaza - golul
     * din stanga, taierea si cardurile acoperite. Dan (2026-09-26): mutat aici din Home, unde
     * ramasese la separarea codului comun. Fara el, pe Plus nimic nu se reaplica dupa ce
     * serviciul se leaga, iar randul ramanea fara gol si fara taiere - se vedea un card retezat
     * chiar langa fereastra.
     */
    // Dan (2026-12-22): reasezarile programate de ultimul semnal PIP - un semnal nou le anuleaza pe cele ramase.
    // Prima deschidere in PIP din Home: randul incepe sa asculte cand porneste motorul si primeste intai valoarea de
    // pornire "inchis", apoi, la 47 ms, "deschis" (masurat .253 22.12 00:58). Cele 3 + 3 reasezari se amestecau ->
    // golul 118 <-> 682 de 6 ori, cardul intra / iesea de sub PIP. Aceeasi pereche "inchis -> deschis" vine din cod si
    // la PIP SDR (fereastra redeschisa la filmul urmator), PIP SDR 2 HDR si "Extinde" din notificare esuat (nedovedit).
    private val danPipPending = ArrayList<Runnable>()

    private fun observePipForHistoryRow() {
        PlaybackService.serviceFlow.onEach { service ->
            service?.isInPiPMode?.observe(viewLifecycleOwner) { pipOpenSignal ->
                val list = historyList ?: return@observe
                if (DanFocusDiag.ON) DanFocusDiag.row("PIP_OBS pipOpen=$pipOpenSignal (primit)", list)   // DAN_FOCUSDIAG
                danPipPending.forEach { list.removeCallbacks(it) }
                danPipPending.clear()
                // Dan (2026-09-22): fereastra nu e la locul ei in clipa in care se deschide -
                // intai apare, apoi se muta animat peste cardul din History (~180ms). O singura
                // verificare, facuta acum, cade pe pozitia veche si iese "nu e acoperit" - de aici
                // cazul "la prima deschidere textul nu se estompeaza". Se reia si dupa ce ajunge
                // la pozitia finala. Nu e o intarziere a comportamentului: in regim normal
                // verificarea ramane instantanee.
                for (delay in longArrayOf(0L, 250L, 500L)) list.postDelayed(Runnable {
                    // starea de ACUM a semnalului (nu cea primita) - acelasi semnal, nu "exista fereastra?" (golul agatat)
                    // Dan (2026-12-25): semnalul e comun cu PIP-ul de sistem - loc se face doar pentru fereastra proprie
                    val pipOpen = (service?.isInPiPMode?.value ?: pipOpenSignal) && service?.isPlayingPopup == true
                    if (DanFocusDiag.ON) DanFocusDiag.row("PIP_OBS +${delay}ms pipOpen=$pipOpen INAINTE gap", list)   // DAN_FOCUSDIAG
                    applyPipGap(list, pipOpen)
                    updateHistoryCoveredCards(list)
                    // Cand randul e la capatul din stanga, golul il impinge la dreapta ferestrei;
                    // fara asta, primul card ramanea chiar sub ea.
                    if (DanFocusDiag.ON) DanFocusDiag.d("PIP_OBS +${delay}ms dupa gap: canL=${list.canScrollHorizontally(-1)} -> scrollToPosition(0)=${pipOpen && !list.canScrollHorizontally(-1)}")   // DAN_FOCUSDIAG
                    if (pipOpen && !list.canScrollHorizontally(-1) && danPipSlot == null) list.scrollToPosition(0)
                    if (DanFocusDiag.ON) list.post { DanFocusDiag.row("PIP_OBS +${delay}ms DUPA (cadru urmator)", list) }   // DAN_FOCUSDIAG
                }.also { danPipPending.add(it) }, delay)
            }
        }.launchIn(viewLifecycleOwner.lifecycleScope)
    }

    /* Dan (2026-12-29, "focusul sta unde e pus"): true = focusul a plecat din randul History pentru ca a fost MUTAT
     * (tasta utilizatorului / alt ecran), nu pentru ca a disparut cardul. La o mutare Android da si elementul vechi;
     * cand cardul cu focus dispare, elementul vechi e null si focusul e pus de Android singur (ex. "Acum se reda"). */
    private var danFocusMovedOut = false

    private fun danWatchFocusLeavingRow(list: RecyclerView) {
        val listener = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
            if (new == null) return@OnGlobalFocusChangeListener
            if (list.hasFocus()) danFocusMovedOut = false
            else if (old != null) danFocusMovedOut = true
        }
        list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnGlobalFocusChangeListener(listener) }
            override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalFocusChangeListener(listener) }
        })
        if (list.isAttachedToWindow) list.viewTreeObserver.addOnGlobalFocusChangeListener(listener)
    }

    /** Legarea la date - se cheama dupa setupHistoryRow(). */
    protected fun observeHistory() {
        observePipForHistoryRow()
        val historyList = this.historyList ?: return
        danWatchFocusLeavingRow(historyList)
        // Dan (2026-11-23): poza unui card care o astepta de la biblioteca e gata (sau a esuat).
        EventTools.getInstance().thumbReady.observe(viewLifecycleOwner) { refreshPendingHistoryThumbs(); scheduleCardsRefresh() }
        // Dan (2026-11-24): Reset / piesa-sursa noua la un playlist - cardul deja desenat se redeseneaza.
        DanHistoryThumbs.cardsChanged.observe(viewLifecycleOwner) { scheduleCardsRefresh() }
        model.history.observe(viewLifecycleOwner) {
            if (it != null) {
                // Dan: mod "izolat" - imbina lista cu snapshot-ul de markere (deja citit pe firul ML).
                val markers = model.historyPlaylistMarkers
                val firstTracks = model.historyPlaylistFirstTrack
                val entries = it.map { m ->
                    val raw = markers[m.id]
                    val pid = raw?.substringBefore('|')?.toLongOrNull()?.takeIf { id -> id > 0L } ?: -1L
                    HistoryEntry(m, pid, if (pid > 0L) raw!!.substringAfter('|') else "", if (pid > 0L) firstTracks[m.id] else null)
                }
                // Dan (2026-11-23): pe disc raman doar pozele History ale elementelor din History.
                val keepIds = entries.map { e -> e.media.id }.toSet()
                val keepPids = entries.filter { e -> e.playlistId > 0L }.map { e -> e.playlistId }.toSet()
                // Dan (2026-11-24): si toate pozele existente intra in memorie DINAINTE, ca la
                // derulare cardurile sa nu mai reapara cu intarziere.
                if (keepIds.isNotEmpty()) lifecycleScope.launch(Dispatchers.IO) {
                    DanHistoryThumbs.prune(keepIds, keepPids)
                    DanHistoryThumbs.preload(entries.filter { e -> e.playlistId <= 0L }.map { e -> e.media.id },
                            entries.filter { e -> e.playlistId > 0L }.map { e -> e.playlistId })
                }
                // Dan (2026-11-16): la Reset / Elimina din istoric cardul cu focus dispare la
                // reincarcare, iar Android da focusul primului element selectabil din ecran (Now
                // Playing, cand se reda ceva). Se retine pozitia cardului cu focus si, daca dupa
                // reincarcare focusul nu mai e in rand, se pune pe cardul de la aceeasi pozitie
                // (vecinul care i-a luat locul) sau pe ultimul.
                val focusedPos = historyList.focusedChild?.let { child -> historyList.getChildAdapterPosition(child) }
                        ?: RecyclerView.NO_POSITION
                // Dan (2026-12-01): se retine si CARDUL cu focus (nu doar pozitia). Un card nou aparut in fata muta
                // cardurile la dreapta; refacerea pe POZITIE dadea focusul cardului nou ("fura focusul"). Regula Dan:
                // focusul se muta doar daca cardul lui a disparut (Reset / Elimina din istoric) - atunci pe vecin.
                val wasAtStart = !historyList.canScrollHorizontally(-1)
                var focusedKey = historyAdapter.currentList.getOrNull(focusedPos)?.let { e -> danHistoryKey(e) }
                // Dan (2026-12-12): cardul cu focus e cel resetat (pe drum spre disparitie) -> focusul trece pe vecinul din
                // dreapta (sau stanga, la capat), din lista VECHE; cand cardul dispare vecinul aluneca pe pozitia veche.
                val danResetMove = danIsResetting(focusedKey)
                if (danResetMove) {
                    val old = historyAdapter.currentList
                    focusedKey = (old.getOrNull(focusedPos + 1) ?: old.getOrNull(focusedPos - 1))?.let { e -> danHistoryKey(e) }
                }
                if (DanFocusDiag.ON) DanFocusDiag.row("HIST_SUBMIT INAINTE n=${entries.size} focusedPos=$focusedPos focusedKey=$focusedKey reset=$danResetMove primul=${entries.firstOrNull()?.media?.title}", historyList)   // DAN_FOCUSDIAG
                historyAdapter.submitList(entries) {
                    if (DanFocusDiag.ON) DanFocusDiag.row("HIST_SUBMIT COMIS", historyList)   // DAN_FOCUSDIAG
                    // Dan (2026-11-24): dupa Reset / Elimina cardurile aluneca fara sa se lege din
                    // nou, deci isi pastreaza transparenta veche - cardul care fusese ascuns sub
                    // fereastra PIP ramanea invizibil in locul celui sters ("gol alb"). Regula PIP
                    // se reaplica pe noile pozitii; memoria titlurilor e tinuta pe POZITII, care
                    // s-au schimbat, deci se goleste.
                    historyTitleOverlap.clear()
                    historyList.post { updateHistoryCoveredCards(historyList) }
                    // Dan (2026-11-24): lista reincarcata (ex. playlist pornit) - cardurile fara poza se redeseneaza.
                    scheduleCardsRefresh()
                    if (focusedPos != RecyclerView.NO_POSITION && entries.isNotEmpty()) historyList.post {
                        if (DanFocusDiag.ON) DanFocusDiag.d("HIST_SUBMIT post: rowHasFocus=${historyList.hasFocus()} reset=$danResetMove")   // DAN_FOCUSDIAG
                        // Dan (2026-12-29): utilizatorul a coborat intre timp pe un buton -> focusul ramane acolo; randul care
                        // era la inceput ramane la inceput (cardul redat sa nu ajunga sub PIP), fara focus.
                        if (danFocusMovedOut) {
                            if (DanFocusDiag.ON) DanFocusDiag.row("HIST_SUBMIT BLOCAT (1) - focus lasat pe ${DanFocusDiag.view(activity?.currentFocus)}", historyList)   // DAN_FOCUSDIAG
                            if (wasAtStart) historyList.scrollToPosition(0)
                            return@post
                        }
                        if (historyList.hasFocus() && !danResetMove) return@post   // Dan (2026-12-12): la Reset focusul e inca pe cardul mutat in fata
                        // cardul cu focus mai exista -> focusul ramane pe el, oriunde s-a mutat; altfel pe vecin
                        val kept = focusedKey?.let { k -> entries.indexOfFirst { e -> danHistoryKey(e) == k } } ?: -1
                        val target = if (kept >= 0) kept else focusedPos.coerceAtMost(entries.size - 1)
                        if (DanFocusDiag.ON) DanFocusDiag.d("HIST_SUBMIT refac focus: kept=$kept target=$target")   // DAN_FOCUSDIAG
                        historyList.scrollToPosition(target)
                        historyList.post {
                            if (danFocusMovedOut) {   // Dan (2026-12-29): verificat din nou, chiar inainte de mutare
                                if (DanFocusDiag.ON) DanFocusDiag.row("HIST_SUBMIT BLOCAT (2) - focus lasat pe ${DanFocusDiag.view(activity?.currentFocus)}", historyList)   // DAN_FOCUSDIAG
                                return@post
                            }
                            historyList.layoutManager?.findViewByPosition(target)?.requestFocus()
                        }
                    }
                    if (!initialHistoryFocusApplied && it.isNotEmpty()) {
                        initialHistoryFocusApplied = true
                        applyInitialFocus(historyList)
                    } else if (!initialHistoryFocusApplied && it.isEmpty()) {
                        // Fara carduri: fallback pe primul buton din browse_list (Memorie
                        // internă/Rețea/Plus, mereu prezente). browse_list se poate popula
                        // async, separat de history - vezi applyEmptyHistoryFallbackFocus(),
                        // apelata si din updateDynamicBrowseItems() pentru cazul in care
                        // browse_list nu are inca itemi in acest moment.
                        applyEmptyHistoryFallbackFocus()
                    }
                }
            }
        }
    }

    /**
     * Dan (2026-09-20): bifa "Sageti" (Setari -> Istoric) se aplica INSTANT, la revenire -
     * inainte, taierea marginilor si sagetile se citeau o singura data, la crearea ecranului,
     * deci cereau repornirea aplicatiei.
     */
    protected fun resumeHistoryRow() {
        view?.findViewById<RecyclerView>(R.id.history_list)?.let { list ->
            if (DanFocusDiag.ON) DanFocusDiag.row("RESUME_ROW (inainte de gap)", list)   // DAN_FOCUSDIAG
            applyPipGap(list)
            // Dan (2026-12-29): telefon/tableta - la intrare fereastra vine din alt loc; dupa ce s-a asezat, cardul de sub
            // locul VECHI trebuie sa reapara
            if (!org.videolan.tools.Settings.device.isTv) list.postDelayed({ updateHistoryCoveredCards(list) }, 400)
            // Dan (2026-11-23): "Rezolutie carduri" schimbata in Setari se aplica la revenire,
            // fara repornire - cardurile se leaga din nou pe loc (focusul ramane pe card).
            val w = DanHistoryThumbs.width()
            if (boundHistoryThumbWidth != w) {
                if (boundHistoryThumbWidth != 0 && ::historyAdapter.isInitialized && historyAdapter.itemCount > 0) {
                    historyAdapter.notifyItemRangeChanged(0, historyAdapter.itemCount)
                    list.post { updateHistoryCoveredCards(list) }
                }
                boundHistoryThumbWidth = w
            }
        }
    }
    private var boundHistoryThumbWidth = 0

    /**
     * Ce face ecranul cand istoricul e confirmat GOL - Home muta focusul pe primul buton din
     * randul lui de jos. Implicit, nimic.
     */
    protected open fun applyEmptyHistoryFallbackFocus() {}

    /**
     * Unde cade focusul la intrarea in ecran, cand istoricul are carduri. Implicit pe primul card
     * din History - asa e in Home. Plus il muta pe primul buton (Cautare), la cererea lui Dan.
     */
    protected open fun applyInitialFocus(historyList: RecyclerView) {
        historyList.post {
            // Dan (2026-12-01): istoricul poate sosi la ~2 s dupa aparitia ecranului (Nokia). Daca focusul e deja pe
            // ceva (pus de Android sau dus de utilizator), ramane acolo - nu se mai muta pe card ("furtul" focusului).
            // Focus INVIZIBIL (pus de Android pe containerul unui rand inca nedesenat) = nimic ales -> primul card, ca
            // inainte. Focus pe un buton/card VIZIBIL (dus de utilizator) -> ramane acolo.
            val cur = activity?.currentFocus
            if (DanFocusDiag.ON) DanFocusDiag.d("INITIAL_FOCUS cur=${DanFocusDiag.view(cur)}")   // DAN_FOCUSDIAG
            if (cur != null && !(cur is RecyclerView && cur.focusedChild == null)) return@post
            historyList.layoutManager?.findViewByPosition(0)?.requestFocus()
        }
    }

    companion object {
        // Dan (2026-09-22): cat mai poate fi acoperit titlul, la IESIRE, ca sa reapara.
        private const val TITLE_SHOW_PERCENT = 10

        /** Dan (2026-12-12): cardul pe care s-a apasat "Reseteaza · Sterge din istoric" (cheia danHistoryKey) - pe drum
         *  spre disparitie. Reset scrie intai pozitia / vizionarile (biblioteca il trimite o clipa in FATA listei), abia
         *  apoi il scoate; focusul NU il urmeaza in fata, trece pe vecin (dovedit Nokia 12.12: 29 carduri cu el pe 0,
         *  apoi 28 -> focusul ramanea pe primul card). Expira dupa 5 s. */
        @Volatile private var danResettingKey: String? = null
        @Volatile private var danResettingAt = 0L
        @JvmStatic fun danMarkResetting(key: String) {
            danResettingKey = key
            danResettingAt = android.os.SystemClock.elapsedRealtime()
        }
        private fun danIsResetting(key: String?): Boolean =
                key != null && key == danResettingKey && android.os.SystemClock.elapsedRealtime() - danResettingAt < 5000L

        // Dan (2026-11-16): cardul arata numele fisierului, cu extensie. Titlul din biblioteca
        // pierde extensia la fisierele deschise individual (PlaylistManager il rescrie cu
        // MediaWrapper.getTitle(), care taie tot dupa ultimul punct). Doar pentru schemele unde
        // ultima bucata din cale e chiar numele fisierului; stream-urile (http...), content://
        // si cardurile sintetice de playlist (fisier numit doar cu un numar) pastreaza titlul.
        private val FILE_NAME_SCHEMES = setOf("file", "smb", "ftp", "ftps", "sftp", "nfs")

        private fun historyCardTitle(media: MediaWrapper): String {
            val uri = media.uri ?: return media.title
            // Dan (2026-12-19): film deschis cu "Deschide ca DVD" -> numele folderului (din setarile programului)
            org.videolan.vlc.util.DanDvdFolder.title(org.videolan.resources.AppContextProvider.appContext, uri)?.let { return it }
            if (uri.scheme?.lowercase() !in FILE_NAME_SCHEMES) return media.title
            if (uri.path?.contains("/dan_isolated_playlists/") == true) return media.title
            val name = uri.lastPathSegment
            return if (name.isNullOrBlank()) media.title else name
        }
    }
}

// Dan (2026-11-21): durata alunecarii randului History la mutarea focusului
private const val HISTORY_SCROLL_MS = 300
