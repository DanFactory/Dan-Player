/*
 * *************************************************************************
 *  BaseTvActivity.java
 * **************************************************************************
 *  Copyright © 2015 VLC authors and VideoLAN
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
 *  ***************************************************************************
 */

package org.videolan.television.ui.browser

import android.annotation.TargetApi
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.FragmentActivity
import com.google.android.material.snackbar.Snackbar
import org.videolan.libvlc.Dialog
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.resources.AppContextProvider
import org.videolan.resources.util.startMedialibrary
import org.videolan.television.R
import org.videolan.television.ui.BrowseRowMetrics
import org.videolan.television.ui.HistoryRowMetrics
import org.videolan.television.ui.SearchActivity
import org.videolan.television.ui.dialogs.ConfirmationTvActivity
import org.videolan.tools.KeyHelper
import org.videolan.tools.Settings
import org.videolan.tools.getContextWithLocale
import org.videolan.vlc.ExternalMonitor
import org.videolan.vlc.MediaParsingService
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.ScanProgress
import org.videolan.vlc.gui.DialogActivity
import org.videolan.vlc.gui.helpers.UiTools
import org.videolan.vlc.gui.view.PopupAnchorProvider
import org.videolan.vlc.gui.view.PopupLayout
import org.videolan.vlc.util.DialogDelegate
import org.videolan.vlc.util.IDialogManager

private const val TAG = "VLC/BaseTvActivity"
const val REQUEST_CODE_NO_CONNECTION = 100
const val REQUEST_CODE_RESTART_APP = 101
const val RESULT_CLOSE_ALL = 1000

@TargetApi(Build.VERSION_CODES.JELLY_BEAN_MR1)
abstract class BaseTvActivity : FragmentActivity(), IDialogManager, PopupAnchorProvider {

    companion object {
        /** Dan (2026-11-29): ultima apasare de tasta a utilizatorului (uptime) - vezi DanHistoryTvFragment.danGuardNowPlayingFocus. */
        @JvmStatic @Volatile var danLastKeyUptime = 0L
        // Dan - cascada de back lung catre Main (vezi onKeyLongPress/onResume mai jos).
        // Volatile: citit/scris din onResume-ul mai multor instante de activitate,
        // fiecare pe main thread-ul ei, dar la momente diferite in timp.
        @Volatile
        private var pendingCloseToHome = false

        // Dan (2026-09-24): la redeschiderea aplicatiei din lansator se intra in prima pagina.
        // Android nu face asta singur: la HOME task-ul ramane intact si la revenire sistemul il
        // readuce cu ecranul din varf.
        // ATENTIE, doua variante gresite incercate azi, ambele au rupt starea listei (shuffle):
        //   - clearTaskOnLaunch in manifest: sistemul distruge TOATE activitatile;
        //   - cascada care inchide ecranele unul cate unul: intre ecranul inchis si urmatorul
        //     ramane o clipa fara nicio activitate legata de serviciul de redare, iar el se poate
        //     opri si pierde starea.
        // Varianta de aici nu are gaura asta: se porneste direct Home, care e singleTask - deci
        // sistemul il aduce in fata si abia DUPA aceea inchide ce e deasupra. Serviciul ramane
        // legat tot timpul.
        @Volatile
        private var appWasInBackground = false
        private var foregroundHookInstalled = false

        // Dan - Obiectiv PIP nativ VLC, punctul 4: fereastra proprie e FLAG_NOT_FOCUSABLE, deci
        // nu poate primi niciun tast - HOME nici macar nu ajunge la aplicatie. BACK insa ajunge
        // normal la ecranul din spate (centralizat aici, pe toate ecranele TV). Companion +
        // Volatile ca la pendingCloseToHome: dublu-back conteaza GLOBAL, chiar daca prima
        // apasare schimba deja ecranul activ inainte sa vina a doua.
        private const val POPUP_DOUBLE_BACK_DELAY_MS = 700L // Dan (2026-12-01): 300 -> 700 (CEC: TV-ul din dormitor trimite dublul BACK la 370-615 ms)
        @Volatile
        private var lastPopupBackTime = 0L

        // Dan - Obiectiv PIP nativ VLC: fereastra se ascunde doar cand View-ul cu focus D-pad
        // CHIAR SE SUPRAPUNE cu zona ei (analiza: OnGlobalFocusChangeListener e per-fereastra,
        // nu per-View, deci un singur listener centralizat aici acopera automat toate ecranele TV,
        // fara sa atinga vreo lista/adaptor existent). Fara marja de proximitate (cerut explicit) -
        // altfel devenea transparent si pt. focusuri departate, de ex. in playlist.
        // Dan (fix, confirmat pe log): la derulare rapida prin lista, focusul se schimba de mai
        // multe ori pe secunda - fara debounce, fereastra primea hide/show/hide/show in
        // succesiune, anuland animatia anterioara inainte sa apuce sa se vada (parea "nu se misca
        // deloc"). Se reactioneaza abia dupa ce focusul se STABILIZEAZA acest interval.
        private const val FOCUS_DEBOUNCE_MS = 200L

        // Dan (2026-09-20): ecranul de detalii - distanta pastrata intre marginea de jos a
        // ferestrei PIP si imagine, plus valorile masurate pe TV, folosite daca View-ul imaginii
        // nu e inca asezat cand se cere pozitia.
        private const val DETAILS_COVER_GAP = 24
        private const val DETAILS_COVER_LEFT_FALLBACK = 256
        private const val DETAILS_COVER_TOP_FALLBACK = 456
    }

