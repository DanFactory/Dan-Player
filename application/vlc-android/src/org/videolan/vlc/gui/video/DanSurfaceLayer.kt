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

/*
 * Dan (2026-11-20) - "Suprafata (Surface)", varianta A/D.
 *
 * Un strat video PROPRIU al aplicatiei (SurfaceControl, Android 10+), plus unul pentru subtitrari.
 * VLC deseneaza mereu in aceleasi doua suprafete; stratul se muta (reparent) sub ancora ecranului
 * care arata filmul. Ancora = SurfaceView-ul din VLCVideoLayout, a carui pozitie/marime e
 * calculata de codul existent (Aspect Ratio neatins) - stratul doar o copiaza.
 *
 * Stratul traieste cat procesul: suprafata nu moare cand ancora dispare, doar ramane fara parinte
 * (invizibila). Activ doar cu bifa DAN_SURFACE_LAYER si Android 10+; altfel calea originala.
 */
package org.videolan.vlc.gui.video

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import org.videolan.libvlc.MediaPlayer
import org.videolan.tools.DAN_SURFACE_LAYER
import org.videolan.tools.Settings

@RequiresApi(Build.VERSION_CODES.Q)
object DanSurfaceLayer : MediaPlayer.ExternalSurfaceProvider {

    private const val TAG = "VLC/DanSurfaceLayer"

    // Dan (2026-11-25): diagnostic TEMPORAR (DanDiag.SURF) - starea stratului la fiecare pas.
    private fun d(msg: String, who: Boolean = false) {
        if (!org.videolan.tools.DanDiag.SURF) return
        val st = "releasePending=$releasePending voutOnLayer=$voutOnLayer handoff=$handoff anchor=${anchor?.let { Integer.toHexString(System.identityHashCode(it)) }} video=${videoControl?.let { Integer.toHexString(System.identityHashCode(it)) }} valid=${videoSurface?.isValid}"
        if (who) Log.i("DIAG_SURF", "$msg | $st", Throwable("cine")) else Log.i("DIAG_SURF", "$msg | $st")
    }

    private var videoControl: SurfaceControl? = null
    private var subtitlesControl: SurfaceControl? = null
    private var videoSurface: Surface? = null
    private var subtitlesSurface: Surface? = null
    private var anchor: SurfaceView? = null

    /**
     * Mutare intre ecrane in curs (ecran intreg <-> PIP): VLC ramane legat de strat, nu se
     * dezleaga si nu i se opreste pista video. Se armeaza doar daca VLC e DEJA pe strat.
     */
    @Volatile
    var handoff = false
        private set

    /**
     * Dan (2026-12-05): PIP SDR 2, film HDR - stratul video tinut ASCUNS de la intrarea in PIP pana la primul cadru SDR,
     * ca ultima imagine HDR ramasa pe el sa nu tina televizorul in HDR. Doar la intrarea in PIP SDR 2.
     */
    @Volatile
    var danHoldVideoHidden = false
        private set

    fun danHideVideoNow() {
        danHoldVideoHidden = true
        videoControl?.let { try { SurfaceControl.Transaction().setVisibility(it, false).apply() } catch (e: Exception) {} }
        Log.i(TAG, "PIP SDR 2: strat video ascuns (fara imaginea HDR ramasa)")
    }

    fun danReleaseVideoHidden(reason: String) {
        if (!danHoldVideoHidden) return
        danHoldVideoHidden = false
        if (anchor != null)
            videoControl?.let { try { SurfaceControl.Transaction().setVisibility(it, true).apply() } catch (e: Exception) {} }
        Log.i(TAG, "PIP SDR 2: strat video vizibil din nou ($reason)")
    }

    /** VLC e legat acum de strat (deseneaza in el). */
    @Volatile
    var voutOnLayer = false
        private set

    /**
     * Armeaza mutarea; true daca VLC chiar e pe strat (altfel calea veche).
     * hasVideo = false (piesa fara imagine, ex. audio pornit in PIP dupa un film): calea veche,
     * care reincarca lista si ajunge la playerul audio, nu la un player video negru.
     */
    fun beginHandoff(hasVideo: Boolean = true): Boolean {
        handoff = voutOnLayer && hasVideo
        d("beginHandoff(hasVideo=$hasVideo) -> $handoff")
        return handoff
    }

