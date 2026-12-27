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

package org.videolan.vlc.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.WorkerThread
import org.videolan.medialibrary.EventTools
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.AppContextProvider
import org.videolan.tools.BitmapCache
import org.videolan.tools.KEY_DAN_HISTORY_THUMB_WIDTH
import org.videolan.tools.KEY_DAN_IMAGES_ENABLED
import org.videolan.tools.Settings
import org.videolan.tools.removeFileScheme
import org.videolan.vlc.gui.helpers.BitmapUtil
import org.videolan.vlc.media.PlaylistManager
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Dan (2026-11-23): pozele PROPRII ale cardurilor din randul History.
 *
 * Doua niveluri independente:
 *  - restul programului (file manager, playlist, liste) - o singura latime fixa,
 *    ThumbnailsProvider.REST_THUMB_WIDTH, pentru mii de fisiere;
 *  - randul History - latimea aleasa in Setari -> Video -> "Rezolutie carduri" (500/600/700/800),
 *    facuta DOAR pentru elementele aflate in History (implicit 30, maxim 100), in folderul propriu
 *    files/dan_history_thumbs_<latime>/. Schimbarea latimii History nu atinge restul, si invers.
 *
 * Sursa pozei:
 *  - film local: cadrul Android, direct la latimea History;
 *  - film din retea (sau local pe care Android nu-l poate decoda): poza bibliotecii VLC, refacuta
 *    la latimea History doar pentru acest film; restul programului o citeste micsorata la 256;
 *  - imagine: decodata din original (local) sau dintr-o descarcare (retea);
 *  - sunet: coperta lui, daca are.
 */
object DanHistoryThumbs {

    val WIDTHS = listOf(500, 600, 700, 800) // Dan (2026-11-24): 500 in loc de 400, plus 700
    private const val DEFAULT_WIDTH = 800 // Dan (2026-11-24): implicit 800 la prima instalare
    private const val DIR_PREFIX = "dan_history_thumbs_"

    /* Filmele pentru care s-a cerut poza bibliotecii si inca se asteapta (id -> momentul cererii).
     * Dupa 2 minute fara raspuns cererea se poate reface (coada bibliotecii poate fi lunga). */
    private val waitingSince = ConcurrentHashMap<Long, Long>()
    private const val WAIT_RETRY_MS = 2 * 60 * 1000L
    /* Cate refaceri de poza s-au cerut bibliotecii pentru un film, in sesiunea curenta. Daca nici
     * dupa 2 nu iese la latimea ceruta (ex. alt ecran a cerut intre timp o poza mica si a castigat
     * coada), se accepta ce exista - altfel s-ar reface la nesfarsit. */
    private val attempts = ConcurrentHashMap<Long, Int>()
    private const val MAX_ATTEMPTS = 2

    @Volatile private var cleanedForWidth = -1

    fun width(): Int = Settings.getInstance(AppContextProvider.appContext)
            .getInt(KEY_DAN_HISTORY_THUMB_WIDTH, DEFAULT_WIDTH).takeIf { it in WIDTHS } ?: DEFAULT_WIDTH

    /* Dan (2026-11-24): MEMORIA PROPRIE a randului History - separata de memoria comuna a pozelor
     * (BitmapCache), ca file manager-ul / playlistul sa nu-i mai arunce pozele (de aici cardurile
     * care "reapareau cu intarziere" la derulare). In memorie poza se tine la MARIMEA REALA a
     * cardului pe ecran (pe Streamer 508x288 - interfata e 1920x1080), nu la latimea fisierului
     * (500/600/700/800): ecranul o micsoreaza oricum la afisare, deci arata la fel, dar ocupa de ~2,5
     * ori mai putin (~0,6 MB pe card in loc de ~1,45 MB). Plafon 64 MB = ~100 de carduri, maximul
     * randului History. */
    private val ram = object : android.util.LruCache<String, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    /** Latimea cardului pe ecran, in pixeli - o da randul History (dan_history_card_width). */
    @Volatile private var displayWidth = 0
    fun setDisplayWidth(px: Int) { if (px > 0) displayWidth = px }
    private fun ramWidth() = displayWidth.takeIf { it > 0 }?.coerceAtMost(width()) ?: width()

