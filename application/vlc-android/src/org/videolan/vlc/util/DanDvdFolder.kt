package org.videolan.vlc.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.MediaBrowser
import org.videolan.resources.VLCInstance
import org.videolan.tools.Settings
import kotlin.coroutines.resume

/**
 * Dan (2026-12-19): "Deschide ca DVD" (apasare lunga pe un folder, file manager).
 *
 * Recunoastere DVD - doua forme: (1) folderul filmului cu subfolderul VIDEO_TS (de obicei si AUDIO_TS);
 * (2) folderul filmului cu fisierele DVD direct in el. Fisierele DVD (VIDEO_TS / VTS_xx_n .IFO .BUP .VOB) si folderele
 * VIDEO_TS / AUDIO_TS nu se numara; orice altceva (coperta, .nfo, subtitrare, alte foldere) e STRAIN - peste MAX_EXTRA
 * straini (folder + VIDEO_TS la un loc) nu e DVD, iar listarea se opreste imediat (un folder mare nu e citit pana la capat).
 * Trebuie sa existe VTS_xx_1.VOB. Filmul = titlul cu cele mai multe bucati.
 *
 * Se deschide prima bucata, iar PlaylistManager ii lipeste restul (input-list) - DOAR pentru adresele deschise prin
 * aceasta optiune (memorate aici, in setarile programului, impreuna cu titlul = numele folderului si subtitrarea cu numele
 * folderului, daca exista). Biblioteca / titlul salvat al fisierului nu se ating.
 */
object DanDvdFolder {

    private val VTS = Regex("^VTS_(\\d\\d)_([1-9])\\.VOB$", RegexOption.IGNORE_CASE)
    private val DVD_FILE = Regex("^(VIDEO_TS|VTS_\\d\\d_\\d)\\.(IFO|BUP|VOB)$", RegexOption.IGNORE_CASE)
    private val DVD_DIR = Regex("^(VIDEO_TS|AUDIO_TS)$", RegexOption.IGNORE_CASE)
    private val SUB_EXT = setOf("srt", "ass", "ssa", "sub", "vtt", "smi", "txt")
    private const val MAX_EXTRA = 5
    private const val LIST_TIMEOUT_MS = 4000L
    private const val PREF = "dan_dvd_whole_uris"
    private const val TITLE_PREFIX = "dan_dvd_title:"
    private const val SUB_PREFIX = "dan_dvd_sub:"

    private class Entry(val name: String, val uri: Uri, val isDir: Boolean)

    class Dvd(val part1: Uri, val title: String?, val subtitle: Uri?)

    /** Cheia memorata = adresa DECODATA (aceeasi adresa apare scrisa si cu %27, si cu apostrof - ex. "Dance 'til Dawn"). */
    private fun key(uri: Uri): String = Uri.decode(uri.toString())

    private fun isDvdName(e: Entry) = if (e.isDir) DVD_DIR.matches(e.name) else DVD_FILE.matches(e.name)

    /** Titlul = numele folderului (daca e chiar VIDEO_TS - numele folderului de deasupra). */
    fun titleFor(folder: Uri): String? {
        val segs = folder.pathSegments
        return if (segs.lastOrNull().equals("VIDEO_TS", ignoreCase = true)) segs.getOrNull(segs.size - 2) else segs.lastOrNull()
    }

