package org.videolan.vlc.util


import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.annotation.WorkerThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.videolan.tools.removeFileScheme
import org.videolan.tools.KEY_DAN_THUMB_WIDTH
import org.videolan.tools.KEY_DAN_THUMBS_ON_OPEN
import kotlinx.coroutines.launch
import org.videolan.tools.Settings
import org.videolan.medialibrary.EventTools
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.Medialibrary.MEDIALIB_FOLDER_NAME
import org.videolan.medialibrary.interfaces.media.Folder
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.interfaces.media.VideoGroup
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.libvlc.LibVLC
import org.videolan.resources.AppContextProvider
import org.videolan.resources.VLCInstance
import org.videolan.tools.BitmapCache
import org.videolan.tools.sanitizePath
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.gui.helpers.AudioUtil
import org.videolan.vlc.gui.helpers.AudioUtil.readCoverBitmap
import org.videolan.vlc.gui.helpers.BitmapUtil
import org.videolan.vlc.gui.helpers.UiTools
import java.io.File
import kotlin.math.min

object ThumbnailsProvider {

    @Suppress("unused")
    private const val TAG = "VLC/ThumbnailsProvider"

    private var appDir: File? = null
    private var cacheDir: String? = null
    private const val MAX_IMAGES = 4
    private val lock = Any()

    /* Dan (2026-11-23): O SINGURA latime pentru pozele facute de program in afara randului History
     * (file manager, playlist, liste). Pe Streamer cardul din file manager se afiseaza la ~250 px
     * (7 coloane), cel din ecranul de playlist la 116 px. Latimea se alege in Setari -> Video ->
     * "Rezolutie miniaturi" (160/200/240/352, implicit 200).
     * Inainte, fiecare ecran cerea latimea lui (80, 116, 384...) iar biblioteca o ingheta pe a
     * primului venit: pozele facute din ecranul de playlist ramaneau la 80-116 px pentru totdeauna.
     * Randul History are pozele lui separate, la latimea aleasa in Setari - vezi DanHistoryThumbs. */
    val REST_WIDTHS = listOf(160, 200, 240, 352) // Dan (2026-11-24): + 200
    private const val REST_DEFAULT_WIDTH = 200 // Dan (2026-11-27): implicit la prima instalare 200 (era 240)
    // Dan (2026-11-24): din Setari -> Video -> "Rezolutie miniaturi" (160/200/240/352, implicit 200).
    val REST_THUMB_WIDTH: Int get() = Settings.getInstance(AppContextProvider.appContext)
            .getInt(KEY_DAN_THUMB_WIDTH, REST_DEFAULT_WIDTH).takeIf { it in REST_WIDTHS } ?: REST_DEFAULT_WIDTH

    /* Cererile mai mari (canalul din launcher 544, cautarea Google TV si serverul web 512) raman
     * cum erau - la cererea lui Dan; doar ecranele programului (sub prag) trec pe REST_THUMB_WIDTH. */
    private const val SYSTEM_REQUEST_MIN_WIDTH = 500
    private fun genWidth(requested: Int) = if (requested < SYSTEM_REQUEST_MIN_WIDTH) REST_THUMB_WIDTH else requested

    /* Pozele de film inghetate sub REST_THUMB_WIDTH (ex. 80/116 px din ecranul de playlist) se refac
     * O SINGURA DATA pe sesiune - fara memoria asta, un film mai mic decat 256 (cadrul Android nu se
     * mareste) s-ar reface la fiecare afisare. */
    private val danRegeneratedSmall = java.util.Collections.synchronizedSet(HashSet<Long>())

    init {
        // Dan (2026-11-23): poza refacuta de biblioteca PESTE cea veche (acelasi fisier) - se scoate
        // din memorie varianta veche, ca urmatoarea afisare sa citeasca poza noua. Nimic nu se
        // sterge de pe disc: pana vine poza noua, se vede cea veche (niciodata generica).
        EventTools.getInstance().thumbnailRefreshedListener = EventTools.ThumbnailRefreshedListener { media ->
            media.artworkMrl?.takeIf { it.isNotEmpty() }?.let { BitmapCache.removeByPrefix(Uri.decode(it).removeFileScheme()) }
            danOnOpenDone(media.id)
        }
    }

    /**
     * Dan (2026-11-23): refacerea unei poze de film prea mici, FARA a o sterge pe cea existenta.
     * Film local: cadrul Android, scris peste copia proprie doar daca a reusit. Altfel (retea):
     * biblioteca o reface peste cea veche (ThumbnailerWorker scrie in acelasi loc).
     * Intoarce poza noua daca s-a facut pe loc, altfel null (se arata in continuare cea veche).
     */
    @WorkerThread
    private fun danRegenerateSmall(media: MediaWrapper, width: Int): Bitmap? {
        val filePath = media.uri.path
        if (media.uri.scheme.isSchemeFile() && filePath != null) {
            val own = ownVideoThumbPath(media)
            val bitmap = localVideoFrame(filePath, REST_THUMB_WIDTH)
            if (bitmap != null && own != null && BitmapUtil.saveOnDisk(bitmap, own)) {
                BitmapCache.removeByPrefix(own)
                media.artworkMrl?.takeIf { it.isNotEmpty() }?.let { BitmapCache.removeByPrefix(Uri.decode(it).removeFileScheme()) }
                media.setThumbnail(own)
                BitmapCache.addBitmapToMemCache("${own}_$width", bitmap)
                return bitmap
            }
        }
        danRequestLibraryThumb(media, REST_THUMB_WIDTH)
        return null
    }

    /**
     * Dan (2026-11-23): decodare corecta la latimea [target]: se micsoreaza cat se poate fara sa
     * coboare sub tinta, apoi se scaleaza exact la tinta. Formula veche (AudioUtil.fetchCoverBitmap,
     * `outWidth / (inSampleSize + 1)`) sarea o treapta prea departe - o poza de 4000 px iesea la 250
     * px pentru o tinta de 384. Nu se mareste niciodata (o sursa mai mica ramane cum e).
     * Folosita DOAR pentru miniaturi; copertile audio din player raman pe drumul vechi.
     */
    @WorkerThread
    fun decodeScaled(requestedPath: String, target: Int): Bitmap? {
        val path = requestedPath.removeFileScheme()
        if (path.isEmpty() || !File(path).exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        if (target > 0) while (bounds.outWidth / (sample * 2) >= target) sample *= 2
        val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (target <= 0 || decoded.width <= target) return decoded
        val height = (decoded.height.toLong() * target / decoded.width).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, target, height, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** Dan (2026-11-23): latimea unei poze de pe disc, fara sa o decodeze (0 = nu se poate citi). */
    @WorkerThread
    fun imageWidthOf(requestedPath: String): Int {
        val path = requestedPath.removeFileScheme()
        if (path.isEmpty() || !File(path).exists()) return 0
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        return bounds.outWidth.coerceAtLeast(0)
    }

    /** Dan (2026-11-23): latura MARE a pozei (un film portret are latimea mica, dar nu e "inghetat mic"). */
    @WorkerThread
    private fun imageLongSideOf(requestedPath: String): Int {
        val path = requestedPath.removeFileScheme()
        if (path.isEmpty() || !File(path).exists()) return 0
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        return maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(0)
    }

    /** Citire de miniatura pentru restul programului: memorie "<cale>_<latime>", apoi decodare corecta. */
    @WorkerThread
    private fun readThumb(path: String, width: Int): Bitmap? {
        if (isSchemeHttpOrHttps(path)) return readCoverBitmap(path, width)
        val key = path.removeFileScheme() + "_$width"
        BitmapCache.getBitmapFromMemCache(key)?.let { return it }
        // Dan (2026-11-24): in memorie, ecranele programului tin poza la cel mult "Rezolutie
        // miniaturi" (mai putin RAM); cererile de sistem (>= 500) raman pe latimea lor.
        val target = if (width in 1 until SYSTEM_REQUEST_MIN_WIDTH) minOf(width, REST_THUMB_WIDTH) else width
        return decodeScaled(path, target)?.also { BitmapCache.addBitmapToMemCache(key, it) }
    }

    /**
     * Dan (2026-11-23): cadrul unui film LOCAL facut de Android, incadrat in [width]x[width].
     * Inainte: MINI_KIND = cutie fixa 512x384, care nu se putea schimba. Pe Android 10+ se cere
     * exact latimea dorita; pe versiuni mai vechi ramane MINI_KIND. Un singur film odata (lock).
     */
    @WorkerThread
    fun localVideoFrame(filePath: String, width: Int): Bitmap? {
        // Dan (2026-12-06): film local HDR -> poza o face VLC (biblioteca), cu formula PIP SDR
        // (vlc_dan_pipsdr.h). Android doar spune ca e HDR. Filmele SDR raman pe Android (rapid).
        if (danLocalIsHdr(filePath)) return null
        var bitmap = synchronized(lock) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ThumbnailUtils.createVideoThumbnail(File(filePath), Size(width, width), null)
                else
                    @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(filePath, MediaStore.Video.Thumbnails.MINI_KIND)
            } catch (e: Exception) {
                null
            }
        }
        bitmap?.let { bmp ->
            bmp.config?.let { config ->
                val emptyBitmap = Bitmap.createBitmap(bmp.width, bmp.height, config)
                if (bmp.sameAs(emptyBitmap)) bitmap = null // poza goala
            }
        }
        // Dan (2026-11-27): cadru negru -> alte momente din film (25%, 60%, 15%); prima poza buna
        // castiga, altfel ramane cea mai luminoasa. Verificat INAINTE de salvare.
        // Dan (2026-12-10): se iau MEREU si momentele 25/60/15% si se pastreaza cel mai CLAR cadru dintre cele
        val first = bitmap
        if (first == null || danIsBlack(first)) danLocalFrameNotBlack(filePath, width, first)?.let { return it }
        return bitmap
    }

