package org.videolan.vlc.gui.touch

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R

/**
 * Dan (2026-12-29): DOAR TELEFON / TABLETA - butoanele in plus din fereastra PIP: anterior, urmator (lista de minim 2) si linia
 * (ascunde fereastra, sunetul continua). Au fisierul lor xml; video_popup.xml ramane al TV-ului.
 */
internal class DanTouchPipButtons(private val service: PlaybackService, root: ViewGroup, before: View, keepVisible: () -> Unit) {
    private val previous: View
    private val next: View
    private val minimize: View

    init {
        LayoutInflater.from(service.applicationContext).inflate(R.layout.dan_popup_touch, root, true)
        previous = root.findViewById(R.id.popup_touch_previous)
        next = root.findViewById(R.id.popup_touch_next)
        minimize = root.findViewById(R.id.popup_touch_minimize)
        // sub butoanele de sus: acolo unde cutiile se ating, cele de sus au prioritate
        listOf(previous, next, minimize).forEach {
            root.removeView(it)
            root.addView(it, root.indexOfChild(before), it.layoutParams)
        }
        previous.setOnClickListener { keepVisible(); service.previous(false) }
        next.setOnClickListener { keepVisible(); if (service.hasNext()) service.next() }
        minimize.setOnClickListener { service.danMinimizePopup() }
    }

    fun show(visibility: Int) {
        minimize.visibility = visibility
        val list = if (service.mediaListSize >= 2) visibility else View.GONE
        previous.visibility = list
        next.visibility = list
    }
}
