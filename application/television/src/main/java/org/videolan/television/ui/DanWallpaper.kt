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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.ImageView
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.tools.Settings
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.media.PlaylistManager
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dan (2026-12-14): wallpaper universal - poza, SVG, WebP/GIF animat. [18.12: motorul se alege dupa EXTENSIA fisierului ales - vezi KEY_TYPE; textul de mai jos descrie varianta veche, dupa CONTINUT]
 * fisierului (nu dupa extensie):
 *  - SVG (text cu <svg)          -> AndroidSVG, desenat O DATA in poza la marimea ecranului -> cost zero dupa;
 *  - orice imagine (jpg, png, bmp, webp, gif, heif, avif) -> ImageDecoder (Android 9+), redusa la marimea ecranului;
 *    daca e animata -> AnimatedImageDrawable (cadrele se decodeaza pe fir separat), altfel poza -> cost zero dupa;
 *  - Lottie (Dan 2026-12-15): text JSON ({...}) sau arhiva .lottie (zip) -> lottie-android (Java, fara nativ),
 *    animatie vectoriala desenata la fiecare cadru, la fps-ul fisierului; aceleasi reguli de oprire ca WebP/GIF;
 *  - altceva (film etc.) -> refuzat la alegere, wallpaper-ul vechi ramane.
 * Fisierul ramane filesDir/dan_wallpaper.jpg (doar numele; continutul poate fi orice din cele de mai sus) ->
 * "Sterge" din meniul Wallpaper si wallpaper-urile deja salvate merg neschimbat.
 * Plan: Tema/PLANURI/Wallpaper-universal-2026-12-14.md
 */
object DanWallpaper {
    const val FILE_NAME = "dan_wallpaper.jpg"
    private const val TMP_NAME = "dan_wallpaper.tmp"

    /** Setari avansate -> Interfata -> "Wallpaper animat cu PIP deschis". Debifata (implicit) = animatia se
     *  opreste cat fereastra PIP are FILM; bifata = animatia merge si atunci. */
    const val KEY_ANIM_WITH_PIP = "dan_wallpaper_anim_with_pip"

    fun file(ctx: Context) = File(ctx.filesDir, FILE_NAME)

    // Poza (sau SVG-ul desenat) tinuta in memorie, comuna celor 3 ecrane (Home, Plus, Teme): intoarcerea in Home
    // nu mai decodeaza nimic. Cheia = fisierul (marime + data) + marimea ecranului.
    private var cacheKey: String? = null
    private var cacheBitmap: Bitmap? = null

    @Synchronized fun cached(key: String): Bitmap? = if (key == cacheKey) cacheBitmap else null
    @Synchronized private fun putCache(key: String, bitmap: Bitmap) { cacheKey = key; cacheBitmap = bitmap }
    @Synchronized fun clearCache() { cacheKey = null; cacheBitmap = null }

    fun keyFor(f: File, w: Int, h: Int) = "${f.length()}|${f.lastModified()}|${w}x$h"

    /** Dan (2026-12-18): tipul wallpaper-ului se ia din EXTENSIA fisierului ales, fara nicio ghicire dupa continut
     *  (ghicirea dupa "<svg" refuza PNG-urile cu iconita SVG ascunsa in semnatura C2PA - ChatGPT etc.).
     *  Tinut minte aici, pentru ca fisierul copiat are mereu acelasi nume (FILE_NAME). Lipsa = poza. */
    private const val KEY_TYPE = "dan_wallpaper_type"
    private const val TYPE_IMAGE = "image"
    private const val TYPE_SVG = "svg"
    private const val TYPE_LOTTIE = "lottie"
    // Dan (2026-12-20): WebP animat al programului (Suc / Cuburi / Karma) -> motorul propriu (DanWebpDrawable)
    private const val TYPE_DAN_WEBP = "dan_webp"

    /** Dan (2026-12-21): fisier WebP dupa continut (antetul RIFF....WEBP), nu dupa nume. */
    private fun isWebp(f: File): Boolean = try {
        val b = ByteArray(12)
        f.inputStream().use { it.read(b) } == 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP"
    } catch (e: Exception) { false }

