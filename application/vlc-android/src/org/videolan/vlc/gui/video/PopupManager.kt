/*
 * ************************************************************************
 *  PopupManager.java
 * *************************************************************************
 *  Copyright © 2016 VLC authors and VideoLAN
 *  Author: Geoffrey Métais
 *
 *  This program is free software; you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation; either version 2 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program; if not, write to the Free Software
 *  Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *
 *  *************************************************************************
 */

package org.videolan.vlc.gui.video

import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.net.Uri
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.view.GestureDetectorCompat
import androidx.lifecycle.Observer
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.ACTION_REMOTE_PLAYPAUSE
import org.videolan.resources.ACTION_REMOTE_STOP
import org.videolan.resources.util.registerReceiverCompat
import org.videolan.resources.ACTION_REMOTE_SWITCH_VIDEO
import org.videolan.resources.NotificationIds
import org.videolan.resources.util.startForegroundCompat
import org.videolan.resources.util.stopForegroundCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.tools.AppScope
import org.videolan.tools.POPUP_KEEPSCREEN
import org.videolan.tools.Settings
import org.videolan.tools.VIDEO_RESUME_TIME
import org.videolan.tools.VIDEO_RESUME_URI
import org.videolan.tools.putSingle
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.helpers.AudioUtil
import org.videolan.vlc.gui.helpers.MISC_CHANNEL_ID
import org.videolan.vlc.gui.view.PopupLayout
import org.videolan.vlc.isVLC4
import org.videolan.vlc.util.getPendingIntent
import kotlin.math.absoluteValue
import kotlin.math.floor

class PopupManager(private val service: PlaybackService) : PlaybackService.Callback, GestureDetector.OnDoubleTapListener, View.OnClickListener, GestureDetector.OnGestureListener, IVLCVout.OnNewVideoLayoutListener, IVLCVout.Callback {

