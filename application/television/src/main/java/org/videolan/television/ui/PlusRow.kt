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

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import org.videolan.television.R
import org.videolan.tools.Settings
import org.videolan.vlc.gui.helpers.setupDpadClickable

/**
 * Dan (2026-11-17): randul de butoane Plus din Home - un rand SEPARAT, asezat in acelasi loc cu
 * randul Home si tinut ascuns pana se apasa Plus. Butoanele exista deja si sunt asezate, deci
 * comutarea Home <-> Plus e doar vizibilitate + focus, in acelasi moment, fara nicio asteptare.
 * Randul Home ramane neatins.
 *
 * Asezarea randului (6 butoane vizibile, sagetile, derularea un buton deodata) e cea din randul
 * vechiului ecran Plus (PlusTvFragment); butoanele si ce face fiecare - PlusMenuController.
 */
class PlusRow(
        private val fragment: Fragment,
        val list: FocusableRecyclerView,
        private val arrowLeft: ImageView?,
        private val arrowRight: ImageView?,
        launchWallpaperPicker: (Intent) -> Unit,
        reloadWallpaper: () -> Unit
) {
    private val adapter = PlusAdapter()
    private var visibleCount = 1
    private var itemWidthPx = 0

    private val menu = PlusMenuController(fragment, object : PlusMenuController.Host {
        override fun anchorFor(id: Int): View? {
            val focusedChild = list.focusedChild
            if (focusedChild != null) return focusedChild
            val lm = list.layoutManager as? LinearLayoutManager
            return lm?.findViewByPosition(adapter.currentList.indexOfFirst { it.id == id })
        }
        override fun refreshPlusItems() {
            submitItems()
            adapter.notifyDataSetChanged()
        }
        override fun launchWallpaperPicker(intent: Intent) = launchWallpaperPicker(intent)
        override fun reloadWallpaper() = reloadWallpaper()
        override fun onThemeChanged() { (fragment as? DanTvFragment)?.danThemeChangedFromMenu() }   // Dan (2026-12-25)
    })

    init {
        list.layoutManager = LinearLayoutManager(fragment.requireContext(), LinearLayoutManager.HORIZONTAL, false)
        list.adapter = adapter
        list.itemAnimator = null
        // Dan (2026-12-30): telefon/tableta - randul Setari se opreste cu un buton intreg, ca randul Home
        if (!org.videolan.tools.Settings.device.isTv) DanStartSnap().attachToRecyclerView(list)
        // Navigare simetrica, un buton deodata - ca in randul din Plus / Home.
        list.offScreenScrollOverride = { _, forward ->
            val lm = list.layoutManager as? LinearLayoutManager
            val firstVisible = lm?.findFirstVisibleItemPosition()?.takeIf { it != RecyclerView.NO_POSITION } ?: 0
            val maxFirst = (adapter.itemCount - visibleCount).coerceAtLeast(0)
            val newFirst = (if (forward) firstVisible + 1 else firstVisible - 1).coerceIn(0, maxFirst)
            lm?.scrollToPositionWithOffset(newFirst, 0)
        }
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                recyclerView.post { updateArrows() }
            }
        })
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { list.post { updateArrows() } }
        })
        val sample = LayoutInflater.from(fragment.requireContext()).inflate(R.layout.dan_card_browse, list, false)
        sample.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        itemWidthPx = sample.measuredWidth
        submitItems()
    }

    private fun submitItems() {
        val visible = menu.visibleItems()
        adapter.submitList(visible) { list.post { updateArrows() } }
        // Latimea randului: cel mult sase butoane, cat incap pe ecran - ca in Plus.
        if (itemWidthPx > 0) {
            val fit = (fragment.resources.displayMetrics.widthPixels / itemWidthPx).coerceAtLeast(1)
            visibleCount = minOf(PlusMenuController.MAX_VISIBLE_ITEMS, visible.size.coerceAtLeast(1), fit)
            val targetWidthPx = visibleCount * itemWidthPx
            if (list.layoutParams.width != targetWidthPx) {
                list.layoutParams = list.layoutParams.apply { width = targetWidthPx }
            }
        }
    }

    /** Arata randul cu focusul pe Cautare. Randul e deja asezat - totul in acelasi moment. */
    fun show() {
        val lm = list.layoutManager as? LinearLayoutManager
        list.visibility = View.VISIBLE
        (lm?.findViewByPosition(0) ?: list.getChildAt(0))?.requestFocus()
        updateArrows()
    }

    /** Ascunde randul (focusul a fost mutat inainte pe randul Home). */
    fun hide() {
        menu.dismissPopup()
        list.visibility = View.INVISIBLE
        // Derulat la inceput cat e ascuns, ca la urmatorul show() Cautare sa fie deja la locul ei.
        (list.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
        arrowLeft?.visibility = View.GONE
        arrowRight?.visibility = View.GONE
    }

    /** Tema (forma/culoare) s-a schimbat - se redeseneaza butoanele. */
    // Dan (2026-11-29): pe loc, nu complet - altfel cardul cu focus e scos din rand si focusul fuge (vezi DanTvFragment)
    fun onThemeChanged() = adapter.notifyItemRangeChanged(0, adapter.itemCount)

    private fun updateArrows() {
        if (list.visibility != View.VISIBLE) {
            arrowLeft?.visibility = View.GONE
            arrowRight?.visibility = View.GONE
            return
        }
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstCompletelyVisibleItemPosition()
        val last = lm.findLastCompletelyVisibleItemPosition()
        val count = adapter.itemCount
        arrowLeft?.visibility = if (first != RecyclerView.NO_POSITION && first > 0) View.VISIBLE else View.GONE
        arrowRight?.visibility = if (last != RecyclerView.NO_POSITION && last < count - 1) View.VISIBLE else View.GONE
    }

    // Acelasi adapter ca in Plus (PlusTvFragment.BrowseAdapter).
    private inner class PlusAdapter : ListAdapter<PlusMenuController.Item, PlusAdapter.ViewHolder>(DiffCallback()) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.dan_card_browse, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            val context = fragment.requireContext()
            holder.title.text = if (item.titleRes != -1) fragment.getString(item.titleRes) else item.titleStr
            holder.icon.setImageResource(item.iconRes)
            DanButtonTheme.applyToCard(context, holder.cardBg, holder.focusBorder, holder.icon,
                    iconOverrideColorRes = menu.iconOverrideColorRes(item.id))
            holder.itemView.setOnClickListenerDebounced { menu.onItemClicked(item.id) }
            holder.itemView.setupDpadClickable(onFocus = { hasFocus ->
                holder.title.isSelected = hasFocus
                holder.focusBorder.visibility = if (hasFocus) View.VISIBLE else View.INVISIBLE
                holder.itemView.z = if (hasFocus) 20f else 0f
            })
            if (!Settings.device.isTv) holder.focusBorder.visibility = View.INVISIBLE
        }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.card_title)
            val icon: ImageView = view.findViewById(R.id.card_icon)
            val focusBorder: View = view.findViewById(R.id.focus_border)
            val cardBg: View = view.findViewById(R.id.card_bg)
        }
    }

    private class DiffCallback : DiffUtil.ItemCallback<PlusMenuController.Item>() {
        override fun areItemsTheSame(oldItem: PlusMenuController.Item, newItem: PlusMenuController.Item): Boolean =
            oldItem.id == newItem.id && (oldItem.titleRes == newItem.titleRes || oldItem.titleStr == newItem.titleStr)
        override fun areContentsTheSame(oldItem: PlusMenuController.Item, newItem: PlusMenuController.Item): Boolean = oldItem == newItem
    }
}