    /** Poza la marimea cardului, pentru memorie (fisierul de pe disc ramane la latimea History). */
    private fun toDisplay(bitmap: Bitmap): Bitmap {
        val target = ramWidth()
        if (bitmap.width <= target) return bitmap
        val height = (bitmap.height.toLong() * target / bitmap.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, target, height, true)
    }

    /** Folderul latimii curente; la schimbarea latimii, folderele celorlalte latimi se sterg. */
    @WorkerThread
    private fun dir(): File {
        val w = width()
        val root = AppContextProvider.appContext.filesDir
        val current = File(root, DIR_PREFIX + w)
        if (cleanedForWidth != w) {
            root.listFiles()?.filter { it.isDirectory && it.name.startsWith(DIR_PREFIX) && it.name != current.name }
                    ?.forEach { it.deleteRecursively() }
            if (cleanedForWidth != -1) ram.evictAll()
            cleanedForWidth = w
        }
        if (!current.exists()) current.mkdirs()
        return current
    }

    private fun memKey(name: String) = "${width()}:$name"
    private fun mediaName(id: Long) = "$id"
    private fun playlistName(pid: Long) = "pl_$pid"

    /** Cautare instantanee in memorie (fara disc) - pentru legarea cardului fara palpaire. */
    fun cachedMedia(id: Long): Bitmap? = ram.get(memKey(mediaName(id)))
    fun cachedPlaylist(pid: Long): Bitmap? = ram.get(memKey(playlistName(pid)))

    /** true = se asteapta poza bibliotecii pentru acest film; cardul se reface la evenimentul "gata". */
    fun isWaiting(id: Long) = waitingSince.containsKey(id)

    /* Dan (2026-11-24): semnal "redeseneaza cardurile vizibile fara poza" - Reset pe film/playlist si
     * schimbarea piesei-sursa a unui card de playlist. Cardul deja desenat nu afla altfel (vezi
     * DanHistoryTvFragment.refreshVisibleCardsWithoutPicture). */
    val cardsChanged = androidx.lifecycle.MutableLiveData<Long>()
    private val cardsChangedSeq = java.util.concurrent.atomic.AtomicLong()
    fun notifyCardsChanged() { cardsChanged.postValue(cardsChangedSeq.incrementAndGet()) }

    fun playlistSourceId(pid: Long): Long = PlaylistManager.pendingThumbSourceMediaId(pid)

    @WorkerThread
    private fun load(name: String): Bitmap? {
        ram.get(memKey(name))?.let { return it }
        val f = File(dir(), "$name.jpg")
        if (!f.exists() || f.length() == 0L) return null
        return ThumbnailsProvider.decodeScaled(f.absolutePath, ramWidth())?.also { ram.put(memKey(name), it) }
    }