    private var rootView: PopupLayout? = null
    /** Dan (2026-11-28): log TEMPORAR DIAG_LOAD - radacina ferestrei PIP. */
    fun danRoot(): View? = rootView
    private lateinit var expandButton: ImageView
    private lateinit var closeButton: ImageView
    private lateinit var playPauseButton: ImageView
    private var danTouchButtons: org.videolan.vlc.gui.touch.DanTouchPipButtons? = null   // Dan (2026-12-29): DOAR telefon/tableta; pe TV null
    // Dan - Obiectiv PIP nativ VLC, punctul 4 (fix v2): butoane REALE ale meniului D-pad,
    // distincte de expandButton/closeButton de mai sus (acelea raman doar pt. tap tactil).
    private lateinit var menuRow: View
    private lateinit var menuExpandButton: ImageView
    private lateinit var menuCloseButton: ImageView
    private lateinit var menuPreviousButton: ImageView
    private lateinit var menuNextButton: ImageView
    // Dan (2026-09-26): Pauza, intre Inchide si Urmator. Aceeasi actiune ca butonul tactil de
    // pauza, si acelasi simbol - vezi updatePlayPauseIcon().
    private lateinit var menuStillButton: ImageView
    // Dan (2026-12-28): accesibilitatea = modul OPTIONAL (application/pip-accessibility, README.md acolo). null = modulul nu e
    // in pachet (implicit): fara randul "accesibilitate", fara mesajul "activeaza ... in accesibilitate".
    private val danAccessibility = DanPipAccessibility.module
    private var menuAccessibility: View? = null   // randul modulului; null si cand device-ul nu are ecranul de Accesibilitate
    private var doubleBackHint: android.widget.TextView? = null
    // Dan (2026-09-27): poza aratata cand piesa nu are imagine (audio). Vezi updateAudioCover().
    private var audioCoverView: ImageView? = null
    private val alwaysOn: Boolean = Settings.getInstance(service).getBoolean(POPUP_KEEPSCREEN, false)
    // Dan - Obiectiv PIP nativ VLC, punctul 1: setat DOAR de PlaybackService.showPopupDirect(),
    // niciodata de switchToPopup() (calea veche, unde media chiar ruleaza deja). Consumat o
    // singura data in onSurfacesCreated() - vezi comentariul de acolo pentru motiv.
    var startPlaybackOnSurfaceReady = false
    // Dan (2026-11-20): "Suprafata (Surface)" - SurfaceView-ul ferestrei ca ancora a stratului video
    private var layerAnchor: android.view.SurfaceView? = null
    private var layerAnchorCallback: android.view.SurfaceHolder.Callback? = null
    var observer: Observer<Boolean> = Observer {
        if (!it) {
            removePopup()
        }}

    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val visibility = if (msg.what == SHOW_BUTTONS) View.VISIBLE else View.GONE
            playPauseButton.visibility = visibility
            closeButton.visibility = visibility
            expandButton.visibility = visibility
            danTouchButtons?.show(visibility)
        }
    }

    /* Dan (2026-12-06): NEGRUL DIN RAMA - pus din start in rama (video_popup.xml); se ascunde la primul cadru desenat de un
     * afisaj NOU (deschis dupa ce negrul a fost pus: dan-vout-gen creste) - cadrele afisajului care se opreste (ecranul intreg)
     * nu-l mai ascund. La film nou (redarea veche oprita) ajunge primul cadru, fara afisaj nou (afisajul poate fi refolosit).
     * Scos de la inceput la trecerea originala pe strat si la audio. Plasa: dupa 15 s se ascunde oricum. */
    private var danBlackCoverStart = 0
    private var danBlackCoverSince = 0L
    private var danBlackCoverGen = 0
    private var danBlackCoverNeedNew = false
    /** PIP SDR verifica inca tipul filmului (HDR/SDR) - negrul nu se ascunde pana la verificare. */
    private var danBlackCoverHold = false

    private fun danLibVlc() = org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC
    private fun danVoutFrame(): Int = danLibVlc()?.danGetVoutFrame() ?: 0
    private fun danVoutGen(): Int = danLibVlc()?.danGetVoutGen() ?: 0

    /** Dan (2026-12-06): imaginea se opreste (pista video oprita) cat fereastra e deschisa -> negrul revine IMEDIAT. */
    fun danVideoStopping() {
        // Dan (2026-12-13, EROARE CIRCULARA nr.2 - PIP mixt): si cand urmeaza o piesa AUDIO. Altfel intre sfarsitul filmului si
        // coperta piesei (~1,2 s, jurnal .253 18:51) rama era goala / transparenta. Negrul sta sub coperta cat se vede ea si
        // se ascunde normal la primul cadru al filmului urmator (danBlackCoverWatch continua sa urmareasca).
        if (rootView != null) danBlackCoverShow("imaginea oprita", true)
    }

    /** [needNewVout] = ascuns doar dupa ce un afisaj NOU a desenat (cand afisajul vechi poate inca desena). */
    private fun danBlackCoverShow(why: String, needNewVout: Boolean) {
        val cover = rootView?.findViewById<View>(R.id.popup_black_cover) ?: return
        handler.removeCallbacks(danBlackCoverWatch)
        danBlackCoverStart = danVoutFrame()
        danBlackCoverGen = danVoutGen()
        danBlackCoverNeedNew = needNewVout
        danBlackCoverSince = android.os.SystemClock.elapsedRealtime()
        cover.visibility = View.VISIBLE
        Log.i(TAG, "PIP: negru in rama ($why)")
        handler.postDelayed(danBlackCoverWatch, 50)
    }

    private val danBlackCoverWatch = object : Runnable {
        override fun run() {
            val cover = rootView?.findViewById<View>(R.id.popup_black_cover) ?: return
            if (cover.visibility != View.VISIBLE) return
            // Dan (2026-12-13): coperta unei piese audio e pe ecran -> negrul ramane sub ea. Urmarirea CONTINUA (nu se
            // opreste): cand vine filmul urmator, coperta dispare si negrul se ascunde la primul lui cadru (altfel ecran negru).
            if (audioCoverView?.visibility == View.VISIBLE) {
                handler.postDelayed(this, 50)
                return
            }
            val waited = android.os.SystemClock.elapsedRealtime() - danBlackCoverSince
            val gen = danVoutGen()
            if (gen != danBlackCoverGen) {
                // afisaj nou deschis: de acum conteaza doar cadrele lui (doar cel mai nou afisaj numara)
                danBlackCoverGen = gen
                danBlackCoverStart = danVoutFrame()
                danBlackCoverNeedNew = false
            } else if (!danBlackCoverNeedNew && !danBlackCoverHold && danVoutFrame() != danBlackCoverStart || waited > 15000) {
                cover.visibility = View.GONE
                Log.i(TAG, "PIP: negrul din rama ascuns dupa $waited ms (${if (waited > 15000) "plasa 15 s" else "primul cadru"})")
                // Dan (2026-12-29): abia acum se stie daca filmul e SDR peste 1080p prin GLES (atunci fara stratul gol)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DanSurfaceLayer.danSdrShown && DanSurfaceLayer.danGlesSdrBig()) DanSurfaceLayer.onSpuChanged()
                danWindowLayerUpdate()
                return
            }
            handler.postDelayed(this, 50)
        }
    }

    /** Dan (2026-12-23): film deschis direct in PIP (varianta E, pe suprafata ferestrei) - dupa primul cadru motorul a decis
     *  deja SDR / HDR: film SDR -> stratul gol peste suprafata ferestrei (ca pe stratul "Suprafata"), HDR / audio -> fara. */
    fun danWindowLayerUpdate() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val sv = rootView?.findViewById<android.view.SurfaceView>(R.id.player_surface_sv)
        val onWindow = org.videolan.libvlc.AWindow.sDanPipSep && sv != null && sv.visibility == View.VISIBLE
        val video = service.currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO
        val show = onWindow && video && DanSurfaceLayer.danLayerAlways() && !danFilmIsHdr() && (DanSurfaceLayer.danProtect || !DanSurfaceLayer.danGlesSdrBig())
        DanSurfaceLayer.danWindowSdrLayer(if (show) sv else null, show)
    }

    /* Dan (2026-12-27): la oprire motorul se opreste in spate (PlayerController.release). Fereastra distrusa cat el inca
     * deseneaza prin GLES = interblocare in driverul NVIDIA (Shield, ANR 27.12 15:26 si 17:02): firul principal in
     * Surface.disconnect asteapta desenul, desenul asteapta suprafata. Acum: fereastra dispare imediat de pe ecran si e
     * distrusa abia dupa ce motorul s-a oprit. La trecerea pe ecran intreg (ANR 27.12 17:42 si 17:53) motorul nu se opreste,
     * dar isi inchide iesirea veche: fereastra e distrusa dupa ce el anunta ca a eliberat-o (AWindow). Filmul mutat pe
     * stratul "Suprafata" (movedAway) nu foloseste fereastra -> inchisa pe loc, ca inainte. */
    private fun danCloseWhenEngineStopped(view: PopupLayout, movedAway: Boolean) {
        val main = Handler(Looper.getMainLooper())
        var closed = false
        val close = Runnable {
            if (!closed) {
                closed = true
                view.close()
            }
        }
        val job = service.playlistManager.player.danReleaseJob
        if (job != null && !job.isCompleted) {
            view.danHideForClose()
            job.invokeOnCompletion { main.post(close) }
        } else if (!movedAway && (service.vout as? org.videolan.libvlc.AWindow)?.danAfterEngineRelease(close) == true) {
            view.danHideForClose()
            main.postDelayed(close, 10000)   // plasa: fereastra nu ramane niciodata agatata
        } else close.run()
    }

    fun removePopup() {
        handler.removeCallbacks(danImgRetryRun)   // Dan (2026-12-23)
        handler.removeCallbacks(danStreamCardRun)   // Dan (2026-12-25)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DanSurfaceLayer.danWindowSdrLayer(null, false)   // Dan (2026-12-23)
        // Dan (2026-12-12): "Fara tranzitie" (PIP SDR) - UNIVERSAL: oricum se iese din PIP spre ecranul intreg (Now Playing,
        // playlist, History, extindere), saltul la cadrul-cheie se face cand filmul apare pe ecranul intreg (PlaybackService)
        if (danPipSdrJump(service) == true) service.danReturnJumpAt = android.os.SystemClock.elapsedRealtime()
        handler.removeCallbacks(danBlackCoverWatch)   // Dan (2026-12-06): negrul din rama
        org.videolan.libvlc.AWindow.sDanPipSep = false   // Dan (2026-12-02): motorul nou PIP SDR - inainte de orice mutare
        // Dan (2026-12-06): fereastra PIP View inchisa -> setarile de imagine se aplica din nou (ecranul intreg)
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danSetPipViewWin(0)
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danSet709Pip(false)   // Dan 06.12: "709"
        handler.removeCallbacks(danPipTypeCheck)   // Dan (2026-12-05)
        if (danPipSdrMode()) danPipSdrGuard(false)   // Dan (2026-12-05): garda HDR oprita la inchiderea ferestrei
        // Dan (2026-12-06): PIP SDR - fereastra se inchide DE TOT (nu redeschidere la film nou) cu filmul pe decodorul de garda
        // (dan_pip_sdr, citeste SDR): pista video repornita o data -> ecranul intreg porneste pe decodorul original, HDR
        // (altfel ecranul intreg ramanea SDR). Ca la iesirea PIP SDR 2.
        if (danPipSdrMode() && !danKeepOldWindow && !danSepCycling) {
            val danDec = try { service.mediaplayer.getActiveVideoDecoder() } catch (e: Exception) { null }
            if (danDec == "dan_pip_sdr" && service.currentVideoTrack != null && service.isPlaying) {
                service.setVideoTrackEnabled(false)
                service.setVideoTrackEnabled(true)
                Log.i(TAG, "PIP SDR: iesire - film pe decodorul de garda, pista video repornita pe decodorul original")
            }
        }
        danPipSdr2Stop()   // Dan (2026-12-04): PIP SDR 2 - semnal oprit, decodorul original revine (HDR)
        danTexClassic = false   // Dan (2026-12-02): motorul TextureView clasic
        handler.removeCallbacks(danSdrSwitch)
        org.videolan.vlc.util.DanHdrUi.danPipHdrListener = null
        DanSurfaceLayer.danGlesPip = false
        org.videolan.vlc.util.DanHdrUi.setPipOpen(false)
        service.isInPiPMode.removeObserver(observer)
        // If the popup is killed from the x button, isInPiPMode will still be true
        // and when reopening the app will restart the video player
        service.isInPiPMode.value = false
        hideNotification()
        val view = rootView ?: return
        service.removeCallback(this)
        val vlcVout = service.vout
        val anchor = layerAnchor
        val danMovedAway = (danTextureMode || anchor != null) && DanSurfaceLayer.handoff
        if (danTextureMode) {
            // "TextureView HDR": filmul inapoi pe stratul "Suprafata" (fara repornire); la extindere playerul il preia
            // de acolo, ca pe drumul cu strat. La inchiderea de tot se dezleaga ca pana acum.
            danEndTextureHdr()
            if (DanSurfaceLayer.handoff) {
                vlcVout?.setOnNewVideoLayoutListener(null)
                vlcVout?.removeCallback(this)
            } else {
                vlcVout?.detachViews()
                DanSurfaceLayer.onVoutBound(false)
            }
        } else if (anchor != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Dan (2026-11-20): fereastra a folosit stratul video. La mutarea spre ecran intreg
            // VLC ramane pe strat (nu se dezleaga); la inchidere se dezleaga ca pana acum.
            DanSurfaceLayer.detachPipAnchor(anchor, layerAnchorCallback)
            layerAnchor = null
            layerAnchorCallback = null
            if (DanSurfaceLayer.handoff) {
                vlcVout?.setOnNewVideoLayoutListener(null)
                // Dan (2026-11-21): fereastra veche nu mai trebuie sa reactioneze la suprafete
                // (pornita direct pe strat, ea ascultase onSurfacesCreated - salt/repornire).
                vlcVout?.removeCallback(this)
            } else {
                vlcVout?.detachViews()
                DanSurfaceLayer.onVoutBound(false)
            }
        } else vlcVout?.detachViews()
        if (danKeepOldWindow) {
            // Dan (2026-12-06): PIP SDR inlocuieste fereastra (film nou / tip schimbat) - fereastra veche, deja DOAR NEAGRA
            // (imaginea oprita), ramane pe ecran pana la primul desen al celei noi: fara golul de ~80 ms prin care se vedea
            // in spate. Nimic din film nu se pastreaza. Plasa: scoasa oricum dupa 1 s.
            danKeepOldWindow = false
            view.findViewById<View>(R.id.popup_black_cover)?.visibility = View.VISIBLE
            danOldWindow?.let { danCloseOldWindow("inca una veche") }
            danOldWindow = view
            handler.postDelayed({ danCloseOldWindow("plasa 1 s") }, 1000)
        } else danCloseWhenEngineStopped(view, danMovedAway)
        rootView = null
        danCenterMessage()   // Dan (2026-12-26): fereastra inchisa -> si mesajul din mijlocul ecranului
        Settings.getInstance(service).unregisterOnSharedPreferenceChangeListener(danFramePrefs)
        handler.removeCallbacks(danFrameRefresh)
        danAccessibility?.stopObserving(service)
        danStopHomeListening()
        hintHandler.removeCallbacks(hintSwitch)
        doubleBackHint = null
    }

    /*
     * Dan (2026-11-29): Setari -> Video -> "TextureView HDR". Filmul HDR intra in PIP pe TextureView (desenat de
     * aplicatie -> iesirea SDR pe orice box), chiar daca e bifat SurfaceView. FARA repornirea decodorului: textura
     * desenatorului PIP (DanTexturePipRenderer, deseneaza pe TextureView la marimea ferestrei, culoare mai vie) ii e
     * data motorului prin AWindow.danReplaceSurfaces, iar afisarea + decodorul se muta pe ea
     * (display.c DanCheckSurfaceSwap + mediacodec.c setOutputSurface). La revenirea pe ecran intreg filmul e mutat la
     * fel inapoi pe stratul "Suprafata" (vezi removePopup). Filmele SDR raman pe drumul de acum.
     */
    private var danTextureRenderer: DanTexturePipRenderer? = null
    private var danTextureMode = false

    /** Dan (2026-11-30): bifa "PIP SDR (gles2)" - filmul HDR intra in PIP pe gles2 (iesirea sigur SDR pe orice box). */
    /** Dan (2026-12-02): motorul nou "PIP SDR" / "PIP SDR separat" - decizia SDR/HDR in motor (display.c), fereastra cu SurfaceView. */
    /** Dan (2026-12-03): "PIP SDR 2" - motorul original, decodorul livreaza SDR; fereastra cu SurfaceView. */
    private fun danPipSdr2Engine(): Boolean =
            pipView(service) == PV_PIP_SDR2 &&
            Settings.getInstance(service).getBoolean("dan_popup_surfaceview", true) &&
            service.vout is org.videolan.libvlc.AWindow

    /* Dan (2026-12-04): "PIP SDR 2" - pachet SEPARAT. Fereastra nu muta nimic (preia stratul ca PIP-ul normal). Cat e
     * deschisa, semnalul "dan-pip-sdr2" e pornit; decodorul-copie dan_pip_sdr (motor) accepta DOAR filmele HDR si le
     * citeste ca SDR. La intrare, cu film HDR pe ecran: se reporneste doar pista video (sunetul continua). */
    private var danPipSdr2Active = false
    private var danSdr2SkipFlush = false   // Dan (2026-12-06): intrare cu imaginea oprita complet - fara flush (sunetul neatins)
    private var danSdr2FreshSession = false   // Dan (2026-12-06): PIP-ul a pornit imaginea pe suprafata ferestrei (fara strat)

    private fun danPipSdr2Start() {
        if (!danPipSdr2Engine()) return
        danPipSdr2Active = true
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danSetPipSdr2(true)
        // Dan (2026-12-06): intrare cu imaginea OPRITA complet (player + serviciu): nimic de mutat sau ascuns - fereastra
        // are suprafata ei, goala; imaginea porneste de la zero in onSurfacesCreated (fara repozitionare: sunetul neatins).
        if (danSdr2FreshEntry) {
            danSdr2FreshEntry = false
            danSdr2SkipFlush = true
            danSdr2FreshSession = true
            Log.i(TAG, "PIP SDR 2: intrare - imaginea porneste de la zero pe suprafata ferestrei")
            return
        }
        // Dan (2026-12-06): film HDR = iesirea HDR de acum SAU filmul deja recunoscut HDR (dupa o repornire a decodorului
        // iesirea nu e inca HDR cat se asteapta cadrul-cheie - un BACK rapid nu mai scapa filmul HDR pe drumul original)
        val danUri = service.currentMediaWrapper?.uri?.toString()
        // Dan (2026-12-06): + fluxul video spune HDR (danBsHdr) - corect si la prima deschidere, pe orice box
        val danHdrNow = org.videolan.vlc.util.DanHdrUi.isHdrOutput() || danBsHdr(service)
        if (danHdrNow && danUri != null) danPipSdr2HdrUri = danUri
        if (danHdrNow || (danUri != null && danUri == danPipSdr2HdrUri)) {
            // Dan (2026-12-04): pista video oprita INAINTE sa apara fereastra - niciun cadru HDR in PIP, televizorul trece
            // direct pe SDR; pornita din nou in danPipSdr2Resume (dupa legarea ferestrei) pe decodorul dan_pip_sdr.
            service.setVideoTrackEnabled(false)
            danPipSdr2Pending = true
            // Dan (2026-12-06): ultima imagine HDR de pe strat ASCUNSA imediat (televizorul iese din HDR instant); stratul
            // reapare cand decodorul PIP SDR 2 anunta PRIMUL cadru SDR scos (contor in motor). Plasa: 20 s.
            danPipSdr2FrameAtHide = (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)
                    ?.danGetPipSdr2Frame() ?: 0
            DanSurfaceLayer.danHideVideoNow()
            danPipSdr2HideT0 = android.os.SystemClock.elapsedRealtime()
            handler.removeCallbacks(danPipSdr2FrameWatch)
            handler.postDelayed(danPipSdr2FrameWatch, 100)
            Log.i(TAG, "PIP SDR 2: film HDR -> pista video oprita inainte de fereastra")
        }
    }

    private var danPipSdr2FrameAtHide = 0
    private var danPipSdr2HideT0 = 0L
    /** Dan (2026-12-06): asteapta primul cadru SDR al decodorului PIP SDR 2, apoi reafiseaza stratul. */
    private val danPipSdr2FrameWatch = object : Runnable {
        override fun run() {
            if (!DanSurfaceLayer.danHoldVideoHidden) return
            val now = (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)
                    ?.danGetPipSdr2Frame() ?: 0
            val waited = android.os.SystemClock.elapsedRealtime() - danPipSdr2HideT0
            when {
                // Dan (2026-12-06): +0,4 s dupa primul cadru - pe strat sunt deja cadre SDR (altfel imaginea HDR veche
                // putea aparea cateva ms la reafisare si televizorul trecea in HDR)
                now != danPipSdr2FrameAtHide -> handler.postDelayed({
                    if (DanSurfaceLayer.danHoldVideoHidden) DanSurfaceLayer.danReleaseVideoHidden("primul cadru SDR (dupa $waited ms) + 0,4 s")
                }, 400)
                waited >= 20000 -> DanSurfaceLayer.danReleaseVideoHidden("plasa 20 s")
                else -> handler.postDelayed(this, 100)
            }
        }
    }

    private var danPipSdr2Pending = false

    private fun danPipSdr2Resume() {
        if (!danPipSdr2Pending) return
        danPipSdr2Pending = false
        service.setVideoTrackEnabled(true)
        Log.i(TAG, "PIP SDR 2: pista video pornita pe decodorul dan_pip_sdr (citire SDR)")
    }

    private fun danPipSdr2Stop() {
        // Dan (2026-12-06): la iesirea/inchiderea PIP-ului stratul nu ramane niciodata ascuns
        handler.removeCallbacks(danPipSdr2FrameWatch)
        DanSurfaceLayer.danReleaseVideoHidden("iesire din PIP")
        if (!danPipSdr2Active) return
        danPipSdr2Active = false
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danSetPipSdr2(false)
        // Dan (2026-12-05): iesirea atinge imaginea DOAR daca filmul ruleaza chiar pe decodorul PIP SDR 2 (film HDR).
        // Filmele SDR (si orice film ramas pe decodorul original) ies din PIP NEATINSE - tranzitia originala, protejata.
        // Dan (2026-12-06): PIP pornit pe suprafata ferestrei (fara strat): NU repornesc pista aici - ecranul intreg, cand
        // isi leaga suprafata, reporneste imaginea O SINGURA DATA, deja pe decodorul original (semnalul e oprit mai sus)
        if (danSdr2FreshSession) {
            danSdr2FreshSession = false
            Log.i(TAG, "PIP SDR 2: iesire - semnal oprit, imaginea reporneste o singura data pe ecranul intreg")
            return
        }
        val dec = service.mediaplayer.getActiveVideoDecoder()
        if (dec == "dan_pip_sdr" && service.currentVideoTrack != null && service.isPlaying) {
            service.setVideoTrackEnabled(false)
            service.setVideoTrackEnabled(true)
            service.currentMediaWrapper?.uri?.toString()?.let { danPipSdr2HdrUri = it }   // filmul ramane recunoscut HDR
            Log.i(TAG, "PIP SDR 2: iesire - film HDR, pista video repornita pe decodorul original")
        } else Log.i(TAG, "PIP SDR 2: iesire - decodor '$dec', imaginea neatinsa (tranzitia originala)")
    }

    /* Dan (2026-12-05): REGULA (PIP SDR si PIP SDR separat) - filmul SDR NEATINS (drumul original al PIP-ului, fara
     * mutare / repornire / gles2); DOAR filmul HDR merge pe motorul PIP SDR (suprafata ferestrei, gles2). Tipul filmului =
     * decizia MOTORULUI (dan-hdr-kind: container + flux + decodor) sau iesirea HDR. La schimbarea tipului intre filme
     * fereastra se inchide si se redeschide pe drumul corect. */
    private var danSepHdrAtOpen = false


    private fun danPipSdrMode(): Boolean = pipView(service) == PV_PIP_SDR || pipView(service) == PV_PIP_SDR_SEP

    /** Filmul curent e HDR (PQ / HLG), dupa motor, dupa iesire, sau pentru ca l-a luat decodorul de garda (dan_pip_sdr
     *  primeste DOAR filme HDR). */
    private fun danFilmIsHdr(): Boolean {
        // Dan (2026-12-12): AUDIO nu e niciodata HDR, si nici un format video care nu poate purta HDR. Semnalele de mai jos
        // (tipul HDR din motor, fluxul) se scriu doar cand se deschide decodorul video hardware - la o piesa audio / un format
        // fara HDR raman de la filmul ANTERIOR (dovedit pe Nokia 11.12 23:54: mp3 dupa film HDR -> "HDR" -> PIP gol).
        val mw = service.currentMediaWrapper
        if (mw?.type == MediaWrapper.TYPE_AUDIO) return false
        val codec = try { service.mediaplayer.currentVideoTrack?.codec } catch (e: Exception) { null }
        if (codec == null) { if (mw?.type != MediaWrapper.TYPE_VIDEO) return false }
        else if (!danHdrCapableCodec(codec)) return false
        val kind = (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danGetHdrKind() ?: 0
        val guardDecoder = try { service.mediaplayer.getActiveVideoDecoder() == "dan_pip_sdr" } catch (e: Exception) { false }
        return kind >= 2 || guardDecoder || org.videolan.vlc.util.DanHdrUi.isHdrOutput() || danBsHdr(service)
    }

    /* Dan (2026-12-05): GARDA - cat fereastra PIP SDR / separat sta pe drumul ORIGINAL (film SDR), decodorul PIP SDR 2
     * (dan_pip_sdr, dovedit 04.12) e armat: un film HDR urmator porneste direct citit ca SDR -> televizorul NU trece prin
     * HDR; apoi fereastra se redeschide pe motorul PIP SDR. Filmele SDR raman pe decodorul original (dan_pip_sdr le refuza). */
    private fun danPipSdrGuard(on: Boolean) {
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danSetPipSdr2(on)
        Log.i(TAG, "PIP SDR: garda HDR ${if (on) "armata (drumul original)" else "oprita"}")
    }

    private fun danPipSdrEngine(): Boolean =
            danPipSdrMode() && danSepHdrAtOpen &&
            Settings.getInstance(service).getBoolean("dan_popup_surfaceview", true) &&
            service.vout is org.videolan.libvlc.AWindow

    /** Dan (2026-12-05): chemat de playlist INAINTE de pornirea filmului urmator. Fereastra e pe motorul PIP SDR (film HDR)
     *  -> se readuce ACUM pe drumul original, cu garda HDR armata: filmul urmator SDR porneste neatins, iar unul HDR porneste
     *  citit ca SDR (televizorul nu trece prin HDR) si apoi fereastra trece pe motorul PIP SDR (danPipTypeCheck). */
    fun danPrepareNextFilm() {
        // Dan (2026-12-16, varianta E): fereastra pe motorul PIP OpenGL ramane pe el - motorul decide la fiecare film, la
        // deschiderea afisajului (video_output.c refoloseste afisajul doar pe acelasi drum). Fara redeschidere inainte.
        if (DAN_PIP_ENGINE_DECIDES) return
        if (rootView == null || danSepCycling || !danPipSdrMode() || !danSepHdrAtOpen) return
        danSepCycling = true
        danSepWant = "sdrprep"
        danPipCheckPending = true   // Dan (2026-12-05): si la repeat (acelasi film) tipul se verifica dupa pornire
        Log.i(TAG, "PIP SDR: film urmator - fereastra readusa pe drumul original inainte de pornire (garda HDR armata)")
        service.danSepReopenDirect()
    }

    /** Film nou in fereastra (PIP SDR / separat): tipul lui fata de drumul pe care e fereastra -> redeschidere daca difera. */
    private val danPipTypeCheck = Runnable {
        danBlackCoverHold = false   // Dan (2026-12-06): verificarea s-a facut - negrul se poate ascunde (sau ramane la redeschidere)
        if (rootView == null || danSepCycling || !danPipSdrMode()) return@Runnable
        val hdr = danFilmIsHdr()
        Log.i(TAG, "PIP SDR: film nou - ${if (hdr) "HDR" else "SDR"}, fereastra pe ${if (danSepHdrAtOpen) "motorul PIP SDR" else "drumul original"}")
        if (hdr && !danSepHdrAtOpen) danSepCycle("film HDR dupa SDR", "pipsdr")
        else if (!hdr && danSepHdrAtOpen) danSepCycle("film SDR dupa HDR", "normal")
    }

    private fun danGlesPipWanted(): Boolean =
            pipView(service) == PV_PIP_SDR &&
            org.videolan.vlc.util.DanHdrUi.isHdrOutput() &&
            service.vout is org.videolan.libvlc.AWindow

    private fun danTextureHdrWanted(): Boolean =
            pipView(service) == PV_TEX_SDR &&
            org.videolan.vlc.util.DanHdrUi.isHdrOutput() &&
            service.vout is org.videolan.libvlc.AWindow

    /** Dan (2026-12-01): motorul B "PIP SDR separat" - copie a conditiei A, pe modul lui. */
    private fun danSepGlesPipWanted(): Boolean =
            pipView(service) == PV_PIP_SDR_SEP &&
            org.videolan.vlc.util.DanHdrUi.isHdrOutput() &&
            service.vout is org.videolan.libvlc.AWindow

    /** Dan (2026-12-01): motorul D "TextureView SDR separat" - copie a conditiei C, pe modul lui. */
    private fun danSepTextureHdrWanted(): Boolean =
            pipView(service) == PV_TEX_SDR_SEP &&
            org.videolan.vlc.util.DanHdrUi.isHdrOutput() &&
            service.vout is org.videolan.libvlc.AWindow

    /**
     * Dan (2026-12-01): motoarele B/D ("separat") - la trecerea SDR<->HDR fac ce facea Dan manual cu telecomanda:
     * PIP inchis, filmul pe ecran intreg (afisajul se reface: HDR sau SDR, cum e filmul), apoi PIP redeschis pe drumul
     * de intrare care merge (gles2 / TextureView pentru HDR, normal pentru SDR). Vezi VideoPlayerActivity.danSepReturn.
     */
    private fun danSepCycle(why: String, want: String = "normal") {
        if (rootView == null || danSepCycling) return
        danSepCycling = true
        danSepWant = want
        // Dan (2026-12-01): redeschidere DIRECT in PIP (ca la pornirea unui film din playlist: showPopupDirect), fara ecran intreg
        Log.i(TAG, "PIP View separat: $why -> PIP inchis si redeschis direct ($want)")
        handler.post { service.danSepReopenDirect() }
    }
    private val danSepSdrCycle = Runnable { danSepCycle("film SDR dupa HDR (TextureView)", "normal") }


    private fun danStartTextureHdr(view: PopupLayout, vlcVout: org.videolan.libvlc.interfaces.IVLCVout,
                                   sv: android.view.SurfaceView, subtitles: android.view.SurfaceView?) {
        // Dan (2026-11-29): suprafata ferestrei si patratelul de subtitrari raman in rama (ascunse), ca un film SDR
        // urmator sa poata trece pe ele (danSwitchToSurface); imaginea vine acum doar din TextureView
        sv.visibility = View.INVISIBLE
        subtitles?.visibility = View.INVISIBLE
        danTextureOn(view)
        vlcVout.setOnNewVideoLayoutListener(this)
        view.setVLCVOut(vlcVout)
        DanSurfaceLayer.onVoutBound(true)
        service.setVideoAspectRatio(null)
        service.setVideoScale(0f)
        updatePlayPauseIcon(service.isPlaying)
        showNotification()
    }

    /** Porneste desenatorul PIP pe TextureView-ul ferestrei; decodorul se muta pe el fara repornire. */
    private fun danTextureOn(view: PopupLayout) {
        danTextureMode = true
        val texture = view.findViewById<android.view.TextureView>(R.id.player_surface) ?: return
        texture.visibility = View.VISIBLE
        fun startOn(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
            // decodorul scrie pe textura desenatorului, desenatorul pe TextureView (vezi DanTexturePipRenderer)
            // Dan (2026-12-01): "TextureView SDR separat" - culoare si contrast cu 20% peste "TextureView SDR"
            val danSep = pipView(service) == PV_TEX_SDR_SEP
            val r = DanTexturePipRenderer(Handler(Looper.getMainLooper()),
                    if (danSep) 1.62f * 1.2f else 1.62f, if (danSep) 1.15f * 1.2f else 1.15f) { input ->
                if (rootView !== view || !danTextureMode) return@DanTexturePipRenderer
                val ok = (service.vout as? org.videolan.libvlc.AWindow)?.danReplaceSurfaces(input, null) == true
                DanSurfaceLayer.danTexturePip = ok
                Log.i(TAG, "TextureView HDR: filmul mutat pe desenatorul PIP (fara repornire) ok=$ok")
            }
            danTextureRenderer = r
            r.start(st, w, h)
        }
        texture.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                if (rootView !== view || !danTextureMode) return
                // suprafata refacuta (ex. trecere intre ecrane): acelasi desenator, legat de suprafata noua
                danTextureRenderer?.let { it.setOutput(st, w, h); return }
                startOn(st, w, h)
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                danTextureRenderer?.resize(w, h)
            }
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                // fara asteptare pe firul principal; suprafata o elibereaza desenatorul dupa ce o lasa
                val r = danTextureRenderer ?: return true
                r.outputDestroyed(st)
                return false
            }
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
        // TextureView-ul are deja suprafata (a doua trecere SDR -> HDR in aceeasi fereastra)
        val st = texture.surfaceTexture
        if (st != null && danTextureRenderer == null) startOn(st, texture.width, texture.height)
    }

    /*
     * Dan (2026-11-29): filme SDR si HDR alternate in aceeasi fereastra PIP (bifa "TextureView HDR"). Motorul anunta
     * iesirea HDR/SDR a fiecarui film (DanHdrUi). HDR -> TextureView (desenatorul PIP); SDR -> SurfaceView (stratul
     * "Suprafata" sub fereastra, ca PIP-ul obisnuit). Decodorul se muta fara repornire; rama, pozitia si meniul raman.
     * SDR se aplica dupa o scurta asteptare: la inchiderea unui film motorul anunta "SDR" si cand urmatorul e tot HDR.
     */
    private val danSdrSwitch = Runnable { danSwitchToSurface() }

    /* Dan (2026-12-02): motorul TextureView pe drumul CLASIC (cel care merge cu "Suprafata SurfaceView" oprita): filmul HDR e
     * legat direct de TextureView-ul ferestrei, cu repornire (un singur set de imagini 4K - fara inghetarea Nokia/Mi), iar
     * gles2 din VLC il deseneaza la marimea ferestrei, cu subtitrarile in imagine. Culoarea +20% (saturatie si contrast) prin
     * filtrul Android pe TextureView, DOAR cat pe el e un film HDR. */
    private var danTexClassic = false

    private fun danApplyTexPaint(tex: android.view.TextureView, on: Boolean) {
        if (!on) { tex.setLayerPaint(null); return }
        val s = 1.2f; val c = 1.2f
        val cm = android.graphics.ColorMatrix().apply { setSaturation(s) }
        val t = 128f * (1f - c)
        cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f)))
        tex.setLayerPaint(android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(cm) })
    }

    /** Intrarea in PIP cu film HDR (C si D): filmul pe TextureView, cu repornire. Continua in showPopup (attachViews). */
    private fun danTexClassicEntry(view: PopupLayout, vlcVout: org.videolan.libvlc.interfaces.IVLCVout,
                                   sv: android.view.SurfaceView, subtitles: android.view.SurfaceView?) {
        val tex = view.findViewById<android.view.TextureView>(R.id.player_surface) ?: return
        vlcVout.detachViews()
        DanSurfaceLayer.onVoutBound(false)
        sv.visibility = View.INVISIBLE
        subtitles?.visibility = View.INVISIBLE
        tex.visibility = View.VISIBLE
        danApplyTexPaint(tex, true)
        vlcVout.setVideoView(tex)
        danTexClassic = true
        danTexUri = service.currentMediaWrapper?.uri?.toString()
    }

    /** Trecerea PE LOC (C, fara "separat"), in aceeasi fereastra: TextureView (HDR) <-> suprafata normala (SDR), cu repornire. */
    private fun danTexSwitch(toTex: Boolean) {
        val view = rootView ?: return
        val vlcVout = service.vout ?: return
        val tex = view.findViewById<android.view.TextureView>(R.id.player_surface) ?: return
        val sv = view.findViewById<android.view.SurfaceView>(R.id.player_surface_sv) ?: return
        val subs = view.findViewById<android.view.SurfaceView>(R.id.popup_subtitles_surface)
        layerAnchor?.let { DanSurfaceLayer.detachPipAnchor(it, layerAnchorCallback) }
        layerAnchor = null
        layerAnchorCallback = null
        vlcVout.removeCallback(this)
        vlcVout.detachViews()
        DanSurfaceLayer.onVoutBound(false)
        if (toTex) {
            sv.visibility = View.INVISIBLE
            subs?.visibility = View.INVISIBLE
            tex.visibility = View.VISIBLE
            danApplyTexPaint(tex, true)
            vlcVout.setVideoView(tex)
            danTexClassic = true
            danTexUri = service.currentMediaWrapper?.uri?.toString()
        } else {
            danApplyTexPaint(tex, false)
            tex.visibility = View.INVISIBLE
            sv.visibility = View.VISIBLE
            subs?.visibility = View.VISIBLE
            vlcVout.setVideoView(sv)
            subs?.let { vlcVout.setSubtitlesView(it) }
            danTexClassic = false
        }
        vlcVout.addCallback(this)
        vlcVout.attachViews(this)
        view.setVLCVOut(vlcVout)
        Log.i(TAG, "TextureView SDR: trecere pe loc -> ${if (toTex) "TextureView (HDR)" else "suprafata normala (SDR)"}")
    }
    private var danTexUri: String? = null

    private fun danOnHdrOutput(hdr: Boolean) {
        handler.removeCallbacks(danSdrSwitch)
        handler.removeCallbacks(danSepSdrCycle)
        if (rootView == null) return
        when (pipView(service)) {
            // D: TextureView doar la HDR; la trecere fereastra se inchide si se redeschide
            // Dan (2026-12-02): D pe drumul clasic - film HDR pe suprafata normala -> PIP inchis si redeschis direct pe TextureView
            PV_TEX_SDR_SEP -> { if (hdr && !danTexClassic) danSepCycle("film HDR dupa SDR (TextureView)", "tex"); return }
            // B: PIP normal (SDR) si vine un film HDR -> ciclul (iesirea ar trece pe HDR)
            // Dan (2026-12-02): motorul nou - decizia e in motor, semnalul HDR nu mai trebuie (filmul HDR nu ajunge pe afisajul normal)
            // Dan (2026-12-05): separat = film SDR pe drumul original; vine un film HDR -> fereastra inchisa si redeschisa
            // direct pe motorul PIP SDR (filmul HDR nu ramane pe drumul original)
            PV_PIP_SDR_SEP, PV_PIP_SDR -> { if (hdr && !danSepHdrAtOpen) danSepCycle("film HDR dupa SDR", "pipsdr"); return }
            // Dan (2026-12-02): C pe drumul clasic - film HDR pe suprafata normala -> trecere pe loc pe TextureView
            PV_TEX_SDR -> { if (hdr && !danTexClassic) danTexSwitch(true); return }
            else -> return
        }
    }

    private fun danSwitchToTexture() {
        val view = rootView ?: return
        val anchor = layerAnchor ?: return // doar din PIP pe strat (SurfaceView)
        if (danTextureMode || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || service.vout !is org.videolan.libvlc.AWindow) return
        if (view.findViewById<android.view.TextureView>(R.id.player_surface) == null) return
        DanSurfaceLayer.detachPipAnchor(anchor, layerAnchorCallback)
        layerAnchor = null
        layerAnchorCallback = null
        danTextureOn(view)
        // suprafata ferestrei ascunsa dupa ce desenatorul a apucat sa deseneze (fara gol negru)
        handler.postDelayed({
            if (rootView === view && danTextureMode) {
                anchor.visibility = View.INVISIBLE
                view.findViewById<View>(R.id.popup_subtitles_surface)?.visibility = View.INVISIBLE
            }
        }, 300)
        Log.i(TAG, "TextureView HDR: film HDR in PIP -> TextureView")
    }

    private fun danSwitchToSurface() {
        val view = rootView ?: return
        if (!danTextureMode) return
        val sv = view.findViewById<android.view.SurfaceView>(R.id.player_surface_sv) ?: return
        sv.visibility = View.VISIBLE
        view.findViewById<View>(R.id.popup_subtitles_surface)?.visibility = View.VISIBLE
        layerAnchor = sv
        layerAnchorCallback = DanSurfaceLayer.attachPipAnchor(sv)
        danEndTextureHdr()
        // TextureView ascuns dupa ce stratul a apucat sa apara sub fereastra (fara gol negru)
        val texture = view.findViewById<View>(R.id.player_surface)
        handler.postDelayed({ if (rootView === view && !danTextureMode) texture?.visibility = View.INVISIBLE }, 300)
        Log.i(TAG, "TextureView HDR: film SDR in PIP -> SurfaceView")
    }

    /** Inainte de inchiderea ferestrei: filmul inapoi pe stratul "Suprafata" (tot fara repornire). */
    private fun danEndTextureHdr() {
        if (!danTextureMode) return
        danTextureMode = false
        DanSurfaceLayer.danTexturePip = false
        val video = DanSurfaceLayer.getVideoSurface()?.takeIf { it.isValid }
        val ok = if (video != null) (service.vout as? org.videolan.libvlc.AWindow)?.danReplaceSurfaces(video,
                DanSurfaceLayer.getSubtitlesSurface()?.takeIf { it.isValid }) == true else false
        Log.i(TAG, "TextureView HDR: filmul inapoi pe strat ok=$ok")
        // eliberat cu intarziere: decodorul pleaca de pe textura desenatorului la urmatorul cadru
        danTextureRenderer?.release()
        danTextureRenderer = null
    }

    private fun danMenuView(): PopupLayout? = rootView

    fun showPopup() {
        service.danReturnJumpAt = 0L   // Dan (2026-12-12): PIP redeschis (film urmator) -> nu e revenire pe ecran intreg, fara salt
        org.videolan.vlc.util.DanDiagClip.log("PIP: showPopup inceput")   // DANDIAG_CLIP (comutator DanDiag.CLIP)
        service.addCallback(this)
        danPipSdr2Start()   // Dan (2026-12-04): PIP SDR 2 - INAINTE de legarea ferestrei (fara cadre HDR in PIP)
        handler.post { danPipSdr2Resume() }   // Dan (2026-12-04): PIP SDR 2 - pista video pornita dupa legarea ferestrei
        danSepLastUri = service.currentMediaWrapper?.uri?.toString()   // Dan (2026-12-01): motorul B - filmul cu care intra PIP-ul
        // Dan (2026-12-05): PIP SDR / separat - motorul PIP SDR DOAR pentru film HDR; film SDR -> drumul original, neatins
        // "sdrprep" = redeschidere inainte de filmul urmator: drumul original FORTAT (tipul vechi nu mai conteaza)
        // Dan (2026-12-16, varianta E): fereastra NOUA cu film video (History / playlist / Auto - filmul porneste dupa
        // fereastra, inca necitit) -> direct pe motorul PIP OpenGL; MOTORUL decide la deschiderea afisajului (sigur SDR ->
        // afisajul normal, HDR / posibil HDR -> PIP OpenGL), fara ghicit dupa semnalele altui film, fara garda, fara
        // redeschidere. Ecran intreg -> PIP (filmul ruleaza deja, semnalele lui sunt corecte) si audio: ca inainte.
        val danFreshVideo = DAN_PIP_ENGINE_DECIDES && startPlaybackOnSurfaceReady && danSepWant == "normal" &&
                service.currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO
        danSepHdrAtOpen = danPipSdrMode() && (danSepWant == "pipsdr" || (danSepWant != "sdrprep" && (danFreshVideo || danFilmIsHdr())))
        if (danSepWant == "sdrprep") danSepWant = "normal"
        if (danPipSdrMode()) {
            Log.i(TAG, "PIP SDR: intrare ${if (danFreshVideo) "fereastra noua -> motorul PIP OpenGL decide (E)" else if (danSepHdrAtOpen) "film HDR -> motorul PIP SDR" else "film SDR -> drumul original, neatins"}")
            danPipSdrGuard(!danSepHdrAtOpen)
        }
        danSepCycling = false
        service.isInPiPMode.value = true
        service.isInPiPMode.observeForever(observer)
        val li = LayoutInflater.from(service.applicationContext)
        rootView = li.inflate(R.layout.video_popup, null) as PopupLayout
        val view = rootView ?: return
        // Dan (2026-12-06): negrul din rama e pus DIN START (video_popup.xml) - fara intarziere la aparitie; se ascunde la
        // primul cadru afisat. Mai jos e scos inainte de primul desen doar la trecerea originala si la audio.
        danBlackCoverShow("fereastra noua", true)
        // Dan (2026-12-06): fereastra veche (neagra) ramasa de la inlocuire se scoate abia dupa primul desen al acesteia
        if (danOldWindow != null) view.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                view.viewTreeObserver.removeOnPreDrawListener(this)
                handler.postDelayed({ danCloseOldWindow("fereastra noua desenata") }, 50)
                return true
            }
        })
        // DANDIAG_CLIP (comutator DanDiag.CLIP): cand fereastra PIP apare pe ecran (atasata + primul desen)
        if (org.videolan.tools.DanDiag.CLIP) {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { org.videolan.vlc.util.DanDiagClip.log("PIP: fereastra atasata pe ecran") }
                override fun onViewDetachedFromWindow(v: View) { org.videolan.vlc.util.DanDiagClip.log("PIP: fereastra scoasa de pe ecran") }
            })
            view.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    org.videolan.vlc.util.DanDiagClip.log("PIP: fereastra - primul desen")
                    view.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            })
        }
        if (alwaysOn) view.keepScreenOn = true
        playPauseButton = view.findViewById(R.id.video_play_pause)
        closeButton = view.findViewById(R.id.popup_close)
        expandButton = view.findViewById(R.id.popup_expand)
        audioCoverView = view.findViewById(R.id.popup_audio_cover)
        playPauseButton.setOnClickListener(this)
        closeButton.setOnClickListener(this)
        expandButton.setOnClickListener(this)
        if (!org.videolan.resources.AndroidDevices.isTv) {   // Dan (2026-12-29): telefon/tableta
            danTouchButtons = org.videolan.vlc.gui.touch.DanTouchPipButtons(service, view, closeButton) {
                handler.removeMessages(HIDE_BUTTONS)
                handler.sendEmptyMessageDelayed(HIDE_BUTTONS, MSG_DELAY)
            }
            // deschisa cat esti pe un ecran care o ascunde (ex. melodie pornita din file manager)
            if (PlaybackService.danTouchPageHidesPip && androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
                            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) service.setPopupHiddenForMenu(true)
        }

        menuRow = view.findViewById(R.id.popup_menu_row)
        menuExpandButton = view.findViewById(R.id.popup_menu_expand)
        menuCloseButton = view.findViewById(R.id.popup_menu_close)
        menuPreviousButton = view.findViewById(R.id.popup_menu_previous)
        menuNextButton = view.findViewById(R.id.popup_menu_next)
        menuStillButton = view.findViewById(R.id.popup_menu_still)
        menuExpandButton.setOnClickListener(this)
        menuCloseButton.setOnClickListener(this)
        menuPreviousButton.setOnClickListener(this)
        menuNextButton.setOnClickListener(this)
        menuStillButton.setOnClickListener(this)
        view.onMenuBackPressed = { hideMenu() }
        // Dan (2026-12-30): Android TV - "fundal", deasupra simbolurilor: SUS de pe oricare simbol
        if (org.videolan.resources.AndroidDevices.isTv) {
            view.findViewById<View>(R.id.popup_menu_background)?.setOnClickListener(this)
            listOf(menuPreviousButton, menuExpandButton, menuCloseButton, menuStillButton, menuNextButton)
                    .forEach { it.nextFocusUpId = R.id.popup_menu_background }
        }

        // Dan (2026-12-28): randul "accesibilitate" de sub simboluri, doar cu modulul optional
        menuAccessibility = view.findViewById<android.view.ViewStub>(R.id.popup_menu_extra)?.let { stub ->
            danAccessibility?.createMenuRow(stub) { hideMenu() }
        }

        // Dan (2026-11-21): indiciul de sub imagine spune si sa activezi serviciul, cat timp nu e
        // activat; se actualizeaza singur daca il activezi cu fereastra deschisa.
        doubleBackHint = view.findViewById(R.id.popup_double_back_hint)
        updateDoubleBackHint()
        danStartHomeListening()
        danAccessibility?.startObserving(service) { updateDoubleBackHint() }

        danApplyFrame(view)
        // Dan (2026-12-26): tema / culoarea / forma ramei schimbate cu fereastra deschisa se aplica pe loc
        Settings.getInstance(service).registerOnSharedPreferenceChangeListener(danFramePrefs)

        val gestureDetector = GestureDetectorCompat(service, this)
        gestureDetector.setOnDoubleTapListener(this)
        view.setGestureDetector(gestureDetector)

        val vlcVout = service.vout ?: return
        // Dan (2026-11-29): filme SDR/HDR alternate in PIP (bifa "TextureView HDR") - vezi danOnHdrOutput
        org.videolan.vlc.util.DanHdrUi.danPipHdrListener = { hdr -> danOnHdrOutput(hdr) }
        org.videolan.vlc.util.DanHdrUi.setPipOpen(true) // Dan (2026-11-30): "HDR psihovizual dinamic" - in PIP culori normale
        // Dan (2026-11-20): "Suprafata (Surface)" - venim din ecranul intreg cu VLC pe stratul
        // video: fereastra doar preia stratul (fara oprirea imaginii, fara salt pe loc).
        val surfaceViewWindow = Settings.getInstance(service).getBoolean("dan_popup_surfaceview", true)
        val layerHandoff = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DanSurfaceLayer.handoff
        if (layerHandoff && !surfaceViewWindow) {
            vlcVout.detachViews()
            DanSurfaceLayer.onVoutBound(false)
        }
        // Dan (2026-11-21): film deschis DIRECT in fereastra (showPopupDirect, ex. din Playlist cu
        // PIP2) - VLC porneste din prima pe strat, nu pe suprafata ferestrei. Altfel la prima
        // extindere nu exista strat de mutat si playerul reincarca filmul (intrerupere).
        val layerFresh = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !layerHandoff
                && surfaceViewWindow && startPlaybackOnSurfaceReady && !danPipSdrEngine()
                && DanSurfaceLayer.isEnabled(service) && !vlcVout.areViewsAttached()
        var freshOnLayer = false
        // Dan (2026-09-20): suprafata ferestrei, aleasa din Setari. Cele doua se exclud: cea
        // nefolosita e SCOASA din ierarhie, ca sa nu ramana un View care consuma spatiu sau
        // primeste cadre degeaba.
        //
        // Dan (2026-09-26): ASCUNS DIN UI - fereastra foloseste de acum DOAR SurfaceView. Bifa e
        // scoasa din Setari (PreferenceVisibilityManager) si porneste activa (preferences.xml +
        // implicitul de mai jos). Motivul: pe calea de decodare SOFTWARE, TextureView-ul nu
        // primeste redesenarea de care are nevoie si imaginea ramane neagra (masurat pe device:
        // maxLum=0 zeci de secunde, cu redarea activa). Ramurile raman amandoua INTACTE, ca
        // reactivarea sa fie un singur rand. NU reactiva fara aprobare explicita.
        // Costul, acceptat de Dan: fara estompare la focus si fara colturi rotunjite pe imagine.
        val subtitles = view.findViewById<android.view.SurfaceView>(R.id.popup_subtitles_surface)
        // Dan (2026-11-28): transparenta, ca suprafata de subtitrari a VLC (VideoHelper/DisplayManager). Opaca si fara
        // imagine (film fara subtitrare), Android ii punea un fond NEGRU opac (4x4 la 4K) - pe Shield compozitorul
        // NVIDIA facea atunci negru tot ecranul din jurul PIP-ului (dovedit 28.11: Avatar fara subtitrare = negru +
        // fond 4x4; film cu subtitrare = suprafata cu imagine, fara fond, fara negru).
        subtitles?.holder?.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        if (Settings.getInstance(service).getBoolean("dan_popup_surfaceview", true)) {
            // Dan (2026-11-29): cu bifa "TextureView HDR" TextureView-ul ramane in fereastra - ascuns cat filmul e
            // pe SurfaceView, ca un film HDR urmator sa treaca pe el (danSwitchToTexture)
            val texture = view.findViewById<View>(R.id.player_surface)
            if ((pipView(service) == PV_TEX_SDR || pipView(service) == PV_TEX_SDR_SEP)   // Dan (2026-12-02): orice intrare (treceri pe loc)
                    && service.vout is org.videolan.libvlc.AWindow) {
                if (!danTextureHdrWanted() && !danSepTextureHdrWanted()) texture?.visibility = View.INVISIBLE
            } else (texture?.parent as? android.view.ViewGroup)?.removeView(texture)
            val surface = view.findViewById<android.view.SurfaceView>(R.id.player_surface_sv)
            // Dan (2026-11-28): transparenta de la creare (o singura data, inainte sa devina vizibila - fara
            // refacere ulterioara). Opaca si goala (audio in PIP, fara imagine), Android ii punea un fond NEGRU opac
            // -> pe Shield compozitorul NVIDIA facea negru tot ecranul (ca la patratelul de subtitrari).
            surface.holder.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
            surface.visibility = View.VISIBLE
            val metrics = service.resources.displayMetrics
            val layerVideo = if (layerFresh && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && DanSurfaceLayer.prepare(metrics.widthPixels, metrics.heightPixels))
                DanSurfaceLayer.getVideoSurface()?.takeIf { it.isValid } else null
            if (danPipSdrEngine()) {
                // Dan (2026-12-02): motorul nou "PIP SDR" / "PIP SDR separat" - filmul MEREU pe suprafata mica a ferestrei, cu
                // subtitrari (niciodata pe stratul mare: gles2 acolo = ANR). Motorul decide singur, la deschiderea afisajului,
                // INAINTE de primul cadru (display.c DanPipSepDecide): film HDR -> gles2 (SDR), film SDR -> drumul normal.
                org.videolan.libvlc.AWindow.sDanPipSep = true
                danSepWant = "normal"
                if (layerHandoff) {
                    vlcVout.detachViews()
                    DanSurfaceLayer.onVoutBound(false)
                }
                subtitles?.visibility = View.VISIBLE
                vlcVout.setVideoView(surface)
                subtitles?.let { vlcVout.setSubtitlesView(it) }
                view.danSetSubsFollow(Settings.getInstance(service).getBoolean("dan_subs_in_pip", true))   // Dan (2026-12-12)
                Log.i(TAG, "PIP SDR (motor nou): film pe suprafata ferestrei, decizia SDR/HDR in motor")
            } else             if (!layerHandoff && danSepWant == "tex" && pipView(service) == PV_TEX_SDR_SEP) {
                // Dan (2026-12-02): "TextureView SDR separat" redeschis direct cu film HDR -> drumul clasic pe TextureView
                danSepWant = "normal"
                danTexClassicEntry(view, vlcVout, surface, subtitles)
                Log.i(TAG, "TextureView SDR separat: redeschis direct, film HDR pe TextureView")
            } else             if (!layerHandoff && danSepWant == "gles" && pipView(service) == PV_PIP_SDR_SEP) {
                // Dan (2026-12-01): motorul B - redeschidere DIRECTA in PIP cu film HDR: suprafata mica a ferestrei, fara
                // subtitrari -> android_display refuza, motorul alege gles2 (ca intrarea A), fara strat si fara ecran intreg.
                danSepWant = "normal"
                subtitles?.visibility = View.GONE
                vlcVout.setVideoView(surface)
                DanSurfaceLayer.danGlesPip = true
                org.videolan.vlc.util.DanHdrUi.recompute()
                Log.i(TAG, "PIP SDR separat (gles2): redeschis direct, film HDR pe compozitorul de pe placa grafica")
            } else             if (layerHandoff && danGlesPipWanted()) {
                // Dan (2026-11-30): bifa "PIP SDR (gles2)" - film HDR in PIP pe gles2 (suprafata SDR 8 biti -> iesirea sigur SDR pe orice
                // box). Filmul iese de pe strat; SurfaceView-ul ferestrei e dat motorului FARA subtitrari ->
                // android_display refuza ("cannot blend subtitles"), motorul alege gles2. Repornire scurta (ca PIP clasic).
                vlcVout.detachViews()
                DanSurfaceLayer.onVoutBound(false)
                subtitles?.visibility = View.GONE
                vlcVout.setVideoView(surface)
                DanSurfaceLayer.danGlesPip = true
                org.videolan.vlc.util.DanHdrUi.recompute()
                Log.i(TAG, "PIP SDR (gles2): film HDR pe compozitorul de pe placa grafica")
            } else if (layerHandoff && danTextureHdrWanted()) {
                // Dan (2026-12-02): motorul TextureView pe drumul CLASIC care merge (ca "Suprafata SurfaceView" oprita): filmul HDR
                // legat direct de TextureView-ul ferestrei, cu repornire (un singur set de imagini 4K), desenat de gles2 din VLC.
                danTexClassicEntry(view, vlcVout, surface, subtitles)
                Log.i(TAG, "TextureView SDR: film HDR pe TextureView (drumul clasic, gles2 din VLC)")
            } else if (layerHandoff && danSepGlesPipWanted()) {
                // Dan (2026-12-01): motorul B "PIP SDR separat" - copie a intrarii A (film HDR pe gles2, suprafata mica a
                // ferestrei, fara subtitrari -> android_display refuza, motorul alege gles2). Fara treceri pe loc.
                vlcVout.detachViews()
                DanSurfaceLayer.onVoutBound(false)
                subtitles?.visibility = View.GONE
                vlcVout.setVideoView(surface)
                DanSurfaceLayer.danGlesPip = true
                org.videolan.vlc.util.DanHdrUi.recompute()
                Log.i(TAG, "PIP SDR separat (gles2): film HDR pe compozitorul de pe placa grafica")
            } else if (layerHandoff && danSepTextureHdrWanted()) {
                // Dan (2026-12-02): "TextureView SDR separat" - aceeasi intrare clasica ca "TextureView SDR".
                danTexClassicEntry(view, vlcVout, surface, subtitles)
                Log.i(TAG, "TextureView SDR separat: film HDR pe TextureView (drumul clasic, gles2 din VLC)")
            } else if (layerHandoff) {
                subtitles.visibility = View.VISIBLE
                layerAnchor = surface
                layerAnchorCallback = DanSurfaceLayer.attachPipAnchor(surface)
            } else if (layerVideo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // stratul sub fereastra (acelasi mecanism ca la venirea de pe ecranul intreg)
                subtitles.visibility = View.VISIBLE
                layerAnchor = surface
                layerAnchorCallback = DanSurfaceLayer.attachPipAnchor(surface)
                vlcVout.setVideoSurface(layerVideo, null)
                DanSurfaceLayer.getSubtitlesSurface()?.takeIf { it.isValid }?.let {
                    vlcVout.setSubtitlesSurface(it, null)
                }
                freshOnLayer = true
            } else {
            vlcVout.setVideoView(surface)
            // Fara ea, "android_display" refuza fereastra ("can't get Subtitles Surface") si
            // se cade pe gles2 - vezi comentariul din video_popup.xml.
            subtitles.visibility = View.VISIBLE
            vlcVout.setSubtitlesView(subtitles)
            // Dan (2026-12-12): subtitrarea desenata pe suprafata ferestrei -> aceeasi marime ca imaginea (era 1dp = invizibila)
            view.danSetSubsFollow(Settings.getInstance(service).getBoolean("dan_subs_in_pip", true))
            }
        } else {
            val surface = view.findViewById<View>(R.id.player_surface_sv)
            (surface?.parent as? android.view.ViewGroup)?.removeView(surface)
            (subtitles?.parent as? android.view.ViewGroup)?.removeView(subtitles)
            vlcVout.setVideoView(view.findViewById<View>(R.id.player_surface) as android.view.TextureView)
        }
        // Dan (2026-12-06): negrul din rama (pus din start) SCOS inainte de primul desen cand filmul CONTINUA pe stratul preluat
        // de pe ecranul intreg (tranzitia originala, neatinsa) si la audio (ramane poza lui). In rest ramane pana la primul cadru.
        // Dan (2026-12-06): PIP View activ -> setarile de imagine NU ating PIP-ul (protectia HDR extinsa la PIP View).
        // Motorul (afisajul gles2 + modulul dan_adjust) afla din "dan-pip-view-win"; filtrele software / reglajele live
        // se scot de pe player (ecranul intreg le pune la loc la pornirea afisajului lui). PIP View oprit = neatins.
        val danPv = pipView(service) != PV_OFF
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)
                ?.danSetPipViewWin(if (!danPv) 0 else if (org.videolan.libvlc.AWindow.sDanPipSep) 2 else 1)
        // Dan (2026-12-11): "Subtitrari in PIP" debifata -> si motorul PIP SDR (gles2 propriu, filme HDR) fara subtitrare.
        // Filmele SDR / PIP original: stratul de subtitrari ascuns (DanSurfaceLayer, Nr.87) - neatinse aici.
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)
                ?.danSetPipNoSubs(!Settings.getInstance(service).getBoolean("dan_subs_in_pip", true))
        danUpdateGopReplay(service)   // Dan (2026-12-12): DAN GOP
        // Dan (2026-12-23): filtrele SW scoase DOAR la filmul HDR (regula Nr.66 doar pentru HDR); SDR le pastreaza in PIP
        if (danPv && danFilmIsHdr()) try {
            service.mediaplayer.setVideoFilters("")
            org.videolan.vlc.util.DanSwChainState.note("${System.identityHashCode(service.mediaplayer)}|${service.currentMediaWrapper?.uri}", "")
        } catch (e: Exception) { }
        danPushImageSettings()
        // Dan (2026-12-06): optiunea HDR "709" - filmul HDR desenat cu formula PIP SDR: in PIP firul video pe prioritate minima
        (org.videolan.resources.VLCInstance.getInstance(service) as? org.videolan.libvlc.LibVLC)?.danSet709Pip(true)
        // Dan (2026-12-13, EROARE CIRCULARA nr.2): piesa AUDIO deschisa direct in PIP (din History) - negrul NU se mai scoate aici.
        // Altfel rama ramanea goala / transparenta pana la coperta (citirea ei poate dura). Negrul sta pana apare coperta, apoi sub ea.
        if (layerAnchor != null && !freshOnLayer) {
            handler.removeCallbacks(danBlackCoverWatch)
            view.findViewById<View>(R.id.popup_black_cover)?.visibility = View.GONE
        }
        if (freshOnLayer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // pornirea ca pe drumul normal (onSurfacesCreated -> playIndex), doar pe strat
            vlcVout.addCallback(this)
            vlcVout.attachViews(this)
            view.setVLCVOut(vlcVout)
            DanSurfaceLayer.onVoutBound(true)
            return
        }
        if (layerAnchor != null) {
            vlcVout.setOnNewVideoLayoutListener(this)
            view.setVLCVOut(vlcVout)
            DanSurfaceLayer.onVoutBound(true)
            // ce face onSurfacesCreated(), fara flush() (saltul pe loc) si fara repornire
            service.setVideoAspectRatio(null)
            service.setVideoScale(0f)
            updatePlayPauseIcon(service.isPlaying)
            showNotification()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DanSurfaceLayer.onVoutBound(false)
        vlcVout.addCallback(this)
        vlcVout.attachViews(this)
        view.setVLCVOut(vlcVout)
    }

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (playPauseButton.visibility == View.VISIBLE) return false
        handler.sendEmptyMessage(SHOW_BUTTONS)
        handler.sendEmptyMessageDelayed(HIDE_BUTTONS, MSG_DELAY)
        return true
    }

    override fun onDoubleTap(e: MotionEvent): Boolean {
        if (!org.videolan.resources.AndroidDevices.isTv) {   // Dan (2026-12-29): telefon/tableta - marimea; ecran intreg = butonul
            rootView?.danNextSize()
            return true
        }
        expandToVideoPlayer()
        return true
    }

    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
        return false
    }

    override fun onDown(e: MotionEvent): Boolean {
        return false
    }

    override fun onShowPress(e: MotionEvent) {}

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        return false
    }


    override fun onScroll(p0: MotionEvent?, p1: MotionEvent, p2: Float, p3: Float): Boolean {
        return false
    }

    override fun onLongPress(e: MotionEvent) {}

    override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
        if (velocityX.absoluteValue > FLING_STOP_VELOCITY || velocityY > FLING_STOP_VELOCITY) {
            stopPlayback()
            return true
        }
        return false
    }

    // Dan - Obiectiv PIP nativ VLC, fix final aspect ratio (analiza): unificat pe
    // PopupLayout.setVideoAspectRatio() - calculul raportului video ramane aici, dar incadrarea
    // in cutia disponibila (fereastra minus marginile asimetrice) se face O SINGURA DATA, in
    // PopupLayout, nu mai depinde de view.width/height (volatil, recalculat la fiecare apel,
    // producea si o mica scadere progresiva prin rotunjiri repetate).
    override fun onNewVideoLayout(vlcVout: IVLCVout, width: Int, height: Int,
                                  visibleWidth: Int, visibleHeight: Int, sarNum: Int, sarDen: Int) {
        if (org.videolan.tools.DanDiag.LOAD) org.videolan.vlc.util.DanDiagLoad.newLayout++ // Dan: log TEMPORAR DIAG_LOAD
        val view = rootView ?: return
        if (width == 0 || height == 0 || visibleWidth == 0 || visibleHeight == 0) {
            view.setVideoAspectRatio(0.0)
            updateAudioCover()
            return
        }
        val ar = if (sarNum == sarDen) visibleWidth.toDouble() / visibleHeight
                 else (visibleWidth * sarNum.toDouble() / sarDen) / visibleHeight
        view.setVideoAspectRatio(ar)
        // Imagine adevarata: poza de audio nu mai are ce cauta pe ecran.
        audioCoverView?.visibility = View.GONE
    }

    /**
     * Dan (2026-09-27): piesa fara imagine - fereastra arata o poza in locul filmului.
     *
     * Coperta piesei daca are una, altfel ic_song_big, acelasi desen ca in playlist, History si
     * file manager. Raportul pozei se da aceluiasi mecanism care incadreaza filmele
     * (setVideoAspectRatio), iar popup_audio_cover e in lista din PopupLayout care primeste
     * geometria suprafetei - deci poza se aseaza exact ca un film, iar chenarul o urmareste.
     *
     * Suprafata video NU se ascunde si NU se detaseaza: poza e desenata deasupra ei.
     */
    fun updateAudioCover() {
        val cover = audioCoverView ?: return
        handler.removeCallbacks(danStreamCardRun)
        // Dan (2026-12-25): stream (posibil fara imagine, ca radioul) - caz separat, vezi danStreamMayLackPicture()
        if (service.videoTracksCount == 0 && danStreamMayLackPicture()) {
            val uri = service.currentMediaWrapper?.uri?.toString()
            if (cover.visibility == View.VISIBLE && uri == danStreamCardUri) return
            cover.visibility = View.GONE
            danStreamCardUri = uri
            handler.postDelayed(danStreamCardRun, DAN_STREAM_CARD_MS)
            return
        }
        // Dan (2026-11-26): poza/cardul audio DOAR pentru fisiere audio. La un film, "Playing" vine
        // adesea inaintea pistei video, iar cardul generic de audio aparea peste PIP pana la prima
        // imagine. La film nu se arata nimic - imaginea vine singura.
        if (service.videoTracksCount > 0 || service.currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO) {
            cover.visibility = View.GONE
            return
        }
        // Dan (2026-12-24): fisier de playlist (cat se desface in piese) si poza (pana se deseneaza) - fara cardul
        // verde de audio; imaginea vine singura
        val danExt = service.currentMediaWrapper?.let { (it.uri?.lastPathSegment ?: it.title ?: "").substringAfterLast('.', "").lowercase() }
        if (danExt != null && (danExt in org.videolan.vlc.gui.helpers.DAN_PLAYLIST_FILE_EXTENSIONS || danExt in org.videolan.vlc.gui.helpers.DAN_IMAGE_EXTENSIONS)) {
            cover.visibility = View.GONE
            return
        }
        danLoadAudioCover()
    }

    /**
     * Dan (2026-12-30): DOAR telefon/tableta - melodie intoarsa de pe ecranul intreg in fereastra: merge deja, Event.Playing nu
     * mai vine si rama ramanea goala. Doar cand biblioteca o stie ca sunet SI nu are pista video; restul ca inainte.
     */
    fun danSoundCoverFromFull() {
        if (org.videolan.resources.AndroidDevices.isTv || rootView == null) return
        if (service.currentMediaWrapper?.type != MediaWrapper.TYPE_AUDIO || service.videoTracksCount > 0) return
        danBlackCoverShow("melodie de pe ecranul intreg", true)   // negru pana la coperta, apoi sub ea
        updateAudioCover()
    }

    /* Dan (2026-12-25): STREAM FARA IMAGINE (radio) in fereastra PIP - caz separat de filme si de piesele audio. Adresa
     * radioului se termina des in .m3u8, deci regula fisierelor de playlist (24.12) il lasa fara cartonas. Dupa
     * DAN_STREAM_CARD_MS fara pista video: poza postului sau cartonasul de streaming. Negrul din rama ramane singur sub
     * cartonas (danBlackCoverWatch, neatins). Un canal cu imagine nu ajunge aici: pista video apare inainte, iar daca
     * intarzie, ESAdded ascunde cartonasul. Fisierele video de pe http (nu playlist) raman la regula filmelor. */
    private var danStreamCardUri: String? = null
    private val danStreamCardRun = Runnable {
        if (rootView != null && service.videoTracksCount == 0 && danStreamMayLackPicture()
                && service.currentMediaWrapper?.uri?.toString() == danStreamCardUri) danLoadAudioCover()
    }

    private fun danIsStreamNow() =
            service.currentMediaWrapper?.uri?.scheme?.lowercase() in org.videolan.vlc.gui.helpers.DAN_STREAM_SCHEMES

    private fun danStreamMayLackPicture(): Boolean {
        val mw = service.currentMediaWrapper ?: return false
        if (!danIsStreamNow()) return false
        val ext = (mw.uri?.lastPathSegment ?: "").substringAfterLast('.', "").lowercase()
        if (ext in org.videolan.vlc.gui.helpers.DAN_IMAGE_EXTENSIONS) return false
        return ext in org.videolan.vlc.gui.helpers.DAN_PLAYLIST_FILE_EXTENSIONS
                || (mw.type != MediaWrapper.TYPE_VIDEO && mw.type != MediaWrapper.TYPE_AUDIO)
    }

    private fun danLoadAudioCover() {
        val artwork = service.currentMediaWrapper?.artworkMrl
        if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "PIP coperta '${service.currentMediaWrapper?.title}' id=${service.currentMediaWrapper?.id} tip=${service.currentMediaWrapper?.type} art=$artwork")
        AppScope.launch(Dispatchers.IO) {
            val bitmap = if (!artwork.isNullOrEmpty())
                AudioUtil.readCoverBitmap(Uri.decode(artwork), COVER_WIDTH) else null
            withContext(Dispatchers.Main) {
                val target = audioCoverView ?: return@withContext
                val view = rootView ?: return@withContext
                // Intre timp poate sa fi aparut imagine adevarata.
                if (service.videoTracksCount > 0) {
                    target.visibility = View.GONE
                    return@withContext
                }
                target.scaleType = ImageView.ScaleType.FIT_CENTER
                if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
                    target.setImageBitmap(bitmap)
                    view.setVideoAspectRatio(bitmap.width.toDouble() / bitmap.height)
                } else if (danIsStreamNow()) {
                    // Dan (2026-12-25): cartonasul de streaming umple rama, ca pe cardul din History
                    target.scaleType = ImageView.ScaleType.CENTER_CROP
                    target.setImageResource(R.drawable.dan_card_stream)
                    view.setVideoAspectRatio(0.0)
                } else {
                    target.setImageResource(R.drawable.ic_song_big)
                    target.drawable?.takeIf { it.intrinsicHeight > 0 }?.let {
                        view.setVideoAspectRatio(it.intrinsicWidth.toDouble() / it.intrinsicHeight)
                    }
                }
                target.visibility = View.VISIBLE
            }
        }
    }

    override fun update() {}

    override fun onMediaEvent(event: IMedia.Event) {}

    /* Dan (2026-12-23): Setari imagine SW/HW + claritatea trimise si din fereastra PIP (inainte doar ecranul intreg le trimitea
     * -> filmul pornit direct in PIP avea motorul neutru). Doar film SDR: HDR ramane protejat (regula Nr.66). Aceeasi logica
     * ca ecranul intreg (DanImagePush). Se re-incearca pana se afla codecul si decodorul real. */
    private var danImgRetry = 0
    private val danImgRetryRun = Runnable { danPushImageSettings() }
    private fun danPushImageSettings() {
        if (rootView == null) return
        if (service.currentMediaWrapper?.type == MediaWrapper.TYPE_AUDIO) return
        val mp = service.mediaplayer
        val s = Settings.getInstance(service)
        val mpId = "${System.identityHashCode(mp)}|"
        val key = "$mpId${service.currentMediaWrapper?.uri}"
        // lantul SW ramas pe acelasi MediaPlayer de la filmul ANTERIOR (PIP poate pune acum un lant; playerul e refolosit)
        val leftover = org.videolan.vlc.util.DanSwChainState.key?.startsWith(mpId) == true
                && !org.videolan.vlc.util.DanSwChainState.chain.isNullOrEmpty()
        fun clearLeftover() {
            if (leftover) { mp.setVideoFilters(""); org.videolan.vlc.util.DanSwChainState.note(key, "") }
        }
        if (danFilmIsHdr()) { if (pipView(service) != PV_OFF) clearLeftover(); return }
        val codec = try { mp.currentVideoTrack?.codec } catch (e: Exception) { null }
        val vt = service.currentVideoTrack
        val px = vt?.let { it.getWidth().toLong() * it.getHeight().toLong() }
        // fara callback: memoria decodorului are un singur callback - nu-l furam ecranului intreg (butonul HW/SW)
        val dec = org.videolan.vlc.util.DanDecoderState.get(mp, key)?.lowercase()
        if (codec.isNullOrBlank() || dec == null) {
            if (danImgRetry < 12) { danImgRetry++; handler.removeCallbacks(danImgRetryRun); handler.postDelayed(danImgRetryRun, 300) }
            return
        }
        danImgRetry = 0
        val hw = dec in setOf("mediacodec", "omxil", "mediacodec_ndk", "iomx", "dan_pip_sdr")
        if (hw) { clearLeftover(); org.videolan.vlc.util.DanImagePush.pushHw(s, mp, codec, px); return }
        val danOver = vt != null && org.videolan.vlc.util.DanImagePush.overImageLimit(s, vt.getWidth(), vt.getHeight())   // Dan (2026-12-27): peste 1080p fara functii de imagine
        val adjustOn = !danOver && s.getBoolean(org.videolan.tools.KEY_VIDEO_FILTER_ADJUST, false)
        val last = org.videolan.vlc.util.DanSwChainState.get(key)
        val sharpen = if (danOver) false to 0 else org.videolan.vlc.util.DanImagePush.resolveSwSharpen(s, codec, px,
                last?.split(":")?.any { it.startsWith("sharpen") } == true) ?: return
        val unsharp = (s.getString(org.videolan.tools.KEY_SHARPEN_ALGO, "sigma") ?: "sigma") == "unsharp"
        val chain = org.videolan.vlc.util.DanImagePush.swChain(adjustOn,
                !danOver && s.getBoolean(org.videolan.tools.KEY_VIDEO_FILTER_GRADFUN, false),
                !danOver && s.getBoolean(org.videolan.tools.KEY_VIDEO_FILTER_POSTPROC, false), sharpen.first, unsharp, sharpen.second)
        if (chain != last) {
            mp.setVideoFilters(chain)
            org.videolan.vlc.util.DanSwChainState.note(key, chain)
        }
        if (adjustOn) {
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Contrast, s.getInt(org.videolan.tools.KEY_IMAGE_ADJUST_CONTRAST, 100) / 100f)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Brightness, s.getInt(org.videolan.tools.KEY_IMAGE_ADJUST_BRIGHTNESS, 100) / 100f)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Saturation, s.getInt(org.videolan.tools.KEY_IMAGE_ADJUST_SATURATION, 100) / 100f)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Gamma, (s.getInt(org.videolan.tools.KEY_IMAGE_ADJUST_GAMMA, 100) / 100f).coerceAtLeast(0.01f))
            val hueRaw = s.getInt(org.videolan.tools.KEY_IMAGE_ADJUST_HUE, 0)
            mp.setVideoAdjustFloat(MediaPlayer.VideoAdjust.Hue, if (hueRaw > 180) (hueRaw - 360).toFloat() else hueRaw.toFloat())
        }
    }

    override fun onMediaPlayerEvent(event: MediaPlayer.Event) {
        when (event.type) {
            // Dan (2026-12-06): film nou in fereastra -> negrul din rama pana la primul lui cadru (nu fundalul din spate)
            MediaPlayer.Event.Opening -> {
                if (rootView != null && service.currentMediaWrapper?.type != MediaWrapper.TYPE_AUDIO) danBlackCoverShow("film nou", false)
            }
            MediaPlayer.Event.Playing -> {
                // Dan (2026-12-01): motorul B "PIP SDR separat" - film NOU cat fereastra e pe gles2 (nu exista semnal HDR/SDR pe
                // gles2) -> ciclul: ecran intreg, unde afisajul afla daca filmul e HDR sau SDR, apoi PIP redeschis.
                val danUri = service.currentMediaWrapper?.uri?.toString()
                val danLast = danSepLastUri
                if (danUri != null) danSepLastUri = danUri
                // Dan (2026-12-16, varianta E): fereastra pe motorul PIP OpenGL -> motorul a decis deja la deschiderea
                // afisajului; fara verificare, fara redeschidere, negrul se ascunde la primul cadru.
                if (danPipSdrMode() && !(DAN_PIP_ENGINE_DECIDES && danSepHdrAtOpen)
                        && (danPipCheckPending || (danUri != null && danLast != null && danUri != danLast))) {
                    danPipCheckPending = false
                    // Dan (2026-12-05): film NOU in fereastra PIP SDR / separat - fereastra se redeschide DOAR daca tipul filmului
                    // (decis de motor la deschiderea decodorului) nu se potriveste cu drumul ferestrei (SDR -> original, HDR -> PIP SDR)
                    handler.removeCallbacks(danPipTypeCheck)
                    handler.postDelayed(danPipTypeCheck, 400)
                    danBlackCoverHold = true   // Dan (2026-12-06): negrul ramane pana dupa verificarea tipului (fara imagine de 0,3 s)
                }
                // Dan (2026-12-02): motorul TextureView - film NOU cat imaginea e pe TextureView (gles2: fara semnal HDR/SDR) ->
                // inapoi pe suprafata normala, unde afisajul afla tipul filmului (HDR -> din nou TextureView).
                if (danTexClassic && danUri != null && danUri != danTexUri) {
                    when (pipView(service)) {
                        PV_TEX_SDR_SEP -> { danSepCycle("film nou dupa HDR (TextureView)", "normal"); return }
                        PV_TEX_SDR -> { danTexSwitch(false); return }
                    }
                }
                rootView?.let { view ->
                    if (!alwaysOn) view.keepScreenOn = true
                    updatePlayPauseIcon(true)
                }
                // Dan (2026-09-27): singurul moment sigur pentru o piesa AUDIO - fara imagine nu
                // exista vout, deci onNewVideoLayout() nu e chemat niciodata si poza n-ar aparea.
                updateAudioCover()
                showNotification()
                danImgRetry = 0
                danPushImageSettings()   // Dan (2026-12-23): Setari imagine si in PIP (film SDR)
            }
            MediaPlayer.Event.Paused -> {
                rootView?.let { view ->
                    if (!alwaysOn) view.keepScreenOn = false
                    updatePlayPauseIcon(false)
                }
                showNotification()
            }
            // Dan (2026-11-23): Playing vine uneori INAINTEA pistei video (bLISS 1997.mpeg: 3,5 s),
            // deci updateAudioCover() a pus poza piesei ca la audio. Pe SW afisarea gles2 nu cheama
            // niciodata onNewVideoLayout(), singurul loc care o ascundea -> poza ramanea peste film
            // ("PIP blocat"). Cand apare pista video, poza dispare si fereastra renunta la raportul ei.
            MediaPlayer.Event.ESAdded -> if (event.esChangedType == IMedia.Track.Type.Video) {
                danImgRetry = 0
                danPushImageSettings()   // Dan (2026-12-23): Setari imagine si in PIP (film SDR)
                val cover = audioCoverView
                if (cover != null && cover.visibility == View.VISIBLE) {
                    cover.visibility = View.GONE
                    rootView?.setVideoAspectRatio(0.0)
                }
            }
        }
    }

    /* Dan (2026-09-26): acelasi simbol pe butonul tactil si pe cel din meniul D-pad - doua liniute
     * cat se reda, triunghi cat e pe pauza, ca butonul sa arate starea reala. */
    private fun updatePlayPauseIcon(playing: Boolean) {
        playPauseButton.setImageResource(
                if (playing) R.drawable.ic_popup_pause else R.drawable.ic_popup_play)
        // Dan: butonul din meniu are simbolurile proprii, fara cercul desenat in PNG-urile
        // ic_popup_pause/play - cercul de aici e doar evidentierea de focus.
        menuStillButton.setImageResource(
                if (playing) R.drawable.dan_popup_menu_pause else R.drawable.dan_popup_menu_play)
    }

    override fun onClick(v: View) {
        when (v.id) {
            // Dan (2026-09-26): butonul de Pauza din meniu face exact ce face cel tactil. NU
            // inchide meniul - la fel ca Anterior/Urmator, ca sa poti si continua redarea, sau
            // sari la alta piesa, fara sa repeti gestul de dublu-BACK.
            R.id.video_play_pause, R.id.popup_menu_still -> if (service.hasMedia()) {
                if (service.isPlaying)
                    service.pause()
                else
                    service.play()
            }
            R.id.popup_close -> stopPlayback()
            R.id.popup_expand -> expandToVideoPlayer()
            // Dan: Inchide/Extindere chiar termina interactiunea cu fereastra (se inchide sau se
            // paraseste popup-ul), deci hideMenu() e corect acolo. Anterior/Urmator NU trebuie
            // sa inchida meniul - utilizatorul vrea sa poata sari prin mai multe piese la rand,
            // fara sa repete gestul de dublu-BACK de fiecare data.
            R.id.popup_menu_close -> { hideMenu(); stopPlayback() }
            R.id.popup_menu_expand -> { hideMenu(); expandToVideoPlayer() }
            R.id.popup_menu_background -> { hideMenu(); service.danMinimizePopup() }   // Dan (2026-12-30)
            // Dan (2026-09-26): acelasi comportament ca butonul din ecranul Playlist
            // (MediaListActivity: previous(false)). Inainte meniul ferestrei folosea
            // previous(true), deci sarea mereu direct la piesa dinainte, in timp ce in Playlist
            // prima apasare reia piesa curenta. Doua butoane cu acelasi desen faceau lucruri
            // diferite.
            R.id.popup_menu_previous -> service.previous(false)
            R.id.popup_menu_next -> service.next()
        }
    }

    // Dan - Obiectiv PIP nativ VLC, punctul 4 (fix v2): meniu REAL, pe fereastra PIP insasi -
    // fereastra fura temporar focusul (setMenuActive(true), scoate FLAG_NOT_FOCUSABLE), arata
    // randul de butoane si muta focusul D-pad pe primul. BACK simplu cat timp meniul e activ e
    // interceptat direct de PopupLayout.dispatchKeyEvent(), care apeleaza hideMenu() prin
    // onMenuBackPressed - elibereaza focusul inapoi la ecranul din spate, ca la PIP-ul de sistem.
    // Dan (2026-11-29, cauza dovedita in jurnal): in "Fereastra in meniuri" meniul PIP e in pagina; ascuns cu focusul pe
    // el, Android dadea focusul primului element (Now playing). Se retine unde era focusul si se pune inapoi INAINTE
    // de ascundere.
    private var danFocusBeforeMenu: java.lang.ref.WeakReference<View>? = null

    /* Dan (2026-12-25): HOME FARA ACCESIBILITATE. Doar pe TV / box, PIP-ul propriu, in afara playerului si cu serviciul de
     * accesibilitate NEactivat: la fiecare HOME scurt sistemul trimite anuntul "inchideti ferestrele" cu motivul homekey
     * (dovedit Sony Android 12 si Streamer Android 14) -> PIP-ul ia telecomanda si deschide meniul normal; BACK
     * o da inapoi. HOME insusi nu poate fi oprit fara accesibilitate (sistemul il executa mereu). Cu accesibilitatea activata: dublu BACK si meniul normal, ca inainte.
     * HOME care te scoate din player nu deschide meniul (procesul e inca "in fata" cand vine anuntul). */
    private var danHomeReceiver: android.content.BroadcastReceiver? = null
    private val DAN_ACTION_MUTE = "android.media.STREAM_MUTE_CHANGED_ACTION"

    private fun danOutsideApp() = !androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private fun danHomeOpensMenu() = org.videolan.resources.AndroidDevices.isTv && danOutsideApp() && !isPipAccessibilityEnabled()

    /** Dan (2026-12-28): Mod fundal/PIP -> "Control PIP extern": VOLUME x2 adaptiv / VOLUME x1 / MUTE / HOME. Implicit: televizor = VOLUME+VOLUME-, box = HOME. */
    private fun danPipControl(): String = DanBackgroundBar.pipControl(service)

    /** Cate apasari de volum deschid meniul: 2 (VOLUME x2 adaptiv sau VOLUME+VOLUME-), 1 (VOLUME x1), 0 = alta tasta. */
    private fun danVolumeWanted() = when (danPipControl()) {
        org.videolan.tools.DAN_PIP_CONTROL_VOLUME_2, org.videolan.tools.DAN_PIP_CONTROL_VOLUME_OPPOSITE -> 2
        org.videolan.tools.DAN_PIP_CONTROL_VOLUME_1 -> 1
        else -> 0
    }

    private fun danControlByVolume() = danVolumeWanted() > 0

    private fun danStartHomeListening() {
        if (danHomeReceiver != null || !org.videolan.resources.AndroidDevices.isTv) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                if (intent.action == DAN_ACTION_MUTE) {
                    danMuteChanged()
                    return
                }
                if (intent.getStringExtra("reason") != "homekey") return
                // Dan (2026-12-25): "PIP in afara playerului" debifat - fereastra se inchide la HOME, nu abia la ON_STOP (~1,3 s)
                if (!danOutsideApp()) {
                    service.danClosePopupOutside()
                    return
                }
                val opens = danHomeOpensMenu() && danPipControl() == org.videolan.tools.DAN_PIP_CONTROL_HOME
                if (danBackgroundKeys) {   // Dan (2026-12-31): HOME deschide si inchide butoanele barei de fundal; fara bara, nimic
                    if (service.danBarMenuOpen) hideMenu()
                    else if (opens) service.danOpenBarMenu()
                    return
                }
                if (!opens) return
                // Dan (2026-12-28): cu meniul deschis, al doilea HOME (la MUTE: al doilea MUTE) iese din meniu, ca BACK.
                // DAN_HOME_CLOSES_MENU = false aduce inapoi varianta din 26.12 (iesire doar cu BACK), cu mesajul ei
                if (danMenuView()?.danIsMenuActive() != true) showMenu()
                else if (DAN_HOME_CLOSES_MENU) hideMenu()
            }
        }
        danMuted = danAudio().isStreamMute(android.media.AudioManager.STREAM_MUSIC)
        service.registerReceiverCompat(receiver, android.content.IntentFilter("android.intent.action.CLOSE_SYSTEM_DIALOGS").apply {
            addAction(DAN_ACTION_MUTE)
        }, true)
        danHomeReceiver = receiver
        danWatchVolume()
    }

    /* Dan (2026-12-26; din 2026-12-30 doar la varianta MUTE): MUTE deschide meniul PIP la fel ca HOME, peste orice aplicatie, fara sa te scoata
     * din ea. Al doilea MUTE inchide meniul (2026-12-28), la fel BACK si HOME. Sunetul oprit de MUTE-ul care a deschis meniul revine la
     * orice inchidere a meniului (BACK, ecran complet, X) sau a ferestrei. Sistemul da cate un anunt per flux - conteaza doar schimbarea starii. */
    private var danMuted = false
    private var danMenuByMute = false

    private fun danAudio() = service.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager

    private fun danMuteChanged() {
        val muted = danAudio().isStreamMute(android.media.AudioManager.STREAM_MUSIC)
        if (muted == danMuted) return
        danMuted = muted
        if (muted) {
            // meniul deja deschis (din HOME): MUTE ramane doar MUTE
            if (!danHomeOpensMenu() || danAnyMenuOpen()
                    || danPipControl() != org.videolan.tools.DAN_PIP_CONTROL_MUTE) return   // Dan (2026-12-30): doar varianta MUTE
            danMenuByMute = true
            showMenu()
        } else if (danMenuByMute && DAN_HOME_CLOSES_MENU) {   // al doilea MUTE inchide meniul
            danMenuByMute = false
            hideMenu()
        }
    }

    /* Dan (2026-12-30): varianta VOLUME x3 SCOASA la cererea lui Dan; regulile de mai jos (masurate pe ea) raman pentru x2 si x1.
     * Dan (2026-12-28): VOLUME x3 adaptiv - 3 apasari RAPIDE pe volum (cel mult 270 ms intre ele, plus sau minus) deschid meniul.
     * Programul NU schimba niciodata volumul si vede doar SCHIMBAREA lui, nu tasta: nimic cand telecomanda trimite volumul direct
     * la TV (infrarosu) sau la capatul scalei.
     * Se cer MEREU 3, cu sau fara linia de volum pe ecran: si prima apasare schimba volumul (jurnal Nokia: 19 din 19). Regula
     * "fara linie ajung 2" (V1.8 - V1.12 beta) pleca de la o explicatie gresita si lasa meniul sa intre din 2.
     * Mai mult de 3 apasari rapide sau tasta TINUTA = omul regleaza volumul: meniul nu apare, se numara iar dupa 500 ms de liniste.
     * Regula lui Dan: exact 3 apasari + PAUZA; fara pauza nu se ia in considerare nimic, oricat de dese ar fi.
     * Pauza INAINTE: seria incepe doar dupa 500 ms de liniste (la tasta tinuta, dupa prima schimbare vin ~260 ms de pauza si
     * altfel se numara doar coada). Pauza DUPA: 500 ms, mereu - boxul se poate
     * opri o clipa cu tasta apasata (Nokia 20:44:43: 417 ms), iar Sony schimba volumul abia la ~165 ms dupa tasta: la 280 ms meniul
     * aparea cu a patra apasare deja facuta (21:04:21).
     * Volumul SARE mai mult decat la prima apasare din serie = tasta tinuta (Sony: 4 -> 3 -> 1 -> 0 = 4 trepte, dar 3 schimbari).
     * Volumul nu inchide meniul: iesirea doar cu BACK.
     * VOLUME x2 adaptiv (Dan 2026-12-29): la fel, exact 2 apasari, cu cel mult 300 ms intre ele.
     * VOLUME x1 (Dan 2026-12-29): aceleasi reguli, dar cu EXACT o apasare - 500 ms de liniste inainte si 500 ms dupa.
     * VOLUME+VOLUME- (Dan 2026-12-31): ca VOLUME x2, dar a doua apasare trebuie sa fie in directia OPUSA celei dintai (oricare
     * prima), cu cel mult 340 ms intre ele (320 la inceput). A doua in aceeasi directie = omul regleaza volumul. */
    private var danVolumeLast = 0L             // ultima schimbare de volum sau pornirea urmaririi
    private var danVolumePresses = 0
    private var danVolumeStep = 0              // cu cat s-a schimbat volumul la prima apasare din serie (0 = inca nu se stie)
    private var danVolumeUp = false            // directia primei apasari din serie
    private var danVolumeHeld = false          // prea multe apasari: pauza pana la 500 ms de liniste

    private val danOpenByVolumeSeries = Runnable {
        danVolumePresses = 0
        if (danVolumeThread != null && danHomeOpensMenu() && !danAnyMenuOpen()) showMenu()
    }

    /** O schimbare de volum: [since] = cel mai devreme cand se putea face, [jump] = cu cat s-a schimbat, [up] = in sus, [late] = citire intarziata. */
    private fun danVolumePressed(time: Long, since: Long, jump: Int, up: Boolean, late: Boolean) {
        val gap = since - danVolumeLast
        danVolumeLast = time
        handler.removeCallbacks(danOpenByVolumeSeries)
        if (!danHomeOpensMenu()) {
            danVolumePresses = 0
            danVolumeHeld = true   // apasare inceputa in program: nu se numara nici dupa iesire, pana la 500 ms de liniste
            return
        }
        if (danAnyMenuOpen()) return
        val wanted = danVolumeWanted()
        val opposite = danPipControl() == org.videolan.tools.DAN_PIP_CONTROL_VOLUME_OPPOSITE
        if (gap > (if (opposite) 340L else if (wanted == 2) 300L else 270L)) {   // incepe o serie noua, doar dupa liniste
            danVolumeHeld = gap <= 500L
            danVolumePresses = 0
            danVolumeStep = 0
            danVolumeUp = up
        } else if (opposite && up == danVolumeUp) danVolumeHeld = true
        danVolumePresses += if (late) jump else 1   // citire intarziata: poate ascunde mai multe apasari
        if (!late) {
            if (danVolumeStep == 0) danVolumeStep = jump
            else if (jump > danVolumeStep) danVolumeHeld = true
        }
        if (danVolumePresses > wanted) danVolumeHeld = true
        if (!danVolumeHeld && danVolumePresses == wanted) handler.postDelayed(danOpenByVolumeSeries, 500L)
    }

    /* Dan (2026-12-28): apasarile de volum NU se pot numara din anunturile sistemului: Android 14+ le tine 500 ms si il livreaza doar pe
     * ultimul (dovedit pe .132: SKIPPED / DELIVERED +502 ms) - 3 apasari rapide ajungeau ca una. De aceea volumul se citeste
     * direct, la 40 ms, pe firul lui, DOAR cu o optiune VOLUME si fereastra PIP deschisa.
     * Porneste odata cu fereastra PIP, nu la iesirea din program: iesirea se afla abia dupa ~1 s, iar o tasta tinuta in timpul ei
     * se vedea doar la coada (2-3 schimbari) si deschidea meniul (Nokia, prima iesire, 18:39:49). Meniul - tot doar in afara. */
    private var danVolumeThread: android.os.HandlerThread? = null

    private fun danWatchVolume() {
        val wanted = danHomeReceiver != null && danControlByVolume()
        if (wanted == (danVolumeThread != null)) return
        danVolumeThread?.let {
            danVolumeThread = null
            handler.removeCallbacks(danOpenByVolumeSeries)
            it.quit()
            return
        }
        // pornit in mijlocul unei apasari lungi (optiune schimbata cu PIP deschis): se numara abia dupa 500 ms de liniste
        danVolumePresses = 0
        danVolumeHeld = true
        danVolumeLast = android.os.SystemClock.elapsedRealtime()
        val thread = android.os.HandlerThread("DanVolumeX3").apply { start() }
        danVolumeThread = thread
        val audio = danAudio()
        val reader = Handler(thread.looper)
        reader.post(object : Runnable {
            private var last = -1
            private var lastRead = 0L
            override fun run() {
                val time = android.os.SystemClock.elapsedRealtime()
                val late = lastRead > 0L && time - lastRead > 100L   // citire intarziata: intre timp pot fi mai multe apasari
                // MUTE nu e o apasare de volum: cat e mut nu se citeste, la revenire volumul e cel dinainte
                if (!audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
                    val now = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                    if (last >= 0 && now != last) {
                        val jump = kotlin.math.abs(now - last)
                        val up = now > last
                        val since = if (late) lastRead + 40L else time   // cel mai devreme cand se putea schimba
                        handler.post { if (danVolumeThread === thread) danVolumePressed(time, since, jump, up, late) }
                    }
                    last = now
                }
                lastRead = time
                reader.postDelayed(this, 40L)
            }
        })
    }

    private fun danRestoreSound() {
        if (!danMenuByMute) return
        danMenuByMute = false
        try {
            danAudio().adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "sunetul nu s-a putut reporni", e)
        }
    }

    private fun danStopHomeListening() {
        danRestoreSound()
        danHomeReceiver?.let { try { service.unregisterReceiver(it) } catch (e: IllegalArgumentException) { } }
        danHomeReceiver = null
        danWatchVolume()
    }

    /** Playerul a iesit din fata / a revenit - mesajul de sub PIP ("apasa HOME" / "apasa dublu back") se potriveste. */
    fun danForegroundChanged() {
        danWatchVolume()
        updateDoubleBackHint()
    }

    /* Dan (2026-12-30): TV, dupa "fundal" fereastra nu mai exista, dar tasta din "Control PIP extern" ramane ascultata: MUTE sau
     * o varianta VOLUME, cu aceleasi reguli ca la meniu si doar in afara programului, aduce PIP-ul inapoi (fara meniu).
     * HOME deschide doar butoanele barei de fundal; fara bara nu se intampla nimic. Porneste / se opreste din PlaybackService (danBackgroundKeys). */
    private var danBackgroundKeys = false

    fun danListenInBackground() {
        danBackgroundKeys = true
        danStartHomeListening()
    }

    fun danStopListeningInBackground() {
        danBackgroundKeys = false
        danStopHomeListening()
    }

    fun showMenu() {
        if (danBackgroundKeys) {
            if (service.danOpenBarMenu()) return   // Dan (2026-12-31): Google TV - butoanele barei de fundal
            service.danRestoreFromBackground()   // PIP revenit -> ascultarea se opreste si sunetul oprit de MUTE revine
            danMenuByMute = false                // PIP nerevenit (pauza, fara PIP in afara) -> MUTE ramane MUTE
            return
        }
        val view = danMenuView() ?: return
        view.findViewById<View>(R.id.popup_menu_row)?.visibility = View.VISIBLE
        menuAccessibility?.visibility = View.VISIBLE
        if (org.videolan.resources.AndroidDevices.isTv) view.findViewById<View>(R.id.popup_menu_background)?.visibility = View.VISIBLE
        view.setMenuActive(true)
        view.findViewById<View>(R.id.popup_menu_expand)?.requestFocus()
        updateDoubleBackHint()   // Dan (2026-12-26): in afara, fara accesibilitate -> "Reapasa HOME sau BACK"
    }

    private fun isInside(v: View, root: View): Boolean {
        var p: android.view.ViewParent? = v.parent
        while (p != null) { if (p === root) return true; p = p.parent }
        return v === root
    }

    /** Meniul ferestrei PIP sau butoanele barei de fundal (Google TV) sunt deschise */
    private fun danAnyMenuOpen() = danMenuView()?.danIsMenuActive() == true || service.danBarMenuOpen

    /** Dan (2026-12-31): textul barei de fundal; null = nu exista o comanda care sa o deschida (accesibilitate) -> fara bara */
    fun danBarHint(): CharSequence? =
            if (!danHomeOpensMenu()) null
            else danKeysBold(if (service.danBarMenuOpen) danExitHint() else danBaseHint())

    /** X din bara de fundal = X din meniul PIP */
    fun danBarStop() { hideMenu(); stopPlayback() }

    fun hideMenu() {
        danRestoreSound()
        if (danBackgroundKeys) service.danCloseBarMenu()
        val view = danMenuView() ?: return
        view.findViewById<View>(R.id.popup_menu_row)?.visibility = View.GONE
        menuAccessibility?.visibility = View.GONE
        view.findViewById<View>(R.id.popup_menu_background)?.visibility = View.GONE
        view.setMenuActive(false)
        updateDoubleBackHint()
    }

    /**
     * Dan (2026-09-20): culoarea ramei ferestrei = culoarea aleasa pentru butoane (Teme).
     * Aceleasi valori ca in DanButtonTheme din modulul television, citite din aceeasi preferinta
     * (culorile traiesc in modulul comun de resurse, deci sunt vizibile si de aici).
     */
    // Dan (2026-12-26): o tema schimba mai multe setari deodata - rama se reface o singura data, dupa toate
    private val danFrameRefresh = Runnable { rootView?.let { danApplyFrame(it) } }
    private val danFramePrefs = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == org.videolan.tools.KEY_DAN_PIP_FRAME_COLOR || key == org.videolan.tools.KEY_DAN_BUTTON_COLOR ||
                key == org.videolan.tools.KEY_DAN_THEME_PALETTE || key == org.videolan.tools.KEY_DAN_FRAME_SHAPE) {
            handler.removeCallbacks(danFrameRefresh)
            handler.post(danFrameRefresh)
        }
    }

    /** Culoarea si forma ramei (Teme), la deschiderea ferestrei si la orice schimbare din Teme; filmul nu e atins. */
    private fun danApplyFrame(view: PopupLayout) {
        // Dan (2026-09-20, estetizare): rama ia culoarea temei butoanelor (Teme -> culoare),
        // citita din aceeasi preferinta ca restul interfetei.
        val color = themeFrameColor()
        view.findViewById<androidx.cardview.widget.CardView>(R.id.pip_video_frame)?.setCardBackgroundColor(color)
        // Dan (2026-12-24): dunga alba pe interiorul ramei (peste marginea imaginii) - doar pe TV,
        // doar cu Teme -> "Forma rama" = Bicolor sau TV (Implicit = rama fara linie, ca inainte)
        val shape = Settings.getInstance(service).getString(org.videolan.tools.KEY_DAN_FRAME_SHAPE, "")
        val tv = shape == org.videolan.tools.DAN_SHAPE_TV
        view.findViewById<View>(R.id.pip_frame_inner_stripe)?.visibility =
                if (Settings.device.isTv && (shape == org.videolan.tools.DAN_SHAPE_BICOLOR || tv)) View.VISIBLE else View.GONE
        // Dan (2026-12-24): "TV" - doua antene mici deasupra ramei, in culoarea ramei; fereastra creste in sus cu ele
        for (id in intArrayOf(R.id.pip_antenna_left, R.id.pip_antenna_right)) view.findViewById<android.widget.ImageView>(id)?.apply {
            visibility = if (tv) View.VISIBLE else View.GONE
            imageTintList = android.content.res.ColorStateList.valueOf(color)
        }
        view.setTopDecorHeight(if (tv) (11.6f * service.resources.displayMetrics.density).toInt() else 0)   // antena 12.6dp, 1dp peste rama
    }

    // Dan (2026-12-18): TEST tema albastra (Teme -> "Teme") - rama PIP albastrul inchis din playlisturi
    private fun themeFrameColor(): Int = if (Settings.getInstance(service).getString(org.videolan.tools.KEY_DAN_THEME_PALETTE, "") == "blue")
            androidx.core.content.ContextCompat.getColor(service, org.videolan.resources.R.color.tv_card_content_dark)
            // Dan (2026-12-22): verdele + cele 20 de culori noi (DanThemeColors); o culoare scoasa din lista = verde
            // Dan (2026-12-23): Teme -> "Rama PIP" aleasa; lipsa = culoarea butoanelor (ca pana acum)
            else org.videolan.resources.util.DanThemeColors.color(service, Settings.getInstance(service).getString(org.videolan.tools.KEY_DAN_PIP_FRAME_COLOR, null)
            ?: Settings.getInstance(service).getString(org.videolan.tools.KEY_DAN_BUTTON_COLOR, "green"))

    private fun isPipAccessibilityEnabled(): Boolean = danAccessibility?.isEnabled(service) == true

    // Dan (2026-12-28): tot ce urmeaza despre "activeaza ... in accesibilitate" e valabil doar cu modulul optional in pachet.
    // Dan (2026-11-21): activat -> "apasa dublu back" (ca pana acum). Neactivat -> se adauga
    // "activeaza Dan player PIP in accesibilitate", cu numele serviciului exact ca in Setari si
    // cuvantul accesibilitate luat din Setarile sistemului, cu litera mica, colorat albastru.
    // Textul lung nu incape in banda, deci se deruleaza (marquee; merge fara focus prin isSelected).
    // Dan (2026-11-28): FARA derulare. Textul derulant se redesena de 60 de ori pe secunda (log DIAG_LOAD: cca
    // 50% procesor pe Nokia/Streamer cu film SW in PIP -> decodorul ramanea in urma, filmul se bloca).
    // Neactivat -> "apasa HOME" (8 s) si "activeaza Dan player PIP in accesibilitate" (10 s) ALTERNAT,
    // pe loc (textul se micsoreaza singur ca sa incapa in banda).
    private val hintHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var hintShowsEnable = false
    private val hintSwitch = object : Runnable {
        override fun run() {
            val hint = doubleBackHint ?: return
            if (danAccessibility == null || isPipAccessibilityEnabled() || !danOutsideApp()) return
            // Dan (2026-11-28): (26.12: timpii lui Dan) "activeaza..." sta 10 s, "apasa HOME" sta 8 s; cu meniul deschis se comuta
            // doar cat mesajul e si in mijlocul ecranului, din 2 in 2 s (ambele texte)
            val showEnableNext = !hintShowsEnable
            // Dan (2026-12-26): se schimba DOAR textul; caseta ramane pe loc (estompa toata banda, parea ca se inchide)
            hintShowsEnable = showEnableNext
            danSetHint(hint, hintShowsEnable)
            hintHandler.postDelayed(this, if (danCenterView != null) 2000L else if (showEnableNext) 10000L else 8000L)
        }
    }

    // Dan (2026-12-25): in afara playerului, fara accesibilitate -> "apasa HOME"; altfel "apasa dublu back"
    private fun danBaseHint(): String =
            if (!org.videolan.resources.AndroidDevices.isTv) service.getString(R.string.dan_pip_touch_hint)   // Dan (2026-12-29): telefon/tableta
            else if (!danHomeOpensMenu()) service.getString(R.string.dan_pip_double_back_hint)
            else when (danPipControl()) {   // Dan (2026-12-28)
                org.videolan.tools.DAN_PIP_CONTROL_VOLUME_2 -> service.getString(R.string.dan_pip_fast_hint, "2x VOLUME")
                org.videolan.tools.DAN_PIP_CONTROL_VOLUME_OPPOSITE -> service.getString(R.string.dan_pip_fast_hint, org.videolan.tools.DAN_PIP_LABEL_VOLUME_OPPOSITE)
                org.videolan.tools.DAN_PIP_CONTROL_VOLUME_1 -> service.getString(R.string.dan_pip_one_key_hint, "1x VOLUME")
                org.videolan.tools.DAN_PIP_CONTROL_MUTE -> service.getString(R.string.dan_pip_one_key_hint, "MUTE")
                org.videolan.tools.DAN_PIP_CONTROL_CARD -> service.getString(R.string.dan_pip_system_card_hint)   // Dan (2026-12-31)
                else -> service.getString(R.string.dan_pip_one_key_hint, "HOME")   // Dan (2026-12-30): era "HOME sau MUTE"
            }

    /* Dan (2026-12-26): peste alte aplicatii, fara accesibilitate - banda alba, 30% transparenta (Dan 2026-12-31; era portocalie), si doar numele tastei
     * ingrosat; cu meniul deschis din HOME sau MUTE scrie "Apasa BACK ca sa iesi". In rest, banda ca pana acum. */
    private fun danSetHint(hint: android.widget.TextView, enable: Boolean) {
        val outside = danHomeOpensMenu()
        (hint.background?.mutate() as? android.graphics.drawable.GradientDrawable)
                ?.setColor(if (outside) DAN_OUTSIDE_BAND else 0x80F6CFA8.toInt())
        val keys = outside && !enable
        hint.typeface = android.graphics.Typeface.create(hint.typeface,
                if (keys) android.graphics.Typeface.NORMAL else android.graphics.Typeface.BOLD)
        if (!keys) {
            hint.text = if (enable) danAccessibility?.enableHint(service) ?: danBaseHint() else danBaseHint()
            return
        }
        hint.text = danKeysBold(if (danMenuView()?.danIsMenuActive() == true) danExitHint() else danBaseHint())
    }

    /** Mesajul cat e deschis meniul: "Reapasa HOME sau BACK" / "Reapasa MUTE sau BACK" (doar cu BACK: "Apasa BACK ca sa iesi"). */
    private fun danExitHint(): String =
            when {
                !DAN_HOME_CLOSES_MENU -> service.getString(R.string.dan_pip_back_exit_hint, "BACK")
                danMenuByMute -> service.getString(R.string.dan_pip_press_again_hint, "MUTE", "BACK")
                danPipControl() == org.videolan.tools.DAN_PIP_CONTROL_HOME -> service.getString(R.string.dan_pip_press_again_hint, "HOME", "BACK")
                else -> service.getString(R.string.dan_pip_back_exit_hint, "BACK")   // meniu ramas deschis din player
            }

    private fun danKeysBold(message: String): CharSequence {
        val text = android.text.SpannableString(message)
        for (k in arrayOf("HOME", "MUTE", org.videolan.tools.DAN_PIP_LABEL_VOLUME_OPPOSITE, "2x VOLUME", "1x VOLUME", "VOLUME", "BACK")) {
            val start = text.indexOf(k)
            if (start >= 0) text.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                    start, start + k.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text
    }

    /* Dan (2026-12-26): Mod fundal/PIP -> "Mesaj PIP in Google Launcher". Meniul PIP deschis din HOME sau MUTE -> acelasi mesaj
     * ("Apasa BACK ca sa iesi") si in mijlocul ecranului: caseta alba transparenta, colturi rotunjite, text maro. Fereastra
     * separata, fara focus si fara atingere; dispare odata cu meniul. */
    private var danCenterView: android.widget.TextView? = null

    private fun danCenterMessage() {
        val show = danMenuView()?.danIsMenuActive() == true && danHomeOpensMenu() &&
                Settings.getInstance(service).getBoolean(org.videolan.tools.KEY_DAN_PIP_CENTER_MSG, false)   // implicit oprita (Dan 2026-12-28)
        if (show == (danCenterView != null)) return
        val wm = service.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        danCenterView?.let {
            danCenterView = null
            try { wm.removeViewImmediate(it) } catch (e: IllegalArgumentException) { }
            return
        }
        val dp = service.resources.displayMetrics.density
        val box = android.widget.TextView(service).apply {
            text = danKeysBold(danExitHint())
            textSize = 16.8f
            setTextColor(0xFF5D4037.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding((22.4f * dp).toInt(), (7.8f * dp).toInt(), (22.4f * dp).toInt(), (7.8f * dp).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF2FFFFFF.toInt())   // alb; Dan (2026-12-27): opac 50% -> 70% -> 95%
                cornerRadius = 11.2f * dp
            }
        }
        val params = android.view.WindowManager.LayoutParams(android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                android.graphics.PixelFormat.TRANSLUCENT).apply { gravity = android.view.Gravity.CENTER }
        try {
            wm.addView(box, params)
            danCenterView = box
        } catch (e: RuntimeException) {
            Log.w(TAG, "mesajul din mijlocul ecranului nu s-a putut afisa", e)
        }
    }

    private fun updateDoubleBackHint() {
        danCenterMessage()
        val hint = doubleBackHint ?: return
        hintHandler.removeCallbacks(hintSwitch)
        // pe loc, fara derulare; textul se micsoreaza singur pana incape in banda
        hint.ellipsize = android.text.TextUtils.TruncateAt.END
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                hint, 7, 12, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        hintShowsEnable = false
        danSetHint(hint, false)
        // Dan (2026-12-25): "activeaza ... in accesibilitate" doar in afara playerului; cu meniul deschis doar daca mesajul
        // "Reapasa" e si in mijlocul ecranului (2026-12-26)
        val center = danCenterView != null
        if (danAccessibility != null && (center || danMenuView()?.danIsMenuActive() != true) && !isPipAccessibilityEnabled() && danOutsideApp())
            hintHandler.postDelayed(hintSwitch, if (center) 2000L else 8000L)
    }

    // Dan: punct de intrare public pt. inchiderea din meniul de comenzi la dublu-BACK.
    fun close() = stopPlayback()

    // Dan - fereastra se ascunde animat cand focusul D-pad de pe ecranul din spate se apropie
    // de zona ei (BaseTvActivity detecteaza asta printr-un OnGlobalFocusChangeListener).
    fun setHiddenForFocus(hidden: Boolean) {
        // Dan (2026-09-24): in modul SurfaceView estomparea e oprita. Continutul unui SurfaceView
        // e compus separat de sistem si nu raspunde la alfa, deci s-ar estompa doar rama, in timp
        // ce imaginea ar ramane la fel - efect fara sens vizual.
        if (Settings.getInstance(service).getBoolean("dan_popup_surfaceview", true)) return
        rootView?.setHiddenForFocus(hidden)
    }

    fun getScreenRect() = rootView?.getScreenRect()

    fun danSetMenuHidden(hidden: Boolean) { rootView?.danSetMenuHidden(hidden) }

    // Dan (2026-09-20): pozitia ferestrei in functie de ecranul din fata (PlaybackService.setPopupAnchor)
    fun setAnchor(mode: Int, topPx: Int, leftPx: Int, bottomEdgePx: Int = 0) {
        rootView?.setAnchor(mode, topPx, leftPx, bottomEdgePx)
    }

    /** Dan (2026-12-26): iesire din program - fereastra in coltul dreapta-jos dintr-o data */
    fun danLeaveToCorner() { rootView?.danLeaveToCorner() }

    // Dan (2026-09-20): marimea imaginii din fereastra (pe TV: exact cat un card din History)
    fun setVideoAreaSize(widthPx: Int, heightPx: Int) {
        rootView?.setVideoAreaSize(widthPx, heightPx)
    }

    /** Dan (2026-12-12): "Deschide" din panoul media al sistemului (StartActivity) - ca la extinderea ferestrei. */
    fun danExpand() = expandToVideoPlayer()

    private fun expandToVideoPlayer() {
        // Dan (2026-11-20): piesa fara imagine -> playerul AUDIO. Ca la video: fereastra se
        // inchide acum si se redeschide la iesirea din playerul audio (BACK, Home) - vezi
        // PlaybackService.closePopupForAudioPlayer(). Playerul video ar reincarca lista, iar
        // playIndex ar redeschide fereastra peste el -> crash.
        // Dan (2026-12-30): si pe telefon/tableta (conditia isTv scoasa) - acelasi player ca din "Acum se reda".
        if (service.hasMedia() && !service.hasVideoToShow) {
            val svc = service
            svc.closePopupForAudioPlayer()
            PlaybackService.danOwnLaunchAt = android.os.SystemClock.uptimeMillis()   // Dan (2026-12-29): nu e iesire din program
            svc.applicationContext.startActivity(Intent().apply {
                setClassName(svc.applicationContext, org.videolan.resources.TV_AUDIOPLAYER_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            return
        }
        // Dan - Obiectiv PIP nativ VLC, punctul 2b (fix v4 - "Path A"): varianta cu
        // switchToVideo() (LocalBroadcast catre o instanta VideoPlayerActivity presupusa deja
        // vie) trecea prin ramura continueplayback(flush+onPlaying) din loadMedia() - flush()
        // concurent cu distrugerea ferestrei PIP producea o cursa GL confirmata pe device
        // (BufferQueue abandoned/EGL_BAD_MATCH -> ecran negru). Incercarea de a repara ordinea
        // (teardown amanat dupa Event.Vout) a esuat complet pe device - redare intrerupta +
        // reinceputa de la 0, PIP corupt.
        //
        // Path A: replica EXACT mecanismul deja folosit de "apasare pe piesa care se reda"
        // (MediaListActivity.openNowPlayingInterface(), functioneaza fara probleme) - un Intent
        // GOL catre VideoPlayerActivity, fara niciun extra. videoUri ramane null in loadMedia(),
        // deci se ocoleste complet ramura cu flush() - VideoPlayerActivity porneste peste
        // redarea deja in curs in Service (currentMediaWrapper/isPlaying/pozitia neatinse).
        // Dan (2026-09-20): retine ACUM de unde se extinde fereastra - daca niciun ecran al
        // aplicatiei nu e in fata, la iesirea din fullscreen te intorci in afara aplicatiei
        // (lansator, Setari, alta aplicatie). Trebuie citit aici, nu in player: cand task-ul
        // nostru vine in fata, Home-ul se reia inaintea playerului si ar falsifica raspunsul.
        // NU AppContextProvider.currentActivity: aceea e stearsa la punerea in pauza a ORICARUI
        // ecran, iar la trecerea A->B ordinea e "B se reia, apoi A se pune in pauza" - deci
        // ramane goala aproape tot timpul si raspundea mereu "esti in afara aplicatiei"
        // (confirmat de Dan: dupa fix ajungea mereu in ecranul de start al televizorului).
        // isAppStarted() e semnalul de PROCES: are aplicatia vreun ecran pornit?
        service.markPlayerOrigin(!org.videolan.tools.isAppStarted())
        // Dan (2026-11-20): "Suprafata (Surface)" - VLC ramane pe strat, il preia ecranul intreg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && DanSurfaceLayer.isEnabled(service))
            DanSurfaceLayer.beginHandoff(service.videoTracksCount > 0)
        service.removePopup()
        if (service.hasMedia() && !service.isPlaying)
            service.currentMediaWrapper?.let { mw -> mw.flags = MediaWrapper.MEDIA_PAUSED }
        service.isInPiPMode.value = false
        val intent = Intent(service.applicationContext, VideoPlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        PlaybackService.danOwnLaunchAt = android.os.SystemClock.uptimeMillis()   // Dan (2026-12-29): nu e iesire din program
        service.applicationContext.startActivity(intent)
    }

    private fun stopPlayback() {
        val time = service.getTime()
        if (time != -1L) {
            // remove saved position if in the last 5 seconds
            // else, go back 2 seconds, to compensate loading time
            val resumeTime = if (service.length - time < 5000L) 0L else 2000L
            // Save position
            if (service.isSeekable) {
                Settings.getInstance(service).putSingle(VIDEO_RESUME_TIME, resumeTime)
                service.currentMediaLocation?.let { Settings.getInstance(service).putSingle(VIDEO_RESUME_URI, it) }
            }
        }
        service.stop()
    }

    private fun showNotification() {
        val piStop = service.getPendingIntent(Intent(ACTION_REMOTE_STOP))
        val builder = NotificationCompat.Builder(service, MISC_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_video)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentTitle(service.title)
                .setContentText(service.getString(R.string.popup_playback))
                .setAutoCancel(false)
                .setOngoing(true)
                .setContentIntent(service.sessionPendingIntent)
                .setDeleteIntent(piStop)

        //Switch
        val notificationIntent = Intent(ACTION_REMOTE_SWITCH_VIDEO)
        val piExpand = service.getPendingIntent(notificationIntent)
        //PLay Pause
        val piPlay = service.getPendingIntent(Intent(ACTION_REMOTE_PLAYPAUSE))

        if (service.isPlaying)
            builder.addAction(R.drawable.ic_popup_pause, service.getString(R.string.pause), piPlay)
        else
            builder.addAction(R.drawable.ic_popup_play, service.getString(R.string.play), piPlay)
        builder.addAction(R.drawable.ic_popup_fullscreen, service.getString(R.string.popup_expand), piExpand)
        service.startForegroundCompat(NotificationIds.PLAYBACK, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    private fun hideNotification() {
        if (service.danPopupForegroundEnds()) return   // Dan (2026-12-29): telefon/tableta, linia din PIP; pe TV mereu false
        service.stopForegroundCompat()
    }

    override fun onSurfacesCreated(vlcVout: IVLCVout) {
        org.videolan.vlc.util.DanDiagClip.log("PIP: suprafata ferestrei creata")   // DANDIAG_CLIP (comutator DanDiag.CLIP)
        service.setVideoAspectRatio(null)
        service.setVideoScale(0f)
        service.setVideoTrackEnabled(true)
        // Dan - Obiectiv PIP nativ VLC, punctul 1 (fix): hasMedia() de mai jos e
        // PlaylistManager.hasMedia() = "lista de redare nu e goala", NU "ceva e incarcat pe
        // player-ul nativ" - pe calea noua (showPopupDirect()), lista e mereu populata inainte
        // sa ajungem aici, deci hasMedia()==true si s-ar alege gresit flush() (no-op cand nimic
        // nu e incarcat) in loc de playIndex(). Flagul explicit, setat DOAR de calea noua,
        // decide corect - calea veche (switchToPopup()) ramane bit-identica.
        if (startPlaybackOnSurfaceReady) {
            startPlaybackOnSurfaceReady = false
            service.playIndex(service.currentMediaPosition)
        } else if (service.hasMedia()) {
            // Dan (2026-11-21): flush() = seek pe loc, ca VLC sa deseneze imediat un cadru in
            // suprafata noua. O piesa fara imagine (nu e film, nicio pista video) n-are cadru de
            // desenat - poza ei e o imagine Android peste suprafata - iar seek-ul doar arunca
            // sunetul din buffer: taietura audibila la revenirea in fereastra. Filmele si pozele
            // (au pista video) raman neschimbate.
            if (danSdr2SkipFlush) { danSdr2SkipFlush = false; Log.i(TAG, "PIP SDR 2: pista video pornita pe suprafata ferestrei (fara flush)") }
            else if ((service.currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO || service.videoTracksCount > 0)
                    && !service.danFundalKept   // Dan (2026-12-30): revenire din "fundal" - imaginea vine de la cadrul-cheie pastrat, sunetul nu se taie
                    && danPipSdrJump(service) != false)   // Dan (2026-12-12): PIP SDR fara "Fara tranzitie" -> fara salt, sunet continuu
                service.flush()
            updatePlayPauseIcon(service.isPlaying)
        } else
            service.playIndex(service.currentMediaPosition)
        showNotification()
    }

    override fun onSurfacesDestroyed(vlcVout: IVLCVout) {
        vlcVout.removeCallback(this)
    }

    companion object {

        private const val TAG = "VLC/PopupManager"
        /** Setari -> PIP: comutatorul "Fereastra dinamica" (false, implicit) / "Fereastra in meniuri" (true). */
        /** Setari -> Video: "TextureView HDR" - filmele HDR intra in PIP pe TextureView (iesire SDR), fara repornire. */
        const val DAN_TEXTURE_HDR = "dan_texture_hdr"
        const val DAN_PIP_SDR_GLES = "dan_pip_sdr_gles"
        /** Dan (2026-12-01): Setari -> "PIP View" - UN singur mod din 4 (se exclud reciproc), fiecare cu motorul lui. */
        const val DAN_PIP_VIEW = "dan_pip_view"
        /** Dan (2026-12-12): pista poate purta HDR? Codul pistei e DESCRIEREA VLC (ex. "MPEG-H Part2/HEVC (H.265)",
         *  "H264 - MPEG-4 AVC (part 10)", "AOMedia's AV1 Video", "Google/On2's VP9 Video") - se cauta numele formatului in ea. */
        @JvmStatic fun danHdrCapableCodec(codec: String?): Boolean {
            val c = codec?.lowercase() ?: return false
            return listOf("hevc", "h265", "h.265", "av1", "av01", "vp9", "vp90", "vp09", "h264", "h.264", "avc").any { c.contains(it) }
        }
        /** Dan (2026-12-26): false = cu meniul PIP deschis se iese doar cu BACK; true = si al doilea HOME / MUTE iese (varianta veche). */
        private const val DAN_HOME_CLOSES_MENU = true   // Dan (2026-12-28): pornita la cererea lui Dan
        const val PV_OFF = "off"
        const val PV_PIP_SDR = "pip_sdr"
        /** Dan (2026-12-16, varianta E): Open GL PIP - fereastra noua cu film video intra direct pe motor, care decide
         *  SDR/HDR la deschiderea afisajului (nativ: DanPipSepDecide + VP9 din primul cadru-cheie + refolosirea afisajului
         *  doar pe acelasi drum). false = comportamentul de dinainte (garda + verificarea de dupa pornire). */
        const val DAN_PIP_ENGINE_DECIDES = true
        /** Dan (2026-12-12): bifa "Fara tranzitie (PIP SDR)" - pe PIP SDR: true = salt la cadrul-cheie (flush) la intrarea in PIP
         *  si la revenire; false = fara salt in ambele sensuri (sunetul continuu). null = alt mod PIP View -> ca inainte. */
        @JvmStatic fun danPipSdrJump(ctx: android.content.Context): Boolean? =
                if (pipView(ctx) != PV_PIP_SDR) null else danOpening || Settings.getInstance(ctx).getBoolean("dan_pip_no_transition", true)

        /* Dan (2026-12-26): DESCHIDEREA unui film (si reluarea din History) merge MEREU ca "Fara tranzitie" - bifa conteaza doar
         * la comutarea ecran intreg <-> PIP. Cu bifa oprita, motorul pastra bucati din film (DAN GOP) chiar de la pornire.
         * Deschiderea se termina cand filmul a mers efectiv DAN_OPENING_MS (un salt nu se pune); abia apoi se aplica bifa. */
        @JvmStatic @Volatile var danOpening = false
        private const val DAN_OPENING_MS = 5000L
        private var danOpeningLast = -1L
        private var danOpeningPlayed = 0L
        @JvmStatic fun danOpeningStart(ctx: android.content.Context) {
            danOpening = true
            danOpeningLast = -1L
            danOpeningPlayed = 0L
            danUpdateGopReplay(ctx)
        }
        @JvmStatic fun danOpeningTime(ctx: android.content.Context, time: Long) {
            if (!danOpening) return
            val step = if (danOpeningLast < 0L) 0L else time - danOpeningLast
            danOpeningLast = time
            if (step in 1L..1500L) danOpeningPlayed += step
            if (danOpeningPlayed < DAN_OPENING_MS) return
            danOpening = false
            danUpdateGopReplay(ctx)
        }
        /** Dan (2026-12-12): PIP SDR cu tranzitie ("Fara tranzitie" oprit) -> motorul reia imaginea de la cadrul-cheie
         *  anterior la repornirea pistei video (es_out.c "DAN GOP"); orice alt caz -> oprit (motorul ca inainte). */
        @JvmStatic fun danUpdateGopReplay(ctx: android.content.Context) {
            // Dan (2026-12-12): si PIP SDR 2 (sunetul e deja continuu acolo, imaginea astepta cadrul-cheie urmator)
            (org.videolan.resources.VLCInstance.getInstance(ctx) as? org.videolan.libvlc.LibVLC)
                    ?.danSetGopReplay(danPipSdrJump(ctx) == false || pipView(ctx) == PV_PIP_SDR2)
        }
        const val PV_PIP_SDR_SEP = "pip_sdr_sep"
        const val PV_TEX_SDR = "tex_sdr"
        const val PV_TEX_SDR_SEP = "tex_sdr_sep"
        const val PV_PIP_SDR2 = "pip_sdr2"   // Dan (2026-12-03): motorul original (android_display), decodorul livreaza SDR
        /* Dan (2026-12-13): "PIP SDR 3" (pip_sdr3) STERS - nu mai e folosit; cine il avea salvat trece o data pe
         * PIP SDR 2 ("SDR PIP"), vezi pipView(). */
        private const val PV_PIP_SDR3_REMOVED = "pip_sdr3"
        /** Dan (2026-12-06): PIP SDR 2 - filmul (adresa) recunoscut HDR; ramane HDR si cat decodorul asteapta cadrul-cheie. */
        @JvmStatic @Volatile var danPipSdr2HdrUri: String? = null
        /** Dan (2026-12-06): PIP SDR 2 - intrare cu imaginea oprita complet (fara strat predat), setat de player. */
        @JvmStatic @Volatile var danSdr2FreshEntry = false
        /** Dan (2026-12-06): PIP SDR inlocuieste fereastra - cea veche (neagra) ramane pana la primul desen al celei noi. */
        @JvmStatic @Volatile var danKeepOldWindow = false
        private var danOldWindow: org.videolan.vlc.gui.view.PopupLayout? = null

        /** Scoate fereastra veche tinuta pe ecran (o singura data). */
        fun danCloseOldWindow(why: String) {
            val old = danOldWindow ?: return
            danOldWindow = null
            try { old.close() } catch (e: Exception) { Log.w(TAG, "PIP: fereastra veche nu a putut fi scoasa", e) }
            Log.i(TAG, "PIP: fereastra veche (neagra) scoasa - $why")
        }
        /** Film HDR acum (decizia motorului sau iesirea HDR) - folosit de PIP SDR 2 la trecere. */
        @JvmStatic fun danFilmHdrNow(ctx: android.content.Context): Boolean {
            val kind = (org.videolan.resources.VLCInstance.getInstance(ctx) as? org.videolan.libvlc.LibVLC)?.danGetHdrKind() ?: 0
            return kind >= 2 || org.videolan.vlc.util.DanHdrUi.isHdrOutput() || danBsHdr(ctx)
        }

        /** Dan (2026-12-06): fluxul video al filmului curent spune PQ / HLG (citit de motor la deschiderea decodorului,
         *  inainte de primul cadru) - semnalul HDR independent de box si de container (Amlogic nu raporteaza culorile,
         *  .mp4 adesea nu le declara). */
        @JvmStatic fun danBsHdr(ctx: android.content.Context): Boolean =
                ((org.videolan.resources.VLCInstance.getInstance(ctx) as? org.videolan.libvlc.LibVLC)?.danGetBsTransfer() ?: 0) != 0
        /** Modul ales; la prima pornire preluat din bifele vechi ("PIP SDR (gles2)" / "TextureView HDR"). */
        fun pipView(ctx: android.content.Context): String {
            val s = Settings.getInstance(ctx)
            // Dan (2026-12-06): cu SDR / SDRD / SDRD2 (Plus -> HDR) filmul e deja SDR - scopul PIP View dispare: PIP-ul merge
            // pe motorul clasic, ca ecranul intreg. Setarea PIP View ramane salvata si revine cu HDR.
            // Dan (2026-12-06): + "709" (filmele HDR deja pe decodorul PIP SDR 2 tot timpul - PIP View dezactivat)
            if (s.getString("video_range_dummy", "") in setOf("sdr", "sdrd", "sdrd2", "709")) return PV_OFF
            // Dan (2026-12-07): "PIP SDR separat", "TextureView SDR" si "TextureView SDR separat" scoase din meniu - cine le
            // avea salvate (sau bifa veche "TextureView HDR") trece O DATA pe PIP SDR.
            s.getString(DAN_PIP_VIEW, null)?.let {
                if (it == PV_PIP_SDR_SEP || it == PV_TEX_SDR || it == PV_TEX_SDR_SEP) {
                    s.edit().putString(DAN_PIP_VIEW, PV_PIP_SDR).apply()
                    return PV_PIP_SDR
                }
                // Dan (2026-12-13): "PIP SDR 3" sters - cine il avea salvat trece O DATA pe PIP SDR 2 ("SDR PIP")
                if (it == PV_PIP_SDR3_REMOVED) {
                    s.edit().putString(DAN_PIP_VIEW, PV_PIP_SDR2).apply()
                    return PV_PIP_SDR2
                }
                return it
            }
            return when {
                s.getBoolean(DAN_PIP_SDR_GLES, false) || s.getBoolean(DAN_TEXTURE_HDR, false) -> PV_PIP_SDR
                else -> PV_OFF
            }
        }
        // Dan (2026-12-01): motoarele "separat" - ciclul PIP inchis -> ecran intreg -> PIP redeschis (ca manual, cu telecomanda)
        @JvmStatic var danSepReturnToPip = false
        @JvmStatic var danSepCycling = false
        var danSepLastUri: String? = null
        // Dan (2026-12-05): verificarea tipului dupa readucerea ferestrei - STATIC (fereastra redeschisa = alt PopupManager)
        @JvmStatic @Volatile var danPipCheckPending = false
        // Dan (2026-12-01): ce se cere la redeschiderea directa: "gles" (B, film HDR), "tex" (D, film HDR), "normal"
        var danSepWant = "normal"
        private const val FLING_STOP_VELOCITY = 3000f
        private const val MSG_DELAY = 3000L

        /* Dan (2026-09-27): latimea la care se citeste coperta pentru fereastra PIP. Fereastra e
         * mica, deci nu are rost sa se desfaca o coperta de mii de pixeli - citirea se face
         * oricum la scara redusa (AudioUtil.fetchCoverBitmap). */
        private const val COVER_WIDTH = 512
        /** Dan (2026-12-25): cat se asteapta imaginea unui stream inainte de cartonas (canalele TV o au de obicei in acest timp) */
        private const val DAN_STREAM_CARD_MS = 3000L

        private const val SHOW_BUTTONS = 0
        private const val HIDE_BUTTONS = 1
    }
}
