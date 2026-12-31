/*
 * ************************************************************************
 *  PopupView.java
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

package org.videolan.vlc.gui.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.util.AttributeSet
import android.util.DisplayMetrics
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.getSystemService
import androidx.core.view.GestureDetectorCompat
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.libvlc.util.AndroidUtil
import org.videolan.tools.CUSTOM_POPUP_HEIGHT
import org.videolan.tools.Settings
import org.videolan.tools.dp
import org.videolan.tools.putSingle
import org.videolan.vlc.R
import kotlin.math.floor

class PopupLayout : ConstraintLayout, ScaleGestureDetector.OnScaleGestureListener, View.OnTouchListener {

    private lateinit var screenSize: DisplayMetrics
    private var vlcVout: IVLCVout? = null
    internal var windowManager: WindowManager? = null
    private var gestureDetector: GestureDetectorCompat? = null
    private var scaleGestureDetector: ScaleGestureDetector? = null
    private var scaleFactor = 1.0
    private var popupWidth: Int = 0
    private var popupHeight: Int = 0
    internal var screenWidth: Int = 0
    internal var screenHeight: Int = 0

    private var initialX: Int = 0
    private var initialY: Int = 0
    private var initialTouchX: Float = 0.toFloat()
    private var initialTouchY: Float = 0.toFloat()
    internal lateinit var mLayoutParams: WindowManager.LayoutParams

    // Dan - Obiectiv PIP nativ VLC, fix final aspect ratio (analiza, confirmata pe cod):
    // player_surface are margini ASIMETRICE (video_popup.xml: 3dp sus/stanga/dreapta, 20dp jos,
    // pt. banda cu indiciul "2 X"). Vechiul cod calcula raportul pe FEREASTRA intreaga si trimitea
    // aceeasi dimensiune motorului video - suprafata reala (fereastra minus margini) avea alt
    // raport, deci imaginea aparea deformata/"trasa" spre banda groasa. chromeW/chromeH oglindesc
    // EXACT sumele marginilor din XML.
    // Dan (2026-09-20, estetizare): rama e acum 3dp pe TOATE laturile, iar sub imagine exista
    // banda alba (25dp) la 4dp distanta => inaltimea "in plus" fata de imagine e
    // 3 (sus) + 3 (jos rama) + 1 (distanta, ca sa fie 4dp de la IMAGINE) + 25 (banda) = 32dp. Oglindesc EXACT video_popup.xml.
    internal val chromeW = 6.dp   // contentPadding 3dp stanga + 3dp dreapta
    // Dan (2026-12-24): + inaltimea antenelor (Teme -> Forma rama "TV"), 0 altfel - zona transparenta DEASUPRA ramei
    internal var topDecorH = 0
    internal val chromeH get() = 32.dp + topDecorH
    // Cutia de BAZA a ferestrei (nominala, din resurse/CUSTOM_POPUP_HEIGHT) - NU se mai citeste
    // niciodata din view.width/height (care e volatil, recalculat la fiecare apel si putea sa
    // "scada" progresiv din rotunjiri repetate).
    internal var baseWindowWidth: Int = 0
    internal var baseWindowHeight: Int = 0
    private var videoAr = 0.0
    // Dan (2026-09-20): pe TV suprafata video are marimea unui card din History (raportul
    // cardului), ca fereastra sa se suprapuna perfect peste el pe Home. Deci fereastra NU se mai
    // strange dupa raportul filmului - filmul se incadreaza in interior, cu benzi egale daca are
    // alt raport. Pe telefon/tableta ramane comportamentul vechi (fereastra ia forma filmului).
    internal var fixedVideoArea = false

    // Dan - Obiectiv PIP nativ VLC, punctul 4 (fix v2, meniu real pe fereastra PIP): fereastra e
    // FLAG_NOT_FOCUSABLE permanent, ca sa nu fure input de la restul aplicatiei - dar la
    // dublu-BACK (vezi BaseTvActivity), fereastra "fura" temporar focusul (scoate acel flag), ca
    // butoanele ei reale (popup_menu_row) sa poata fi navigate cu D-pad. BACK simplu cat timp
    // meniul e activ il elibereaza inapoi - exact ca la PIP-ul de sistem.
    private var menuActive = false
    var onMenuBackPressed: (() -> Unit)? = null

    // Dan - Obiectiv PIP nativ VLC: fereastra devine semitransparenta (alpha) cand focusul D-pad
    // de pe ecranul din spate se apropie de zona ei - NU mutare de pozitie. Confirmat pe device
    // (dumpsys window): sistemul CLAMPEAZA orice x negativ pt. o fereastra TYPE_APPLICATION_OVERLAY
    // (si TYPE_PHONE, testat si el, cade la addView() pe Android modern) - fereastra nu poate fi
    // scoasa efectiv in afara ecranului prin pozitie pe acest device. Alpha nu implica deloc
    // WindowManager/pozitia ferestrei, deci nu exista nimic de clampat.
    private var isTouching = false
    private var hiddenForFocus = false
    private var alphaAnimator: ValueAnimator? = null

    // Dan (2026-09-20): pozitie dinamica dupa ecranul din fata (vezi PlaybackService.setPopupAnchor
    // si BaseTvActivity.onResume). x/y raman distante fata de marginile DREAPTA/JOS
    // (Gravity.BOTTOM or END) - nu se schimba gravitatia, deci tragerea cu degetul,
    // getScreenRect() si containInScreen() raman neatinse.
    // Pe TV pozitia se schimba la fiecare ecran; pe telefon/tableta se aplica DOAR prima data
    // (pozitie de start), apoi fereastra ramane unde o muta userul.
    internal var anchorMode = ANCHOR_BOTTOM_RIGHT
    internal var anchorTopPx = 0
    internal var anchorLeftPx = 0
    // Dan (2026-09-20): modul "coborat" - unde trebuie sa cada marginea de JOS a ferestrei
    // (coordonata ecran), ca sa se alinieze cu textul butoanelor de jos
    internal var anchorBottomEdgePx = 0
    internal var anchorApplied = false
    private var positionAnimator: ValueAnimator? = null

    /** Dan (2026-12-29): DOAR telefon/tableta; pe TV e null si niciun rand cu danTouch nu face nimic */
    private val danTouch = if (Settings.device.isTv) null else org.videolan.vlc.gui.touch.DanTouchPopup(this)

    /**
     * Dan (2026-09-20): cutia maxima a FERESTREI (rama inclusa), ceruta din afara (TV) ca
     * fereastra sa acopere selectia unui card din History si textul de sub el. Fereastra isi
     * pastreaza raportul video, deci se incadreaza in cutie fara s-o depaseasca.
     * Doar pe TV - pe telefon/tableta ramane marimea din resurse / cea aleasa de user prin
     * CUSTOM_POPUP_HEIGHT.
     */
    fun setVideoAreaSize(cardWidthPx: Int, cardHeightPx: Int) {
        if (cardWidthPx > 0 && cardHeightPx > 0) danTouch?.setCard(cardWidthPx, cardHeightPx)
        if (!Settings.device.isTv || cardWidthPx <= 0 || cardHeightPx <= 0) return
        val newW = cardWidthPx + chromeW
        val newH = cardHeightPx + chromeH
        if (fixedVideoArea && baseWindowWidth == newW && baseWindowHeight == newH) return
        fixedVideoArea = true
        baseWindowWidth = newW
        baseWindowHeight = newH
        applyLayout()
    }

    /**
     * Dan: [topPx] = distanta de la marginea de SUS a ecranului pana unde trebuie sa inceapa
     * fereastra in modul ANCHOR_HISTORY_CENTER (marginea de sus a selectiei cardului central din
     * History). E calculata de apelant (modulul television, care are resursele rândului), fiindcă
     * dimensiunile alea nu sunt vizibile din acest modul.
     */
    fun setAnchor(mode: Int, topPx: Int, leftPx: Int = 0, bottomEdgePx: Int = 0) {
        danTouch?.let { it.setAnchor(mode, topPx, leftPx, bottomEdgePx); return }
        val animate = anchorApplied
        anchorMode = mode
        anchorTopPx = topPx
        anchorLeftPx = leftPx
        anchorBottomEdgePx = bottomEdgePx
        applyAnchor(animate)
    }

    /** Dan (2026-12-24): Forma rama "TV" - fereastra creste in sus cu [px] (antenele); rama si imaginea raman pe loc
     *  (pozitiile "de sus" scad zona antenelor, cele "de jos" nu se schimba). 0 = fara antene. */
    fun setTopDecorHeight(px: Int) {
        if (px == topDecorH) return
        val delta = px - topDecorH
        topDecorH = px
        // rama coboara in fereastra exact cat zona antenelor (inaltimea ei ramane aceeasi)
        findViewById<View>(R.id.pip_video_frame)?.let { f ->
            (f.layoutParams as? MarginLayoutParams)?.let { lp -> lp.topMargin = px; f.layoutParams = lp }
        }
        baseWindowHeight += delta
        applyLayout()
        if (anchorApplied) applyAnchor(false)
    }

    internal fun applyAnchor(animateReq: Boolean) {
        // "Fereastra in meniuri": imediat dupa intrarea intr-o pagina (0,8 s) pozitia se aplica pe loc, fara animatie
        val animate = animateReq && android.os.SystemClock.uptimeMillis() - danEnteredAt > 800
        if (org.videolan.tools.DanDiag.LOAD) org.videolan.vlc.util.DanDiagLoad.applyAnchor++ // Dan: log TEMPORAR DIAG_LOAD
        if (!::mLayoutParams.isInitialized || windowManager == null) return
        if (danTouch != null) updateWindowSize()   // ecranul se roteste
        val w = mLayoutParams.width
        val h = mLayoutParams.height
        val hFrame = h - topDecorH   // Dan (2026-12-24): fereastra fara zona antenelor - pozitiile "de sus" raman ale ramei
        val targetX: Int
        val targetY: Int
        if (anchorMode == ANCHOR_TOP_LEFT) {
            // Dan (2026-09-24): sus-STANGA, dar nu "in colt": se aliniaza la stanga cu randurile
            // listei (aceeasi pozitie ca pe Home) si sus cu numele playlistului. Coordonatele vin
            // de la ecran; daca inca nu sunt cunoscute, se cade pe colt.
            targetX = if (anchorLeftPx > 0) (screenWidth - anchorLeftPx - w).coerceAtLeast(0)
                      else (screenWidth - w - CORNER_SIDE_MARGIN).coerceAtLeast(0)
            targetY = if (anchorTopPx > 0) (screenHeight - anchorTopPx - hFrame).coerceAtLeast(0)
                      else (screenHeight - hFrame - FRAME_BOTTOM_BAND).coerceAtLeast(0)
        } else if (anchorMode == ANCHOR_TOP_RIGHT) {
            // Dan (2026-09-20): ecranul de detalii (apasare lunga pe o piesa) - colt dreapta-SUS,
            // la aceleasi distante ca in coltul dreapta-jos.
            targetX = CORNER_SIDE_MARGIN
            targetY = (screenHeight - hFrame - FRAME_BOTTOM_BAND).coerceAtLeast(0)
        } else if (anchorMode == ANCHOR_RIGHT_ABOVE_EDGE && anchorBottomEdgePx > 0) {
            // Dan (2026-11-26): file manager, focus pe rotita - aceeasi coloana din dreapta ca in colt,
            // dar ridicata: marginea de JOS a ferestrei (banda de text inclusa) cade la anchorBottomEdgePx.
            targetX = CORNER_SIDE_MARGIN
            targetY = (screenHeight - anchorBottomEdgePx).coerceAtLeast(0)
        } else if (anchorMode == ANCHOR_HISTORY_CARD && anchorTopPx > 0) {
            // Peste PRIMUL card din History (stanga): x/y sunt distante fata de marginile
            // DREAPTA/JOS, deci se convertesc din coordonatele stanga-sus primite.
            // Dan (2026-09-20, corectie): coordonatele primite sunt ale IMAGINII cardului, nu ale
            // selectiei. Imaginea ferestrei incepe la FRAME_SIDE in interiorul ei, deci fereastra
            // se aseaza cu o grosime de rama mai sus si mai la stanga - asa imaginea ferestrei
            // cade EXACT peste imaginea cardului, iar rama ramane in plus, peste rama de selectie.
            targetX = (screenWidth - (anchorLeftPx - FRAME_SIDE) - w).coerceAtLeast(0)
            targetY = (screenHeight - (anchorTopPx - FRAME_SIDE) - hFrame).coerceAtLeast(0)
        } else {
            // Colt dreapta-jos: 20dp fata de jos (grosimea benzii de jos a ramei), iar lateral
            // 20dp + 3x grosimea ramei laterale (3dp) = 29dp - Dan a cerut, in doua etape, intai
            // o grosime de rama spre stanga, apoi inca doua.
            targetX = CORNER_SIDE_MARGIN
            targetY = FRAME_BOTTOM_BAND
        }
        anchorApplied = true
        positionAnimator?.cancel()
        if (!animate) {
            mLayoutParams.x = targetX
            mLayoutParams.y = targetY
            if (danTouch?.placeOnCard() == true) return
            containInScreen(w, h)
            danApply()
            return
        }
        val fromX = mLayoutParams.x
        val fromY = mLayoutParams.y
        if (fromX == targetX && fromY == targetY) return
        positionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                if (windowManager == null) return@addUpdateListener
                val f = it.animatedValue as Float
                mLayoutParams.x = (fromX + (targetX - fromX) * f).toInt()
                mLayoutParams.y = (fromY + (targetY - fromY) * f).toInt()
                containInScreen(mLayoutParams.width, mLayoutParams.height)
                danApply()
            }
            start()
        }
    }

    fun setHiddenForFocus(hidden: Boolean) {
        // Dan (2026-11-29): cu TextureView (player_surface in fereastra) NICIO transparenta - nici rama, nici imaginea.
        if (findViewById<View>(R.id.player_surface) != null) return
        if (hiddenForFocus == hidden || isTouching) return
        hiddenForFocus = hidden
        // Dan: TextureView-ul video (player_surface) e desenat separat de restul ierarhiei -
        // alpha pe PARINTE (this) nu ajunge singur la continutul lui video, deci se seteaza si
        // pe el explicit.
        // Dan (2026-09-20): cand focusul acopera fereastra, IMAGINEA dispare complet (alpha 0),
        // iar RAMA ramane la 25% - practic se vede doar conturul ferestrei. Alpha-urile se
        // inmultesc, deci suprafata ajunge la 0.25 * 0 = 0.
        // Se foloseste DOAR alpha, NICIODATA setVisibility(GONE/INVISIBLE) pe suprafata video:
        // ascunderea prin vizibilitate distruge suprafata => recreare de decoder => ecran negru /
        // cadere HW->SW (clasa de probleme confirmata pe device pe 2026-09-19/20). Cu alpha,
        // suprafata ramane vie si redarea nu e atinsa deloc.
        val surface = findViewById<View>(R.id.player_surface)
        alphaAnimator?.cancel()
        alphaAnimator = ValueAnimator.ofFloat(alpha, if (hidden) HIDDEN_ALPHA else 1f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val a = it.animatedValue as Float
                alpha = a
                // 1f -> 0f pe imagine, in timp ce rama merge 1f -> 0.25f
                surface?.alpha = (a - HIDDEN_ALPHA) / (1f - HIDDEN_ALPHA)
            }
            start()
        }
    }

    // Dan: zona reala ocupata de fereastra pe ecran, in coordonate absolute - foloseste
    // Gravity.BOTTOM or Gravity.END, deci x/y sunt distante fata de marginile DREAPTA/JOS.
    // Ecranul din spate (BaseTvActivity) o compara cu dreptunghiul View-ului cu focus curent.
    fun getScreenRect(): Rect {
        if (!::mLayoutParams.isInitialized) return Rect()
        danTouch?.screenRect()?.let { return it }
        val left = screenWidth - mLayoutParams.x - mLayoutParams.width
        val top = screenHeight - mLayoutParams.y - mLayoutParams.height
        // Dan (2026-12-24): fara zona transparenta a antenelor (nu acopera nimic)
        return Rect(left, top + topDecorH, left + mLayoutParams.width, top + mLayoutParams.height)
    }

    fun danIsMenuActive() = menuActive

    fun setMenuActive(active: Boolean) {
        if (menuActive == active) return
        menuActive = active
        mLayoutParams.flags = if (active)
            mLayoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else
            mLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        danApply()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (menuActive && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onMenuBackPressed?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    constructor(context: Context) : super(context) {
        init(context)
    }

    constructor(context: Context, attrs: AttributeSet) : super(context, attrs) {
        init(context)
    }

    constructor(context: Context, attrs: AttributeSet, defStyleAttr: Int) : super(context, attrs, defStyleAttr) {
        init(context)
    }

    fun setVLCVOut(vout: IVLCVout) {
        vlcVout = vout
        // Dan (fix AR): trimite dimensiunea SUPRAFETEI (fereastra minus margini), nu a ferestrei.
        vout.setWindowSize((baseWindowWidth - chromeW).coerceAtLeast(1), (baseWindowHeight - chromeH).coerceAtLeast(1))
    }

    /*
     * Remove layout from window manager
     */
    fun close() {
        // Dan (analiza, obligatoriu): anuleaza animatorul INAINTE de removeView() - un
        // frame de animatie care ar mai apuca sa ruleze dupa ar lovi updateViewLayout() pe o
        // view deja detasata (IllegalArgumentException) sau windowManager!! deja null (NPE).
        alphaAnimator?.cancel()
        alphaAnimator = null
        positionAnimator?.cancel()
        positionAnimator = null
        keepScreenOn = false
        windowManager!!.removeView(this)
        windowManager = null
        vlcVout = null
    }

    /** Dan (2026-12-27): inchisa pentru utilizator (invizibila, fara taste), dar suprafata ramane vie pana se opreste motorul. */
    fun danHideForClose() {
        if (!::mLayoutParams.isInitialized || windowManager == null) return
        alphaAnimator?.cancel()
        danFadeAnimator?.cancel()
        positionAnimator?.cancel()
        removeCallbacks(danCornerMove)
        removeCallbacks(danCornerShow)
        keepScreenOn = false
        menuActive = false
        danMenuHidden = true
        mLayoutParams.alpha = 0f
        mLayoutParams.flags = mLayoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        danApply()
    }

    internal fun danApply() {
        windowManager?.updateViewLayout(this, mLayoutParams)
    }

    /** Dan (2026-12-20): toata fereastra PIP transparenta (rama + imaginea: stratul video e copil al ferestrei). Doar
     *  transparenta, niciodata vizibilitate - suprafata ramane vie, redarea neatinsa (vezi setHiddenForFocus). */
    fun danSetMenuHidden(hidden: Boolean) {
        if (!::mLayoutParams.isInitialized || windowManager == null) return
        danMenuHidden = hidden
        danTouch?.setTouchable(!hidden)
        danUpdateAlpha()
    }
    private var danMenuHidden = false
    private var danLeaveHidden = false   // Dan (2026-12-26): stinsa cat trece in colt, la iesirea din program

    private fun danUpdateAlpha() {
        danFadeAnimator?.cancel()
        if (!::mLayoutParams.isInitialized || windowManager == null) return
        val a = if (danMenuHidden || danLeaveHidden) 0f else 1f
        if (mLayoutParams.alpha == a) return
        mLayoutParams.alpha = a
        danApply()
    }

    /* Dan (2026-12-29): la iesirea din program fereastra se stinge si apare lin, PE LOC (doar transparenta, nicio mutare).
     * Scurt: pe box filmul e afisat separat de rama, la durate mari (150 / 200 ms) cele doua se despart.
     * Orice alta schimbare (danUpdateAlpha) opreste animatia si se aplica imediat. */
    private var danFadeAnimator: ValueAnimator? = null
    private fun danFade(ms: Long) {
        danFadeAnimator?.cancel()
        if (!::mLayoutParams.isInitialized || windowManager == null) return
        val to = if (danMenuHidden || danLeaveHidden) 0f else 1f
        if (mLayoutParams.alpha == to) return
        danFadeAnimator = ValueAnimator.ofFloat(mLayoutParams.alpha, to).apply {
            duration = ms
            addUpdateListener {
                if (windowManager == null) return@addUpdateListener
                mLayoutParams.alpha = it.animatedValue as Float
                danApply()
            }
            start()
        }
    }
    private var danEnteredAt = 0L
    /** Dan (2026-11-29): s-a intrat intr-o pagina noua - pozitiile primite in urmatoarele 0,8 s se aplica PE LOC (fara
     *  animatie), ca fereastra sa ajunga direct la locul paginii, nu sa se plimbe prin pozitii intermediare. */
    fun danPageEntered() {
        danEnteredAt = android.os.SystemClock.uptimeMillis()
        positionAnimator?.cancel()
        danTouch?.let { it.pageEntered(); return }
        danCancelLeaving()
        // Dan (2026-12-26): intrarea in program = ca in V1; doar se anuleaza ce a pus iesirea. Fereastra NU se stinge la
        // intrare: imediat dupa pornire programul e ocupat, s-ar aprinde tarziu si ar ramane gol in pagina.
        if (!danOutside) return
        danOutside = false
        removeCallbacks(danCornerMove)
        removeCallbacks(danCornerShow)
        danLeaveHidden = false
        danSystemMoveAnimation(true)
        danUpdateAlpha()
    }

    /* Dan (2026-12-26): IESIREA DIN PROGRAM (HOME, alta aplicatie) FARA ANIMATIE, pe TV / box. La ON_STOP (Android a scos
     * deja pagina de pe ecran) fereastra se stinge, trece in coltul dreapta-jos si se aprinde acolo; film si suprafata
     * raman vii (doar transparenta). Sunt oprite ambele animatii: a noastra (180 ms) si cea pusa de Android la orice
     * fereastra mutata. NU readuce animatia aici: cu ea Home-ul sistemului isi reincarca pagina la HOME.
     * NU stinge cat se vede pagina: ramane gol in ea. */
    private var danOutside = false
    private val danCornerMove = Runnable { danMoveToCorner() }
    private val danCornerShow = Runnable {
        danLeaveHidden = false
        danFade(DAN_FADE_IN_MS)
    }

    /* Dan (2026-12-29): HOME / butonul altei aplicatii, dintr-un ecran al programului. ON_STOP vine abia dupa ce interfata a
     * disparut -> fereastra ramanea o clipa in stanga, singura. Acum se stinge cat interfata se stinge si ea, dupa
     * danLeaveDelayMs; mutarea in colt si aprinderea raman la ON_STOP (danLeaveToCorner). Daca ON_STOP nu vine (peste
     * program a aparut doar ceva trecator), fereastra se aprinde la loc. */
    private val danLeaveHide = Runnable {
        danLeaveHidden = true
        danFade(DAN_FADE_OUT_MS)
        postDelayed(danLeaveUndo, 2000)
    }
    private val danLeaveUndo = Runnable {
        if (danOutside) return@Runnable
        danLeaveHidden = false
        danUpdateAlpha()
    }

    fun danLeaving(delayMs: Long) {
        if (!::mLayoutParams.isInitialized || windowManager == null || !Settings.device.isTv || danOutside) return
        if (mLayoutParams.x == CORNER_SIDE_MARGIN && mLayoutParams.y == FRAME_BOTTOM_BAND) return   // e deja in colt
        danCancelLeaving()
        postDelayed(danLeaveHide, delayMs)
    }

    fun danCancelLeaving() {
        removeCallbacks(danLeaveHide)
        removeCallbacks(danLeaveUndo)
        if (danOutside || !danLeaveHidden) return
        danLeaveHidden = false
        danUpdateAlpha()
    }

    fun danLeaveToCorner() {
        if (!::mLayoutParams.isInitialized || windowManager == null) return
        removeCallbacks(danLeaveHide)
        removeCallbacks(danLeaveUndo)
        if (!Settings.device.isTv) {
            danTouch?.leave()
            return
        }
        removeCallbacks(danCornerMove)
        removeCallbacks(danCornerShow)
        danOutside = true
        danSystemMoveAnimation(false)
        if (mLayoutParams.x == CORNER_SIDE_MARGIN && mLayoutParams.y == FRAME_BOTTOM_BAND) {   // e deja in colt
            danLeaveHidden = false
            danMoveToCorner()
            danUpdateAlpha()
            return
        }
        danLeaveHidden = true
        danUpdateAlpha()
        postDelayed(danCornerMove, 60)   // intai se stinge, apoi se muta
        postDelayed(danCornerShow, 300)
    }

    private fun danMoveToCorner() {
        if (windowManager == null) return
        anchorMode = ANCHOR_BOTTOM_RIGHT
        anchorTopPx = 0
        anchorLeftPx = 0
        anchorBottomEdgePx = 0
        applyAnchor(false)
    }

    private fun danSystemMoveAnimation(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 34) mLayoutParams.setCanPlayMoveAnimation(on)
        else try {
            // sub Android 14 nu exista functie publica: PRIVATE_FLAG_NO_MOVE_ANIMATION = 0x40
            val f = WindowManager.LayoutParams::class.java.getField("privateFlags")
            val v = f.getInt(mLayoutParams)
            f.setInt(mLayoutParams, if (on) v and 0x40.inv() else v or 0x40)
        } catch (e: Exception) {
            android.util.Log.w("PopupLayout", "animatia sistemului nu s-a putut opri", e)
        }
        if (on) danApply()
    }
    fun setGestureDetector(gdc: GestureDetectorCompat) {
        gestureDetector = gdc
    }

    /*
     * Dan (fix final AR, analiza): singurul punct care calculeaza dimensiunile ferestrei -
     * inlocuieste setViewSize(). Primeste raportul de aspect al VIDEO-ULUI (nu o dimensiune de
     * fereastra) si face incadrare tip "contain" in spatiul DISPONIBIL pt. suprafata (cutia de
     * baza minus chromeW/chromeH), apoi seteaza fereastra = suprafata + margini, si raporteaza
     * motorului video dimensiunea SUPRAFETEI, nu a ferestrei.
     */
    fun setVideoAspectRatio(ar: Double) {
        if (org.videolan.tools.DanDiag.LOAD) org.videolan.vlc.util.DanDiagLoad.setAr++ // Dan: log TEMPORAR DIAG_LOAD
        videoAr = ar
        applyLayout()
    }

    /**
     * Dan (2026-09-26): suprafata video, centrata, la raportul filmului. Conteaza doar cand
     * fereastra e fixata la marimea cardului (TV): atunci ea nu se mai poate strange, deci
     * incadrarea trebuie facuta aici, iar restul cutiei ramane negru. Cand fereastra NU e fixata
     * (telefon/tableta), ea are deja exact forma filmului, deci suprafata umple tot - se revine
     * la match_parent, ca sa nu ramana o marime veche dupa o schimbare de film.
     */
    private fun applyVideoSurfaceSize(surfaceW: Int, surfaceH: Int, fixed: Boolean) {
        // Dan (2026-09-26): chenarul care acopera fasia transparenta de pe conturul suprafetei
        // primeste EXACT aceeasi marime ca suprafata, deci cade fix peste marginea ei. E desenat
        // in fereastra, deci deasupra suprafetei - singurul lucru care o poate acoperi.
        // Dan (2026-09-27): popup_audio_cover e in aceeasi lista, deci poza unei piese audio
        // primeste EXACT geometria pe care ar primi-o un film - incadrata in cutie la raportul
        // ei - iar chenarul o urmareste de la sine, fara nimic in plus.
        for (id in intArrayOf(R.id.player_surface, R.id.player_surface_sv,
                              R.id.popup_audio_cover,
                              R.id.popup_surface_seam_cover)) {
            val surface = findViewById<View>(id) ?: continue
            val lp = surface.layoutParams as? FrameLayout.LayoutParams ?: continue
            val w = if (fixed) surfaceW else FrameLayout.LayoutParams.MATCH_PARENT
            val h = if (fixed) surfaceH else FrameLayout.LayoutParams.MATCH_PARENT
            if (lp.width == w && lp.height == h && lp.gravity == Gravity.CENTER) continue
            lp.width = w
            lp.height = h
            lp.gravity = Gravity.CENTER
            surface.layoutParams = lp
        }
        danApplySubsSize(surfaceW, surfaceH, fixed)
    }

    /** Dan (2026-12-12): suprafata de subtitrare a ferestrei (popup_subtitles_surface, 1dp in xml) - cand motorul chiar
     *  deseneaza subtitrarea pe ea (filmul pornit direct pe fereastra, nu pe strat) si "Subtitrari in PIP" e bifata,
     *  primeste EXACT geometria imaginii; altfel ramane 1dp, ca pana acum (dovedit Nokia 12.12: PIP SDR 2, text pictat
     *  508x212 dar suprafata de 4x4 pixeli -> subtitrare invizibila). */
    private var danSubsFollow = false
    private var danLastSurfW = 0
    private var danLastSurfH = 0
    private var danLastFixed = false

    fun danSetSubsFollow(on: Boolean) {
        if (danSubsFollow == on) return
        danSubsFollow = on
        danApplySubsSize(danLastSurfW, danLastSurfH, danLastFixed)
    }

    private fun danApplySubsSize(surfaceW: Int, surfaceH: Int, fixed: Boolean) {
        danLastSurfW = surfaceW; danLastSurfH = surfaceH; danLastFixed = fixed
        val subs = findViewById<View>(R.id.popup_subtitles_surface) ?: return
        val lp = subs.layoutParams as? FrameLayout.LayoutParams ?: return
        val one = Math.round(resources.displayMetrics.density).coerceAtLeast(1)
        val w: Int; val h: Int; val g: Int
        if (danSubsFollow && (!fixed || (surfaceW > 0 && surfaceH > 0))) {
            w = if (fixed) surfaceW else FrameLayout.LayoutParams.MATCH_PARENT
            h = if (fixed) surfaceH else FrameLayout.LayoutParams.MATCH_PARENT
            g = Gravity.CENTER
        } else {
            w = one; h = one; g = lp.gravity
        }
        if (lp.width == w && lp.height == h && lp.gravity == g) return
        lp.width = w
        lp.height = h
        lp.gravity = g
        subs.layoutParams = lp
    }

    internal fun applyLayout() {
        if (org.videolan.tools.DanDiag.LOAD) org.videolan.vlc.util.DanDiagLoad.applyLayout++ // Dan: log TEMPORAR DIAG_LOAD
        if (!::mLayoutParams.isInitialized) return
        var availW = (baseWindowWidth - chromeW).coerceAtLeast(1)
        var availH = (baseWindowHeight - chromeH).coerceAtLeast(1)
        availW = availW.coerceAtMost((screenWidth - chromeW).coerceAtLeast(1))
        availH = availH.coerceAtMost((screenHeight - chromeH).coerceAtLeast(1))
        // Dan (2026-09-26): raportul filmului se respecta ACUM si cand fereastra e fixata la
        // marimea unui card (pe TV). Inainte, incadrarea se facea doar prin micsorarea FERESTREI:
        // pe telefon mergea, fiindca fereastra lua forma filmului, dar pe TV fereastra e blocata
        // la forma cardului, iar suprafata ramanea cat ea - deci filmul era INTINS. VLC nu pune
        // el benzi in arhitectura asta; marimea suprafetei o decide aplicatia.
        // Acum se calculeaza mereu suprafata incadrata in raportul filmului; diferenta e doar ce
        // se face cu ea: fara fereastra fixa, fereastra se strange pe ea (ca inainte); cu
        // fereastra fixa, fereastra ramane cat cardul si suprafata sta centrata in ea, cu negru
        // in rest.
        var sw = availW.toDouble()
        var sh = availH.toDouble()
        if (videoAr > 0.0) {
            if (availW.toDouble() / availH < videoAr) sh = sw / videoAr
            else sw = sh * videoAr
        }
        val surfaceW = floor(sw).toInt().coerceAtLeast(1)
        val surfaceH = floor(sh).toInt().coerceAtLeast(1)
        mLayoutParams.width = (if (fixedVideoArea) availW else surfaceW) + chromeW
        mLayoutParams.height = (if (fixedVideoArea) availH else surfaceH) + chromeH
        applyVideoSurfaceSize(surfaceW, surfaceH, fixedVideoArea)
        containInScreen(mLayoutParams.width, mLayoutParams.height)
        danApply()
        vlcVout?.setWindowSize(surfaceW, surfaceH)
        // Dan (2026-09-20): pozitia centrata depinde de marimea ferestrei, iar marimea se schimba
        // cu raportul video - deci se reaplica ancorarea curenta. Doar pe TV: pe telefon/tableta
        // fereastra ramane unde a mutat-o userul.
        if (Settings.device.isTv && anchorApplied) applyAnchor(false)
        danTouch?.afterLayout()
    }

    /** Dan (2026-12-29): dubla atingere, doar telefon/tableta */
    fun danNextSize() { danTouch?.nextSize() }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        danTouch?.rotated()
    }

    private fun init(context: Context) {
        windowManager = context.applicationContext.getSystemService()

        screenSize = DisplayMetrics().also { windowManager!!.defaultDisplay.getMetrics(it) }
        popupWidth = context.resources.getDimensionPixelSize(R.dimen.video_pip_width)
        popupHeight = context.resources.getDimensionPixelSize(R.dimen.video_pip_height)
        val ratio = popupWidth.toFloat() / popupHeight.toFloat()
        val customPopupHeight = Settings.getInstance(context).getInt(CUSTOM_POPUP_HEIGHT, -1)
        if (customPopupHeight != -1) {
            popupHeight = customPopupHeight
            popupWidth = (popupHeight.toFloat() * ratio).toInt()
        }
        // Dan (fix AR): cutia de baza - punctul de plecare fix pt. applyLayout(), nu se mai
        // recalculeaza niciodata din view.width/height (volatil).
        baseWindowWidth = popupWidth
        baseWindowHeight = popupHeight

        vlcVout?.setWindowSize(popupWidth, popupHeight)

        val params = WindowManager.LayoutParams(
                popupWidth,
                popupHeight,
                if (AndroidUtil.isOOrLater) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                // Dan (fix transparenta pe focus): OPAQUE nu are canal alfa - alpha pe view-ul
                // radacina n-avea niciun efect vizibil. TRANSLUCENT e necesar pt. setHiddenForFocus().
                PixelFormat.TRANSLUCENT)

        params.gravity = Gravity.BOTTOM or Gravity.END
        // Dan: lipita de marginea DREAPTA (x=0, Gravity.END). Pe verticala: 64dp (original) +
        // 20dp (mai sus, cu grosimea benzii de jos) - 6dp (mai jos, cu 2x grosimea marginii de
        // sus a suprafetei video, 3dp) = 78dp.
        params.x = 0
        params.y = 64.dp + 20.dp - 6.dp
        scaleGestureDetector = ScaleGestureDetector(context, this)
        setOnTouchListener(this)
        windowManager!!.addView(this, params)
        if (!isInEditMode) {
            mLayoutParams = layoutParams as WindowManager.LayoutParams
        }

        updateWindowSize()
        danTouch?.created()
    }

    internal fun updateWindowSize() {
        val size = Point()
        windowManager!!.defaultDisplay.getSize(size)
        screenWidth = size.x
        screenHeight = size.y
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (windowManager == null)
            return false
        if (scaleGestureDetector != null)
            scaleGestureDetector!!.onTouchEvent(event)
        if (gestureDetector != null && gestureDetector!!.onTouchEvent(event))
            return true
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                isTouching = true
                alphaAnimator?.cancel()
                initialX = mLayoutParams.x
                initialY = mLayoutParams.y
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                updateWindowSize()
                return true
            }
            MotionEvent.ACTION_UP -> {
                isTouching = false
                danTouch?.released()
                return true
            }
            MotionEvent.ACTION_MOVE -> if (scaleGestureDetector == null || !scaleGestureDetector!!.isInProgress) {
                if (danTouch?.fixed == true) return true
                // Dan: gravity e Gravity.BOTTOM or Gravity.END (mutat azi din START) - x e acum
                // distanta fata de marginea DREAPTA, nu stanga, deci semnul se inverseaza fata
                // de formula veche (scrisa pt. START): tras la dreapta (rawX creste) trebuie sa
                // SCADA x (mai aproape de marginea dreapta), nu sa-l creasca.
                mLayoutParams.x = initialX - (event.rawX - initialTouchX).toInt()
                mLayoutParams.y = initialY - (event.rawY - initialTouchY).toInt()
                containInScreen(mLayoutParams.width, mLayoutParams.height)
                danApply()
                return true
            }
        }
        return false
    }

    override fun onScale(detector: ScaleGestureDetector): Boolean {
        // Dan (fix AR): doar acumuleaza factorul in timpul gestului - fara setWindowSize live
        // aici (trimitea mereu dimensiunea FERESTREI, nu a suprafetei). Aplicarea reala se face
        // o singura data, in onScaleEnd(), prin applyLayout(). Pe TV (fara pinch) neatins.
        scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(0.1, 5.0)
        return true
    }

    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
        return true
    }

    override fun onScaleEnd(detector: ScaleGestureDetector) {
        danTouch?.let { it.scaled(scaleFactor); scaleFactor = 1.0; return }
        baseWindowWidth = (baseWindowWidth * scaleFactor).toInt().coerceAtLeast(chromeW + 1)
        baseWindowHeight = (baseWindowHeight * scaleFactor).toInt().coerceAtLeast(chromeH + 1)
        Settings.getInstance(context).putSingle(CUSTOM_POPUP_HEIGHT, baseWindowHeight)
        scaleFactor = 1.0
        applyLayout()
    }

    internal fun containInScreen(width: Int, height: Int) {
        // Dan: x/y sunt distante fata de marginile DREAPTA/JOS (Gravity.BOTTOM or Gravity.END,
        // schimbat azi din START) - limitele vechi (gandite pt. origine stanga-sus) tineau cont
        // de directie gresita pe ambele axe. 0 = lipit de margine; max = screenWidth/Height -
        // dimensiune (marginea opusa lipita de cealalta margine a ecranului).
        mLayoutParams.x = mLayoutParams.x.coerceIn(0, (screenWidth - width).coerceAtLeast(0))
        mLayoutParams.y = mLayoutParams.y.coerceIn(0, (screenHeight - height).coerceAtLeast(0))
    }

    companion object {
        private const val DAN_FADE_OUT_MS = 50L   // Dan (2026-12-29): stins lin la iesirea din program
        private const val DAN_FADE_IN_MS = 60L    // aparut lin in coltul dreapta-jos
        private const val TAG = "VLC/PopupView"
        // Dan (2026-09-20): rama ramane la 15% cand focusul o acopera (era 25%)
        private const val HIDDEN_ALPHA = 0.15f

        // Dan (2026-09-20): moduri de pozitionare - vezi setAnchor()/PlaybackService.setPopupAnchor()
        const val ANCHOR_BOTTOM_RIGHT = 0
        // Dan (2026-09-20, ajustare): peste PRIMUL card din History (initial era cardul central)
        const val ANCHOR_HISTORY_CARD = 1
        // Dan (2026-09-20): acelasi X ca ANCHOR_HISTORY_CARD, dar coborat pana cand marginea de
        // jos a ferestrei se aliniaza cu textul butoanelor de jos (doar Home si Plus, la focus)
        const val ANCHOR_HISTORY_CARD_LOW = 2
        // Dan (2026-09-20): colt dreapta-SUS (ecranul de detalii, deschis prin apasare lunga)
        const val ANCHOR_TOP_RIGHT = 3

        // Dan (2026-09-24): ecranul de Playlist - colt stanga-SUS. Acolo fereastra cade pe banda
        // de sus, care e statica: nu deruleaza si nu recicleaza nimic. Lista coboara ca sa-i faca
        // loc, deci nu se suprapun deloc.
        const val ANCHOR_TOP_LEFT = 4

        // Dan (2026-11-26): file manager, focus pe rotita/butoanele ei - colt dreapta, ridicat
        // deasupra coloanei de butoane (marginea de jos a ferestrei = bottomEdgePx)
        const val ANCHOR_RIGHT_ABOVE_EDGE = 5

        // grosimea benzii de jos a ramei PIP (video_popup.xml: marginBottom 20dp) - aceeasi
        // distanta e ceruta si fata de laturi in coltul dreapta-jos
        internal val FRAME_BOTTOM_BAND = 20.dp
        // grosimea laterala a ramei (video_popup.xml: marginStart/End 3dp)
        internal val FRAME_SIDE = 3.dp
        // distanta laterala in colturi: banda de jos + 3 grosimi de rama laterala = 29dp
        internal val CORNER_SIDE_MARGIN = 20.dp + 3 * 3.dp
    }
}

/**
 * Dan (2026-09-20): implementat de ecranele care stiu unde trebuie sa stea fereastra PIP
 * (BaseTvActivity). La CREAREA ferestrei, PlaybackService intreaba ecranul care e chiar atunci in
 * fata, in loc sa foloseasca ultima pozitie memorata - aceea putea fi ramasa de la un ecran
 * anterior (confirmat pe device: Home deja deschis, fereastra creata din History primea pozitia
 * de Playlist, adica coltul dreapta-jos, in loc de primul card).
 */
interface PopupAnchorProvider {
    fun applyPopupAnchor()
}
