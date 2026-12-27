package org.videolan.vlc.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.TYPE_NETWORK_FAV
import org.videolan.tools.Settings
import org.videolan.tools.livedata.LiveDataset
import org.videolan.vlc.mediadb.models.BrowserFav
import org.videolan.vlc.repository.BrowserFavRepository

/**
 * Dan (2026-12-20): serverele adaugate ("Adaugare server") apar DOAR in "Retea locala" (file manager mare si mic),
 * deasupra celor gasite singure in retea; pe Home raman doar scurtaturile.
 * Server = salvat din "Adaugare server" (tinut minte aici, cu sau fara folder) SAU favorit de retea fara cale dupa nume.
 */
object DanNetworkServers {
    private const val KEY_ADDED = "dan_added_servers"

    fun markAdded(context: Context, uri: Uri, oldUri: Uri? = null) {
        val s = Settings.getInstance(context)
        val set = (s.getStringSet(KEY_ADDED, emptySet()) ?: emptySet()).toMutableSet()
        oldUri?.let { set.remove(it.toString()) }
        set.add(uri.toString())
        s.edit().putStringSet(KEY_ADDED, set).apply()
        // editat: daca era pus si pe Home, ramane pe Home cu adresa noua
        if (oldUri != null && oldUri != uri && isOnHome(context, oldUri)) { setOnHome(context, oldUri, false); setOnHome(context, uri, true) }
    }

    /** Server sters: uitat si ca "adaugat", si de pe Home. */
    fun forget(context: Context, uri: Uri) {
        val s = Settings.getInstance(context)
        val set = (s.getStringSet(KEY_ADDED, emptySet()) ?: emptySet()).toMutableSet()
        set.remove(uri.toString())
        s.edit().putStringSet(KEY_ADDED, set).apply()
        setOnHome(context, uri, false)
    }

    fun isServer(context: Context, fav: BrowserFav): Boolean = fav.type == TYPE_NETWORK_FAV && isServerUri(context, fav.uri)

    fun isServerUri(context: Context, uri: Uri): Boolean {
        if (uri.scheme == null || uri.scheme == "file") return false
        if (Settings.getInstance(context).getStringSet(KEY_ADDED, emptySet())?.contains(uri.toString()) == true) return true
        val p = uri.path
        return p.isNullOrEmpty() || p == "/"
    }

    // Dan (2026-12-20): server pus si pe Home ("Adauga la favorite" pe cardul serverului); se scoate de pe Home cu
    // apasare lunga pe butonul lui - serverul ramane in "Retea locala".
    private const val KEY_HOME = "dan_servers_on_home"

    fun isOnHome(context: Context, uri: Uri) = Settings.getInstance(context).getStringSet(KEY_HOME, emptySet())?.contains(uri.toString()) == true

    fun setOnHome(context: Context, uri: Uri, on: Boolean) {
        val s = Settings.getInstance(context)
        val set = (s.getStringSet(KEY_HOME, emptySet()) ?: emptySet()).toMutableSet()
        if (on) set.add(uri.toString()) else set.remove(uri.toString())
        s.edit().putStringSet(KEY_HOME, set).apply()
    }

    /** Ce apare pe Home din favorite: tot, in afara de serverele care nu au fost puse pe Home. */
    fun showOnHome(context: Context, fav: BrowserFav) = !isServer(context, fav) || isOnHome(context, fav.uri)

    fun homeKey(context: Context): Set<String> = Settings.getInstance(context).getStringSet(KEY_HOME, emptySet())?.toSet() ?: emptySet()

    /** Serverele salvate, gata de afisat in lista "Retea locala". */
    suspend fun saved(context: Context): List<MediaWrapper> = withContext(Dispatchers.IO) {
        convertFavorites(BrowserFavRepository.getInstance(context).networkFavs.first().filter { isServer(context, it) })
    }

    fun sameServer(a: Uri?, b: Uri?): Boolean {
        if (a == null || b == null) return false
        return a.scheme.equals(b.scheme, true) && a.host.equals(b.host, true) && a.port == b.port &&
                (a.path ?: "").trimEnd('/') == (b.path ?: "").trimEnd('/')
    }

    /** Pune serverele salvate sus (cele gasite deja si identice se scot). Intoarce cate sunt sus. */
    fun putOnTop(dataset: LiveDataset<MediaLibraryItem>, saved: List<MediaWrapper>): Int {
        if (saved.isEmpty()) return 0
        val rest = dataset.getList().filterNot { item -> saved.any { sameServer(it.uri, (item as? MediaWrapper)?.uri) } }
        dataset.value = (saved + rest).toMutableList()
        return saved.size
    }

    /** Dan (2026-12-20): la intoarcerea in lista - serverele de sus potrivite cu ce e salvat acum (sters / editat / nou).
     *  Daca sunt deja la fel, lista nu se atinge. Intoarce cate sunt sus. */
    fun syncTop(dataset: LiveDataset<MediaLibraryItem>, onTop: Int, saved: List<MediaWrapper>): Int {
        val list = dataset.getList()
        val top = list.take(onTop).map { (it as? MediaWrapper)?.uri.toString() + "|" + it.title }
        if (top == saved.map { it.uri.toString() + "|" + it.title }) return onTop
        val rest = list.drop(onTop).filterNot { item -> saved.any { sameServer(it.uri, (item as? MediaWrapper)?.uri) } }
        dataset.value = (saved + rest).toMutableList()
        return saved.size
    }

    /** Un server gasit in retea: sarit daca e deja sus, altfel pus sub cele salvate, in ordine alfabetica. */
    fun addFound(dataset: LiveDataset<MediaLibraryItem>, onTop: Int, item: MediaLibraryItem): Boolean {
        val list = dataset.getList()
        val uri = (item as? MediaWrapper)?.uri
        // Dan (2026-12-20): un server identic deja ORIUNDE in lista nu se mai pune (doua cautari in retea paralele
        // la intrare - dovedit in jurnal: SERVER pus de doua ori)
        if (list.any { sameServer((it as? MediaWrapper)?.uri, uri) }) return true
        if (onTop <= 0) return false
        val title = item.title ?: ""
        val idx = (onTop until list.size).firstOrNull { (list[it].title ?: "").compareTo(title, true) > 0 } ?: list.size
        dataset.add(idx, item)
        return true
    }
}