    private val focusDebounceHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingFocusNear: Boolean? = null
    private val focusDebounceRunnable = Runnable {
        // Dan (2026-09-20, fix confirmat pe log): NU se mai foloseste ultima valoare primita, ci
        // se RECALCULEAZA din View-ul care are focus in acest moment. Pe History, in timpul
        // derularii, evenimentele alternau de zeci de ori pe secunda intre cardul intreg
        // (118-682, se suprapune) si cardul taiat de la marginea ecranului (0-118, nu se
        // suprapune); daca ultima valoare cadea pe cel taiat, fereastra ramanea opaca desi
        // vizual focusul era pe primul card - de aici intermitenta semnalata de Dan.
        val stableNear = computeFocusOverlap() ?: return@Runnable
        // Dan (2026-09-20): pe TOATE ecranele, inclusiv Home si Plus, fereastra se ESTOMPEAZA la
        // focus. Coborarea ei pe Home/Plus a fost incercata si scoasa la cererea lui Dan -
        // ramanem pe comportamentul cu transparenta.
        PlaybackService.instance?.setPopupHiddenForFocus(stableNear)
    }

    /**
     * Dan (2026-09-20): zona imaginii (copertei) din ecranul de detalii, in coordonate ecran.
     * Se citeste din View-ul real cand e deja asezat; daca inca nu e (onResume vine inaintea
     * primului layout), se folosesc valorile masurate pe TV: 256 stanga, 456 sus.
     */
    private fun detailsCoverRect(): Rect {
        val fallback = Rect(DETAILS_COVER_LEFT_FALLBACK, DETAILS_COVER_TOP_FALLBACK, 0, 0)
        val image = findViewById<View>(androidx.leanback.R.id.details_overview_image) ?: return fallback
        if (image.width <= 0 || image.height <= 0) return fallback
        val loc = IntArray(2)
        image.getLocationOnScreen(loc)
        if (loc[1] <= 0) return fallback
        return Rect(loc[0], loc[1], loc[0] + image.width, loc[1] + image.height)
    }

    // Dan (2026-09-20): doar Home si Plus - cerut explicit de Dan
    private val popupMovesDownOnFocus: Boolean
        get() = this.javaClass.name == "org.videolan.television.ui.MainTvActivity" ||
                this.javaClass.name == "org.videolan.television.ui.PlusActivity"

    /**
     * Dan (2026-09-20): decide daca fereastra trebuie estompata, dupa View-ul care are focus ACUM.
     * Regula ceruta de Dan, universala pe toate ecranele: ORICE atingere intre View-ul cu focus si
     * fereastra estompeaza - si un card mare care doar atinge marginea ferestrei (suprapunere
     * 211x29 px, masurat in log), si un buton mic aflat complet sub ea (112x112 px), si randurile
     * late de lista din File manager (96-1824).
     * Am incercat o exceptie pentru View-urile foarte late (fereastra nu se estompa la ele) -
     * REGRESIE semnalata de Dan: in File manager cu carduri mici nu se mai estompa deloc. Scoasa.
     * Estomparea "degeaba" din File manager, de dinainte, avea alta cauza: fereastra ramanea peste
     * zona continutului in loc sa fie in colt (reparat separat in f15e08bda).
     * Intoarce null daca nu se poate calcula (fereastra inexistenta, niciun focus).
     */
    private fun computeFocusOverlap(): Boolean? {
        val service = PlaybackService.instance ?: return null
        if (!service.isPlayingPopup) return null
        val popupRect = service.getPopupScreenRect() ?: return null
        // Dan (2026-09-22): pe Home fereastra nu se mai estompeaza la focus, cerut explicit.
        // Celelalte ecrane raman neatinse.
        if (this.javaClass.name == "org.videolan.television.ui.MainTvActivity") return false
        val focused = window?.decorView?.findFocus() ?: return null
        val focusRect = Rect()
        focused.getGlobalVisibleRect(focusRect)
        val overlap = Rect(popupRect)
        if (!overlap.intersect(focusRect)) return false
        return true
    }