    /** Filmul DVD din folder, sau null daca nu are format DVD (prea multi straini, lipsa VTS_xx_1, listare prea lunga). */
    suspend fun detect(ctx: Context, folder: Uri): Dvd? {
        val title = titleFor(folder)
        val outer = list(ctx, folder, MAX_EXTRA) ?: return null
        var extra = outer.count { !isDvdName(it) }
        var dvdFiles = outer
        val all = ArrayList(outer)
        outer.firstOrNull { it.isDir && it.name.equals("VIDEO_TS", ignoreCase = true) }?.let { sub ->
            val inner = list(ctx, sub.uri, MAX_EXTRA - extra) ?: return null
            extra += inner.count { !isDvdName(it) }
            dvdFiles = inner
            all.addAll(inner)
        }
        if (extra > MAX_EXTRA) return null
        val parts = dvdFiles.mapNotNull { e -> VTS.matchEntire(e.name)?.let { m -> Triple(m.groupValues[1], m.groupValues[2], e) } }
        val best = parts.groupBy { it.first }
            .filterValues { g -> g.any { it.second == "1" } }
            .maxByOrNull { it.value.size } ?: return null
        val part1 = best.value.first { it.second == "1" }.third.uri
        // subtitrarea cu numele folderului (in folder sau in VIDEO_TS)
        val subtitle = if (title.isNullOrEmpty()) null else all.firstOrNull { e ->
            !e.isDir && e.name.substringBeforeLast('.').equals(title, ignoreCase = true) &&
                e.name.substringAfterLast('.', "").lowercase() in SUB_EXT
        }?.uri
        // Dan (2026-12-24): recunoscut ca DVD (apasare lunga) -> si iconul folderului primeste discul
        markDvdFolder(ctx, folder)
        return Dvd(part1, title, subtitle)
    }

    /** Dan (2026-12-24): folderul DVD al unei bucati (<DVD>/VTS_.. sau <DVD>/VIDEO_TS/VTS_..). */
    fun folderOfPart(part: Uri): Uri? {
        val p1 = part.retrieveParentUri() ?: return null
        return if (p1.lastPathSegment.equals("VIDEO_TS", ignoreCase = true)) p1.retrieveParentUri() else p1
    }

    /** Dan (2026-12-24): noteaza folderul (si folderul filmului, daca e chiar VIDEO_TS) ca DVD. */
    fun markDvdFolder(ctx: Context, folder: Uri) {
        noteListing(ctx, folder, listOf("VIDEO_TS" to true))
    }