    private fun typeFromName(name: String?): String {
        val n = name?.lowercase() ?: return TYPE_IMAGE
        return when {
            n.endsWith(".svg") -> TYPE_SVG
            n.endsWith(".json") || n.endsWith(".lottie") -> TYPE_LOTTIE
            else -> TYPE_IMAGE
        }
    }

    fun savedType(ctx: Context): String = Settings.getInstance(ctx).getString(KEY_TYPE, TYPE_IMAGE) ?: TYPE_IMAGE

    /** Decodare pe fir separat, dupa tipul dat (din extensie). Rezultat: BitmapDrawable (poza / SVG),
     *  AnimatedImageDrawable sau LottieDrawable; null = nu se poate afisa. */
    fun decode(ctx: Context, f: File, w: Int, h: Int, type: String): Drawable? {
        if (!f.exists() || f.length() == 0L) return null
        return try {
            when (type) {
                TYPE_SVG -> decodeSvg(ctx, f, w, h)
                TYPE_LOTTIE -> decodeLottie(ctx, f, w, h)
                TYPE_DAN_WEBP -> DanWebpDrawable.open(f) ?: decodeImage(ctx, f, w, h)   // nu se poate -> drumul vechi
                // Dan (2026-12-21): orice WebP ANIMAT (si cel ales din fisiere, si unul ales inainte) -> motorul propriu;
                // WebP cu o singura imagine / nedeschis de motor -> drumul vechi (sistemul)
                else -> (if (isWebp(f)) DanWebpDrawable.open(f) else null) ?: decodeImage(ctx, f, w, h)
            }
        } catch (e: Throwable) { null }
    }

    private fun decodeLottie(ctx: Context, f: File, w: Int, h: Int): Drawable? {
        val result = java.io.BufferedInputStream(f.inputStream()).use {
            com.airbnb.lottie.LottieCompositionFactory.fromInputStreamSync(ctx, it, null)
        }
        val comp = result.value ?: return null
        if (comp.bounds.width() <= 0 || comp.bounds.height() <= 0) return null
        // Dan (2026-12-21): JSON desenat pe firul propriu (prioritate minima), afisat ca WebP-ul propriu; nu se poate -> drumul vechi
        DanLottieDrawable.create(comp, w, h)?.let { return it }
        return com.airbnb.lottie.LottieDrawable().apply {
            setComposition(comp)
            repeatCount = com.airbnb.lottie.LottieDrawable.INFINITE
            setSafeMode(true)                 // un fisier stricat nu opreste aplicatia la desenare
            setUseCompositionFrameRate(true)  // deseneaza la fps-ul fisierului, nu la fiecare reimprospatare a ecranului
        }
    }

    private fun decodeSvg(ctx: Context, f: File, w: Int, h: Int): Drawable? {
        val svg = f.inputStream().use { com.caverock.androidsvg.SVG.getFromInputStream(it) }
        // Proportia desenului: din viewBox, altfel din latime/inaltime, altfel a ecranului
        var vb = svg.documentViewBox
        if (vb == null && svg.documentWidth > 0 && svg.documentHeight > 0) {
            svg.setDocumentViewBox(0f, 0f, svg.documentWidth, svg.documentHeight)
            vb = svg.documentViewBox
        }
        val aw = vb?.width()?.takeIf { it > 0 } ?: w.toFloat()
        val ah = vb?.height()?.takeIf { it > 0 } ?: h.toFloat()
        // Poza acopera ecranul (ca centerCrop), la proportia desenului
        val s = max(w / aw, h / ah)
        val bw = (aw * s).roundToInt().coerceIn(1, 4096)
        val bh = (ah * s).roundToInt().coerceIn(1, 4096)
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        svg.renderToCanvas(Canvas(bmp), RectF(0f, 0f, bw.toFloat(), bh.toFloat()))
        return BitmapDrawable(ctx.resources, bmp)
    }

