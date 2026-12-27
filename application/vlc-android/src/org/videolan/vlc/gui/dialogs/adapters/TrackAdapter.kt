/*
 * ************************************************************************
 *  TrackAdapter.kt
 * *************************************************************************
 * Copyright © 2020 VLC authors and VideoLAN
 * Author: Nicolas POMEPUY
 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 * **************************************************************************
 *
 *
 */

package org.videolan.vlc.gui.dialogs.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.videolan.tools.Settings
import org.videolan.vlc.R
import org.videolan.vlc.databinding.VideoTrackItemBinding
import org.videolan.vlc.gui.helpers.MARQUEE_ACTION
import org.videolan.vlc.gui.helpers.enableMarqueeEffect
import org.videolan.vlc.util.LifecycleAwareScheduler

class TrackAdapter(private val tracks: Array<VlcTrack>, var selectedTrack: VlcTrack?, val trackTypePrefix:String,
                   private val fullNamePopup: Boolean = false) : RecyclerView.Adapter<TrackAdapter.ViewHolder>() {

    lateinit var trackSelectedListener: (VlcTrack) -> Unit
    private var scheduler: LifecycleAwareScheduler? = null

    /*
     * Dan (2026-11-29): lista de SUBTITRARI - cand numele subtitrarii selectate (focus) nu incape in rand, deasupra
     * ei apare o caseta cu numele INTREG: pe linia randului de deasupra, centrata pe meniu, lata cat numele (fara sa
     * depaseasca marginile ecranului; in cazul extrem textul e taiat cu "..."), inaltimea unui rand, fundal gri,
     * acelasi text (marime, tip) ca in lista. Statica - se deseneaza o data, fara derulare.
     */
    private var namePopup: android.widget.PopupWindow? = null

    private fun hideNamePopup() {
        namePopup?.dismiss()
        namePopup = null
    }

    private fun showNamePopup(row: android.view.View, title: android.widget.TextView, menu: android.view.View) {
        hideNamePopup()
        val text = title.text ?: return
        val available = title.width - title.totalPaddingLeft - title.totalPaddingRight
        if (available <= 0 || title.paint.measureText(text, 0, text.length) <= available) return // incape
        val ctx = row.context
        val screenW = ctx.resources.displayMetrics.widthPixels
        val pad = (8 * ctx.resources.displayMetrics.density).toInt()
        val tv = android.widget.TextView(ctx).apply {
            this.text = text
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, title.textSize)
            typeface = title.typeface
            setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(pad, 0, pad, 0)
            setBackgroundColor(0xFF616161.toInt())
        }
        val rowH = row.height
        tv.measure(android.view.View.MeasureSpec.makeMeasureSpec(screenW, android.view.View.MeasureSpec.AT_MOST),
                android.view.View.MeasureSpec.makeMeasureSpec(rowH, android.view.View.MeasureSpec.EXACTLY))
        val w = tv.measuredWidth.coerceAtMost(screenW)
        val rowLoc = IntArray(2).also { row.getLocationOnScreen(it) }
        // centrul MENIULUI (fereastra dialogului de piste, centrata pe ecran), nu al listei din el
        val menuRoot = menu.rootView
        val menuLoc = IntArray(2).also { menuRoot.getLocationOnScreen(it) }
        val centerX = menuLoc[0] + menuRoot.width / 2
        val xScreen = (centerX - w / 2).coerceIn(0, (screenW - w).coerceAtLeast(0))
        val yScreen = rowLoc[1] - rowH
        val popup = android.widget.PopupWindow(tv, w, rowH, false).apply {
            isTouchable = false
            isFocusable = false
            isClippingEnabled = false // poate iesi din marginile dialogului (numele lungi), nu si din ecran
        }
        try {
            // pozitia unei ferestre-copil se da fata de fereastra dialogului, nu fata de ecran (de aici
            // deplasarea spre dreapta) -> pe ORIZONTALA se scade marginea stanga a dialogului; inaltimea ramane (era buna)
            popup.showAtLocation(row, android.view.Gravity.NO_GRAVITY, xScreen - menuLoc[0], yScreen)
            namePopup = popup
        } catch (e: Exception) { }
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        hideNamePopup()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        val binding = VideoTrackItemBinding.inflate(inflater, parent, false)
        return ViewHolder(binding)
    }

    fun setOnTrackSelectedListener(listener: (VlcTrack) -> Unit) {
        trackSelectedListener = listener
    }

    override fun getItemCount() = tracks.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(tracks[position], tracks[position] == selectedTrack)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        if (Settings.listTitleEllipsize == 4) scheduler = enableMarqueeEffect(recyclerView)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        scheduler?.cancelAction(MARQUEE_ACTION)
        super.onViewRecycled(holder)
    }


    inner class ViewHolder(val binding: VideoTrackItemBinding) : RecyclerView.ViewHolder(binding.root) {

        init {

            itemView.setOnClickListener {
                val oldSelectedIndex = tracks.indexOf(selectedTrack)
                selectedTrack = tracks[layoutPosition]
                notifyItemChanged(oldSelectedIndex)
                notifyItemChanged(layoutPosition)
                trackSelectedListener.invoke(tracks[layoutPosition])
            }
            if (fullNamePopup) itemView.setOnFocusChangeListener { v, hasFocus ->
                val menu = v.parent as? android.view.View
                if (hasFocus && menu != null) v.post { if (v.hasFocus()) showNamePopup(v, binding.trackTitle, menu) }
                else if (!hasFocus) hideNamePopup()
            }
        }

        fun bind(trackDescription: VlcTrack, selected: Boolean) {
            binding.track = trackDescription
            val context = binding.root.context
            binding.contentDescription = context.getString(R.string.talkback_track, trackTypePrefix, if (trackDescription.getId() == "-1") context.getString(R.string.disable_track) else trackDescription.getName(), if (selected) context.getString(R.string.selected) else "")
            binding.selected = selected
            binding.executePendingBindings()
        }
    }
}