    /** Dan (2026-12-06): rezultatul citirii „HDR?” pe fisier (o singura citire pe sesiune). */
    private val danHdrByPath = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Film local HDR (PQ / HLG) dupa datele fisierului (Android 11+). Doar citire de date, fara decodare.
     *  Pe Android mai vechi nu se poate sti -> false (poza ramane pe Android, ca inainte). */
    private fun danLocalIsHdr(filePath: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        danHdrByPath[filePath]?.let { return it }
        val mmr = android.media.MediaMetadataRetriever()
        val hdr = try {
            mmr.setDataSource(filePath)
            val t = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
            t == android.media.MediaFormat.COLOR_TRANSFER_ST2084 || t == android.media.MediaFormat.COLOR_TRANSFER_HLG
        } catch (e: Exception) { false } finally { try { mmr.release() } catch (e: Exception) {} }
        danHdrByPath[filePath] = hdr
        return hdr
    }

    // ---------------- Dan (2026-11-27): carduri negre ----------------
    // Regula: o poza buna nu se inlocuieste niciodata cu una neagra. "Neagra" = pe TOATA imaginea
    // foarte intunecata (luminozitate medie sub ~8%) SI aproape uniforma (fara contururi) - o scena
    // de noapte cu detalii ramane poza buna. Se citeste un pixel din 8 pe fiecare directie.

    private val DAN_RETRY_POSITIONS = floatArrayOf(0.25f, 0.6f, 0.15f)

    /** Dan (2026-12-20): partea din punctele grilei (~3000; 21.12: era ~4000) care sunt foarte intunecate (luminozitate sub 40 din 255). */
    private const val DAN_DARK_LUMA = 40.0
    private const val DAN_DARK_FRACTION = 0.80