    /** Continutul unui folder (si subtitrarile / pozele). null = peste maxExtra straini (oprire imediata) sau prea lent. */
    private suspend fun list(ctx: Context, uri: Uri, maxExtra: Int): List<Entry>? = withTimeoutOrNull(LIST_TIMEOUT_MS) {
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<List<Entry>?> { cont ->
                val out = ArrayList<Entry>()
                var extra = 0
                var browser: MediaBrowser? = null
                fun finish(result: List<Entry>?) {
                    val b = browser
                    browser = null
                    if (b != null) android.os.Handler(android.os.Looper.getMainLooper()).post { b.release() }
                    if (cont.isActive) cont.resume(result)
                }
                browser = MediaBrowser(VLCInstance.getInstance(ctx), object : MediaBrowser.EventListener {
                    override fun onMediaAdded(index: Int, media: IMedia) {
                        if (!cont.isActive) return
                        val u = media.uri ?: return
                        val name = u.lastPathSegment ?: return
                        val e = Entry(name, u, media.type == IMedia.Type.Directory)
                        out.add(e)
                        if (!isDvdName(e) && ++extra > maxExtra) finish(null)
                    }
                    override fun onMediaRemoved(index: Int, media: IMedia) {}
                    override fun onBrowseEnd() = finish(out)
                })
                cont.invokeOnCancellation {
                    val b = browser
                    browser = null
                    if (b != null) android.os.Handler(android.os.Looper.getMainLooper()).post { b.release() }
                }
                // Dan (2026-12-24): "." (ca file manager-ul), NU "" - lista goala = VLC pune lista lui implicita (ascunde srt/txt)
                browser!!.setIgnoreFileTypes(".")   // si subtitrarile / pozele - se numara ca straini
                browser!!.browse(uri, MediaBrowser.Flag.NoSlavesAutodetect)
            }
        }
    }

    /** Memorat in setarile programului (History / reluare): film DVD intreg + titlu + subtitrare. */
    fun remember(ctx: Context, dvd: Dvd) {
        val prefs = Settings.getInstance(ctx)
        val key = key(dvd.part1)
        val set = prefs.getStringSet(PREF, emptySet())!!.toMutableSet()
        set.add(key)
        prefs.edit().apply {
            putStringSet(PREF, set)
            if (!dvd.title.isNullOrEmpty()) putString(TITLE_PREFIX + key, dvd.title) else remove(TITLE_PREFIX + key)
            if (dvd.subtitle != null) putString(SUB_PREFIX + key, dvd.subtitle.toString()) else remove(SUB_PREFIX + key)
        }.apply()
    }

    fun isWhole(ctx: Context, uri: Uri?): Boolean =
        uri != null && Settings.getInstance(ctx).getStringSet(PREF, emptySet())!!.contains(key(uri))

    /** Titlul de afisat (numele folderului) pentru un film deschis cu "Deschide ca DVD", altfel null. */
    fun title(ctx: Context, uri: Uri?): String? =
        if (uri == null) null else Settings.getInstance(ctx).getString(TITLE_PREFIX + key(uri), null)

    /** Subtitrarea cu numele folderului, daca a fost gasita la deschidere. */
    fun subtitle(ctx: Context, uri: Uri?): String? =
        if (uri == null) null else Settings.getInstance(ctx).getString(SUB_PREFIX + key(uri), null)

    /* Dan (2026-12-24): FOLDERE RECUNOSCUTE CA DVD (discul de pe iconul folderului in file manager). Se noteaza cand
     * intri in folder: file manager-ul ii citeste oricum continutul - daca are VIDEO_TS sau VTS_xx_1.VOB e DVD, altfel
     * se scoate. Fara citiri in plus prin retea. Tinut minte intr-un fisier de setari SEPARAT (dan_dvd_folders), nu in
     * setarile principale (nu intra in "Exporta setarile"); citit o data in memorie. */
    private const val FOLDERS_PREF_FILE = "dan_dvd_folders"
    private const val FOLDERS_KEY = "folders"
    private val VTS1 = Regex("^VTS_\\d\\d_1\\.VOB$", RegexOption.IGNORE_CASE)
    @Volatile private var dvdFolders: MutableSet<String>? = null

    private fun folderKey(uri: Uri): String = Uri.decode(uri.toString()).trimEnd('/')

    private fun folders(ctx: Context): MutableSet<String> = dvdFolders ?: synchronized(this) {
        dvdFolders ?: HashSet(ctx.getSharedPreferences(FOLDERS_PREF_FILE, Context.MODE_PRIVATE)
                .getStringSet(FOLDERS_KEY, emptySet()) ?: emptySet<String>()).also { dvdFolders = it }
    }

    /** Folderul e notat ca DVD (doar memorie, fara retea). */
    fun isDvdFolder(ctx: Context, uri: Uri?): Boolean = uri != null && synchronized(this) { folderKey(uri) in folders(ctx) }

    /** Dupa citirea unui folder in file manager: numele (fisiere + foldere) din el. */
    fun noteListing(ctx: Context, folder: Uri?, names: List<Pair<String, Boolean>>) {
        if (folder == null || folder.scheme.isNullOrEmpty()) return
        val dvd = names.any { (n, isDir) -> if (isDir) n.equals("VIDEO_TS", ignoreCase = true) else VTS1.matches(n) }
        val keys = ArrayList<String>()
        keys.add(folderKey(folder))
        // in VIDEO_TS - si folderul filmului de deasupra
        if (folder.lastPathSegment.equals("VIDEO_TS", ignoreCase = true)) folder.retrieveParentUri()?.let { keys.add(folderKey(it)) }
        synchronized(this) {
            val set = folders(ctx)
            var c = false
            for ((i, k) in keys.withIndex()) {
                if (dvd) { if (set.add(k)) c = true }
                else if (i == 0 && set.remove(k)) c = true   // scos doar folderul citit acum
            }
            if (c) ctx.getSharedPreferences(FOLDERS_PREF_FILE, Context.MODE_PRIVATE).edit().putStringSet(FOLDERS_KEY, HashSet(set)).apply()
            c
        }
    }

    private fun Uri.retrieveParentUri(): Uri? {
        val segs = pathSegments
        if (segs.isEmpty()) return null
        return buildUpon().path(segs.dropLast(1).joinToString("/", prefix = "/")).build()
    }
}