    private fun decodeImage(ctx: Context, f: File, w: Int, h: Int): Drawable? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(f)) { decoder, info, _ ->
                // Redusa la marimea ecranului (acopera ecranul), niciodata marita
                val s = min(1f, max(w.toFloat() / info.size.width, h.toFloat() / info.size.height))
                if (s < 1f) decoder.setTargetSize(
                    (info.size.width * s).roundToInt().coerceAtLeast(1),
                    (info.size.height * s).roundToInt().coerceAtLeast(1))
            }
            if (d is android.graphics.drawable.AnimatedImageDrawable) d.repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE
            return d
        }
        // Android mai vechi de 9: doar poza (animatiile raman pe primul cadru)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return BitmapDrawable(ctx.resources, bmp)
    }

    /** Alegerea din FilePicker: copiat intai intr-un fisier temporar, verificat (se poate afisa?), abia apoi pus in
     *  locul wallpaper-ului. false = nerecunoscut -> wallpaper-ul vechi ramane. */
    suspend fun importFrom(ctx: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val tmp = File(ctx.filesDir, TMP_NAME)
        try {
            val input = ctx.contentResolver.openInputStream(uri) ?: return@withContext false
            input.use { i -> FileOutputStream(tmp).use { o -> i.copyTo(o) } }
            val dm = ctx.resources.displayMetrics
            val type = typeFromName(uri.lastPathSegment ?: uri.path)
            val d = decode(ctx, tmp, dm.widthPixels, dm.heightPixels, type)
            if (d == null) { tmp.delete(); return@withContext false }
            // LottieDrawable nu e pornit, iar stop() pe un fir fara Looper ar arunca -> doar WebP/GIF
            if (d is DanWebpDrawable) withContext(Dispatchers.Main) { d.release() }
            else if (d is DanLottieDrawable) withContext(Dispatchers.Main) { d.release() }   // Dan (2026-12-21): motorul propriu - doar verificare
            else if (d !is com.airbnb.lottie.LottieDrawable) (d as? Animatable)?.stop()
            val dst = file(ctx)
            if (!tmp.renameTo(dst)) {
                dst.delete()
                if (!tmp.renameTo(dst)) { tmp.delete(); return@withContext false }
            }
            Settings.getInstance(ctx).edit().putString(KEY_TYPE, type).commit()
            clearCache()
            true
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    /** Dan (2026-12-20): wallpaper-urile proprii ale programului (meniul Wallpaper: Suc / Cuburi / Karma) - fisierele din
     *  assets/dan_wallpaper/ (tipul dupa extensie), puse exact ca o alegere din FilePicker. Lipsa fisierului = false
     *  (nimic schimbat). Karma = cel implicit la instalare noua. */
    const val ASSETS_DIR = "dan_wallpaper"
    const val ASSET_KARMA = "Karma.webp"
    const val ASSET_CUBES = "Cuburi.webp"
    const val ASSET_JUICE = "Suc.webp"   // afisat "Cirese" (2026-12-24)
    const val ASSET_KIWI = "Kiwi.webp"   // Dan (2026-12-24)

    suspend fun importFromAssets(ctx: Context, name: String): Boolean = withContext(Dispatchers.IO) {
        val tmp = File(ctx.filesDir, TMP_NAME)
        try {
            ctx.assets.open("$ASSETS_DIR/$name").use { i -> FileOutputStream(tmp).use { o -> i.copyTo(o) } }
            val dm = ctx.resources.displayMetrics
            val type = if (name.lowercase().endsWith(".webp")) TYPE_DAN_WEBP else typeFromName(name)
            val d = decode(ctx, tmp, dm.widthPixels, dm.heightPixels, type)
            if (d == null) { tmp.delete(); return@withContext false }
            if (d is DanWebpDrawable) withContext(Dispatchers.Main) { d.release() }
            else if (d is DanLottieDrawable) withContext(Dispatchers.Main) { d.release() }
            else if (d !is com.airbnb.lottie.LottieDrawable) (d as? Animatable)?.stop()
            val dst = file(ctx)
            if (!tmp.renameTo(dst)) {
                dst.delete()
                if (!tmp.renameTo(dst)) { tmp.delete(); return@withContext false }
            }
            Settings.getInstance(ctx).edit().putString(KEY_TYPE, type).commit()
            clearCache()
            true
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    /** Dan (2026-12-20): instalare noua -> wallpaper-ul "Dan Player" pus o singura data (semnul il pune VersionMigration;
     *  se sterge inainte de incercare, deci nu se repeta niciodata). true = pus acum. */
    const val KEY_INSTALL_PENDING = "dan_wallpaper_install_pending"

    fun installPending(ctx: Context) = Settings.getInstance(ctx).getBoolean(KEY_INSTALL_PENDING, false)

    suspend fun applyInstallDefault(ctx: Context): Boolean {
        val sp = Settings.getInstance(ctx)
        if (!sp.getBoolean(KEY_INSTALL_PENDING, false)) return false
        sp.edit().remove(KEY_INSTALL_PENDING).commit()
        return importFromAssets(ctx, ASSET_KARMA)
    }

    /** Fereastra PIP are FILM acum (film = mediu video; audio cu coperta in PIP nu conteaza). */
    fun pipHasFilm(): Boolean {
        val s = PlaybackService.instance ?: return false
        val film = s.isPlayingPopup && s.currentMediaWrapper?.type == MediaWrapper.TYPE_VIDEO
        // Dan (2026-12-20): pauza data DIN PIP -> animatia wallpaper-ului se reda. Un film pus pe pauza in ecran
        // complet si ajuns apoi in PIP NU porneste animatia (doar trecerea redare -> pauza cat e in PIP).
        if (!film) { pausedInPip = false; lastPlaying = false; return false }
        if (s.isPlaying) pausedInPip = false
        else if (lastPlaying) pausedInPip = true
        lastPlaying = s.isPlaying
        return !pausedInPip
    }

    private var pausedInPip = false
    private var lastPlaying = false

    internal fun storeStatic(key: String, d: Drawable) {
        if (d is BitmapDrawable) d.bitmap?.let { putCache(key, it) }
    }
}

/**
 * Dan (2026-12-20): incarcarea procesorului cu film in PIP (Plan: Tema/PLANURI/Wallpaper-SW-artefacte-si-prag-procesor-
 * 2026-12-20.md). O data pe secunda, pe un fir propriu cu prioritate minima: timpul de procesor al PROGRAMULUI
 * (/proc/self/stat - fara VLC, fara lacate) + marja fixa pentru serviciile sistemului. Peste 85% din procesor 2 secunde la
 * rand -> filmul e "greu" pana la sfarsit (wallpaper-ul trece pe regula bifei) si citirea se opreste. Film nou = de la capat.
 */
object DanCpuLoad {
    // Dan (20.12): limita = 85% din TOT procesorul (pe 4 nuclee = 3,4), nu un numar fix de nuclee
    // Dan (2026-12-21): prag 70% din TOATE nucleele, doar procesorul PROGRAMULUI (masurat, /proc/self/stat); fara marja ghicita
    // pentru sistem (Android nu lasa aplicatia sa vada procesorul intregului aparat). .132 Boss.Level: programul 284% din 400% = 71%.
    private val LIMIT_CORES: Double by lazy { 0.70 * Runtime.getRuntime().availableProcessors().coerceAtLeast(1) }
    private const val OVER_SAMPLES = 2           // 2 citiri la rand peste prag (~2 s)
    private const val PERIOD_MS = 1000L

    private val worker: android.os.Handler by lazy {
        android.os.Handler(android.os.HandlerThread("DanCpuLoad", android.os.Process.THREAD_PRIORITY_LOWEST).apply { start() }.looper)
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val clkTck: Long by lazy { try { android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK).coerceAtLeast(1L) } catch (t: Throwable) { 100L } }

    @Volatile private var heavyUri: String? = null
    // doar pe firul principal
    private var owner: Any? = null
    private var trackedUri: String? = null
    private var onHeavy: (() -> Unit)? = null
    // doar pe firul de citire
    private var lastTicks = -1L
    private var lastAt = 0L
    private var over = 0
    @Volatile private var gen = 0

    fun isHeavy(uri: String?) = uri != null && uri == heavyUri

    /** Firul principal: wallpaper-ul a sacadat cu filmul [uri] in PIP -> filmul "greu" pana la sfarsit, fara alte citiri. */
    fun markHeavy(uri: String) {
        heavyUri = uri
        if (trackedUri == uri) gen++
    }

    /** Firul principal: [uri] = filmul din PIP de urmarit, null = nimic (citirea se opreste). */
    fun track(who: Any, uri: String?, heavy: () -> Unit) {
        if (uri == null) { if (owner === who) stop(); return }
        owner = who
        onHeavy = heavy
        if (uri == trackedUri) return
        if (uri != heavyUri) heavyUri = null             // film nou -> de la capat
        trackedUri = uri
        if (isHeavy(uri)) return                         // deja hotarat pentru filmul asta
        val g = ++gen
        worker.post { lastTicks = -1L; over = 0; tick(g, uri) }
    }

    private fun stop() {
        owner = null; trackedUri = null; onHeavy = null
        gen++
        worker.removeCallbacksAndMessages(null)
    }

    private fun tick(g: Int, uri: String) {
        if (g != gen) return
        val ticks = selfTicks()
        val now = android.os.SystemClock.elapsedRealtime()
        if (ticks >= 0 && lastTicks >= 0 && now > lastAt) {
            val cores = (ticks - lastTicks).toDouble() / clkTck / ((now - lastAt) / 1000.0)
            // Dan (2026-12-25): efortul deschiderii (pana la 3 s dupa pornire) nu se numara
            over = if (cores > LIMIT_CORES && !org.videolan.vlc.util.DanMediaOpen.inOpening()) over + 1 else 0
            if (over >= OVER_SAMPLES) {
                main.post {
                    if (g != gen || trackedUri != uri) return@post
                    heavyUri = uri
                    gen++                                // gata pentru filmul asta - fara alte citiri
                    onHeavy?.invoke()
                }
                return
            }
        }
        lastTicks = ticks; lastAt = now
        worker.postDelayed({ tick(g, uri) }, PERIOD_MS)
    }

    /** utime + stime ale procesului (campurile 14 si 15 din /proc/self/stat), in tacte; -1 = necitibil. */
    private fun selfTicks(): Long = try {
        val s = java.io.File("/proc/self/stat").readText()
        val f = s.substring(s.lastIndexOf(')') + 2).split(' ')
        f[11].toLong() + f[12].toLong()
    } catch (t: Throwable) { -1L }
}

/**
 * Dan (2026-12-14): wallpaper-ul unui ecran (Home / Plus / Teme). Incarcare pe fir separat, poza din memorie cand
 * fisierul nu s-a schimbat. Animatia (WebP/GIF) merge DOAR cat ecranul e in fata; cu bifa "Wallpaper animat cu PIP
 * deschis" debifata se opreste si cat fereastra PIP are film.
 */
// Dan (2026-12-21): controlorul merge si pe ecrane-activitate (Playlist, Adaugare fluxuri, Adaugare server), nu doar pe fragmente.
class DanWallpaperController(private val owner: LifecycleOwner, private val ctxOf: () -> android.content.Context?, private val image: ImageView) : DefaultLifecycleObserver {
    constructor(fragment: Fragment, image: ImageView) : this(fragment.viewLifecycleOwner, { fragment.context }, image)
    private var key: String? = null
    private var job: Job? = null
    private var anim: Animatable? = null
    private var resumed = false
    private val recheck = Runnable { updateAnimation() }

    init {
        owner.lifecycle.addObserver(this)
        // Film <-> audio in PIP, PIP inchis / pornit -> se reevalueaza; a doua verificare dupa 1 s prinde fereastra
        // PIP creata dupa schimbarea piesei.
        PlaylistManager.currentPlayedMedia.observe(owner) { onPlaybackChanged() }
        PlaylistManager.playingState.observe(owner) { onPlaybackChanged() }
    }

    // Dan (2026-12-20): anuntul de STARE al playerului (redare / pauza / schimbare piesa) - pauza data din PIP
    // trebuie sa reevalueze animatia; evenimentele de timp nu se folosesc.
    private var cbService: PlaybackService? = null
    private val stateCb = object : PlaybackService.Callback {
        override fun update() { image.post { updateAnimation() } }
        override fun onMediaEvent(event: org.videolan.libvlc.interfaces.IMedia.Event) {}
        override fun onMediaPlayerEvent(event: org.videolan.libvlc.MediaPlayer.Event) {}
    }

    private fun bindService() {
        val s = PlaybackService.instance
        if (s === cbService) return
        cbService?.removeCallback(stateCb)
        cbService = s
        s?.addCallback(stateCb)
    }

    private fun onPlaybackChanged() {
        bindService()
        updateAnimation()
        image.removeCallbacks(recheck)
        image.postDelayed(recheck, 1000)
    }

    override fun onResume(owner: LifecycleOwner) {
        resumed = true; bindService(); load()
        // Dan (2026-12-21): animatia JSON (Lottie) desprinsa cat ecranul nu s-a vazut -> pusa la loc, din acelasi cadru
        val l = anim as? com.airbnb.lottie.LottieDrawable
        if (l != null && image.drawable == null) image.setImageDrawable(l)
        updateAnimation()
    }
    // Dan (2026-12-30): sub "Fluxuri" / "Adaugare server" / file manager-ul de la Wallpaper (transparente, DanScreenBehind)
    // wallpaper-ul se vede in continuare -> animatia merge dupa aceleasi reguli; se opreste abia cand ecranul nu se mai vede
    override fun onPause(owner: LifecycleOwner) { if (org.videolan.vlc.util.DanScreenBehind.content == null) pauseAnimation() }
    override fun onStop(owner: LifecycleOwner) { if (resumed) pauseAnimation() }
    override fun onStart(owner: LifecycleOwner) { if (org.videolan.vlc.util.DanScreenBehind.content != null) onResume(owner) }

    private fun pauseAnimation() {
        resumed = false; updateAnimation()
        // Dan (2026-12-21): JSON (Lottie) - ecranul nu se mai vede -> animatia oprita si DESPRINSA de pe ecran. Lottie are
        // regula proprie "ascunsa in mers -> porneste singura cand se vede din nou", peste regulile noastre (film in PIP,
        // bifa, procesor); desprinsa nu mai poate porni. Pozitia ramane in obiect (onResume o pune la loc).
        val l = anim as? com.airbnb.lottie.LottieDrawable
        if (l != null && image.drawable === l) {
            l.pauseAnimation()
            image.setImageDrawable(null)
        }
    }
    override fun onDestroy(owner: LifecycleOwner) {
        cbService?.removeCallback(stateCb)
        cbService = null
        image.removeCallbacks(recheck)
        job?.cancel()
        stopAnim()
        anim = null
        DanCpuLoad.track(this, null) {}
        (image.drawable as? DanWebpDrawable)?.release()
        (image.drawable as? DanLottieDrawable)?.release()
    }

    /** Fisierul nou / sters / neschimbat: neschimbat -> nimic de facut. */
    fun load() {
        val ctx = ctxOf() ?: return
        val f = DanWallpaper.file(ctx)
        if (!f.exists()) { key = null; job?.cancel(); clear(); return }
        val dm = ctx.resources.displayMetrics
        val w = dm.widthPixels; val h = dm.heightPixels
        val k = DanWallpaper.keyFor(f, w, h)
        if (k == key) return
        key = k
        job?.cancel()
        DanWallpaper.cached(k)?.let { show(BitmapDrawable(ctx.resources, it)); return }
        val app = ctx.applicationContext
        job = owner.lifecycleScope.launch {
            val d = withContext(Dispatchers.IO) { DanWallpaper.decode(app, f, w, h, DanWallpaper.savedType(app)) }
            if (key != k) return@launch
            if (d == null) { clear(); return@launch }
            if (d !is Animatable) DanWallpaper.storeStatic(k, d)
            show(d)
            // Dan (2026-12-21): mostra mica pentru playlist, gata dinainte
            withContext(Dispatchers.IO) { danWallpaperSampleCached(app) }
        }
    }

    private fun stopAnim() {
        val a = anim
        if (a is DanLottieDrawable) a.stopNow()
        else if (a is com.airbnb.lottie.LottieDrawable) a.pauseAnimation() else a?.stop()
    }

    private fun show(d: Drawable) {
        stopAnim()
        val old = image.drawable
        // Dan (2026-12-20): sacadarea masurata de wallpaper, cu film in PIP si bifa "cu PIP deschis" -> oprire lina pana la
        // sfarsitul filmului (ca limita de procesor)
        val stutter = {
            val ctx = ctxOf()
            val uri = PlaybackService.instance?.currentMediaWrapper?.uri?.toString()
            if (ctx != null && resumed && uri != null && DanWallpaper.pipHasFilm()
                    && Settings.getInstance(ctx).getBoolean(DanWallpaper.KEY_ANIM_WITH_PIP, false)) {
                DanCpuLoad.markHeavy(uri)
                updateAnimation()
            }
        }
        (d as? DanWebpDrawable)?.onStutter = stutter
        (d as? DanLottieDrawable)?.onStutter = stutter   // Dan (2026-12-21): aceeasi regula pentru JSON
        image.setImageDrawable(d)
        if (old !== d) { (old as? DanWebpDrawable)?.release(); (old as? DanLottieDrawable)?.release() }   // Dan (2026-12-20): motorul WebP propriu - decodorul nativ eliberat
        image.visibility = View.VISIBLE
        anim = d as? Animatable
        updateAnimation()
    }

    private fun clear() {
        stopAnim()
        anim = null
        DanCpuLoad.track(this, null) {}
        val old = image.drawable
        image.visibility = View.GONE
        image.setImageDrawable(null)
        (old as? DanWebpDrawable)?.release(); (old as? DanLottieDrawable)?.release()
    }

    fun updateAnimation() {
        val a = anim ?: return
        val ctx = ctxOf() ?: return
        // Dan (2026-12-20, decizie): film in PIP (pauza din PIP nu conteaza ca film) ->
        //  bifa "Wallpaper animat cu PIP deschis" debifata = fara miscare;
        //  bifata = animatia merge cat procesorul (programul + marja) ramane sub 85% (DanCpuLoad) si wallpaper-ul nu sacadeaza (DanWebpDrawable.onStutter); 2 s peste prag ->
        //  oprire lina pana la sfarsitul filmului.
        val film = DanWallpaper.pipHasFilm()
        val withPip = Settings.getInstance(ctx).getBoolean(DanWallpaper.KEY_ANIM_WITH_PIP, false)
        val uri = if (resumed && film && withPip) PlaybackService.instance?.currentMediaWrapper?.uri?.toString() else null
        DanCpuLoad.track(this, uri) { if (resumed) updateAnimation() }
        val run = resumed && (!film || (withPip && !DanCpuLoad.isHeavy(uri)))
        if (a is DanLottieDrawable) {
            // Dan (2026-12-21): JSON - aceleasi reguli ca motorul WebP: oprire lina cand doar PIP-ul cu film o cere,
            // la iesirea din Home oprire imediata; oprit = stopNow (sterge si pornirea automata a Lottie)
            if (run) { if (a.isSlowing) a.cancelSlow() else if (!a.isWanted) a.startSmooth() }
            else if (a.isWanted) { if (resumed && a.isRunning) a.stopSmooth() else a.stopNow() }
            else a.stopNow()
            return
        }
        if (a is com.airbnb.lottie.LottieDrawable) {
            // Lottie: pauza / continuare din acelasi loc (stop() ar reveni la primul cadru)
            if (run && !a.isAnimating) a.resumeAnimation() else if (!run && a.isAnimating) a.pauseAnimation()
            return
        }
        if (a is DanWebpDrawable) {
            // Dan (2026-12-20): motorul propriu - oprire lina cand doar PIP-ul cu film o cere (Home ramas pe ecran);
            // la iesirea din Home oprire imediata, ca inainte
            if (run) { if (a.isSlowing) a.cancelSlow() else if (!a.isRunning) a.start() }
            else if (a.isRunning) { if (resumed) a.stopSmooth() else a.stop() }
            return
        }
        if (run && !a.isRunning) a.start() else if (!run && a.isRunning) a.stop()
    }
}

/** Dan (2026-12-21): fundalul din Home pe un ecran-activitate (Playlist, Adaugare fluxuri): culoarea Home + wallpaper-ul
 *  din Home (miscat / nemiscat dupa aceleasi reguli), pus in spatele continutului [root]. */
fun danAttachHomeBackground(activity: androidx.fragment.app.FragmentActivity, root: android.view.ViewGroup): DanWallpaperController {
    DanButtonTheme.applyScreenBackground(activity, root)
    val image = ImageView(activity).apply {
        id = View.generateViewId()
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
        isFocusable = false
    }
    if (root is androidx.constraintlayout.widget.ConstraintLayout) {
        val lp = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(0, 0).apply {
            topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
        }
        root.addView(image, 0, lp)
    } else root.addView(image, 0, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
    org.videolan.vlc.util.DanHdrUi.dark.observe(activity) {
        image.setColorFilter(org.videolan.vlc.util.DanHdrUi.multiplyColor(org.videolan.vlc.util.DanHdrUi.WALLPAPER), android.graphics.PorterDuff.Mode.MULTIPLY)
    }
    return DanWallpaperController(activity, { activity }, image)
}

/** Dan (2026-12-21): o mostra MICA (latime ~96 px) din wallpaper-ul din Home, in memoria obisnuita - primul cadru la cele
 *  animate (cum se nimereste). Pentru detectia alb / negru a textelor de pe fundal. null = fara wallpaper / nu se poate.
 *  Se cheama pe un fir de fundal. */
// Dan (2026-12-21): mostra tinuta minte (o singura pe wallpaper) - playlistul o gaseste gata, culorile se pun inainte de
// primul cadru desenat (fara clipire alb / negru)
@Volatile private var danSampleKey: String? = null
@Volatile private var danSampleBmp: android.graphics.Bitmap? = null

/** Mostra din memorie, daca e a wallpaper-ului curent; altfel null (fara citire de fisier - se poate chema pe firul interfetei). */
fun danWallpaperSampleIfReady(ctx: android.content.Context): android.graphics.Bitmap? {
    val f = DanWallpaper.file(ctx)
    return if (f.exists() && danSampleKey == "${f.length()}:${f.lastModified()}") danSampleBmp else null
}

/** Mostra (din memorie sau citita acum si tinuta minte). Pe un fir de fundal. */
fun danWallpaperSampleCached(ctx: android.content.Context): android.graphics.Bitmap? {
    val f = DanWallpaper.file(ctx)
    if (!f.exists()) return null
    val k = "${f.length()}:${f.lastModified()}"
    if (danSampleKey == k) return danSampleBmp
    val b = danWallpaperSmallSample(ctx)
    danSampleBmp = b; danSampleKey = k
    return b
}

fun danWallpaperSmallSample(ctx: android.content.Context): android.graphics.Bitmap? {
    val f = DanWallpaper.file(ctx)
    if (!f.exists() || f.length() == 0L) return null
    val W = 96
    return try {
        val n = f.name.lowercase()
        val type = DanWallpaper.savedType(ctx)
        if (type == "lottie" || n.endsWith(".json") || n.endsWith(".lottie")) {
            val comp = java.io.BufferedInputStream(f.inputStream()).use {
                com.airbnb.lottie.LottieCompositionFactory.fromInputStreamSync(ctx, it, null)
            }.value ?: return null
            val bw = comp.bounds.width(); val bh = comp.bounds.height()
            if (bw <= 0 || bh <= 0) return null
            val h = (W * bh / bw).coerceAtLeast(1)
            val bmp = android.graphics.Bitmap.createBitmap(W, h, android.graphics.Bitmap.Config.ARGB_8888)
            com.airbnb.lottie.LottieDrawable().apply { setComposition(comp); setBounds(0, 0, W, h) }.draw(android.graphics.Canvas(bmp))
            bmp
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(f)) { d, info, _ ->
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetSize(W, (W * info.size.height / info.size.width.coerceAtLeast(1)).coerceAtLeast(1))
            }
        } else {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
            if (o.outWidth <= 0) return null
            var s = 1
            while (o.outWidth / (s * 2) >= W) s *= 2
            android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
        }
    } catch (e: Throwable) { null }
}
