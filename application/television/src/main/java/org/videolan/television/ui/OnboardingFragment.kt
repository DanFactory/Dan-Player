/*
 * ************************************************************************
 *  OnboardingFragment.kt
 * *************************************************************************
 * Copyright © 2021 VLC authors and VideoLAN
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

package org.videolan.television.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.leanback.app.OnboardingSupportFragment
import org.videolan.resources.TV_MAIN_ACTIVITY
import org.videolan.resources.util.canReadStorage
import org.videolan.resources.util.isExternalStorageManager
import org.videolan.television.R
import org.videolan.tools.KEY_TV_ONBOARDING_DONE
import org.videolan.tools.Settings
import org.videolan.tools.putSingle
import org.videolan.vlc.util.Permissions

/**
 * Dan (2026-12-07): prima pornire pe TV - 4 pasi: Bun venit / Acces la fisiere / Afisare peste alte aplicatii (PIP) / Gata.
 * Pasii de permisiune deschid pagina din Setari; cat stai acolo, playerul verifica permisiunea de cateva ori pe secunda si,
 * cand e data, INCHIDE singur pagina (finishActivity) si trece la pasul urmator. Fara VLC in texte. Sageata inainte = sari peste.
 */
class OnboardingFragment : OnboardingSupportFragment() {
    override fun getPageCount() = 4

    private val handler = Handler(Looper.getMainLooper())
    private var waitingFor = 0          // REQ_FILES / REQ_OVERLAY cat asteptam in Setari
    private var waitStart = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startButtonText = getString(org.videolan.resources.R.string.dan_onb_start)
        arrowColor = ContextCompat.getColor(requireActivity(), R.color.white)
    }

    private fun filesOk() = canReadStorage(requireActivity())
    private fun overlayOk() = Permissions.canDrawOverlays(requireActivity())

    override fun getPageTitle(pageIndex: Int) = getString(when (pageIndex) {
        0 -> org.videolan.resources.R.string.dan_onb_welcome_title
        1 -> org.videolan.resources.R.string.dan_onb_files_title
        2 -> org.videolan.resources.R.string.dan_onb_overlay_title
        else -> org.videolan.resources.R.string.dan_onb_done_title
    })

    override fun getPageDescription(pageIndex: Int) = getString(when (pageIndex) {
        0 -> org.videolan.resources.R.string.dan_onb_welcome_desc
        1 -> if (filesOk()) org.videolan.resources.R.string.dan_onb_files_ok else org.videolan.resources.R.string.dan_onb_files_desc
        2 -> if (overlayOk()) org.videolan.resources.R.string.dan_onb_overlay_ok else org.videolan.resources.R.string.dan_onb_overlay_desc
        else -> org.videolan.resources.R.string.dan_onb_done_desc
    })

    override fun onCreateBackgroundView(inflater: LayoutInflater?, container: ViewGroup?) =
        View(activity).apply { setBackgroundColor(ContextCompat.getColor(requireActivity(), R.color.onboarding_grey)) }

    /** Dan (2026-12-07): sigla mica (era la marimea intreaga a zonei). */
    override fun onCreateContentView(inflater: LayoutInflater?, container: ViewGroup?): View {
        val size = (120 * resources.displayMetrics.density).toInt()
        val frame = FrameLayout(requireActivity())
        frame.addView(ImageView(requireActivity()).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        return frame
    }

    override fun onPageChanged(newPage: Int, previousPage: Int) {
        super.onPageChanged(newPage, previousPage)
        when (newPage) {
            1 -> if (!filesOk()) askFiles()
            2 -> if (!overlayOk()) askOverlay()
        }
    }

    private fun askFiles() {
        val act = requireActivity()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.fromParts("package", act.packageName, null))
            if (open(intent, REQ_FILES)) return
        }
        Permissions.checkReadStoragePermission(act)   // Android vechi / fara pagina: cererea clasica
    }

    private fun askOverlay() {
        val act = requireActivity()
        val intent = Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${act.packageName}"))
        open(intent, REQ_OVERLAY)
    }

    /** Pagina din Setari deschisa PENTRU REZULTAT (in sarcina playerului) -> o putem inchide noi cand permisiunea e data. */
    private fun open(intent: Intent, req: Int): Boolean = try {
        if (intent.resolveActivity(requireActivity().packageManager) == null) false else {
            @Suppress("DEPRECATION") requireActivity().startActivityForResult(intent, req)
            waitingFor = req
            waitStart = System.currentTimeMillis()
            handler.removeCallbacks(watch)
            handler.postDelayed(watch, 400)
            true
        }
    } catch (e: Exception) { false }

    /** Cat stai in Setari: permisiunea data -> pagina inchisa, pasul urmator. Se opreste dupa 5 minute. */
    private val watch = object : Runnable {
        override fun run() {
            val act = activity ?: return
            val ok = when (waitingFor) { REQ_FILES -> filesOk() || isExternalStorageManager(); REQ_OVERLAY -> overlayOk(); else -> return }
            if (ok) {
                val req = waitingFor
                waitingFor = 0
                try { act.finishActivity(req) } catch (e: Exception) {}
                handler.postDelayed({ if (isAdded && getCurrentPageIndex() < pageCount - 1) moveToNextPage() }, 300)
                return
            }
            if (System.currentTimeMillis() - waitStart < 5 * 60_000L) handler.postDelayed(this, 400) else waitingFor = 0
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onFinishFragment() {
        super.onFinishFragment()
        // Dan (2026-12-17): fara permisiunile cerute nu se intra in player - pasii o iau de la capat
        if (!Permissions.danOnboardingPermsOk(requireActivity())) {
            val act = requireActivity()
            act.finish()
            startActivity(Intent(act.intent).setClassName(act, act.javaClass.name))
            return
        }
        Settings.getInstance(requireActivity()).putSingle(KEY_TV_ONBOARDING_DONE, true)
        requireActivity().finish()
        val intent = Intent(Intent.ACTION_VIEW).setClassName(requireActivity(), TV_MAIN_ACTIVITY)
        startActivity(intent)
    }

    override fun onCreateForegroundView(inflater: LayoutInflater?, container: ViewGroup?) = null

    companion object {
        private const val REQ_FILES = 7101
        private const val REQ_OVERLAY = 7102
    }
}
