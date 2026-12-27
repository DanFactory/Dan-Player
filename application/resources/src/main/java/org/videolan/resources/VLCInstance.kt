/*****************************************************************************
 * VLCInstance.java
 *
 * Copyright © 2011-2014 VLC authors and VideoLAN
 *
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
 */

package org.videolan.resources

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.videolan.libvlc.FactoryManager
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.interfaces.ILibVLC
import org.videolan.libvlc.interfaces.ILibVLCFactory
import org.videolan.libvlc.util.VLCUtil
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.resources.VLCInstance.init
import org.videolan.resources.util.VLCCrashHandler
import org.videolan.tools.SingletonHolder

object VLCInstance : SingletonHolder<ILibVLC, Context>({ init(it.applicationContext) }) {
    const val TAG = "VLC/UiTools/VLCInstance"

    @SuppressLint("StaticFieldLeak")
    private lateinit var sLibVLC: ILibVLC

    private val libVLCFactory= FactoryManager.getFactory(ILibVLCFactory.factoryId) as ILibVLCFactory

    @Throws(IllegalStateException::class)
    fun init(ctx: Context) : ILibVLC {
        Thread.setDefaultUncaughtExceptionHandler(VLCCrashHandler())

        if (!VLCUtil.hasCompatibleCPU(ctx)) {
            Log.e(TAG, VLCUtil.getErrorMsg())
            throw IllegalStateException("LibVLC initialisation failed: " + VLCUtil.getErrorMsg())
        }

        // TODO change LibVLC signature to accept a List instead of an ArrayList
        sLibVLC = libVLCFactory.getFromOptions(ctx, VLCOptions.libOptions)
        danHwMemLoad(ctx)
        return sLibVLC
    }

    /* Dan (2026-12-05, H264): memoria "profil nedeclarat = se incearca pe hardware" - per box, per (tip + profil):
     * 1 = merge pe HW, 0 = nu merge (direct SW). Data motorului la pornire, salvata inapoi din motor. */
    private const val KEY_DAN_HW_PROFILE_MEM = "dan_hw_profile_mem"

    private fun danHwMemLoad(ctx: Context) {
        val mem = org.videolan.tools.Settings.getInstance(ctx).getString(KEY_DAN_HW_PROFILE_MEM, "") ?: ""
        (sLibVLC as? LibVLC)?.danSetHwProfileMem(mem)
    }

    fun danHwMemSave(ctx: Context) {
        if (!::sLibVLC.isInitialized) return
        val lib = sLibVLC as? LibVLC ?: return
        val mem = lib.danGetHwProfileMem()
        val prefs = org.videolan.tools.Settings.getInstance(ctx)
        if (mem.isNotEmpty() && mem != prefs.getString(KEY_DAN_HW_PROFILE_MEM, "")) {
            prefs.edit().putString(KEY_DAN_HW_PROFILE_MEM, mem).apply()
            Log.i(TAG, "dan profil nedeclarat: memorie salvata $mem")
        }
    }

    /** Dan (2026-12-27): repornirile merg pe rand. Doua schimbari rapide in setari porneau doua reporniri deodata: una dadea
     *  medialibrary motorul pe care cealalta tocmai il eliberase -> SIGSEGV in setLibVLCInstance (jurnal .197, 03:56). */
    private val restartLock = kotlinx.coroutines.sync.Mutex()

    @Throws(IllegalStateException::class)
    suspend fun restart() = withContext(Dispatchers.IO) {
        restartLock.lock()
        try {
            restartLocked()
        } finally {
            restartLock.unlock()
        }
    }

    private fun restartLocked() {
        danHwMemSave(AppContextProvider.appContext)
        sLibVLC.release()
        sLibVLC = libVLCFactory.getFromOptions(AppContextProvider.appContext, VLCOptions.libOptions)
        instance = sLibVLC
        danHwMemLoad(AppContextProvider.appContext)
        if (org.videolan.tools.DanDiag.INST) android.util.Log.i("DIAG_INST", "VLCInstance.restart: motor nou=${System.identityHashCode(sLibVLC)} marime=${VLCOptions.libOptions.firstOrNull { it.startsWith("--freetype-rel-fontsize") }}")
        Medialibrary.getInstance().setLibVLCInstance((sLibVLC as LibVLC).instance)
    }

    fun testCompatibleCPU(context: Context): Boolean {
        return if (!VLCUtil.hasCompatibleCPU(context)) {
            if (context is Activity) {
                val i = Intent(Intent.ACTION_VIEW).setClassName(context.applicationContext, COMPATERROR_ACTIVITY)
                context.startActivity(i)
            }
            false
        } else true
    }
}