    // Dan: pasiv - doar citeste pozitia View-ului cu focus si o compara cu zona ferestrei
    // proprii; nu intercepteaza, nu consuma, nu redirectioneaza focusul (spre deosebire de
    // focusSearch() din navigarea TV existenta, neatinsa aici).
    private val globalFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        val service = PlaybackService.instance
        if (service?.isPlayingPopup != true || newFocus == null) {
            return@OnGlobalFocusChangeListener
        }
        val popupRect = service.getPopupScreenRect() ?: return@OnGlobalFocusChangeListener
        val focusRect = Rect()
        newFocus.getGlobalVisibleRect(focusRect)
        val near = Rect.intersects(popupRect, focusRect)
        focusDebounceHandler.removeCallbacks(focusDebounceRunnable)
        pendingFocusNear = near
        // Dan (2026-09-22): INSTANT, fara cele 200ms. Pe Home estomparea e oprita complet
        // (computeFocusOverlap intoarce false acolo), deci intarzierea nu mai are ce proteja.
        focusDebounceHandler.post(focusDebounceRunnable)
    }

    private lateinit var mediaLibrary: Medialibrary
    private lateinit var settings: SharedPreferences
    @Volatile
    private var currentlyVisible = false
    private val dialogsDelegate = DialogDelegate()

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.getContextWithLocale(AppContextProvider.locale))
    }

    override fun getApplicationContext(): Context {
        return super.getApplicationContext().getContextWithLocale(AppContextProvider.locale)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Orientarea NU mai vine din manifest (scoasa intentionat la toate activitatile care
        // extind aceasta clasa) - daca ar ramane acolo, sistemul creeaza fereastra initiala in
        // landscape (valoarea din manifest, citita inainte ca acest cod sa ruleze) si abia apoi o
        // roteste vizibil la portret, cand ajunge aici. Fara valoare in manifest, fereastra
        // initiala respecta deja orientarea fizica a device-ului; acest cod doar o FIXEAZA pe TV
        // (care nu se roteste oricum). Centralizat aici (nu per-activitate) ca sa acopere automat
        // toate ecranele care extind BaseTvActivity, fara copy-paste.
        requestedOrientation = if (Settings.device.isTv) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        // Pe telefon/tableta, scoate focusableInTouchMode din stilurile publice Leanback care il
        // au (butoane de actiuni Detalii, randuri GuidedStep) - fara asta, prima atingere pe ele
        // doar ia focus (View.onTouchEvent ACTION_UP) in loc sa execute click-ul. Pe TV nu se
        // aplica niciodata, deci comportamentul D-pad ramane exact cel actual.
        if (!Settings.device.isTv) theme.applyStyle(org.videolan.vlc.R.style.ThemeOverlay_Dan_Touch, true)
        //Init Medialibrary if KO
        if (savedInstanceState != null) startMedialibrary(firstRun = false, upgrade = false, parse = true)
        super.onCreate(savedInstanceState)
        // Dan (2026-09-24): vezi appWasInBackground. Se instaleaza o singura data pe proces.
        if (!foregroundHookInstalled) {
            foregroundHookInstalled = true
            application.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) { PlaybackService.instance?.danPopupStaying() }
                override fun onActivityStarted(activity: android.app.Activity) { PlaybackService.instance?.danPopupStaying() }
                override fun onActivityResumed(activity: android.app.Activity) { PlaybackService.instance?.danPopupStaying() }
                override fun onActivityPaused(activity: android.app.Activity) {}
                override fun onActivityStopped(activity: android.app.Activity) {}
                override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: android.app.Activity) {}
            })
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
                    androidx.lifecycle.LifecycleEventObserver { _, event ->
                        when (event) {
                            androidx.lifecycle.Lifecycle.Event.ON_STOP -> appWasInBackground = true
                            // Stergerea se amana cu un mesaj, ca sa apuce sa fie citita de
                            // onResume-ul ecranului care revine; dupa aceea nu mai are efect.
                            androidx.lifecycle.Lifecycle.Event.ON_START ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    appWasInBackground = false
                                }
                            else -> {}
                        }
                    })
        }
        mediaLibrary = Medialibrary.getInstance()
        settings = Settings.getInstance(this)
        registerLiveData()
        dialogsDelegate.observeDialogs(this, this)
    }

    // Dan (2026-11-21): boxul a intrat in standby -> fiecare ecran TV se inchide (aplicatia se
    // inchide). Semnalul vine de la PlaybackService (ACTION_DAN_CLOSE_APP), doar pe TV.
    private val closeAppReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isFinishing) finish()
        }
    }
    private var closeAppReceiverRegistered = false

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (!closeAppReceiverRegistered) {
            androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this)
                    .registerReceiver(closeAppReceiver, android.content.IntentFilter(PlaybackService.ACTION_DAN_CLOSE_APP))
            closeAppReceiverRegistered = true
        }
    }

    override fun onDestroy() {
        if (closeAppReceiverRegistered) {
            androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(this)
                    .unregisterReceiver(closeAppReceiver)
            closeAppReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onStart() {
        ExternalMonitor.subscribeStorageCb(this)

        // super.onStart must be called after receiver registration
        super.onStart()
        currentlyVisible = true
    }

    /* Dan (2026-12-29): iesirea din program (HOME, butonul altei aplicatii) - PIP-ul se stinge odata cu interfata. Android
     * anunta la fel si cand programul isi deschide singur un ecran; acelea trec prin startActivityForResult -> nu conteaza. */
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        PlaybackService.danOwnLaunchAt = SystemClock.uptimeMillis()
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isFinishing) PlaybackService.instance?.danPopupLeaving()
    }

    override fun onStop() {
        currentlyVisible = false
        ExternalMonitor.unsubscribeStorageCb(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Dan (2026-09-22): pe Home fereastra revine OPACA imediat, fara sa astepte o schimbare
        // de focus. Altfel, daca venea estompata de pe alt ecran, ramanea asa pana miscai ceva.
        if (this.javaClass.name == "org.videolan.television.ui.MainTvActivity")
            PlaybackService.instance?.setPopupHiddenForFocus(false)
        // Dan (2026-12-20): PIP ascuns cat esti in "Fluxuri" / "Adaugare server" - reapare pe orice alt ecran TV
        // Dan (2026-12-29): telefon/tableta - ascuns la fel si in Setari avansate, Cautare si file manager-ul principal
        if (!Settings.device.isTv) PlaybackService.danTouchPageHidesPip = danTouchHidesPip()
        if (!Settings.device.isTv && PlaybackService.danTouchPageHidesPip)
            PlaybackService.instance?.let { if (it.isPlayingPopup) it.setPopupHiddenForMenu(true) }
        else if (this !is TVActivity && this !is org.videolan.television.ui.DanColorPaletteActivity) PlaybackService.instance?.setPopupHiddenForMenu(false)
        // Dan - continuarea cascadei de back lung catre Main (vezi onKeyLongPress).
        // Ruleaza la fiecare revenire in prim-plan a oricarui BaseTvActivity, indiferent
        // cum a fost pornit ecranul (startActivity sau startActivityForResult) - repara
        // cazul in care lantul se rupea (ex. din Plus, pornit cu startActivity simplu).
        // VideoPlayerActivity NU extinde BaseTvActivity, deci nu ajunge niciodata aici -
        // ramane neatins de cascada asta, indiferent unde sta in task (PIP inclus).
        // Dan (2026-09-24): aplicatia tocmai a revenit din fundal si nu suntem pe prima pagina -
        // o pornim direct. E singleTask, deci sistemul o aduce in fata si inchide ce e deasupra
        // abia dupa ce ea e activa; serviciul de redare ramane legat tot timpul. Vezi
        // appWasInBackground pentru variantele gresite incercate inainte.
        if (appWasInBackground) {
            appWasInBackground = false
            if (this.javaClass.name != "org.videolan.television.ui.MainTvActivity") {
                startActivity(Intent(this, org.videolan.television.ui.MainTvActivity::class.java))
                return
            }
        }
        // Dan (2026-11-27): cererea venita dintr-un ecran care nu e BaseTvActivity (egalizator) - vezi DanNav
        if (org.videolan.tools.DanNav.closeToHomeRequested) {
            org.videolan.tools.DanNav.closeToHomeRequested = false
            pendingCloseToHome = true
        }
        if (pendingCloseToHome) {
            if (this.javaClass.name == "org.videolan.television.ui.MainTvActivity") {
                // Am ajuns acasa - cascada s-a terminat. Stergem flag-ul explicit aici,
                // ca sa nu ramana activ accidental pentru o viitoare deschidere normala
                // (nelegata de back lung) a vreunui ecran.
                pendingCloseToHome = false
                // Dan (2026-11-21): si pagina principala, nu randul Plus/"Liste de redare"
                (this as? org.videolan.television.ui.MainTvActivity)?.showMainPage()
            } else {
                finish()
            }
        }
        // Dan - Obiectiv PIP nativ VLC, punctul 4: adaugat aici (nu in onCreate) ca sa fim
        // GARANTAT ultimul callback inregistrat, deci primul care primeste BACK - MainTvActivity
        // isi inregistreaza propriul callback in onCreate (mai devreme in ciclul de viata).
        // Scos in onPause() - altfel s-ar aduna inregistrari duplicate la fiecare revenire.
        onBackPressedDispatcher.addCallback(popupBackCallback)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(globalFocusListener)
        PlaybackService.instance?.danPopupPageEntered() // Dan (2026-11-29): fereastra PIP direct la locul paginii
        applyPopupAnchor()
        // Dan (2026-12-31): inapoi in program dupa "Iesire extern in fundal" -> revine PIP-ul
        PlaybackService.danPageTakesPip = Settings.device.isTv && this !is TVActivity
                && this !is org.videolan.television.ui.DanColorPaletteActivity
                && this !is org.videolan.television.ui.audioplayer.AudioPlayerActivity
        if (PlaybackService.danPageTakesPip) window.decorView.post { PlaybackService.instance?.danReturnFromBackground() }
    }

    /**
     * Dan (2026-09-20): pozitia ferestrei PIP proprii, in functie de ecranul care tocmai a intrat
     * in fata:
     *  - Home / PLUS / Setari  -> peste cardul central din History (centrat stanga-dreapta,
     *    marginea de sus la marginea de sus a SELECTIEI cardului)
     *  - orice alt ecran TV (Playlist, File manager, Detalii, Cautare...) -> colt dreapta-jos
     * Aplicatia in fundal (butonul Home) e tratata separat, in PlaybackService.
     * Pe telefon/tableta doar prima pozitionare conteaza - vezi PopupLayout.setAnchor().
     */
    override fun applyPopupAnchor() {
        // Dan (2026-09-20, fix regresie): NU se mai iese devreme cand fereastra nu exista inca.
        // Serviciul trebuie sa RETINA oricum pozitia ceruta de acest ecran; altfel, daca fereastra
        // se creeaza mai tarziu chiar aici, primeste pozitia retinuta de pe ecranul ANTERIOR
        // (confirmat pe device: intrat in Playlist, apoi Home, inchis, revenit in Playlist ->
        // fereastra aparea peste primul card, pozitia de Home).
        val service = PlaybackService.instance
        val mode = when (this.javaClass.name) {
            "org.videolan.television.ui.MainTvActivity",
            "org.videolan.television.ui.PlusActivity",
            // Dan (2026-09-26): si in Teme fereastra sta unde sta pe Home, peste primul card.
            "org.videolan.television.ui.ThemesActivity",
            "org.videolan.television.ui.preferences.PreferencesActivity" -> PopupLayout.ANCHOR_HISTORY_CARD
            // ecranul de detalii, cel deschis prin apasare lunga pe o piesa: colt dreapta-sus
            "org.videolan.television.ui.DetailsActivity" -> PopupLayout.ANCHOR_TOP_RIGHT
            // Dan (2026-09-25): in Playlist fereastra sta EXACT unde sta pe Home - aceeasi ancora,
            // deci aceleasi coordonate. Lista coboara ca sa-i faca loc (vezi MediaListActivity),
            // deci nu se suprapun.
            "org.videolan.television.ui.details.MediaListActivity" -> PopupLayout.ANCHOR_HISTORY_CARD
            else -> PopupLayout.ANCHOR_BOTTOM_RIGHT
        }
        // Dan (2026-11-28): serviciul de redare inca nu exista (primul film dupa pornirea playerului) - pozitia
        // se retine oricum, ca fereastra PIP sa se deschida direct la locul ei, nu intai in coltul dreapta-jos.
        if (service == null) {
            PlaybackService.rememberPopupVideoArea(HistoryRowMetrics.cardWidthPx(this), HistoryRowMetrics.cardHeightPx(this))
            PlaybackService.rememberPopupAnchor(mode, HistoryRowMetrics.cardImageTopPx(this),
                    HistoryRowMetrics.firstCardImageLeftPx(this))
            // Dan (2026-12-29): telefon/tableta - si aici locul paginii (sub bara de sus), altfel primul PIP iesea nealiniat
            if (!Settings.device.isTv) danPlaceTouchPopup(mode)
            return
        }
        // Dan (2026-09-20, ajustare): fereastra acopera SELECTIA cardului (mai lata decat cardul)
        // si coboara pana sub textul cardului. Fereastra isi pastreaza raportul video, deci se
        // incadreaza in cutia asta - nu o depaseste niciodata.
        // Dan (2026-09-20, estetizare): suprafata video = exact un card din History
        service.setPopupVideoArea(HistoryRowMetrics.cardWidthPx(this), HistoryRowMetrics.cardHeightPx(this))
        // Dan (2026-09-20, corectie): se trimite coltul stanga-sus al IMAGINII primului card, nu
        // al selectiei - fereastra isi scade singura grosimea ramei, deci imaginea ei ajunge
        // exact peste imaginea cardului, iar rama de selectie ramane vizibila de jur imprejur.
        if (mode == PopupLayout.ANCHOR_TOP_LEFT) {
            // Dan (2026-09-24): in Playlist fereastra se aliniaza la STANGA cu randurile listei -
            // aceeasi pozitie ca pe Home, din aceeasi sursa - si SUS cu numele playlistului,
            // citit din View-ul lui real. Daca numele nu e inca asezat, ramane pe fallback-ul
            // din PopupLayout (coltul), iar apelul urmator il corecteaza.
            val titleView = findViewById<View>(R.id.albumTitle)
            val titleTop = titleView?.let { title ->
                if (title.height <= 0) 0 else IntArray(2).also { title.getLocationOnScreen(it) }[1]
            } ?: 0
            // Dan (2026-09-24, fix): applyPopupAnchor() ruleaza din onResume, INAINTE ca ecranul
            // sa fie asezat - numele are inaltime 0, deci pozitia lui iese 0. Daca in acel moment
            // am muta fereastra oricum, ar pleca intai pe rezerva din colt si abia apoi pe locul
            // bun: doua mutari vizibile, una gresita. Asa ca daca pozitia inca nu e stiuta NU se
            // muta nimic - se asteapta asezarea si se muta o singura data, direct la locul bun.
            if (titleTop > 0) {
                service.setPopupAnchor(mode, titleTop, HistoryRowMetrics.firstCardImageLeftPx(this))
                return
            }
            if (titleView != null) titleView.post {
                if (isFinishing || isDestroyed) return@post
                val top = if (titleView.height <= 0) 0
                          else IntArray(2).also { titleView.getLocationOnScreen(it) }[1]
                if (top > 0) PlaybackService.instance?.setPopupAnchor(
                        mode, top, HistoryRowMetrics.firstCardImageLeftPx(this))
            }
            return
        }
        if (!Settings.device.isTv) {
            // Dan (2026-12-29): telefon/tableta - pagina poate incepe sub barele sistemului: locul primului card = locul paginii + al lui
            danPlaceTouchPopup(mode)
            return
        }
        service.setPopupAnchor(mode, HistoryRowMetrics.cardImageTopPx(this),
                HistoryRowMetrics.firstCardImageLeftPx(this))
    }

    /** Dan (2026-12-29): DOAR telefon/tableta */
    private fun danTouchHidesPip() = this is org.videolan.television.ui.preferences.PreferencesActivity ||
            this is org.videolan.television.ui.SearchActivity || (this is VerticalGridActivity && danIsFileManager())

    private fun danPlaceTouchPopup(mode: Int) {
        val page = findViewById<View>(android.R.id.content)
        val place = Runnable {
            if (isFinishing || isDestroyed) return@Runnable
            val at = IntArray(2).also { page.getLocationOnScreen(it) }
            val top = at[1] + HistoryRowMetrics.cardImageTopPx(this)
            val left = at[0] + HistoryRowMetrics.firstCardImageLeftPx(this)
            PlaybackService.instance?.setPopupAnchor(mode, top, left) ?: PlaybackService.rememberPopupAnchor(mode, top, left)
        }
        if (page.height > 0) place.run() else page.post(place)
        // la iesirea din player barele sistemului reapar dupa cateva sute de ms si pagina coboara
        page.postDelayed({ if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) place.run() }, 600)
    }

    override fun onPause() {
        PlaybackService.danPageTakesPip = false   // Dan (2026-12-31)
        backReDispatchHandler.removeCallbacks(backReDispatchRunnable)
        popupBackCallback.remove()
        window.decorView.viewTreeObserver.removeOnGlobalFocusChangeListener(globalFocusListener)
        focusDebounceHandler.removeCallbacks(focusDebounceRunnable)
        // Dan: reseteaza starea la parasirea ecranului - altfel ultimul dreptunghi ramane agatat
        // (fereastra poate ramane ascunsa gresit dupa ce ai plecat de pe ecranul care a ascuns-o).
        PlaybackService.instance?.setPopupHiddenForFocus(false)
        super.onPause()
    }

    // Dan - Obiectiv PIP nativ VLC: hook-ul de relansare StartActivity la task gol (incercat
    // aici) a fost ELIMINAT - confirmat pe cod ca declansa exact bug-ul "intrarea in
    // aplicatie deschide brusc playerul in full screen" (StartActivity.kt:304, cazul de PIP
    // sistem citea gresit isInPiPMode, stare partajata). Acel bug e reparat direct in
    // StartActivity.kt (discriminare pe isPlayingPopup) - nu mai e nevoie de acest hook, si
    // isTaskRoot ramanea oricum neverificat pe device.


    override fun fireDialog(dialog: Dialog) {
        DialogActivity.dialog = dialog
        startActivity(Intent(DialogActivity.KEY_DIALOG, null, this, DialogActivity::class.java))
    }

    override fun dialogCanceled(dialog: Dialog?) {
        when(dialog) {
            is Dialog.ErrorMessage -> {
                Snackbar.make(window.decorView, "${dialog.title}: ${dialog.text}", Snackbar.LENGTH_LONG).show()
            }
        }
    }

    // Dan - Obiectiv PIP nativ VLC, punctul 4 (fix v3, ZERO delay cand fereastra proprie NU e
    // activa): callback-ul e DEZACTIVAT complet (isEnabled=false) in acel caz - dispatcher-ul
    // trece direct la comportamentul implicit (navigare normala / dialogul de pe Home), fara
    // nicio ramura interna, fara disable/redispatch/enable, deci fara nicio latenta artificiala.
    // isEnabled e reevaluat la FIECARE apasare de tasta (onKeyDown mai jos), nu doar la onResume -
    // altfel, daca fereastra se deschide cat timp ecranul e deja in prim-plan (punctul 1,
    // deschidere directa), flag-ul ar ramane gresit dezactivat pana la urmatorul onResume.
    private val backReDispatchHandler: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val backReDispatchRunnable: Runnable = Runnable {
        popupBackCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
    }

    private val popupBackCallback: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // Dan - la cererea explicita a lui Dan: dublu-BACK ramane trigger-ul pt. meniu,
            // dar o singura apasare, daca a doua nu vine in fereastra de timp, se
            // re-dispecerizeaza normal dupa acel interval (nu mai ramane fara niciun efect).
            backReDispatchHandler.removeCallbacks(backReDispatchRunnable)
            val now = SystemClock.elapsedRealtime()
            if (lastPopupBackTime != 0L && now - lastPopupBackTime <= POPUP_DOUBLE_BACK_DELAY_MS) {
                lastPopupBackTime = 0L
                // Dan - Obiectiv PIP nativ VLC, punctul 4 (fix v2): meniul REAL, pe fereastra
                // PIP insasi (fura focusul) - nu mai e dialog pe ecranul din spate.
                PlaybackService.instance?.showPopupMenu()
            } else {
                lastPopupBackTime = now
                backReDispatchHandler.postDelayed(backReDispatchRunnable, POPUP_DOUBLE_BACK_DELAY_MS)
            }
        }
    }

    /*
     * Dan (2026-11-26): MENIUL PIP PRIN DUBLU-BACK - REGULA UNIVERSALA, pe orice ecran TV (Home, file
     * manager la orice nivel / Retea / Memorie interna / favorite, setari la orice nivel, playlist...).
     * Prins la INCEPUTUL drumului tastei, inaintea oricarui ecran/fragment, doar cat fereastra PIP e
     * deschisa: prima apasare e tinuta 0,3 s; a doua in acest timp -> meniul PIP (niciuna nu ajunge
     * la ecran); daca nu vine, apasarea e trimisa mai departe NESCHIMBATA (ecranul face ce facea).
     * BACK tinut lung trece ca inainte. Fara PIP: BACK neatins. In afara aplicatiei: serviciul de
     * accesibilitate (DanPipAccessibilityService, modulul optional application/pip-accessibility) face acelasi lucru.
     */
    private val danBackHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var danBackPending: KeyEvent? = null
    private var danBackPendingTime = 0L
    private var danBackSwallowUp = false
    private var danBackHeld = false
    private var danBackPassthrough = false
    // a doua apasare rapida: meniul PIP se deschide abia la RIDICAREA ei - altfel meniul lua focusul
    // imediat, ridicarea ajungea la fereastra PIP si o inchidea (PopupLayout inchide meniul la BACK UP)
    private var danBackMenuOnUp = false

    private fun danReplayBack(withUp: Boolean) {
        val down = danBackPending ?: return
        danBackPending = null
        danBackHandler.removeCallbacks(danBackReplayRunnable)
        danBackPassthrough = true
        try {
            val t = SystemClock.uptimeMillis()
            super.dispatchKeyEvent(KeyEvent(down.downTime, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0,
                    down.metaState, down.deviceId, down.scanCode, down.flags, down.source))
            if (withUp)
                super.dispatchKeyEvent(KeyEvent(down.downTime, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0,
                        down.metaState, down.deviceId, down.scanCode, down.flags, down.source))
        } finally {
            danBackPassthrough = false
        }
    }

    private val danBackReplayRunnable = Runnable { danReplayBack(true) }

    /* Dan (2026-12-18): lupa de langa ceas e selectabila doar in timpul tastei utilizatorului (DanCenterSearch.onUserKey) */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return danDispatchKeyEvent(event)
        org.videolan.television.ui.DanCenterSearch.onUserKey(this, true)
        // navigarea cu sagetile (mutarea focusului) o face Android DUPA ce aceasta functie se termina -> lupa ramane
        // selectabila pana la urmatorul pas al buclei, nu doar pe durata functiei
        try { return danDispatchKeyEvent(event) } finally { window?.decorView?.post { org.videolan.television.ui.DanCenterSearch.onUserKey(this, false) } }
    }

    private fun danDispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) danLastKeyUptime = android.os.SystemClock.uptimeMillis()
        if (event.keyCode != KeyEvent.KEYCODE_BACK || danBackPassthrough)
            return super.dispatchKeyEvent(event)
        // Dan (2026-12-29): doar pe TV - pe telefon/tableta PIP-ul are butoanele lui la atingere, BACK nu mai asteapta 0,7 s
        val pipOpen = Settings.device.isTv && PlaybackService.instance?.let { it.isPlayingPopup && !it.danPopupHiddenForMenu } == true   // Dan (2026-12-20): PIP ascuns = ca inchis
        if (!pipOpen && danBackPending == null && !danBackSwallowUp && !danBackHeld && !danBackMenuOnUp)
            return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) {
                    if (danBackMenuOnUp) return true
                    // tinut apasat: apasarea tinuta pleaca la ecran, iar repetarile trec (BACK lung ca inainte)
                    if (!danBackHeld) {
                        danBackHeld = true
                        danBackSwallowUp = false
                        danReplayBack(false)
                    }
                    return super.dispatchKeyEvent(event)
                }
                val now = SystemClock.uptimeMillis()
                if (danBackPending != null && now - danBackPendingTime <= POPUP_DOUBLE_BACK_DELAY_MS) {
                    danBackHandler.removeCallbacks(danBackReplayRunnable)
                    danBackPending = null
                    danBackSwallowUp = false
                    danBackMenuOnUp = true
                    return true
                }
                if (danBackPending != null) danReplayBack(true)
                danBackPending = KeyEvent(event)
                danBackPendingTime = now
                danBackSwallowUp = true
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (danBackMenuOnUp) {
                    danBackMenuOnUp = false
                    PlaybackService.instance?.showPopupMenu()
                    return true
                }
                if (danBackHeld) {
                    danBackHeld = false
                    return super.dispatchKeyEvent(event)
                }
                if (danBackSwallowUp) {
                    danBackSwallowUp = false
                    if (danBackPending != null) {
                        val left = POPUP_DOUBLE_BACK_DELAY_MS - (SystemClock.uptimeMillis() - danBackPendingTime)
                        danBackHandler.removeCallbacks(danBackReplayRunnable)
                        danBackHandler.postDelayed(danBackReplayRunnable, if (left > 0) left else 0L)
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        KeyHelper.manageModifiers(event)
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            event.startTracking()
            // Dan (2026-11-26): dublu-BACK pentru meniul PIP se trateaza acum UNIVERSAL, la inceputul
            // drumului (dispatchKeyEvent mai jos). Detectorul vechi de la capat ramane oprit, ca sa nu
            // existe doua mecanisme (el primea BACK-ul doar daca niciun ecran nu-l folosea).
            popupBackCallback.isEnabled = false
        }
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            startActivity(org.videolan.television.ui.DanCenterSearch.searchIntent(this))
            return true
        }

        // Map keyboard/numpad arrows to DPAD equivalents for consistent TV navigation
        val newKeyCode = when (keyCode) {
            KeyEvent.KEYCODE_NUMPAD_8 -> KeyEvent.KEYCODE_DPAD_UP
            KeyEvent.KEYCODE_NUMPAD_2 -> KeyEvent.KEYCODE_DPAD_DOWN
            KeyEvent.KEYCODE_NUMPAD_4 -> KeyEvent.KEYCODE_DPAD_LEFT
            KeyEvent.KEYCODE_NUMPAD_6 -> KeyEvent.KEYCODE_DPAD_RIGHT
            KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_ENTER -> KeyEvent.KEYCODE_DPAD_CENTER
            else -> -1
        }

        if (newKeyCode != -1) {
            return super.onKeyDown(newKeyCode, KeyEvent(event.downTime, event.eventTime, event.action, newKeyCode, event.repeatCount, event.metaState, event.deviceId, event.scanCode, event.flags, event.source))
        }

        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            danLongBack()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    /** Dan (2026-12-20): BACK-ul lung al acestui ecran - si din pop-up-urile de la butoane (DanPopupLongBack). */
    fun danLongBack() {
        run {
            // Pe Home, apăsarea lungă e complet ignorată (nu iese din aplicație, nu arată dialogul) -
            // consumăm evenimentul aici ca să nu ajungă și la onKeyUp (care ar arăta dialogul de close).
            if (this.javaClass.name == "org.videolan.television.ui.MainTvActivity") {
                // Dan (2026-11-21): cu randul Plus/"Liste de redare" deschis -> pagina principala;
                // pe pagina principala ramane ignorata (fara dialogul de iesire).
                (this as? org.videolan.television.ui.MainTvActivity)?.showMainPage()
                return
            }

            // Dan - back lung din ORICE ecran -> interfata principala (DanTvFragment din
            // MainTvActivity). NU mai folosim CLEAR_TOP (inchidea orbeste tot task-ul,
            // inclusiv PIP - VideoPlayerActivity traieste in acelasi task ca MainTvActivity,
            // fara taskAffinity explicit). In loc, pornim o cascada care se propaga prin
            // onResume() (vezi mai sus) - se inchide doar cate un BaseTvActivity o data, pe
            // masura ce fiecare revine in prim-plan, indiferent cum a fost pornit (repara si
            // cazul din Plus, care folosea startActivity simplu si rupea vechea cascada
            // RESULT_CLOSE_ALL). VideoPlayerActivity nu extinde BaseTvActivity, deci nu
            // reactioneaza niciodata la acest flag.
            pendingCloseToHome = true
            finish()
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        KeyHelper.manageModifiers(event)
        return super.onKeyUp(keyCode, event)
    }

    protected abstract fun refresh()

    protected open fun onParsingServiceStarted() {}

    protected open fun onParsingServiceProgress(scanProgress: ScanProgress?) {}
    protected open fun onParsingServiceFinished() {}

    private fun registerLiveData() {
        MediaParsingService.progress.observe(this) { scanProgress -> if (scanProgress != null) onParsingServiceProgress(scanProgress) }
        Medialibrary.getState().observe(this) { started ->
            if (started == null) return@observe
            if (started)
                onParsingServiceStarted()
            else
                onParsingServiceFinished()
        }
        MediaParsingService.newStorages.observe(this) { devices ->
            if (devices == null) return@observe
            for (device in devices) UiTools.newStorageDetected(this@BaseTvActivity, device)
            MediaParsingService.newStorages.value = null
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (resultCode == RESULT_CLOSE_ALL && (this.javaClass.name != "org.videolan.television.ui.MainTvActivity")) {
            setResult(RESULT_CLOSE_ALL)
            finish()
            return
        }
        when (requestCode) {
            REQUEST_CODE_NO_CONNECTION -> {
                if (resultCode == ConfirmationTvActivity.ACTION_ID_NEGATIVE) finish() else {

                    try {
                        val name = ComponentName("com.android.tv.settings",
                                "com.android.tv.settings.connectivity.NetworkActivity")
                        val i = Intent(Intent.ACTION_MAIN)
                        i.addCategory(Intent.CATEGORY_LAUNCHER)
                        i.flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        i.component = name
                        startActivity(i)
                    } catch (e: Exception) {
                        startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
                    }
                }
            }
            REQUEST_CODE_RESTART_APP -> {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
        super.onActivityResult(requestCode, resultCode, data)
    }
}