    private fun danLumaStats(bmp: Bitmap): Triple<Double, Double, Double> {
        // Dan (2026-12-21): grila 55 x 55 (~3000 de puncte), era 64 x 64 (~4000)
        val stepX = maxOf(1, bmp.width / 55)
        val stepY = maxOf(1, bmp.height / 55)
        var n = 0; var sum = 0.0; var sumSq = 0.0; var dark = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val l = 0.299 * ((c shr 16) and 0xff) + 0.587 * ((c shr 8) and 0xff) + 0.114 * (c and 0xff)
                sum += l; sumSq += l * l; n++
                if (l < DAN_DARK_LUMA) dark++
                x += stepX
            }
            y += stepY
        }
        if (n == 0) return Triple(0.0, 0.0, 0.0)
        val mean = sum / n
        return Triple(mean, Math.sqrt(maxOf(0.0, sumSq / n - mean * mean)), dark.toDouble() / n)
    }

    fun danIsBlack(bmp: Bitmap): Boolean = try {
        val (mean, sd, darkFr) = danLumaStats(bmp)
        // Dan (2026-12-20): + neagra si cand cel putin 80% din imagine e foarte intunecata, chiar cu un logo / text
        // luminos (Chico Buarque: cadrul de 40% negru cu o parte luminoasa -> trecea drept "buna" si nu se inlocuia).
        darkFr >= DAN_DARK_FRACTION || (mean < 20.0 && sd < 12.0)
    } catch (e: Exception) { false }

    private fun danLuma(bmp: Bitmap): Double = try { danLumaStats(bmp).first } catch (e: Exception) { 0.0 }

    /** Fisier local: alte momente din film, prin MediaMetadataRetriever. null = nimic mai bun. */
    private fun danLocalFrameNotBlack(filePath: String, width: Int, first: Bitmap?): Bitmap? {
        var best: Bitmap? = first
        val mmr = android.media.MediaMetadataRetriever()
        try {
            synchronized(lock) {
                mmr.setDataSource(filePath)
                val durMs = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return best
                if (durMs <= 0L) return best
                for (pos in DAN_RETRY_POSITIONS) {
                    val raw = mmr.getFrameAtTime((durMs * pos).toLong() * 1000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                    val frame = if (raw.width > width) {
                        val h = (raw.height.toLong() * width / raw.width).toInt().coerceAtLeast(1)
                        Bitmap.createScaledBitmap(raw, width, h, true).also { if (it !== raw) raw.recycle() }
                    } else raw
                    if (!danIsBlack(frame)) return frame
                    if (best == null || danLuma(frame) > danLuma(best!!)) best = frame
                }
            }
        } catch (e: Exception) {
        } finally {
            try { mmr.release() } catch (e: Exception) {}
        }
        return best
    }

    /** O refacere in curs la biblioteca: latimea, copia pozei vechi BUNE (daca era), urmatorul cadru. */
    private class DanLibPending(val width: Int, val backup: File?, var nextPos: Int, var retried40: Boolean = false)
    private val danLibPending = java.util.concurrent.ConcurrentHashMap<Long, DanLibPending>()
    /** Filme carora li s-a pus inapoi poza veche / s-au incercat toate cadrele - nu se mai refac in sesiune. */
    private val danNoRegen: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Poze deja negre trimise o data la reparat (in sesiune). */
    private val danBlackFixTried: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var danHookInstalled = false

    private fun danPrevDir(): File = File(AppContextProvider.appContext.cacheDir, "dan_thumb_prev").also { it.mkdirs() }

    private fun danArtPath(media: MediaWrapper): String? = media.artworkMrl?.takeIf { it.isNotEmpty() }
            ?.let { Uri.decode(it).removeFileScheme() }?.takeIf { !isSchemeHttpOrHttps(it) && !it.contains("://") }

    /**
     * Cerere de poza catre biblioteca (inlocuieste requestThumbnail(w, 0.4f) din program): poza veche
     * BUNA se copiaza deoparte; daca cea noua iese neagra, se pune inapoi cea veche (danOnLibraryThumb).
     * [startPos] >= 0 = poza actuala e deja neagra -> se incepe direct cu alte cadre.
     */
    fun danRequestLibraryThumb(media: MediaWrapper, width: Int, startPos: Int = -1, urgent: Boolean = false, history: Boolean = false) {
        if (media.id <= 0L) return
        danInstallHook()
        val old = danArtPath(media)?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        if (old != null && danNoRegen.contains(media.id)) return
        val backup = if (startPos < 0 && old != null) {
            val small = decodeScaled(old.absolutePath, 160)
            if (small != null && !danIsBlack(small)) try {
                File(danPrevDir(), "${media.id}.jpg").also { old.copyTo(it, overwrite = true) }
            } catch (e: Exception) { null } else null
        } else null
        danLibPending[media.id] = DanLibPending(width, backup, maxOf(0, startPos)).also { it.retried40 = startPos >= 0 }
        val pos = if (startPos >= 0) DAN_RETRY_POSITIONS[startPos.coerceAtMost(DAN_RETRY_POSITIONS.size - 1)] else 0.4f
        // urgent = filmul pornit acum: biblioteca il trece in fata cozii (marcaj position + 10, vezi ThumbnailerWorker)
        media.requestThumbnail(width, if (urgent) pos + 10f else pos)
        if (startPos >= 0) danLibPending[media.id]?.nextPos = startPos + 1
    }

    private fun danInstallHook() {
        if (danHookInstalled) return
        danHookInstalled = true
        EventTools.danThumbResultHook = EventTools.DanThumbResultHook { media, success -> danOnLibraryThumb(media, success) }
    }

    /** Rezultatul bibliotecii. true = nu se anunta inca (urmeaza alt cadru). Ruleaza pe firul bibliotecii. */
    private fun danOnLibraryThumb(media: MediaWrapper, success: Boolean): Boolean {
        val id = media.id
        // Dan (2026-12-10): un cadru-candidat pentru "Refacere miniaturi" (alegere manuala) - nu se anunta
        danCandWait.remove(id)?.let { d -> d.complete(if (success) danArtPath(media) else null); return true }
        val p = danLibPending[id] ?: return false
        val art = danArtPath(media)
        if (!success || art == null || !File(art).exists()) {
            // Dan (2026-12-19): nicio poza (ex. 4K greu prin Wi-Fi, cadrul bun n-a venit in 15 s) - INTAI inca o data
            // 40% (locul obisnuit; a doua deschidere e de obicei mai rapida), apoi 25% / 60% / 15% ca la negru.
            // Inainte se renunta pe loc si cardul ramanea fara poza.
            if (!p.retried40) {
                p.retried40 = true
                if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "FARA POZA '${media.title}' id=$id -> inca o data 0.4")
                org.videolan.tools.AppScope.launch(Dispatchers.IO) { media.requestThumbnail(p.width, 0.4f) }
                return true
            }
            if (p.nextPos < DAN_RETRY_POSITIONS.size) {
                val pos = DAN_RETRY_POSITIONS[p.nextPos++]
                if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "FARA POZA '${media.title}' id=$id -> alt cadru $pos")
                org.videolan.tools.AppScope.launch(Dispatchers.IO) { media.requestThumbnail(p.width, pos) }
                return true
            }
            danLibPending.remove(id)
            return false
        }
        val small = decodeScaled(art, 160) ?: run { danLibPending.remove(id); return false }
        if (!danIsBlack(small)) {
            danLibPending.remove(id)
            p.backup?.delete()
            File(danPrevDir(), "${id}_best.jpg").delete()
            return false
        }
        // Neagra. Dan (2026-11-27, corectat): INTAI alte cadre (25% / 60% / 15%) la latimea ceruta - poza
        // veche buna e doar plasa de siguranta. Inainte, poza veche (ex. 200 px) era pusa inapoi imediat si
        // filmul nu se mai refacea: History ramanea cu poza mica, marita = neclara (Dance 'til Dawn .mkv).
        val best = File(danPrevDir(), "${id}_best.jpg")
        val bestSmall = if (best.exists()) decodeScaled(best.absolutePath, 160) else null
        if (bestSmall == null || danLuma(small) > danLuma(bestSmall)) try { File(art).copyTo(best, overwrite = true) } catch (e: Exception) {}
        if (p.nextPos < DAN_RETRY_POSITIONS.size) {
            val pos = DAN_RETRY_POSITIONS[p.nextPos++]
            if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "NEAGRA '${media.title}' id=$id -> alt cadru $pos (latime ${p.width})")
            org.videolan.tools.AppScope.launch(Dispatchers.IO) { media.requestThumbnail(p.width, pos) }
            return true
        }
        // Toate cadrele negre: poza veche buna, daca era; altfel cea mai luminoasa.
        if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "NEAGRA '${media.title}' id=$id - toate cadrele; ramane ${if (p.backup?.exists() == true) "poza veche" else "cea mai luminoasa"}")
        if (p.backup != null && p.backup.exists()) {
            try { p.backup.copyTo(File(art), overwrite = true) } catch (e: Exception) {}
            p.backup.delete()
            best.delete()
        } else if (best.exists()) { try { best.copyTo(File(art), overwrite = true) } catch (e: Exception) {}; best.delete() }
        danLibPending.remove(id)
        danNoRegen.add(id)
        BitmapCache.removeByPrefix(art)
        return false
    }

    /**
     * Poza existenta a unui film e neagra -> o singura data pe sesiune se repara: film local = cadru
     * nou de la Android (fara negru); din retea = biblioteca, direct cu alte cadre.
     */
    fun danFixIfBlack(media: MediaWrapper, shown: Bitmap?): Boolean {
        if (shown == null || media.id <= 0L || media.type != MediaWrapper.TYPE_VIDEO) return false
        if (danBlackFixTried.contains(media.id) || !danIsBlack(shown)) return false
        if (!danBlackFixTried.add(media.id)) return false
        org.videolan.tools.AppScope.launch(Dispatchers.IO) {
            val path = media.uri?.path
            if (media.uri?.scheme.isSchemeFile() && path != null && !danLocalIsHdr(path)) {   // Dan 06.12: HDR -> biblioteca VLC
                val own = ownVideoThumbPath(media)
                val frame = localVideoFrame(path, REST_THUMB_WIDTH)
                if (frame != null && !danIsBlack(frame) && own != null && BitmapUtil.saveOnDisk(frame, own)) {
                    BitmapCache.removeByPrefix(own)
                    media.setThumbnail(own)
                    EventTools.getInstance().thumbReady.postValue(media)
                }
            } else danRequestLibraryThumb(media, REST_THUMB_WIDTH, startPos = 0)
        }
        return true
    }

    /* Dan (2026-09-27): extensiile de imagine pentru care se incearca miniatura reala.
     * Aceeasi lista ca cea din ImageLoader (cartonasul generic); daca cele doua nu coincid,
     * o extensie primeste cartonas dar nu ajunge niciodata la miniatura. */
    private val DAN_IMAGE_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "tif", "tiff")

    /* Limita de octeti pentru o poza adusa de pe retea. NU e limita de memorie - decodarea se
     * face oricum la scara redusa, deci o poza de 22 de milioane de pixeli nu se desface
     * intreaga. E limita de TRAFIC: nu se trag zeci de megaocteti prin wifi pentru un cartonas
     * de cateva sute de pixeli. */
    private const val DAN_NETWORK_IMAGE_MAX_BYTES = 24L * 1024 * 1024

    /* Pozele care au dat gres in sesiunea curenta. Fara memoria asta, un card care se leaga din
     * nou la fiecare defilare ar reincerca la infinit - exact capcana documentata mai jos la
     * miniaturile de film ("scaneaza la infinit"), doar ca aici pe retea: o gazda moarta ar
     * bombarda reteaua fara oprire. */
    /* Dan (2026-11-23): esecul EXPIRA dupa 5 minute (inainte tinea pana la iesirea din program). */
    private val danNetworkImageFailures = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val DAN_NETWORK_FAILURE_EXPIRY_MS = 5 * 60 * 1000L
    private fun danNetworkFailedRecently(url: String): Boolean {
        val at = danNetworkImageFailures[url] ?: return false
        if (SystemClock.elapsedRealtime() - at > DAN_NETWORK_FAILURE_EXPIRY_MS) {
            danNetworkImageFailures.remove(url)
            return false
        }
        return true
    }
    private fun danMarkNetworkFailed(url: String) { danNetworkImageFailures[url] = SystemClock.elapsedRealtime() }

    /* Cel mult doua citiri de pe retea in acelasi timp: un rand de zece carduri ar deschide
     * altfel zece fluxuri SMB simultan pe un procesor slab, prin wifi.
     * Dan (2026-11-23): asteptarea la rand e o SUSPENDARE (nu blocheaza niciun fir) si nu mai
     * renunta dupa 20 s - inainte, cardul care nu prindea loc ramanea generic pana la iesire. */
    private val danNetworkImageGate = kotlinx.coroutines.sync.Semaphore(2)

    /* Dan (2026-09-27): O SINGURA miniatura per poza, nu una pentru fiecare latime ceruta.
     *
     * Prima varianta punea latimea in numele fisierului. Ecranele cer latimi diferite - pe
     * Streamer s-au gasit in cache patru (96, 116, 124, 384) - deci aceeasi poza se descarca si
     * se prelucra de pana la patru ori. Cu doua citiri simultane si 20 de secunde de asteptare,
     * intr-un folder cu multe poze cele de la urma renuntau si ramaneau pe cartonasul generic:
     * exact "nu apar miniaturile in file manager".
     *
     * Acum se scrie una singura, generoasa, si afisarea o micsoreaza: readCoverBitmap decodeaza
     * oricum la scara ceruta, dintr-un fisier local, deci nu costa nimic in plus. O descarcare
     * in loc de patru. */
    private val DAN_THUMB_SIZE get() = REST_THUMB_WIDTH

    /** Dan (2026-09-27): o singura lista de extensii, folosita si din afara (randul History). */
    fun isImageFile(uri: Uri) = danImageExtension(uri) != null

    private fun danImageExtension(uri: Uri): String? {
        val name = uri.lastPathSegment ?: uri.path ?: return null
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext in DAN_IMAGE_EXTENSIONS) ext else null
    }

    /**
     * Dan (2026-09-27): miniatura unei poze aflate pe retea.
     *
     * Decodorul Androidului nu stie sa citeasca o cale de retea, VLC stie. Deci VLC aduce
     * fisierul local (doar octetii, fara nicio decodare), miniatura se face cu acelasi mecanism
     * ca la pozele locale - care citeste la scara redusa si nu desface poza intreaga - iar
     * originalul se sterge imediat. Pe disc ramane doar miniatura, de cateva zeci de kilooctesti,
     * deci a doua afisare nu mai atinge reteaua.
     */
    private fun danNetworkThumbFile(url: String): File {
        val dir = File(AppContextProvider.appContext.cacheDir, "dan_img_thumbs")
        // Numele fisierului vine din amprenta caii, nu din numele pozei: doua poze din foldere
        // diferite pot avea acelasi nume, iar o amprenta scurta de 32 de biti ar putea da acelasi
        // fisier pentru doua cai diferite - adica miniatura unei poze pusa pe alta.
        val digest = java.security.MessageDigest.getInstance("MD5").digest(url.toByteArray())
        return File(dir, digest.joinToString("") { "%02x".format(it) } + ".jpg")
    }

    /**
     * Dan (2026-11-23): aduce originalul unei poze de pe retea, il da lui [use] si il sterge.
     * O SINGURA descarcare serveste ambele niveluri: miniatura de restul programului
     * (dan_img_thumbs, REST_THUMB_WIDTH) se scrie aici daca lipseste, oricine a cerut descarcarea.
     */
    private suspend fun <T> danWithNetworkOriginal(url: String, restOnly: Boolean, use: (File) -> T?): T? {
        if (danNetworkFailedRecently(url)) return null
        return danNetworkImageGate.withPermit {
            val restFile = danNetworkThumbFile(url)
            // Inca o data, la rand: cat am asteptat, alt card poate sa o fi facut deja.
            if (restOnly && restFile.exists()) return@withPermit use(restFile)
            val dir = restFile.parentFile ?: return@withPermit null
            if (!dir.exists() && !dir.mkdirs()) return@withPermit null
            val original = File(dir, restFile.name + ".part")
            try {
                val libVlc = VLCInstance.getInstance(AppContextProvider.appContext) as? LibVLC
                if (libVlc == null || !libVlc.fetchToFile(url, original.absolutePath, DAN_NETWORK_IMAGE_MAX_BYTES)) {
                    danMarkNetworkFailed(url)
                    return@withPermit null
                }
                if (!restFile.exists()) decodeScaled(original.absolutePath, DAN_THUMB_SIZE)?.let {
                    BitmapUtil.saveOnDisk(it, restFile.absolutePath)
                }
                val result = use(original)
                if (result == null) danMarkNetworkFailed(url)
                result
            } finally {
                original.delete()
            }
        }
    }

    @WorkerThread
    private suspend fun danNetworkImageThumbnail(item: MediaWrapper, width: Int): Bitmap? {
        val url = item.uri.toString()
        val thumbFile = danNetworkThumbFile(url)
        if (thumbFile.exists()) return readThumb(thumbFile.absolutePath, width)
        // Se intoarce de pe disc, la latimea CERUTA de ecranul care a cerut-o - altfel prima
        // afisare ar primi alta marime decat urmatoarele, si s-ar vedea diferenta.
        danWithNetworkOriginal(url, restOnly = true) { if (thumbFile.exists()) true else null } ?: return null
        return readThumb(thumbFile.absolutePath, width)
    }

    /**
     * Dan (2026-11-23): poza de History pentru o imagine de pe retea, la latimea [width] a
     * randului History. Foloseste aceeasi descarcare ca restul programului (vezi mai sus).
     */
    @WorkerThread
    suspend fun danNetworkImageForHistory(item: MediaWrapper, width: Int): Bitmap? =
        danWithNetworkOriginal(item.uri.toString(), restOnly = false) { original -> decodeScaled(original.absolutePath, width) }

    @WorkerThread
    fun getFolderThumbnail(folder: Folder, width: Int): Bitmap? {
        val media = folder.media(Folder.TYPE_FOLDER_VIDEO, Medialibrary.SORT_DEFAULT, true, true, false,4, 0).filterNotNull()
        return getComposedImage("folder:${folder.mMrl.sanitizePath()}", media, width)
    }

    @WorkerThread
    fun getVideoGroupThumbnail(group: VideoGroup, width: Int): Bitmap? {
        val media = group.media(Medialibrary.SORT_DEFAULT, true, true, false, 4, 0).filterNotNull()
        return getComposedImage("videogroup:${group.title}", media, width)
    }

    @WorkerThread
    suspend fun getMediaThumbnail(item: MediaWrapper, width: Int): Bitmap? {
        // Dan (2026-11-27): DIAG_ART TEMPORAR - ce drum ia poza unui element (fisierele audio dupa extensie)
        if (org.videolan.tools.DanDiag.ART && danIsAudioName(item)) Log.i("DIAG_ART",
                "CARD getMediaThumbnail '${item.title}' id=${item.id} tip=${item.type} art=${item.artworkMrl} -> ${if (isMediaVideo(item)) "DRUM FILM" else "drum copertă"}")
        if (isMediaVideo(item)) return getVideoThumbnail(item, width)

        // Dan (2026-11-27): piesa audio care si-a primit coperta la redare, cu obiect vechi in lista.
        if (item.artworkMrl.isNullOrEmpty()) danSavedAudioCover(item)?.let { item.setArtworkURL(it) }
        // Dan (2026-11-27): generatorul audio (bifa "Miniaturi la deschidere" debifata) - vezi danRequestAudioCover.
        if (item.artworkMrl.isNullOrEmpty() || danAudioArtMissing(item)) danRequestAudioCover(item)
        val artworkMrl = item.artworkMrl
        if (!artworkMrl.isNullOrEmpty()) {
            val path = Uri.decode(artworkMrl)
            // Dan (2026-11-23): poza de film inghetata sub REST_THUMB_WIDTH (ex. 80/116 px, ceruta
            // candva de ecranul de playlist) se reface o data, la latimea corecta.
            // Dan (2026-11-23, corectat): FARA stergere - pana vine poza noua, se vede cea veche.
            if (item.type == MediaWrapper.TYPE_VIDEO && item.id > 0L && !isSchemeHttpOrHttps(path)
                    && !danThumbsOnOpen() && imageLongSideOf(path) in 1 until REST_THUMB_WIDTH && danRegeneratedSmall.add(item.id)) {
                danRegenerateSmall(item, width)?.let { return it }
            }
            return readThumb(path, width)
        }

        // If it's an image file, use the file itself as the thumbnail source
        // Dan (2026-09-27): si de pe retea, nu doar local - vezi danNetworkImageThumbnail.
        // Dan (2026-11-23): calea DECODATA (uri.path) - uri.toString() pastra %20 & co., iar pozele
        // cu spatii sau diacritice in nume nu se gaseau pe disc. Latime unica REST_THUMB_WIDTH.
        if (danImageExtension(item.uri) != null) {
            val bitmap = if (item.uri.scheme.isSchemeFile()) item.uri.path?.let { decodeScaled(it, REST_THUMB_WIDTH) }
            else danNetworkImageThumbnail(item, width)
            // Dan (2026-09-27): in memorie sub cheia elementului, exact ca la filme
            // (getVideoThumbnail). Fara asta, la fiecare re-legare a cartonasului cautarea
            // instantanee din loadImage nu gaseste nimic, iar poza - pusa direct pe vedere in
            // modul TV - e stearsa de urmatoarea trecere a legarii de date, care reaplica
            // android:src="@{cover}". Exact "apar si dispar in folder".
            if (bitmap != null)
                BitmapCache.addBitmapToMemCache(getMediaCacheKey(true, item, width.toString()), bitmap)
            return bitmap
        }

        return null
    }

    /**
     * Dan (2026-11-25): preincarcarea in RAM a pozei unui card din file manager, DOAR daca poza exista
     * deja pe disc - nu genereaza nimic (generarea ramane cum e). Pune poza sub cheia caii (ca readThumb)
     * si, daca [cardWidth] > 0, si sub cheia pe care o cauta cardul in loadImage, ca sa apara instant.
     * Intoarce cheile adaugate ACUM (nu cele care existau deja) - ca playerul sa le scoata la iesire.
     */
    @WorkerThread
    fun danPreloadCard(item: MediaWrapper, cardWidth: Int): List<String> {
        if (item.type != MediaWrapper.TYPE_VIDEO) {
            if (org.videolan.tools.DanDiag.FM_THUMB) Log.i("DIAG_FMTHUMB", "preload SARIT (nu e video type=${item.type}) '${item.title}'")
            return emptyList()
        }
        val art = item.artworkMrl
        val path = if (!art.isNullOrEmpty()) Uri.decode(art)
                   else if (item.id > 0L) getMediaThumbnailPath(true, item) else null
        if (path == null || isSchemeHttpOrHttps(path) || !File(path.removeFileScheme()).exists()) {
            if (org.videolan.tools.DanDiag.FM_THUMB) Log.i("DIAG_FMTHUMB", "preload SARIT '${item.title}' id=${item.id} art=${art != null} path=$path")
            return emptyList()
        }
        if (org.videolan.tools.DanDiag.FM_THUMB) Log.i("DIAG_FMTHUMB", "preload OK '${item.title}' id=${item.id} cheie=${path.removeFileScheme()}_${if (cardWidth > 0) cardWidth else REST_THUMB_WIDTH} cheieCard=${getMediaCacheKey(true, item, cardWidth.toString())}")
        val width = if (cardWidth > 0) cardWidth else REST_THUMB_WIDTH
        val added = ArrayList<String>(2)
        val pathKey = path.removeFileScheme() + "_$width"
        val hadPath = BitmapCache.getBitmapFromMemCache(pathKey) != null
        val bitmap = readThumb(path, width) ?: return emptyList()
        if (!hadPath) added.add(pathKey)
        if (cardWidth > 0) getMediaCacheKey(true, item, cardWidth.toString())?.let { cardKey ->
            if (cardKey != pathKey && BitmapCache.getBitmapFromMemCache(cardKey) == null) {
                BitmapCache.addBitmapToMemCache(cardKey, bitmap)
                added.add(cardKey)
            }
        }
        return added
    }

    fun isMediaVideo(item: MediaWrapper) =item.type == MediaWrapper.TYPE_VIDEO && item.artworkMrl.isNullOrEmpty()

    /**
     * Dan (2026-11-24): Setari -> Video -> "Refa miniaturile". Sterge TOATE miniaturile - filme din
     * playlisturi, file manager, biblioteca, History, poze din retea - ca sa se refaca la
     * rezolutiile curente, pe masura ce apar pe ecran. Pozele filmelor le sterge BIBLIOTECA
     * (removeThumbnail / flushUserProvidedThumbnails): doar asa stie ca lipsesc si le reface; un
     * fisier sters "de mana" ar ramane inregistrat ca existent si nu s-ar mai reface niciodata.
     * Doar filme: copertele audio nu se pot reface prin generator (el refuza sunetul).
     * Biblioteca nu are o lista a TUTUROR elementelor (cele adaugate la redare din retea nu apar
     * in getVideos), deci se parcurg id-urile pana dincolo de cel mai mare id cunoscut.
     * History, playlisturile si setarile raman neatinse. Intoarce cate poze de film s-au sters.
     */
    @WorkerThread
    fun danResetAllThumbnails(): Int {
        val ml = Medialibrary.getInstance()
        var removed = 0
        if (ml.isInitiated) {
            var maxKnown = 0L
            fun see(list: Array<MediaWrapper>?) { list?.forEach { if (it.id > maxKnown) maxKnown = it.id } }
            see(ml.history(Medialibrary.HISTORY_TYPE_LOCAL))
            see(ml.videos)
            ml.getPlaylists(org.videolan.medialibrary.interfaces.media.Playlist.Type.All, false)?.forEach { see(it.tracks) }
            var id = 1L
            while (id <= maxKnown + 3000) {
                ml.getMedia(id)?.let { m ->
                    if (m.type == MediaWrapper.TYPE_VIDEO && !m.artworkMrl.isNullOrEmpty()) {
                        m.removeThumbnail()
                        removed++
                    }
                }
                id++
            }
            ml.flushUserProvidedThumbnails()
        }
        // Copiile proprii ale filmelor locale: DOAR fisierele "<id>.jpg" din medialib, nu subfolderul
        // bibliotecii si nimic altceva.
        if (appDir == null) appDir = AppContextProvider.appContext.getExternalFilesDir(null)
        appDir?.let { File(it, MEDIALIB_FOLDER_NAME.trimStart('/')) }?.listFiles()
                ?.filter { it.isFile && it.name.matches(Regex("\\d+\\.jpg")) }?.forEach { it.delete() }
        val ctx = AppContextProvider.appContext
        File(ctx.cacheDir, "dan_img_thumbs").deleteRecursively()
        danStreamTriedDir().deleteRecursively()   // Dan (2026-12-25)
        ctx.filesDir.listFiles()?.filter { it.isDirectory && (it.name.startsWith("dan_history_thumbs_") || it.name == "dan_isolated_playlists_thumbs") }
                ?.forEach { it.deleteRecursively() }
        danRegeneratedSmall.clear()
        // Dan (2026-11-27): copertele audio se refac si ele (generatorul audio reia piesele).
        danAudioCoversSaved.clear()
        danAudioScanTried.clear()
        danNoRegen.clear()
        danBlackFixTried.clear()
        danNetworkImageFailures.clear()
        EventTools.getInstance().clearAllThumbnailFailures()
        BitmapCache.clear()
        DanHistoryThumbs.clearMemory()
        return removed
    }

    /* Dan (2026-11-24): Setari -> Video -> "Miniaturi la deschidere". Pornita: ecranele programului
     * (file manager, playlist) NU mai fac miniaturi la rasfoire - doar le afiseaza pe cele existente;
     * miniatura unui film se face cand e REDAT, imediat (danThumbnailOnOpen). Generatoarele raman
     * aceleasi: local - cadrul Android, retea - biblioteca la 40%. */
    private fun danThumbsOnOpen() = Settings.getInstance(AppContextProvider.appContext).getBoolean(KEY_DAN_THUMBS_ON_OPEN, true)

    /** true cat playerul pe tot ecranul a pus fundalul bibliotecii pe pauza (VideoPlayerActivity). */
    @Volatile var danPlayerPausedBackground = false
    private val danOnOpenWaiting = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /**
     * Miniatura filmului care tocmai a pornit, imediat. Local: cadrul Android, pe loc. Retea:
     * generatorul bibliotecii - care sta pe pauza cat playerul e pe tot ecranul - e lasat sa lucreze
     * pentru aceasta cerere si pus la loc pe pauza cand e gata (sau dupa 60 s, ca siguranta).
     */
    @WorkerThread
    /** Dan (2026-11-27): DIAG_ART - fisier audio dupa extensie (doar pentru log). */
    fun danIsAudioName(item: MediaWrapper?): Boolean {
        val n = item?.uri?.lastPathSegment?.lowercase() ?: item?.title?.lowercase() ?: return false
        return n.substringAfterLast('.', "") in setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "ape", "mka")
    }

    /**
     * Dan (2026-11-27): coperta unei piese audio gasita la REDARE (VLC o scrie in .cache/art) se
     * salveaza ca miniatura piesei in biblioteca - exact mecanismul de la filme (copie proprie
     * <id>.jpg + setThumbnail). Fara asta coperta traia doar in obiectul din lista de redare:
     * History si file managerul (care citesc din biblioteca) aratau cartonasul generic, iar
     * fisierele de pe server (neindexate) nu primeau niciodata coperta in biblioteca.
     * Nu inlocuieste o poza buna deja existenta in biblioteca.
     */
    /** Dan (2026-11-27): copertele audio salvate in sesiunea asta (id -> copia proprie). */
    private val danAudioCoversSaved = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** Coperta salvata la redare pentru o piesa al carei obiect (din lista) e de dinainte - altfel null. */
    fun danSavedAudioCover(item: MediaWrapper): String? =
            if (item.id > 0L && item.type == MediaWrapper.TYPE_AUDIO) danAudioCoversSaved[item.id] else null

    @WorkerThread
    suspend fun danSaveAudioCover(playing: MediaWrapper) {
        if (playing.type != MediaWrapper.TYPE_AUDIO) return
        danSaveAudioCoverFrom(playing.uri, playing.artworkMrl)
    }

    /**
     * Dan (2026-11-27): generatorul AUDIO al sistemului universal de miniaturi - pereche cu cel de
     * filme, aceleasi reguli: cu "Miniaturi la deschidere" DEBIFAT, cardul unei piese fara coperta
     * (playlist, file manager, History) cere coperta cand apare pe ecran. VLC citeste doar etichetele
     * fisierului (fara redare, merge si pe server), coperta incorporata se salveaza exact ca la
     * redare (danSaveAudioCoverFrom). Una cate una, la coada; o piesa incercata nu se reia in
     * sesiunea curenta (fara coperta in fisier = ramane cartonasul generic).
     * Cu bifa BIFATA coperta vine doar la redare - ca la filme.
     */
    private val danAudioScanTried: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val danAudioScanLock = kotlinx.coroutines.sync.Mutex()

    /** Piesa audio a carei coperta e inregistrata, dar fisierul ei nu mai exista (ex. dupa "Sterge miniaturile"). */
    fun danAudioArtMissing(item: MediaWrapper): Boolean {
        if (item.type != MediaWrapper.TYPE_AUDIO) return false
        val art = item.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() } ?: return false
        return !isSchemeHttpOrHttps(art) && !art.contains("://") && !File(art).exists()
    }

    fun danRequestAudioCover(item: MediaWrapper) {
        if (item.type != MediaWrapper.TYPE_AUDIO || item.id <= 0L || danThumbsOnOpen()) return
        if (danAudioCoversSaved.containsKey(item.id) || !danAudioScanTried.add(item.id)) return
        org.videolan.tools.AppScope.launch(Dispatchers.IO) {
            danAudioScanLock.withLock { danScanAudioCover(item) }
        }
    }

    private suspend fun kotlinx.coroutines.sync.Mutex.withLock(block: suspend () -> Unit) {
        lock(); try { block() } finally { unlock() }
    }

    private suspend fun danScanAudioCover(item: MediaWrapper) {
        val uri = item.uri ?: return
        val media = org.videolan.libvlc.Media(VLCInstance.getInstance(AppContextProvider.appContext), uri)
        try {
            val parsed = kotlinx.coroutines.withTimeoutOrNull(20_000L) {
                kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
                    media.setEventListener { event ->
                        if (event.type == org.videolan.libvlc.interfaces.IMedia.Event.ParsedChanged && cont.isActive)
                            cont.resumeWith(Result.success(event.parsedStatus == org.videolan.libvlc.interfaces.IMedia.ParsedStatus.Done))
                    }
                    val flags = org.videolan.libvlc.interfaces.IMedia.Parse.ParseNetwork or org.videolan.libvlc.interfaces.IMedia.Parse.FetchLocal
                    if (!media.parseAsync(flags, 15_000) && cont.isActive) cont.resumeWith(Result.success(false))
                }
            } ?: false
            media.setEventListener(null)
            val art = if (parsed) media.getMeta(org.videolan.libvlc.interfaces.IMedia.Meta.ArtworkURL) else null
            if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "SCAN AUDIO '${item.title}' id=${item.id} parsat=$parsed art=$art")
            if (!art.isNullOrEmpty()) danSaveAudioCoverFrom(uri, art)
        } catch (e: Exception) {
        } finally {
            media.setEventListener(null)
            media.release()
        }
    }

    @WorkerThread
    private suspend fun danSaveAudioCoverFrom(uri: Uri?, artMrl: String?) {
        if (uri == null || artMrl.isNullOrEmpty()) return
        val artPath = Uri.decode(artMrl).removeFileScheme()
        if (isSchemeHttpOrHttps(artPath) || !File(artPath).exists()) return
        // Piesa redata prima data intra in biblioteca abia dupa pornire - cel mult 5 s.
        var mw: MediaWrapper? = Medialibrary.getInstance().getMedia(uri)
        var tries = 0
        while ((mw == null || mw.id <= 0L) && tries < 10) {
            kotlinx.coroutines.delay(500)
            mw = Medialibrary.getInstance().getMedia(uri)
            tries++
        }
        val ml = mw?.takeIf { it.id > 0L } ?: return
        val own = ownVideoThumbPath(ml) ?: return
        val current = ml.artworkMrl?.takeIf { it.isNotEmpty() }?.let { Uri.decode(it).removeFileScheme() }
        if (current != null && current != artPath && File(current).exists() && File(current).length() > 0L) {
            if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "SALVARE COPERTA '${ml.title}' id=${ml.id}: biblioteca are deja poza $current - nimic")
            // obiectul vechi din lista (fara coperta) o ia pe cea din biblioteca
            danAudioCoversSaved[ml.id] = current
            EventTools.getInstance().thumbReady.postValue(ml)
            return
        }
        val saved = try {
            File(own).parentFile?.mkdirs()
            File(artPath).copyTo(File(own), overwrite = true)
            true
        } catch (e: Exception) { false }
        if (!saved) return
        BitmapCache.removeByPrefix(own)
        ml.setThumbnail(own)
        EventTools.getInstance().clearThumbnailFailed(ml.id)
        // Cardurile vizibile afla imediat: acelasi semnal ca o poza facuta de biblioteca; obiectele
        // vechi din liste (coperta goala) o gasesc prin danSavedAudioCover.
        danAudioCoversSaved[ml.id] = own
        EventTools.getInstance().thumbReady.postValue(ml)
        if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "SALVARE COPERTA '${ml.title}' id=${ml.id}: $artPath -> $own (era: $current)")
    }

    suspend fun danThumbnailOnOpen(started: MediaWrapper) {
        if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART",
                "DESCHIDERE (miniaturi la deschidere) '${started.title}' id=${started.id} tip=${started.type} art=${started.artworkMrl} " +
                "activ=${danThumbsOnOpen()} -> ${if (started.type != MediaWrapper.TYPE_VIDEO) "iese (nu e film)" else "CONTINUA CA FILM"}")
        // Dan (2026-11-27): ruleaza si cu bifa DEBIFATA - orice film deschis (manual, "next", avans
        // singur) primeste poza imediat, in fata cozii. Bifa decide doar daca se fac poze si la rasfoire.
        if (started.type != MediaWrapper.TYPE_VIDEO) return
        // Un film redat PRIMA data intra in biblioteca abia dupa pornire (savePlaycount) - se
        // asteapta cel mult 5 s sa primeasca loc, altfel miniatura n-ar avea unde fi salvata.
        var mw: MediaWrapper = started
        var tries = 0
        while (mw.id <= 0L && tries < 10) {
            kotlinx.coroutines.delay(500)
            Medialibrary.getInstance().getMedia(started.uri)?.let { if (it.id > 0L) mw = it }
            tries++
        }
        if (mw.id <= 0L) return
        // Dan (2026-12-10, plan Carduri-History): "a intrat in History -> poza acum" - poza History (latimea
        // cardului mare) se face ACUM, la pornire, nu cand apare cardul; poza mica a restului programului
        // vine din ea. Drumul unic: DanHistoryThumbs.ensureNow.
        // poza mica existenta neagra -> se repara si acum (carduri negre, 27.11), inainte de drumul History
        if (!mw.artworkMrl.isNullOrEmpty()) danArtPath(mw)?.let { decodeScaled(it, 160) }?.let { danFixIfBlack(mw, it) }
        if (DanHistoryThumbs.ensureNow(mw)) return
        if (!mw.artworkMrl.isNullOrEmpty()) {
            // Dan (2026-11-27): poza existenta neagra -> se repara la deschidere (carduri negre)
            danArtPath(mw)?.let { decodeScaled(it, 160) }?.let { danFixIfBlack(mw, it) }
            return
        }
        val own = ownVideoThumbPath(mw)
        if (own != null && File(own).exists()) return
        val path = mw.uri?.path
        if (mw.uri?.scheme.isSchemeFile() && path != null) {
            val bitmap = localVideoFrame(path, REST_THUMB_WIDTH)
            if (bitmap != null && own != null && BitmapUtil.saveOnDisk(bitmap, own)) {
                BitmapCache.removeByPrefix(own)
                mw.setThumbnail(own)
                return
            }
        }
        if (EventTools.getInstance().isThumbnailFailedRecently(mw.id)) return
        if (org.videolan.tools.DanDiag.ART) Log.i("DIAG_ART", "DESCHIDERE cere poza bibliotecii '${mw.title}' id=${mw.id} fundalPauza=$danPlayerPausedBackground")
        danOnOpenWaiting[mw.id] = SystemClock.elapsedRealtime()
        if (danPlayerPausedBackground) Medialibrary.getInstance().resumeBackgroundOperations()
        danRequestLibraryThumb(mw, REST_THUMB_WIDTH, urgent = true)
        val id = mw.id
        org.videolan.tools.AppScope.launch { kotlinx.coroutines.delay(60_000L); danOnOpenDone(id) }
    }

    /** Dan (2026-12-10): cerere bibliotecii pentru poza History a unui film din retea, ACUM - in fata cozii si
     *  si cat playerul e pe tot ecranul (fundalul e pornit doar pentru ea, ca la "la deschidere"). */
    fun danRequestHistoryNow(mw: MediaWrapper, width: Int) {
        danOnOpenWaiting[mw.id] = SystemClock.elapsedRealtime()
        if (danPlayerPausedBackground) Medialibrary.getInstance().resumeBackgroundOperations()
        danRequestLibraryThumb(mw, width, urgent = true, history = true)
        val id = mw.id
        org.videolan.tools.AppScope.launch { kotlinx.coroutines.delay(60_000L); danOnOpenDone(id) }
    }

    /** Dan (2026-12-10): poza mica proprie a unui film LOCAL, din poza History (fara a doua generare). */
    @WorkerThread
    fun danSaveSmallFrom(mw: MediaWrapper, history: Bitmap) {
        val own = ownVideoThumbPath(mw) ?: return
        val w = REST_THUMB_WIDTH
        val small = if (history.width > w) Bitmap.createScaledBitmap(history, w, (history.height.toLong() * w / history.width).toInt().coerceAtLeast(1), true) else history
        if (!BitmapUtil.saveOnDisk(small, own)) return
        BitmapCache.removeByPrefix(own)
        mw.artworkMrl?.takeIf { it.isNotEmpty() }?.let { BitmapCache.removeByPrefix(Uri.decode(it).removeFileScheme()) }
        mw.setThumbnail(own)
        EventTools.getInstance().thumbReady.postValue(mw)
    }

    /*
     * Dan (2026-12-10): "Refacere miniaturi" cu ALEGERE - poza actuala + momentele 15/25/30/40/50/60/80/90% la latimea History, pe rand,
     * catre [onEach] (pe firul IO). Local: cadrele Android. Retea (si local HDR): biblioteca VLC, cate o cerere pe
     * moment; fiecare rezultat se copiaza deoparte si NU se anunta. La final poza bibliotecii de dinainte e pusa la
     * loc (alegerea o inlocuieste abia cand Dan alege - DanHistoryThumbs.applyChosen).
     */
    private val danCandWait = java.util.concurrent.ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<String?>>()
    private val DAN_CAND_POSITIONS = floatArrayOf(0.15f, 0.25f, 0.30f, 0.40f, 0.50f, 0.60f, 0.80f, 0.90f)
    private val danCandStopIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Dan a ales deja un cadru - nu se mai cer altele (cel in curs se termina). */
    fun danCandStop(id: Long) { danCandStopIds.add(id) }

    @WorkerThread
    suspend fun danThumbCandidates(media: MediaWrapper, width: Int, onEach: (Bitmap) -> Unit) {
        val id = media.id
        if (id <= 0L) return
        val path = media.uri?.path
        if (media.uri?.scheme.isSchemeFile() && path != null && !danLocalIsHdr(path)) {
            val mmr = android.media.MediaMetadataRetriever()
            try {
                val frames: List<Bitmap> = synchronized(lock) {
                    mmr.setDataSource(path)
                    val durMs = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (durMs <= 0L) emptyList() else DAN_CAND_POSITIONS.toList().mapNotNull { pos: Float ->
                        mmr.getFrameAtTime((durMs * pos).toLong() * 1000L, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { raw: Bitmap ->
                            if (raw.width > width) Bitmap.createScaledBitmap(raw, width, (raw.height.toLong() * width / raw.width).toInt().coerceAtLeast(1), true).also { if (it !== raw) raw.recycle() } else raw
                        }
                    }
                }
                frames.forEach { onEach(it) }
                if (frames.isNotEmpty()) return
            } catch (e: Exception) {
            } finally {
                try { mmr.release() } catch (e: Exception) {}
            }
            // Dan (2026-12-13): Android n-a scos niciun cadru (ex. OGM local - MediaMetadataRetriever nu-l stie) ->
            // cadrele se cer motorului playerului (VLC), ca la filmele din retea. Inainte se oprea aici: "Refacere
            // miniaturi" nu facea nimic la fisierele locale pe care Android nu le citeste.
        }
        danInstallHook()
        danCandStopIds.remove(id)
        val dir = File(AppContextProvider.appContext.cacheDir, "dan_cand").also { it.mkdirs() }
        val origArt = danArtPath(media)?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        val backup = origArt?.let { o -> File(dir, "${id}_orig.jpg").also { try { o.copyTo(it, overwrite = true) } catch (e: Exception) {} } }
        try {
            for ((i, pos) in DAN_CAND_POSITIONS.withIndex()) {
                if (danCandStopIds.remove(id)) break
                val d = kotlinx.coroutines.CompletableDeferred<String?>()
                danCandWait[id] = d
                media.requestThumbnail(width, 10f + pos)   // urgent
                val art = kotlinx.coroutines.withTimeoutOrNull(45_000L) { d.await() }
                danCandWait.remove(id)
                if (art == null || !File(art).exists()) continue
                val copy = File(dir, "${id}_$i.jpg")
                try { File(art).copyTo(copy, overwrite = true) } catch (e: Exception) { continue }
                decodeScaled(copy.absolutePath, width)?.let { onEach(it) }
            }
        } finally {
            danCandWait.remove(id)
            // poza de dinainte inapoi (fisierul bibliotecii e acelasi loc)
            val now = danArtPath(Medialibrary.getInstance().getMedia(id) ?: media)
            if (backup != null && backup.exists() && now != null) {
                try { backup.copyTo(File(now), overwrite = true) } catch (e: Exception) {}
                BitmapCache.removeByPrefix(now)
            }
            backup?.delete()
        }
    }

    /*
     * Dan (2026-12-25): POZA AUTOMATA A UNUI CANAL (stream) - drum separat de al filmelor (danThumbnailOnOpen cere TYPE_VIDEO).
     * Chemat din PlaylistManager dupa ce canalul are imagine de ~10 s. UN SINGUR cadru, prin biblioteca (deschide sursa inca o
     * data, ca "Refacere miniaturi"), fara reincercari: esec sau cadru negru -> semn pe disc, nu se mai cere automat (manual
     * merge). O poza existenta nu se atinge. Semnele se sterg la "Refa miniaturile".
     */
    private fun danStreamTriedDir() = File(AppContextProvider.appContext.filesDir, "dan_stream_thumb_tried")

    fun danStreamThumbWanted(media: MediaWrapper): Boolean =
            media.type != MediaWrapper.TYPE_VIDEO && media.type != MediaWrapper.TYPE_AUDIO && media.type != MediaWrapper.TYPE_DIR
                    && media.uri?.scheme?.lowercase() in org.videolan.vlc.gui.helpers.DAN_STREAM_SCHEMES

    @WorkerThread
    suspend fun danStreamThumbnail(started: MediaWrapper) {
        val uri = started.uri ?: return
        val ml = Medialibrary.getInstance()
        val mw = ml.getMedia(uri)?.takeIf { it.id > 0L } ?: return
        val id = mw.id
        if (!mw.artworkMrl.isNullOrEmpty() || DanHistoryThumbs.currentPicture(mw) != null) return
        val tried = File(danStreamTriedDir(), Integer.toHexString(uri.toString().hashCode()))
        if (tried.exists() || danCandWait.containsKey(id)) return
        danInstallHook()
        val d = kotlinx.coroutines.CompletableDeferred<String?>()
        danCandWait[id] = d
        danOnOpenWaiting[id] = SystemClock.elapsedRealtime()
        if (danPlayerPausedBackground) ml.resumeBackgroundOperations()
        val width = DanHistoryThumbs.width()
        val art = try {
            tried.parentFile?.mkdirs()
            tried.createNewFile()
            mw.requestThumbnail(width, 10f + DAN_CAND_POSITIONS[0])   // urgent
            kotlinx.coroutines.withTimeoutOrNull(45_000L) { d.await() }
        } catch (e: java.io.IOException) { null } finally {
            danCandWait.remove(id, d)
            danOnOpenDone(id)
        }
        val bitmap = art?.let { decodeScaled(it, width) }
        val black = bitmap != null && danIsBlack(bitmap)
        Log.i(TAG, "Poza automata canal id=$id: ${if (bitmap == null) "fara cadru" else if (black) "cadru negru" else "gata ${bitmap.width}x${bitmap.height}"}")
        val fresh = ml.getMedia(id) ?: return
        if (bitmap == null) return
        if (black) { fresh.removeThumbnail(); return }
        tried.delete()
        DanHistoryThumbs.applyChosen(fresh, bitmap)
    }

    /** Dan (2026-12-10): "Refacere miniaturi" - starea de sesiune a filmului se uita (negru, esecuri, refaceri). */
    fun danForgetMedia(id: Long) {
        danNoRegen.remove(id)
        danBlackFixTried.remove(id)
        danRegeneratedSmall.remove(id)
        danLibPending.remove(id)
        EventTools.getInstance().clearThumbnailFailed(id)
    }

    /** Cererea "la deschidere" s-a terminat - fundalul revine pe pauza daca playerul e inca pe ecran. */
    fun danOnOpenDone(id: Long) {
        if (danOnOpenWaiting.remove(id) == null) return
        if (danOnOpenWaiting.isEmpty() && danPlayerPausedBackground) Medialibrary.getInstance().pauseBackgroundOperations()
    }

    /** Dan (2026-11-23): copia PROPRIE a pozei unui film local (<extFiles>/medialib/<id>.jpg). */
    private fun ownVideoThumbPath(media: MediaWrapper): String? {
        if (media.id <= 0L) return null
        if (appDir == null) appDir = AppContextProvider.appContext.getExternalFilesDir(null)
        val dir = appDir?.takeIf { it.exists() } ?: return null
        return dir.absolutePath + MEDIALIB_FOLDER_NAME + "/" + media.id + ".jpg"
    }

    /**
     * Dan (2026-09-28): Reset complet pe film - sterge copia PROPRIE a miniaturii (fisierul
     * <id>.jpg salvat de getVideoThumbnail + toate latimile din memorie). removeThumbnail() din
     * biblioteca nu le atinge, de aceea poza ramanea dupa Reset.
     */
    @WorkerThread
    fun removeAppThumbnail(media: MediaWrapper) {
        if (media.id == 0L) return
        media.artworkMrl?.takeIf { it.isNotEmpty() }?.let { BitmapCache.removeByPrefix(it) }
        if (appDir == null) appDir = AppContextProvider.appContext.getExternalFilesDir(null)
        val dir = appDir?.takeIf { it.exists() } ?: return
        val path = dir.absolutePath + MEDIALIB_FOLDER_NAME + "/" + media.id + ".jpg"
        File(path).delete()
        BitmapCache.removeByPrefix(path)
        // Dan (2026-11-23): si poza proprie din randul History.
        DanHistoryThumbs.removeMedia(media.id)
    }

    private fun getMediaThumbnailPath(isMedia: Boolean, item: MediaLibraryItem): String? {
        if (isMedia && isMediaVideo(item as MediaWrapper)) {
            if (item.id == 0L) return item.uri.toString()
            if (appDir == null) appDir = AppContextProvider.appContext.getExternalFilesDir(null)
            val hasCache = appDir != null && appDir!!.exists()
            if (hasCache && cacheDir == null) cacheDir = appDir!!.absolutePath + MEDIALIB_FOLDER_NAME
            return if (hasCache) StringBuilder(cacheDir!!).append('/').append(item.id).append(".jpg").toString() else null
        }
        // Dan (2026-09-27): o poza nu are artworkMrl, deci cheia iesea sirul "null_<latime>" -
        // ACEEASI pentru toate pozele si, cand folderul extern lipseste, si pentru filme (linia
        // de mai sus intoarce null si atunci). De acolo cartonasele amestecate in History: poza
        // citea din memorie miniatura unui film, fiindca impart aceeasi cheie.
        // Calea pozei e unica - exact solutia folosita mai sus pentru filmele neindexate.
        val artwork = item.artworkMrl
        if (artwork.isNullOrEmpty()) {
            val media = item as? MediaWrapper
            if (media != null && danImageExtension(media.uri) != null) return media.uri.toString()
        }
        return artwork
    }

    fun getMediaCacheKey(isMedia: Boolean, item: MediaLibraryItem, width: String = "") = if (width.isEmpty()) getMediaThumbnailPath(isMedia, item) else "${getMediaThumbnailPath(isMedia, item)}_$width"

    @WorkerThread
    fun getVideoThumbnail(media: MediaWrapper, width: Int): Bitmap? {
        val filePath = media.uri.path ?: return null
        if (appDir == null) appDir = AppContextProvider.appContext.getExternalFilesDir(null)
        val hasCache = appDir?.exists() == true
        val thumbPath = getMediaThumbnailPath(true, media) ?: return null
        val cacheBM = if (hasCache) BitmapCache.getBitmapFromMemCache(getMediaCacheKey(true, media, width.toString())) else null
        if (cacheBM != null) return cacheBM
        if (hasCache && File(thumbPath).exists()) {
            // Dan (2026-11-23): copia proprie inghetata sub REST_THUMB_WIDTH se reface o data, FARA
            // stergere - daca refacerea nu reuseste pe loc, se arata in continuare cea veche.
            if (media.id > 0L && !danThumbsOnOpen() && imageLongSideOf(thumbPath) in 1 until REST_THUMB_WIDTH && danRegeneratedSmall.add(media.id))
                danRegenerateSmall(media, width)?.let { return it }
            return readThumb(thumbPath, width).also { if (!danThumbsOnOpen()) danFixIfBlack(media, it) }
        }
        if (media.isThumbnailGenerated) return null
        // Dan: generarea a esuat deja pentru piesa asta in sesiunea curenta -> nu re-cere (altfel
        // "scaneaza la infinit": nativul nu are nicio garda pe Failure, doar pe Missing, deci fara
        // aceasta memorie a rezultatelor fiecare bind reintra pe requestThumbnail).
        // Dan (2026-11-23): blocajul expira dupa 5 minute, nu mai tine pana la repornire.
        if (media.id != 0L && EventTools.getInstance().isThumbnailFailedRecently(media.id)) return null
        // Dan (2026-11-23): o singura latime pentru ecranele programului (REST_THUMB_WIDTH);
        // cererile de sistem (>= 500) raman pe latimea lor.
        val generateWidth = genWidth(width)
        // Dan (2026-11-23): obiectul din lista ecranului poate fi de DINAINTEA pozei (ecranul de
        // playlist isi tine lista); biblioteca poate avea deja poza - se citeste de acolo, in loc sa
        // ramana pictograma generica pana la iesirea din ecran.
        if (media.id > 0L && !media.uri.scheme.isSchemeFile()) {
            Medialibrary.getInstance().getMedia(media.id)?.artworkMrl?.takeIf { it.isNotEmpty() }?.let { art ->
                media.artworkURL = art
                return readThumb(Uri.decode(art), width).also { if (!danThumbsOnOpen()) danFixIfBlack(media, it) }
            }
        }
        // Dan (2026-11-24): "Miniaturi la deschidere" - ecranele programului nu mai genereaza la rasfoire
        // (miniatura se face la redare, danThumbnailOnOpen); cererile de sistem (>= 500) raman ca inainte.
        if (width < SYSTEM_REQUEST_MIN_WIDTH && danThumbsOnOpen()) return null
        val bitmap = if (media.uri.scheme.isSchemeFile()) localVideoFrame(filePath, generateWidth) else null
        if (bitmap != null) {
            BitmapCache.addBitmapToMemCache(getMediaCacheKey(true, media, width.toString()), bitmap)
            if (hasCache) {
                media.setThumbnail(thumbPath)
                if (media.id > 0) {
                    BitmapUtil.saveOnDisk(bitmap, thumbPath)
                    media.artworkURL = thumbPath
                }
            }
        } else if (media.id != 0L) {
            danRequestLibraryThumb(media, generateWidth)
        }
        return bitmap
    }

    suspend fun getPlaylistOrGenreImage(key: String, mediaList: List<MediaWrapper>, width: Int, iconAddition: Bitmap? = null): Bitmap? {
        // to force the thumbnail regeneration on change, we append the ids of the media that will be used to the cache key
        val saltedKey = key + getArtworkListForPlaylistOrGenre(mediaList).joinToString("_", ":") { it.id.toString() }
        if (BuildConfig.DEBUG) Log.d(this::class.java.simpleName, "Salted key from $key is $saltedKey")
        return (BitmapCache.getBitmapFromMemCache(saltedKey) ?: composePlaylistOrGenreImage(mediaList, width, iconAddition))?.also {
            BitmapCache.addBitmapToMemCache(saltedKey, it)
        }
    }

    /**
     * Retrieve the images to be used for the playlist/genre's thumbnail
     * @param mediaList the media list for the playlist or genre
     * @return a sanitied list of media to be used for the playlist thumbnail composition
     */
    private fun getArtworkListForPlaylistOrGenre(mediaList: List<MediaWrapper>):ArrayList<MediaWrapper> {
        if (mediaList.isEmpty()) return arrayListOf()
        val url = mediaList[0].artworkURL
        val isAllSameImage = !mediaList.any { it.artworkURL != url }
        if (isAllSameImage) return arrayListOf(mediaList[0])
        val artworks = ArrayList<MediaWrapper>()
        for (mediaWrapper in mediaList) {

            val artworkAlreadyHere = artworks.any { it.artworkURL == mediaWrapper.artworkURL }

            if (!artworkAlreadyHere && !mediaWrapper.artworkURL.isNullOrBlank()) {
                artworks.add(mediaWrapper)
            }
            if (artworks.size > 3) {
                break
            }
        }

        if (artworks.size == 2) {
            artworks.add(artworks[1])
            artworks.add(artworks[0])
        } else if (artworks.size == 3) {
            artworks.add(artworks[0])
        }
        return artworks
    }

    /**
     * Compose 1 image from tracks of a Playlist or a genre
     * @param mediaList The track list of the playlist or genre
     * @return a Bitmap object
     */
    private suspend fun composePlaylistOrGenreImage(mediaList: List<MediaWrapper>, width: Int, iconAddition: Bitmap?): Bitmap? {
        val artworks = getArtworkListForPlaylistOrGenre(mediaList)
        if (artworks.isEmpty()) return null

        val sameImage = if (artworks.size == 1) obtainBitmap(artworks[0], width)
                ?: return null else null

        val cs = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888)
        val comboImage = Canvas(cs)

        if (sameImage != null) {
            /* Scale the cover art, as obtainBitmap may return a larger or smaller image size */
            comboImage.drawBitmap(sameImage, Rect(0, 0, sameImage.width, sameImage.height), Rect(0, 0, width, width), null)
        } else {
            val images = ArrayList<Bitmap>(4)
            artworks.forEach {
                val image = obtainBitmap(it, width / 2)
                if (image != null) {
                    images.add(image)
                }
                if (images.size >= 4) {
                    return@forEach
                }

            }


            for (i in 0..3) {
                if (images.size < i + 1) {
                    images.add(UiTools.getDefaultAudioDrawable(AppContextProvider.appContext).bitmap)
                    /* Place the first image on the diagonal */
                    if (images.size == 3) {
                        images.add(images[0])
                    }
                }
            }

            comboImage.drawBitmap(images[0], Rect(0, 0, images[0].width, images[0].height), Rect(0, 0, width / 2, width / 2), null)
            comboImage.drawBitmap(images[1], Rect(0, 0, images[1].width, images[1].height), Rect(width / 2, 0, width, width / 2), null)
            comboImage.drawBitmap(images[2], Rect(0, 0, images[2].width, images[2].height), Rect(0, width / 2, width / 2, width), null)
            comboImage.drawBitmap(images[3], Rect(0, 0, images[3].width, images[3].height), Rect(width / 2, width / 2, width, width), null)
        }

        iconAddition?.let {
            comboImage.drawBitmap(iconAddition, (comboImage.width.toFloat() - iconAddition.width) / 2, (comboImage.height.toFloat() - iconAddition.height) / 2, null)
        }

        return cs
    }

    suspend fun obtainBitmap(item: MediaLibraryItem, width: Int) = withContext(Dispatchers.IO) {
        when (item) {
            is MediaWrapper -> getMediaThumbnail(item, width)
            is Folder -> getFolderThumbnail(item, width)
            is VideoGroup -> getVideoGroupThumbnail(item, width)
            else -> readCoverBitmap(Uri.decode(item.artworkMrl), width)
        }
    }


    @WorkerThread
    fun getComposedImage(key: String, mediaList: List<MediaWrapper>, width: Int): Bitmap? {
        var composedImage = BitmapCache.getBitmapFromMemCache(key)
        if (composedImage == null) {
            composedImage = composeImage(mediaList, width)
            if (composedImage != null) BitmapCache.addBitmapToMemCache(key, composedImage)
        }
        return composedImage
    }

    /**
     * Compose 1 image from combined media thumbnails
     * @param mediaList The media list from which will extract thumbnails
     * @return a Bitmap object
     */
    private fun composeImage(mediaList: List<MediaWrapper>, imageWidth: Int): Bitmap? {
        val sourcesImages = arrayOfNulls<Bitmap>(min(MAX_IMAGES, mediaList.size))
        var count = 0
        var minWidth = Integer.MAX_VALUE
        var minHeight = Integer.MAX_VALUE
        for (media in mediaList) {
            val bm = getVideoThumbnail(media, imageWidth)
            if (bm != null) {
                val width = bm.width
                val height = bm.height
                sourcesImages[count++] = bm
                minWidth = min(minWidth, width)
                minHeight = min(minHeight, height)
                if (count == MAX_IMAGES) break
            }
        }
        if (count == 0) return null

        return if (count == 1) sourcesImages[0] else composeCanvas(sourcesImages.filterNotNull().toTypedArray(), count, minWidth, minHeight)
    }

    private fun composeCanvas(sourcesImages: Array<Bitmap>, count: Int, minWidth: Int, minHeight: Int): Bitmap {
        val overlayWidth: Int
        val overlayHeight: Int
        when (count) {
            4 -> {
                overlayWidth = 2 * minWidth
                overlayHeight = 2 * minHeight
            }
            else -> {
                overlayWidth = minWidth
                overlayHeight = minHeight
            }
        }
        val bmOverlay = Bitmap.createBitmap(overlayWidth, overlayHeight, sourcesImages[0].config!!)

        val canvas = Canvas(bmOverlay)
        when (count) {
            2 -> {
                for (i in 0 until count)
                    sourcesImages[i] = BitmapUtil.centerCrop(sourcesImages[i], minWidth / 2, minHeight)
                canvas.drawBitmap(sourcesImages[0], 0f, 0f, null)
                canvas.drawBitmap(sourcesImages[1], (minWidth / 2).toFloat(), 0f, null)
            }
            3 -> {
                sourcesImages[0] = BitmapUtil.centerCrop(sourcesImages[0], minWidth / 2, minHeight / 2)
                sourcesImages[1] = BitmapUtil.centerCrop(sourcesImages[1], minWidth / 2, minHeight / 2)
                sourcesImages[2] = BitmapUtil.centerCrop(sourcesImages[2], minWidth, minHeight / 2)
                canvas.drawBitmap(sourcesImages[0], 0f, 0f, null)
                canvas.drawBitmap(sourcesImages[1], (minWidth / 2).toFloat(), 0f, null)
                canvas.drawBitmap(sourcesImages[2], 0f, (minHeight / 2).toFloat(), null)
            }
            4 -> {
                for (i in 0 until count)
                    sourcesImages[i] = BitmapUtil.centerCrop(sourcesImages[i], minWidth, minHeight)
                canvas.drawBitmap(sourcesImages[0], 0f, 0f, null)
                canvas.drawBitmap(sourcesImages[1], minWidth.toFloat(), 0f, null)
                canvas.drawBitmap(sourcesImages[2], 0f, minHeight.toFloat(), null)
                canvas.drawBitmap(sourcesImages[3], minWidth.toFloat(), minHeight.toFloat(), null)
            }
        }
        return bmOverlay
    }
}