    override fun isHandoff(): Boolean = handoff

    /**
     * Dan (2026-11-24, varianta A - Tema/PLANURI/Suprafata-inchiderea-stratului-analiza-2026-11-24.md):
     * stratul pastreaza ULTIMUL cadru al filmului; ca filmul urmator sa nu-l arate, la urmatoarea
     * pornire noua (prepare) se face un strat nou, gol. DAR doar dupa o oprire REALA a redarii
     * (stop / eliberarea MediaPlayer-ului) - numai atunci VLC si-a distrus si afisajul "pus deoparte",
     * care tine suprafata stratului intre filme. Inainte (21.11) se arunca la orice dezlegare, iar
     * afisajul pus deoparte scria apoi intr-un strat aruncat = ecran negru (Mi Box, 24.11).
     * Se anuleaza daca VLC se leaga din nou de stratul existent.
     */
    private var releasePending = false

    override fun onVoutBound(bound: Boolean) {
        voutOnLayer = bound
        handoff = false
        if (bound) releasePending = false
        d("onVoutBound($bound)")
    }

    /**
     * Dan (2026-11-24): redarea a fost OPRITA de-a binelea (PlayerController.stop/release,
     * comutarea HW/SW). VLC nu mai deseneaza in strat si nu mai tine nimic din el.
     */
    fun onPlaybackStopped() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { onPlaybackStopped() }
            return
        }
        d("onPlaybackStopped (inainte)", true)
        releasePending = true
        voutOnLayer = false
        handoff = false
    }

    private fun releaseLayers() {
        d("releaseLayers", true)
        val video = videoControl
        val subtitles = subtitlesControl
        try {
            val t = SurfaceControl.Transaction()
            if (video != null) t.reparent(video, null)
            if (subtitles != null) t.reparent(subtitles, null)
            t.apply()
        } catch (e: Exception) {
            Log.e(TAG, "desprinderea stratului vechi a esuat", e)
        }
        videoSurface?.release()
        subtitlesSurface?.release()
        video?.release()
        subtitles?.release()
        videoSurface = null
        subtitlesSurface = null
        videoControl = null
        subtitlesControl = null
        anchor = null
        releasePending = false
    }

    /**
     * Dan (2026-11-25): "film nou = suprafata noua". Apelat intre filme (motorul a distrus deja
     * iesirea video a filmului vechi la schimbarea filmului): face un strat NOU, il pune sub ancora
     * curenta (ecran intreg sau PIP), VLC il primeste pe tacute (AWindow.danReplaceSurfaces, fara
     * callback-uri) si abia apoi stratul vechi se elibereaza. Suprafata veche, mostenita de la
     * decodorul HW, se strica sub sarcina (2k SW in PIP). false = nimic schimbat (calea veche).
     */
    /** Dan (2026-11-29): true cat filmul e in PIP pe desenatorul "TextureView HDR" (PopupManager). */
    @Volatile var danTexturePip = false
    /** Dan (2026-11-30): TEST 2 - filmul e in PIP pe gles2 (PopupManager), deci iesirea e sigur SDR. */
    @Volatile var danGlesPip = false

    fun renewForNextFilm(window: org.videolan.libvlc.AWindow): Boolean {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return false
        if (!voutOnLayer || handoff) return false
        // Dan (2026-11-29): "TextureView HDR" - filmul e pe desenatorul PIP, nu pe strat; mutat pe un strat nou
        // (ascuns in PIP) filmul urmator ramanea negru. Ramane pe desenator; stratul se reia la iesirea din PIP.
        if (danTexturePip) return false
        val oldVideo = videoControl ?: return false
        val oldSubtitles = subtitlesControl
        val oldVideoSurface = videoSurface
        val oldSubtitlesSurface = subtitlesSurface
        val currentAnchor = anchor
        val frame = currentAnchor?.holder?.surfaceFrame
        val w = frame?.width()?.takeIf { it > 0 } ?: lastWidth
        val h = frame?.height()?.takeIf { it > 0 } ?: lastHeight
        if (w <= 0 || h <= 0) return false
        // straturi noi (ensureLayers le creeaza doar daca lipsesc)
        videoControl = null
        subtitlesControl = null
        videoSurface = null
        subtitlesSurface = null
        anchor = null
        if (!ensureLayers(w, h) || (currentAnchor != null && !attachTo(currentAnchor, w, h))
                || !window.danReplaceSurfaces(videoSurface, subtitlesSurface)) {
            // nu s-a putut: se revine la stratul vechi, neatins
            d("renewForNextFilm: ESUAT, revin la stratul vechi")
            videoSurface?.release(); subtitlesSurface?.release()
            videoControl?.release(); subtitlesControl?.release()
            videoControl = oldVideo; subtitlesControl = oldSubtitles
            videoSurface = oldVideoSurface; subtitlesSurface = oldSubtitlesSurface
            anchor = currentAnchor
            return false
        }
        d("renewForNextFilm: strat nou ${w}x$h")
        try {
            val t = SurfaceControl.Transaction()
            t.reparent(oldVideo, null)
            if (oldSubtitles != null) t.reparent(oldSubtitles, null)
            t.apply()
        } catch (e: Exception) {
            Log.e(TAG, "desprinderea stratului vechi a esuat", e)
        }
        oldVideoSurface?.release()
        oldSubtitlesSurface?.release()
        oldVideo.release()
        oldSubtitles?.release()
        return true
    }

    private var lastWidth = 0
    private var lastHeight = 0

    /** Fereastra PIP: SurfaceView-ul ei devine ancora stratului. Intoarce callback-ul de scos. */
    /* Dan (2026-11-29): ancora ferestrei PIP. In PIP stratul de subtitrare e ASCUNS: tinut pe ecran (chiar gol) era un
     * strat in plus peste film, iar compozitorul box-ului (dovedit pe Streamer MediaTek, dumpsys SurfaceFlinger)
     * scotea atunci filmul de pe planul video -> amestecat pe placa grafica -> iesirea trecea pe SDR. Fara el:
     * 3 straturi, ca pe ecran intreg, filmul afisat direct, HDR pastrat. Pe ecran intreg subtitrarea ramane. */
    private var pipAnchor: SurfaceView? = null

    /* TEST Dan 29.11 seara "meniuri mereu SDR": in PIP, peste film, un strat GOL si transparent (nu se vede). Pe box-urile
     * cu putine planuri (Streamer) stratul in plus obliga compunerea pe placa grafica -> iesirea SDR in meniuri. Se
     * verifica pe toate box-urile daca e unitar. Pe ecran intreg stratul e ascuns. */
    private var danSdrControl: SurfaceControl? = null
    private var danSdrSurface: Surface? = null
    /** Dan (2026-11-30): stratul gol e pus acum (PIP) - iesirea trece pe SDR (Streamer). Citit de "HDR psihovizual dinamic". */
    @Volatile var danSdrShown = false
        private set
    private fun danSdrSet(shown: Boolean) {
        if (danSdrShown == shown) return
        danSdrShown = shown
        android.os.Handler(android.os.Looper.getMainLooper()).post { org.videolan.vlc.util.DanHdrUi.recompute() }
    }

    /** Dan (2026-12-09): Setari -> Subtitrari -> "Subtitrari in PIP" debifata -> fara stratul gol in PIP (drumul original):
     *  fara subtitrari in PIP si fara compunerea pe placa grafica. Bifata (implicit) = ca pana acum. */
    private fun danSubsInPip(): Boolean = try {
        org.videolan.tools.Settings.getInstance(org.videolan.resources.AppContextProvider.appContext).getBoolean("dan_subs_in_pip", true)
    } catch (e: Exception) { true }

    /** Dan (2026-12-23): bifa "Suprafata subtitrari PIP activa permanent" (2026-12-26: implicit OPRITA). */
    fun danLayerAlways(): Boolean = try {
        org.videolan.tools.Settings.getInstance(org.videolan.resources.AppContextProvider.appContext).getBoolean("dan_pip_layer_always", true)
    } catch (e: Exception) { false }

    /** Dan (2026-12-29): film SDR peste 1080p desenat prin GLES -> stratul gol nu se pune in PIP: imaginea e deja una obisnuita (nu pe
     *  planul video), iar stratul obliga compunerea pe placa grafica. Intreaba motorul FILMULUI (dupa o setare schimbata in PIP
     *  motorul programului e altul). */
    fun danGlesSdrBig(): Boolean = try {
        (org.videolan.vlc.PlaybackService.instance?.mediaplayer?.libVLC as? org.videolan.libvlc.LibVLC)?.danIsGlesSdrBig() == true
    } catch (e: Exception) { false }

    /** Dan (2026-12-10): filmul are o subtitrare aleasa? Fara subtitrare stratul gol din PIP nu se pune (nu are ce
     *  arata, doar ar trece filmul prin placa grafica = sacadarea de pe Streamer). */
    private fun danHasSubs(): Boolean = try {
        org.videolan.vlc.PlaybackService.instance?.spuTrack?.let { it.isNotEmpty() && it != "-1" } ?: true
    } catch (e: Exception) { true }

    /**
     * Dan (2026-12-12): PROTECTIA PIP la Cautare. Dovedit pe Streamer (MediaTek): cu filmul din PIP pe circuitul MDP, la
     * iesirea din Cautare imaginea pica (bucati de rama / Home / butoane). Cu stratul gol filmul e compus pe placa grafica
     * si nu mai pica (15 iesiri). Stratul se pune cat e deschisa Cautarea si se scoate la 2 s dupa iesire (la scoatere
     * poate aparea o clipire scurta). Universal - pe celelalte box-uri stratul doar trece compunerea pe placa grafica.
     */
    @Volatile var danProtect = false
        private set
    private val danProtectHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val danProtectOff = Runnable { danProtect = false; danProtectApply() }
    fun danPipProtect(on: Boolean) {
        danProtectHandler.removeCallbacks(danProtectOff)
        if (on) { if (!danProtect) { danProtect = true; danProtectApply() } }
        else danProtectHandler.postDelayed(danProtectOff, 2000)
    }
    /* Dan (2026-12-29): si la filmul SDR peste 1080p prin GLES deschis direct in PIP (fara foaie in rest) foaia revine cat e deschisa Cautarea */
    private fun danProtectApply() {
        onSpuChanged()
        if (danGlesSdrBig()) org.videolan.vlc.PlaybackService.instance?.danPipLayerRefresh()
    }

    /** Dan (2026-12-10): subtitrare aleasa / scoasa in timpul redarii - stratul gol din PIP se pune sau se scoate. */
    fun onSpuChanged() {
        val a = anchor ?: return
        if (a === pipAnchor && lastWidth > 0 && lastHeight > 0) attachTo(a, lastWidth, lastHeight)
    }

    /** Dan (2026-12-23): acelasi strat gol peste suprafata FERESTREI PIP, cand filmul SDR e deschis direct in PIP
     *  (varianta E: filmul sta pe suprafata ferestrei, nu pe stratul "Suprafata"). Filmele HDR (desenate de motorul PIP
     *  OpenGL, imagine obisnuita) nu au nevoie de el. show = false -> scos. */
    private var danWinSdrControl: SurfaceControl? = null
    private var danWinSdrSurface: Surface? = null
    private var danWinSdrParent: SurfaceControl? = null
    fun danWindowSdrLayer(view: SurfaceView?, show: Boolean) {
        try {
            val parent = view?.surfaceControl
            val existing = danWinSdrControl
            if (!show || parent == null) {
                if (existing != null) SurfaceControl.Transaction().reparent(existing, null).setVisibility(existing, false).apply()
                danWinSdrSurface?.release(); danWinSdrSurface = null
                existing?.release(); danWinSdrControl = null; danWinSdrParent = null
                if (existing != null) danSdrSet(false)
                return
            }
            if (existing != null && danWinSdrParent === parent) return
            if (existing != null) { danWinSdrSurface?.release(); danWinSdrSurface = null; existing.release() }
            val w = view.width.coerceAtLeast(1); val h = view.height.coerceAtLeast(1)
            val sc = SurfaceControl.Builder().setName("DanSdrLayerWin").setBufferSize(w, h)
                    .setFormat(PixelFormat.TRANSLUCENT).setOpaque(false).build()
            danWinSdrControl = sc; danWinSdrParent = parent
            val s = Surface(sc).also { danWinSdrSurface = it }
            SurfaceControl.Transaction().reparent(sc, parent).setLayer(sc, 10).setVisibility(sc, true).apply()
            s.lockCanvas(null)?.let { c ->
                c.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                s.unlockCanvasAndPost(c)
            }
            danSdrSet(true)
        } catch (e: Exception) {
            Log.w(TAG, "stratul gol din fereastra PIP a esuat: $e")
        }
    }

    private fun danSdrLayer(t: SurfaceControl.Transaction, parent: SurfaceControl, w: Int, h: Int, show: Boolean) {
        danSdrSet(show)
        val existing = danSdrControl
        if (!show) { if (existing != null) t.setVisibility(existing, false); return }
        try {
            val sc = existing ?: SurfaceControl.Builder().setName("DanSdrLayer").setBufferSize(w, h)
                    .setFormat(PixelFormat.TRANSLUCENT).setOpaque(false).build().also { danSdrControl = it }
            val s = danSdrSurface ?: Surface(sc).also { danSdrSurface = it }
            t.reparent(sc, parent).setLayer(sc, 2).setBufferSize(sc, w, h).setVisibility(sc, true)
            s.lockCanvas(null)?.let { c ->
                c.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                s.unlockCanvasAndPost(c)
            }
        } catch (e: Exception) {
            Log.w(TAG, "stratul gol din PIP a esuat: $e")
        }
    }
    fun attachPipAnchor(view: SurfaceView): SurfaceHolder.Callback {
        pipAnchor = view
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {}
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width > 0 && height > 0) onAnchorSizeChanged(view, width, height)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                onAnchorDetached(view)
            }
        }
        val holder = view.holder
        holder.addCallback(callback)
        val frame = holder.surfaceFrame
        if (holder.surface?.isValid == true && frame.width() > 0 && frame.height() > 0)
            onAnchorSizeChanged(view, frame.width(), frame.height())
        return callback
    }

    fun detachPipAnchor(view: SurfaceView, callback: SurfaceHolder.Callback?) {
        if (callback != null) view.holder.removeCallback(callback)
        onAnchorDetached(view)
    }

    /** Bifa activa (Android 10+ verificat de apelanti). Dan (2026-11-22): implicit ACTIVATA la prima
     *  instalare - acelasi implicit ca in preferences.xml. */
    fun isEnabled(context: Context): Boolean =
            Settings.getInstance(context).getBoolean(DAN_SURFACE_LAYER, true)

    private fun ensureLayers(width: Int, height: Int): Boolean {
        if (videoControl != null) return true
        d("ensureLayers: STRAT NOU ${width}x$height")
        return try {
            // marime reala de la creare: suprafata (Surface) unui strat 0x0 poate fi invalida
            // Dan (2026-11-28): stratul video e OPAC, ca suprafata clasica a Android (SurfaceView). Netransparent
            // declarat, compozitorul amesteca alpha din imagine peste fundalul negru: pe Nokia (Amlogic) placa
            // grafica deseneaza SW in RGBA_1010102 (2 biti de alpha) -> imagine intunecata / clipiri / negru.
            val video = SurfaceControl.Builder()
                    .setName("DanVideoLayer")
                    .setBufferSize(width, height)
                    .setOpaque(true)
                    .build()
            val subtitles = SurfaceControl.Builder()
                    .setName("DanSubtitlesLayer")
                    .setBufferSize(width, height)
                    .setFormat(PixelFormat.TRANSLUCENT)
                    .setOpaque(false)
                    .build()
            videoControl = video
            subtitlesControl = subtitles
            lastWidth = width; lastHeight = height
            videoSurface = Surface(video)
            subtitlesSurface = Surface(subtitles)
            true
        } catch (e: Exception) {
            Log.e(TAG, "nu s-a putut crea stratul video", e)
            false
        }
    }

    private fun attachTo(newAnchor: SurfaceView, width: Int, height: Int): Boolean {
        d("attachTo(${Integer.toHexString(System.identityHashCode(newAnchor))}, ${width}x$height)")
        if (!ensureLayers(width, height)) return false
        val parent = newAnchor.surfaceControl ?: return false
        val video = videoControl ?: return false
        val subtitles = subtitlesControl ?: return false
        return try {
            SurfaceControl.Transaction()
                    .reparent(video, parent)
                    .setLayer(video, 0)
                    .setBufferSize(video, width, height)
                    .setVisibility(video, !danHoldVideoHidden)   // Dan (2026-12-05): PIP SDR 2 - ascuns pana la primul cadru SDR
                    .reparent(subtitles, parent)
                    .setLayer(subtitles, 1)
                    .setBufferSize(subtitles, width, height)
                    // TEST Dan 29.11 seara: subtitrarile din nou vizibile si in PIP (ca inainte de 370a89e24).
                    // Dan (2026-12-09): "Subtitrari in PIP" debifata -> stratul de subtitrari ascuns in PIP (pe orice box)
                    .setVisibility(subtitles, newAnchor !== pipAnchor || danSubsInPip())
                    // Dan (2026-12-23): bifa "Suprafata subtitrari PIP activa permanent" (implicit oprita, 26.12) -> stratul gol la ORICE
                    // film in PIP, independent de "Subtitrari in PIP" (care ascunde doar subtitrarea): fara el filmul HW sta pe planul
                    // video si orice strat aparut peste PIP (bara de volum) il muta pe placa grafica si inapoi -> luminozitatea sare
                    // (masurat .253 22-23.12). Pret: compunerea pe placa grafica. Debifata = regula Nr.96 (doar cu subtitrare aleasa).
                    .also { t -> danSdrLayer(t, parent, width, height, newAnchor === pipAnchor &&
                            (danProtect || !danGlesSdrBig() && (danLayerAlways() || (danSubsInPip() && danHasSubs())))) }
                    .apply()
            anchor = newAnchor
            lastWidth = width; lastHeight = height
            true
        } catch (e: Exception) {
            Log.e(TAG, "mutarea stratului a esuat", e)
            false
        }
    }

    override fun prepare(width: Int, height: Int): Boolean {
        d("prepare(${width}x$height)", true)
        if (releasePending && !voutOnLayer) releaseLayers()
        if (!ensureLayers(width, height)) return false
        if (anchor != null) return true
        val video = videoControl ?: return false
        val subtitles = subtitlesControl ?: return false
        return try {
            SurfaceControl.Transaction()
                    .setBufferSize(video, width, height)
                    .setBufferSize(subtitles, width, height)
                    .apply()
            videoSurface?.isValid == true
        } catch (e: Exception) {
            Log.e(TAG, "pregatirea stratului a esuat", e)
            false
        }
    }

    override fun onAnchorSizeChanged(anchor: SurfaceView, width: Int, height: Int) {
        d("onAnchorSizeChanged(${Integer.toHexString(System.identityHashCode(anchor))}, ${width}x$height)")
        if (width > 0 && height > 0) { lastWidth = width; lastHeight = height }
        if (anchor !== this.anchor) {
            // ancora si-a refacut suprafata (ex. revenire din fundal) - stratul revine sub ea
            attachTo(anchor, width, height)
            return
        }
        val video = videoControl ?: return
        val subtitles = subtitlesControl ?: return
        try {
            SurfaceControl.Transaction()
                    .setBufferSize(video, width, height)
                    .setBufferSize(subtitles, width, height)
                    .apply()
        } catch (e: Exception) {
            Log.e(TAG, "redimensionarea stratului a esuat", e)
        }
    }

    override fun onAnchorDetached(anchor: SurfaceView) {
        d("onAnchorDetached(${Integer.toHexString(System.identityHashCode(anchor))})", true)
        if (anchor !== this.anchor) return
        this.anchor = null
        val video = videoControl ?: return
        val subtitles = subtitlesControl ?: return
        try {
            SurfaceControl.Transaction()
                    .reparent(video, null)
                    .setVisibility(video, false)
                    .reparent(subtitles, null)
                    .setVisibility(subtitles, false)
                    .also { t -> danSdrControl?.let { t.reparent(it, null).setVisibility(it, false) } }.also { danSdrSet(false) } // TEST meniuri SDR
                    .apply()
        } catch (e: Exception) {
            Log.e(TAG, "desprinderea stratului a esuat", e)
        }
    }

    override fun getVideoSurface(): Surface? = videoSurface

    override fun getSubtitlesSurface(): Surface? = subtitlesSurface
}