    /*
     * Dan (2026-11-28): pozele preincarcate se urca in placa grafica DINAINTE (prepareToDraw), ca la prima
     * derulare History sa nu se mai urce pe firul de desenare al interfetei (Sony: cadre de 100-130 ms). Urcate
     * TOATE odata blocau interfata ~450 ms -> se urca PE RAND, cate una pe cadru, in ordinea randului.
     */
    private fun danUploadGradually(bitmaps: List<Bitmap>) {
        if (bitmaps.isEmpty()) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val it = bitmaps.iterator()
            val cb = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!it.hasNext()) return
                    val b = it.next()
                    if (!b.isRecycled) b.prepareToDraw()
                    android.view.Choreographer.getInstance().postFrameCallback(this)
                }
            }
            android.view.Choreographer.getInstance().postFrameCallback(cb)
        }
    }

    @WorkerThread
    private fun store(name: String, bitmap: Bitmap): Bitmap {
        BitmapUtil.saveOnDisk(bitmap, File(dir(), "$name.jpg").absolutePath)
        return toDisplay(bitmap).also { ram.put(memKey(name), it) }
    }

    /**
     * Dan (2026-11-24): toate pozele History care exista pe disc intra in memorie DINAINTE, in
     * fundal, cand apare lista - la derulare cardurile sunt deja acolo, fara intarziere.
     */
    @Volatile private var lastIds: List<Long> = emptyList()
    @Volatile private var lastPlaylistIds: List<Long> = emptyList()

    // Dan (2026-11-28): o preincarcare pentru aceleasi carduri deja in curs nu se mai porneste a doua oara
    // (la deschidere rula de 3 ori: 1076 ms + 590 ms + 5 ms, munca in plus fix in primele secunde).
    private val preloadRunning = java.util.concurrent.atomic.AtomicReference<Pair<List<Long>, List<Long>>?>(null)

    @WorkerThread
    fun preload(ids: List<Long>, playlistIds: List<Long>) {
        val job = ids to playlistIds
        val running = preloadRunning.get()
        if (running == job) return
        preloadRunning.set(job)
        try { danPreload(ids, playlistIds) } finally { preloadRunning.compareAndSet(job, null) }
    }

    @WorkerThread
    private fun danPreload(ids: List<Long>, playlistIds: List<Long>) {
        lastIds = ids
        lastPlaylistIds = playlistIds
        // Dan (2026-11-28): log TEMPORAR DIAG_HIST - cat dureaza preincarcarea si cate poze aduce
        val t0 = android.os.SystemClock.uptimeMillis()
        var fromRam = 0; var fromDisk = 0; var missing = 0
        val loaded = ArrayList<Bitmap>()
        fun one(name: String) {
            val had = ram.get(memKey(name)) != null
            val b = load(name)
            when { had -> fromRam++; b != null -> { fromDisk++; loaded.add(b) } else -> missing++ }
        }
        playlistIds.forEach { one(playlistName(it)) }
        ids.forEach { one(mediaName(it)) }
        danUploadGradually(loaded)
        if (org.videolan.tools.DanDiag.HIST) android.util.Log.i("DIAG_HIST", "preload: ${ids.size + playlistIds.size} carduri, " +
                "deja in RAM=$fromRam, de pe disc=$fromDisk, fara poza=$missing, durata=${android.os.SystemClock.uptimeMillis() - t0} ms")
    }

    /** Dan (2026-11-28): log TEMPORAR DIAG_HIST - poza e deja in memorie? (fara incarcare) */
    fun danInRam(isPlaylist: Boolean, id: Long) =
            ram.get(memKey(if (isPlaylist) playlistName(id) else mediaName(id))) != null

    /*
     * Dan (2026-11-24): memoria History se tine DOAR cat esti in program (orice ecran al lui,
     * inclusiv playerul). Cand programul iese in fundal - inclusiv cand ramane doar fereastra PIP
     * peste Home-ul sistemului, care nu foloseste randul History - memoria se elibereaza; la
     * revenire, pozele se incarca din nou in fundal, dinainte.
     */
    /** Dan (2026-11-24): "Refa miniaturile" - memoria si starea de asteptare se golesc. */
    fun clearMemory() {
        ram.evictAll()
        waitingSince.clear()
        attempts.clear()
        cleanedForWidth = -1
    }

    @Volatile private var lifecycleInstalled = false

    @androidx.annotation.MainThread
    fun installLifecycle() {
        if (lifecycleInstalled) return
        lifecycleInstalled = true
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { ram.evictAll() }
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                val ids = lastIds
                val pids = lastPlaylistIds
                if (ids.isEmpty() && pids.isEmpty()) return
                kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) { preload(ids, pids) }
            }
        })
    }

    private val blackChecked: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Poza cardului unui element din History; null = inca nu exista (vezi [isWaiting]). */
    @WorkerThread
    suspend fun mediaThumbnail(media: MediaWrapper): Bitmap? {
        val id = media.id
        if (id <= 0L) return null
        load(mediaName(id))?.let { copy ->
            // Dan (2026-11-27): carduri negre - copia proprie neagra se verifica o data pe sesiune;
            // neagra -> se arunca si se reface (filmul primeste alt cadru, vezi ThumbnailsProvider).
            if (!blackChecked.add(id) || !ThumbnailsProvider.danIsBlack(copy)) return copy
            File(dir(), "${mediaName(id)}.jpg").delete()
            ram.remove(memKey(mediaName(id)))
        }
        val w = width()
        val bitmap = generate(media, w) ?: return null
        // Dan (2026-11-24): un film din RETEA a carui poza din biblioteca nu a iesit inca la latimea
        // History (generare esuata / cerere suprapusa cu una mica) NU se salveaza definitiv - inainte
        // ramanea mica pentru totdeauna (Boss.Level pe Mi box). Se arata doar acum; la urmatoarea
        // sesiune se reincearca 800. Filmele locale mai mici decat latimea raman cum sunt (sursa e mica).
        if (media.type == MediaWrapper.TYPE_VIDEO && !media.uri.scheme.isSchemeFile() && bitmap.width < w * 95 / 100)
            return toDisplay(bitmap).also { if (org.videolan.tools.DanDiag.ART) android.util.Log.i("DIAG_ART", "HISTORY NESALVAT (mica) '${media.title}' id=$id poza=${bitmap.width}x${bitmap.height} latimeHistory=$w") }
        if (org.videolan.tools.DanDiag.ART) android.util.Log.i("DIAG_ART", "HISTORY salvat '${media.title}' id=$id poza=${bitmap.width}x${bitmap.height}")
        return store(mediaName(id), bitmap)
    }

    /** true = cardul playlistului are deja copia proprie (la latimea curenta). */
    @WorkerThread
    fun hasPlaylistCopy(pid: Long): Boolean = pid > 0L && File(dir(), "${playlistName(pid)}.jpg").let { it.exists() && it.length() > 0L }

    @WorkerThread
    private suspend fun generate(media: MediaWrapper, w: Int): Bitmap? {
        if (org.videolan.tools.DanDiag.ART && ThumbnailsProvider.danIsAudioName(media)) android.util.Log.i("DIAG_ART",
                "HISTORY generate '${media.title}' id=${media.id} tip=${media.type} art=${media.artworkMrl} -> ${if (media.type != MediaWrapper.TYPE_VIDEO) "drum copertă" else "DRUM FILM"}")
        val uri = media.uri ?: return null
        val local = uri.scheme.isSchemeFile()

        // Imagini
        if (ThumbnailsProvider.isImageFile(uri)) {
            // Dan (2026-12-19): miniatura pozei se face indiferent de bifa "Imagini in istoric" (bifa decide doar intrarea in istoric)
            return if (local) uri.path?.let { ThumbnailsProvider.decodeScaled(it, w) }
            else ThumbnailsProvider.danNetworkImageForHistory(media, w)
        }

        if (media.type != MediaWrapper.TYPE_VIDEO) {
            // Sunet & altele: coperta existenta; lipsa -> generatorul audio (danRequestAudioCover).
            // Dan (2026-11-27): + coperta salvata la redare in sesiunea asta (obiectul din History e mai vechi).
            val art = (media.artworkMrl?.takeIf { it.isNotEmpty() } ?: ThumbnailsProvider.danSavedAudioCover(media))?.let { Uri.decode(it) }
                    ?: run { ThumbnailsProvider.danRequestAudioCover(media); return null }
            if (ThumbnailsProvider.danAudioArtMissing(media)) { ThumbnailsProvider.danRequestAudioCover(media); return null }
            if (isSchemeHttpOrHttps(art)) return null
            return ThumbnailsProvider.decodeScaled(art, w)
        }

        // Film local: cadrul Android, direct la latimea History.
        if (local) uri.path?.let { path -> ThumbnailsProvider.localVideoFrame(path, w)?.let { return it } }

        // Film din retea (sau local nedecodabil de Android): poza bibliotecii VLC.
        return fromLibrary(media.id, w)
    }

    @WorkerThread
    private fun fromLibrary(id: Long, w: Int): Bitmap? {
        if (EventTools.getInstance().isThumbnailFailedRecently(id)) {
            waitingSince.remove(id)
            return null
        }
        // Obiect proaspat din biblioteca: cel din lista History poate fi de dinaintea pozei.
        val fresh = Medialibrary.getInstance().getMedia(id) ?: return null
        val art = fresh.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() }
        val tries = attempts[id] ?: 0
        if (art != null && !isSchemeHttpOrHttps(art) && File(art).exists()) {
            val artWidth = ThumbnailsProvider.imageWidthOf(art)
            if (org.videolan.tools.DanDiag.ART) android.util.Log.i("DIAG_ART", "HISTORY biblioteca '${fresh.title}' id=$id art=$art latimeArt=$artWidth latimeHistory=$w incercari=$tries")
            if (artWidth >= w || tries >= MAX_ATTEMPTS) {
                waitingSince.remove(id)
                // Dan (2026-11-27): poza bibliotecii neagra -> nu se copiaza in History, se repara intai
                return ThumbnailsProvider.decodeScaled(art, w)?.takeUnless { ThumbnailsProvider.danFixIfBlack(fresh, it) }
            }
        }
        if (stillWaiting(id)) return null
        if (tries >= MAX_ATTEMPTS) return null
        attempts[id] = tries + 1
        waitingSince[id] = SystemClock.elapsedRealtime()
        // Poza existenta e prea mica pentru History: biblioteca o reface la latimea History PESTE
        // cea veche (Dan, 2026-11-23: nimic nu se sterge - pana vine cea noua, se vede cea veche,
        // si in History - vezi previewMedia - si in restul programului).
        // Dan (2026-11-27): urgent - History (filmele deschise) trece inaintea pozelor cerute la rasfoire.
        ThumbnailsProvider.danRequestLibraryThumb(fresh, w, urgent = true, history = true)
        return null
    }

    /*
     * Dan (2026-12-10, plan Tema/PLANURI/Carduri-History-poza-imediata-analiza-2026-12-10.md): DRUMUL UNIC
     * "a intrat in History -> poza acum". Chemat la pornirea redarii (ThumbnailsProvider.danThumbnailOnOpen,
     * deci si piesele pornite dintr-un playlist) si din "Refacere miniaturi". Face poza History (latimea
     * cardului mare) ACUM, nu cand apare cardul pe ecran:
     *  - film local: cadrul Android (40%, negrul prioritar) -> copia History + poza mica a restului
     *    programului, micsorata din ea (fara a doua generare);
     *  - film din retea (sau local pe care Android nu-l decodeaza, ex. HDR): O SINGURA cerere bibliotecii, direct la
     *    latimea History, in fata cozii, si cat playerul e pe tot ecranul. Restul programului citeste apoi aceeasi
     *    poza, micsorata.
     * true = poza History exista deja sau a fost ceruta (apelantul nu mai face nimic); false = nu e film.
     */
    @WorkerThread
    fun ensureNow(media: MediaWrapper): Boolean {
        val id = media.id
        if (id <= 0L || media.type != MediaWrapper.TYPE_VIDEO) return false
        val f = File(dir(), "${mediaName(id)}.jpg")
        if (f.exists() && f.length() > 0L) {
            // Dan (2026-12-19): cardul mare exista dar miniatura mica lipseste (ex. stearsa de "Refacere miniaturi"
            // fara alegere) - se face din cardul mare, micsorat (fara generator); inainte filmul ramanea fara ea.
            val fresh = Medialibrary.getInstance().getMedia(id) ?: media
            val art = fresh.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() }
            if (art == null || (!isSchemeHttpOrHttps(art) && !File(art).exists()))
                ThumbnailsProvider.decodeScaled(f.absolutePath, width())?.let { ThumbnailsProvider.danSaveSmallFrom(fresh, it) }
            return true
        }
        val w = width()
        val uri = media.uri ?: return false
        if (uri.scheme.isSchemeFile()) uri.path?.let { path ->
            ThumbnailsProvider.localVideoFrame(path, w)?.let { bmp ->
                store(mediaName(id), bmp)
                ThumbnailsProvider.danSaveSmallFrom(media, bmp)
                notifyCardsChanged()
                return true
            }
        }
        // Retea: daca biblioteca are deja poza la latimea History, cardul o copiaza la afisare (fara generare).
        val fresh = Medialibrary.getInstance().getMedia(id) ?: media
        val art = fresh.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() }
        if (art != null && !isSchemeHttpOrHttps(art) && File(art).exists() && ThumbnailsProvider.imageWidthOf(art) >= w) return true
        if (stillWaiting(id)) return true
        attempts[id] = (attempts[id] ?: 0) + 1
        waitingSince[id] = SystemClock.elapsedRealtime()
        ThumbnailsProvider.danRequestHistoryNow(fresh, w)
        return true
    }

    /** Dan (2026-12-10): "Refacere miniaturi" - poza History si miniatura filmului se refac de la zero, ACUM. */
    @WorkerThread
    fun refreshNow(media: MediaWrapper) {
        val id = media.id
        if (id <= 0L) return
        File(dir(), "${mediaName(id)}.jpg").delete()
        ram.remove(memKey(mediaName(id)))
        ram.remove(previewKey(mediaName(id)))
        waitingSince.remove(id)
        attempts.remove(id)
        blackChecked.remove(id)
        ThumbnailsProvider.danForgetMedia(id)
        if (media.type == MediaWrapper.TYPE_VIDEO) {
            ThumbnailsProvider.removeAppThumbnail(media)
            media.removeThumbnail()
            media.artworkURL = null
            ensureNow(media)
        }
        notifyCardsChanged()
    }

    /** Dan (2026-12-10): poza ACTUALA a filmului (copia History, altfel miniatura bibliotecii) - prima in alegere. */
    @WorkerThread
    fun currentPicture(media: MediaWrapper): Bitmap? {
        val id = media.id
        if (id <= 0L) return null
        File(dir(), "${mediaName(id)}.jpg").takeIf { it.exists() && it.length() > 0L }
                ?.let { return ThumbnailsProvider.decodeScaled(it.absolutePath, width()) }
        val fresh = Medialibrary.getInstance().getMedia(id) ?: media
        val art = fresh.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() } ?: return null
        if (isSchemeHttpOrHttps(art) || !File(art).exists()) return null
        return ThumbnailsProvider.decodeScaled(art, width())
    }

    /** Dan (2026-12-10): cadrul ALES de Dan in "Refacere miniaturi" devine poza History + miniatura filmului
     *  (si poza cardului de playlist [pid], daca s-a ales de pe el). Nicio refacere automata nu o mai inlocuieste:
     *  copia History exista, iar miniatura mica e la latimea normala. */
    @WorkerThread
    fun applyChosen(media: MediaWrapper, bitmap: Bitmap, pid: Long = -1L) {
        val id = media.id
        if (id <= 0L) return
        store(mediaName(id), bitmap)
        ram.remove(previewKey(mediaName(id)))
        waitingSince.remove(id)
        attempts.remove(id)
        blackChecked.add(id)
        ThumbnailsProvider.danForgetMedia(id)
        // poza bibliotecii (fisierul pe care il citesc listele deja deschise) = cadrul ales
        (Medialibrary.getInstance().getMedia(id) ?: media).artworkMrl?.takeIf { it.isNotEmpty() }
                ?.let { Uri.decode(it).removeFileScheme() }?.takeIf { !isSchemeHttpOrHttps(it) && File(it).exists() }?.let { art ->
                    BitmapUtil.saveOnDisk(bitmap, art)
                    BitmapCache.removeByPrefix(art)
                }
        ThumbnailsProvider.danSaveSmallFrom(media, bitmap)
        if (pid > 0L) {
            File(dir(), "${playlistName(pid)}.jpg").delete()
            ram.remove(memKey(playlistName(pid)))
            ram.remove(previewKey(playlistName(pid)))
        }
        notifyCardsChanged()
    }

    /** Dan (2026-12-10): "Refacere miniaturi" pe cardul unui playlist - copia cardului + poza piesei-sursa. */
    @WorkerThread
    fun refreshPlaylistNow(pid: Long) {
        if (pid <= 0L) return
        File(dir(), "${playlistName(pid)}.jpg").delete()
        ram.remove(memKey(playlistName(pid)))
        ram.remove(previewKey(playlistName(pid)))
        val src = playlistSourceId(pid).takeIf { it > 0L }?.let { Medialibrary.getInstance().getMedia(it) }
        if (src != null) refreshNow(src) else notifyCardsChanged()
    }

    private fun stillWaiting(id: Long): Boolean {
        val since = waitingSince[id] ?: return false
        if (SystemClock.elapsedRealtime() - since > WAIT_RETRY_MS) {
            waitingSince.remove(id)
            return false
        }
        return true
    }

    /**
     * Poza cardului unui playlist izolat: copie PROPRIE (independenta de piesa-sursa) a pozei
     * History a primei piese, facuta o singura data. null = inca nu exista (vezi [previewPlaylist]).
     */
    @WorkerThread
    suspend fun playlistThumbnail(pid: Long): Bitmap? {
        if (pid <= 0L) return null
        load(playlistName(pid))?.let { return it }
        val srcId = playlistSourceId(pid)
        if (srcId <= 0L) return null
        val src = Medialibrary.getInstance().getMedia(srcId) ?: return null
        mediaThumbnail(src) ?: return null
        // Copia proprie = fisierul de pe disc al piesei-sursa (la latimea History), nu poza din
        // memorie (care e micsorata la marimea cardului).
        val srcFile = File(dir(), "${mediaName(srcId)}.jpg")
        val dest = File(dir(), "${playlistName(pid)}.jpg")
        if (!srcFile.exists() || runCatching { srcFile.copyTo(dest, overwrite = true) }.isFailure) return null
        return load(playlistName(pid))
    }

    /* Dan (2026-11-23): poza PROVIZORIE a cardului - ce exista deja, de orice marime - aratata cat
     * se asteapta poza History. Regula lui Dan: pictograma generica doar cand nu exista nicio
     * poza; o poza afisata nu se mai intoarce la generica. Tinuta in memorie, ca o noua legare a
     * cardului sa o gaseasca instant (fara palpaire). */
    private fun previewKey(name: String) = "prev:$name"
    fun cachedPreviewMedia(id: Long): Bitmap? = ram.get(previewKey(mediaName(id)))
    fun cachedPreviewPlaylist(pid: Long): Bitmap? = ram.get(previewKey(playlistName(pid)))

    @WorkerThread
    fun previewMedia(media: MediaWrapper): Bitmap? {
        val id = media.id
        if (id <= 0L) return null
        cachedPreviewMedia(id)?.let { return it }
        val fresh = Medialibrary.getInstance().getMedia(id) ?: media
        val art = fresh.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() } ?: return null
        if (isSchemeHttpOrHttps(art) || !File(art).exists()) return null
        return ThumbnailsProvider.decodeScaled(art, ramWidth())?.also { ram.put(previewKey(mediaName(id)), it) }
    }

    @WorkerThread
    fun previewPlaylist(pid: Long): Bitmap? {
        if (pid <= 0L) return null
        cachedPreviewPlaylist(pid)?.let { return it }
        // Copia din versiunea anterioara (dan_isolated_playlists_thumbs), apoi poza existenta a piesei-sursa.
        val bitmap = PlaylistManager.syntheticPlaylistThumbPath(pid)?.let { ThumbnailsProvider.decodeScaled(it, ramWidth()) }
                ?: playlistSourceId(pid).takeIf { it > 0L }?.let { Medialibrary.getInstance().getMedia(it) }?.let { previewMedia(it) }
                ?: return null
        ram.put(previewKey(playlistName(pid)), bitmap)
        return bitmap
    }

    /** Reset pe film / scoatere din istoric. */
    @WorkerThread
    fun removeMedia(id: Long) {
        if (id <= 0L) return
        File(dir(), "${mediaName(id)}.jpg").delete()
        ram.remove(memKey(mediaName(id)))
        ram.remove(previewKey(mediaName(id)))
        waitingSince.remove(id)
        attempts.remove(id)
        notifyCardsChanged()
    }

    /** Reset pe playlist. */
    @WorkerThread
    fun removePlaylist(pid: Long) {
        if (pid <= 0L) return
        File(dir(), "${playlistName(pid)}.jpg").delete()
        ram.remove(memKey(playlistName(pid)))
        ram.remove(previewKey(playlistName(pid)))
        notifyCardsChanged()
    }

    /**
     * Curatenie: pastreaza doar pozele elementelor aflate acum in History (+ piesele-sursa ale
     * playlisturilor din History). Cel mult ~100 de fisiere raman pe disc.
     */
    @WorkerThread
    fun prune(keepIds: Set<Long>, keepPlaylistIds: Set<Long>) {
        val keepSources = keepPlaylistIds.map { playlistSourceId(it) }.filter { it > 0L }.toSet()
        dir().listFiles()?.forEach { f ->
            val name = f.name.removeSuffix(".jpg")
            val keep = if (name.startsWith("pl_")) name.removePrefix("pl_").toLongOrNull() in keepPlaylistIds
            else name.toLongOrNull()?.let { it in keepIds || it in keepSources } == true
            if (!keep) f.delete()
        }
    }
}
