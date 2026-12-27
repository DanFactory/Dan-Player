package org.videolan.vlc.gui.helpers

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.MainThread
import androidx.appcompat.content.res.AppCompatResources
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.databinding.BindingAdapter
import androidx.databinding.DataBindingUtil
import androidx.databinding.OnRebindCallback
import androidx.databinding.ViewDataBinding
import androidx.leanback.widget.ImageCardView
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.medialibrary.interfaces.media.Folder
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.medialibrary.media.DummyItem
import org.videolan.medialibrary.media.MediaLibraryItem
import org.videolan.resources.DUMMY_NEW_GROUP
import org.videolan.resources.HEADER_MOVIES
import org.videolan.resources.HEADER_TV_SHOW
import org.videolan.libvlc.util.Extensions
import org.videolan.tools.BitmapCache
import org.videolan.tools.HttpImageLoader
import org.videolan.tools.KEY_DAN_IMAGES_ENABLED
import org.videolan.tools.KEY_DAN_VECTOR_THUMBS
import org.videolan.tools.Settings
import org.videolan.tools.sanitizePath
import org.videolan.vlc.BR
import org.videolan.vlc.R
import org.videolan.vlc.util.ThumbnailsProvider
import org.videolan.vlc.util.ThumbnailsProvider.obtainBitmap
import org.videolan.vlc.util.isSchemeHttpOrHttps
import org.videolan.vlc.util.scope

private val sMedialibrary = Medialibrary.getInstance()
@Volatile
private var defaultImageWidth = 0
private var defaultImageWidthTV = 0
private const val TAG = "ImageLoader"

/**
 * Dan: latimea folosita pentru decodarea si caching-ul thumbnail-ului. TREBUIE sa fie identica
 * intre loadImage (care compune cheia de cache citita din memorie) si getImage (care decodeaza
 * si scrie in cache), altfel cheia nu se potriveste niciodata -> cache-miss permanent -> re-citire
 * de pe disc / re-request la fiecare bind. Vizibil mai ales pe cardurile din istoric pe TV, unde
 * imageWidth=800 dar decodarea foloseste tv_grid_card_thumb_width (ramura tv are prioritate).
 * Vezi Tema/PLANURI/Card-playlist-izolat-instant-open-2026-09-13.md, Commit D.
 */
private fun resolveThumbWidth(v: View, imageWidth: Int, tv: Boolean): Int = when {
    tv -> {
        if (defaultImageWidthTV == 0) {
            defaultImageWidthTV = v.context.resources.getDimensionPixelSize(R.dimen.tv_grid_card_thumb_width)
        }
        defaultImageWidthTV
    }
    imageWidth > 0 -> imageWidth
    v.width > 0 -> v.width
    defaultImageWidth > 0 -> defaultImageWidth
    else -> {
        defaultImageWidth = v.context.resources.getDimensionPixelSize(if (v is ImageCardView) R.dimen.tv_grid_card_thumb_width else R.dimen.audio_browser_item_size)
        defaultImageWidth
    }
}

/* Dan (2026-09-26): poza generica pentru SUBTITRARI si IMAGINI, ceruta de Dan - se vad in
 * file manager si in randul History. Doar aceste doua tipuri; tot restul (video, sunet, foldere)
 * ramane exact cum era.
 *
 * Subtitrarile au tip propriu in VLC. Imaginile NU au - un .jpg e un fisier oarecare pentru
 * program - deci se recunosc dupa extensie, si lista asta se foloseste NUMAI pentru poza de aici:
 * nu schimba cu nimic ce se deschide sau cum se reda. */
val DAN_IMAGE_EXTENSIONS = setOf(   // Dan (2026-12-12): folosita si de TvUtil.danOpenable (OK pe imagine o deschide)
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "tif", "tiff")

/** Dan (2026-12-20): fisiere care NU se deschid, dar pot fi wallpaper (cartonasul pozelor, apasare lunga cu
 *  "Wallpaper" + "Rasfoiti parintele"). */
val DAN_WALLPAPER_ONLY_EXTENSIONS = setOf("svg", "json")

/** Dan (2026-12-24): fisierele de playlist - cartonasul rosu al playlisturilor (dan_card_playlist_file), definitiv
 *  (nu au miniatura). .ifo inclus. */
val DAN_PLAYLIST_FILE_EXTENSIONS = setOf("m3u", "m3u8", "pls", "xspf", "asx", "wax", "wpl", "b4s", "ram", "ifo")

fun danGenericCardRes(item: MediaLibraryItem): Int? {
    val media = item as? MediaWrapper ?: return null
    // Dan (2026-12-25): stream de pe internet (http / rtsp / udp ...) = cartonasul de streaming, chiar daca adresa se termina
    // in .m3u8 (IPTV); nu e definitiv - o poza reala a streamului il inlocuieste. Fisierele .m3u de pe disc / smb raman rosii.
    if (media.type != MediaWrapper.TYPE_DIR && media.uri?.scheme?.lowercase() in DAN_STREAM_SCHEMES) return null
    val name = media.uri?.lastPathSegment ?: media.title ?: return null
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.isEmpty()) return null
    if (media.type == MediaWrapper.TYPE_SUBTITLE || ".$ext" in Extensions.SUBTITLES)
        return R.drawable.dan_card_subtitle
    if (ext in DAN_IMAGE_EXTENSIONS) return R.drawable.dan_card_image
    if (ext in DAN_PLAYLIST_FILE_EXTENSIONS) return R.drawable.dan_card_playlist_file   // Dan (2026-12-24)
    if (ext == "svg") return R.drawable.dan_card_image   // Dan (2026-12-18): .svg = acelasi cartonas ca pozele (definitiv, fara miniatura)
    if (ext == "json") return R.drawable.dan_card_image  // Dan (2026-12-20): .json (Lottie) = ca .svg
    return null
}

@MainThread
@BindingAdapter(value = ["media", "imageWidth", "tv", "card"], requireAll = false)
fun loadImage(v: View, item: MediaLibraryItem?, imageWidth: Int = 0, tv: Boolean = false, card: Boolean = false) {
    if (item === null) return
    // Dan (2026-12-06): bifa "Miniaturi dezactivate" (teste) - in playlist si file manager locul pozei ramane gol, doar
    // textul; nu se cere nicio miniatura. History si restul programului neatinse.
    if (Settings.getInstance(v.context).getBoolean(org.videolan.tools.KEY_DAN_THUMBS_DISABLED, false)) {
        val danB = DataBindingUtil.findBinding<ViewDataBinding>(v)
        if (danIsFmList(danB) || danIsPlaylistRow(danB)) {
            (v as? ImageView)?.setImageDrawable(null)
            return
        }
    }
    // Dan (2026-12-08): rand din lista usoara a playlistului (adresa "danlight://", fara datele complete) - cartonasul
    // obisnuit al tipului, ca la orice rand care isi incarca poza; poza reala vine cand randul primeste datele complete.
    if (item is MediaWrapper && item.uri?.scheme == "danlight") {
        (v as? ImageView)?.let { updateImageViewTv(danGridIconRes(item), it) }
        return
    }
    val danPrevTitle = v.tag
    v.tag = item.title

    // Dan (2026-09-26): cartonasul generic. Aici, nu mai jos, ca sa acopere dintr-un singur loc
    // ambele ecrane - randul History si file manager trec amandoua pe aici.
    //
    // La SUBTITRARI e definitiv: nu exista miniatura de incarcat, deci se opreste aici.
    // La IMAGINI e doar imagine de ASTEPTARE, cum a cerut Dan ("pana apare thumbnailul"): se
    // pune si se merge mai departe, iar cand miniatura reala e gata o inlocuieste. Prima
    // varianta iesea din functie si la imagini, deci miniatura nu se mai incarca niciodata -
    // de acolo "nu face carduri la imagini".
    danGenericCardRes(item)?.let { res ->
        val listRes = danListCardRes(res)   /* Dan (2026-12-05): setul listelor (History nu trece pe aici) */
        if (tv && danVectorThumbs(v.context)) {
            // Dan (2026-12-05): bifa "Miniaturi vectoriale" BIFATA - si imaginea / subtitrarea ca VECTOR DIRECT, ca filmul
            // (inainte aici se facea mereu o poza, indiferent de bifa)
            updateImageViewTv(res, v)
        } else {
            // Dan (2026-11-27): cartonasul la rezolutia miniaturilor (danSmallGenericBitmap), nu 1536x1024 / 6 MB
            val bmp = danSmallGenericBitmap(v.context, listRes) ?: run {
                val key = "dan_generic_card:$listRes"
                BitmapCache.getBitmapFromMemCache(key)
                        ?: getBitmapFromDrawable(v.context, listRes).also { BitmapCache.addBitmapToMemCache(key, it) }
            }
            updateImageView(bmp, v, DataBindingUtil.findBinding<ViewDataBinding>(v), tv = tv, card = card)
        }
        // La subtitrari e definitiv: nu exista miniatura de incarcat.
        //
        // La imagini se merge mai departe si pentru cele de pe retea (Dan, 2026-09-27): VLC aduce
        // fisierul local si de acolo miniatura se face ca la pozele locale - vezi
        // ThumbnailsProvider.danNetworkImageThumbnail. Daca nu reuseste, cartonasul de aici RAMANE:
        // getImage nu il mai acopera cu pictograma implicita.
        if (res == R.drawable.dan_card_subtitle || res == R.drawable.dan_card_playlist_file) return   // Dan (2026-12-24): + playlist
        // Dan (2026-12-18): .svg - doar cartonasul pozelor, nu se cauta miniatura (VLC / Android nu fac miniatura din svg)
        if ((item as? MediaWrapper)?.let { (it.uri?.lastPathSegment ?: it.title ?: "").substringAfterLast('.', "").lowercase() } in DAN_WALLPAPER_ONLY_EXTENSIONS) return   // Dan (2026-12-20): + .json
        // Dan (2026-12-19): bifa "Imagini in istoric" NU mai opreste miniaturile pozelor in file manager / liste - ea
        // decide DOAR daca pozele intra in istoric (PlaylistManager.danImagesSuppressed). Pana acum (27.09) bifa
        // debifata lasa pozele peste tot la cartonasul generic.
    }

    if (item.itemType == MediaLibraryItem.TYPE_PLAYLIST || item.itemType == MediaLibraryItem.TYPE_GENRE) {
        if (imageWidth != 0) {
            loadPlaylistImageWithWidth(v as ImageView, item, imageWidth, card)
        }
        return
    }

    val binding = DataBindingUtil.findBinding<ViewDataBinding>(v)
    val isMedia = item.itemType == MediaLibraryItem.TYPE_MEDIA
    if (!Settings.showVideoThumbs && ((isMedia && (item as MediaWrapper).type == MediaWrapper.TYPE_VIDEO) || item.itemType == MediaLibraryItem.TYPE_VIDEO_GROUP || item is Folder) ) {
        // Dan (2026-12-05): pe TV - cartonasul video din setul listelor (History nu trece pe aici)
        if (tv) updateImageViewTv(R.drawable.ic_video_big, v)   /* -> dan_list_card_video, cu setarile miniaturilor */
        else updateImageView(danListCoverRes(v.context, R.drawable.ic_video_big).bitmap, v, binding, tv = tv, card = card)   /* Dan (2026-12-05): sursa comuna cu grila */
        return
    }
    val isGroup = isMedia && item.itemType == MediaLibraryItem.TYPE_VIDEO_GROUP
    val isFolder = !isMedia && item.itemType == MediaLibraryItem.TYPE_FOLDER
    val cacheWidth = resolveThumbWidth(v, imageWidth, tv)
    val cacheKey = when {
        isGroup -> "videogroup:${item.title}"
        isFolder -> "folder:${(item as Folder).mMrl.sanitizePath()}"
        else -> ThumbnailsProvider.getMediaCacheKey(isMedia, item, cacheWidth.toString())
    }
    val bitmap = if (cacheKey !== null) BitmapCache.getBitmapFromMemCache(cacheKey) else null
    // Dan (2026-11-27): DIAG_ART TEMPORAR - cardul unui fisier audio: ce cheie cauta si daca o gaseste in RAM
    if (org.videolan.tools.DanDiag.ART && item is MediaWrapper && ThumbnailsProvider.danIsAudioName(item)) android.util.Log.i("DIAG_ART",
            "CARD loadImage [${binding?.javaClass?.simpleName}] '${item.title}' id=${item.id} tip=${item.type} art=${item.artworkMrl} cheie=$cacheKey inRAM=${bitmap != null}")
    if (danThumbDiag(binding)) android.util.Log.i("DIAG_FMTHUMB",
            "bind [${binding?.javaClass?.simpleName}] '${item.title}' id=${item.id} type=${(item as? MediaWrapper)?.type} art=${(item as? MediaWrapper)?.artworkMrl != null} " +
            "vWidth=${v.width} imageWidth=$imageWidth cacheWidth=$cacheWidth hitRAM=${bitmap != null} key=$cacheKey")
    if (bitmap !== null) updateImageView(bitmap, v, binding, tv = tv, card = card)
    else if (DanFmNoPicture.isKnown(item, binding)) {
        // Dan (2026-11-26): card mare din file manager deja cautat in acest folder si iesit "fara poza" -
        // pictograma pe loc, fara o noua cautare (log .253: 695 cautari inutile, 66-631 ms fiecare).
        if (danGenericCardRes(item) == null && tv) updateImageViewTv(danGridIconRes(item), v)
    } else {
        // Dan (2026-11-26): card mare din file manager fara poza in RAM - pictograma IMEDIAT, ca sa nu stea gol
        // cat dureaza cautarea (~66 ms); daca se gaseste o poza, getImage o pune peste. Nimic altceva neatins.
        if (DanFmNoPicture.isFmCardActive(binding) && danGenericCardRes(item) == null && tv) updateImageViewTv(danGridIconRes(item), v)
        // Dan (2026-11-30): la fel randurile din playlist si lista din file manager - cartonasul LA LEGARE (fara gol cat
        // dureaza cautarea, ~0,8 s pe Nokia cu PIP). Regula "poza nu revine la generic": randul care arata deja poza
        // ACELEIASI piese (relegare pe loc) o pastreaza; poza ALTEI piese (rand refolosit) e inlocuita.
        else if (tv && danGenericCardRes(item) == null && (danIsPlaylistRow(binding) || danIsFmList(binding))
                && !(danPrevTitle == item.title && v is ImageView && v.drawable != null && !danShowsGeneric(v)))
            updateImageViewTv(danGridIconRes(item), v)
        v.scope.takeIf { it.isActive }?.launch { getImage(v, findInLibrary(item, isMedia), binding, imageWidth, tv = tv, card = card) }
    }
}

fun loadPlaylistImageWithWidth(v: ImageView, item: MediaLibraryItem?, imageWidth: Int, card: Boolean) {
    if (imageWidth == 0) return
    if (item == null) return
    val binding = DataBindingUtil.findBinding<ViewDataBinding>(v)
    v.scope.takeIf { it.isActive }?.launch { getPlaylistOrGenreImage(v, item, binding, imageWidth, card) }
}

fun getAudioIconDrawable(context: Context?, type: Int, big: Boolean = false): BitmapDrawable? = context?.let {
    when (type) {
        MediaLibraryItem.TYPE_ALBUM -> if (big) UiTools.getDefaultAlbumDrawableBig(it) else UiTools.getDefaultAlbumDrawable(it)
        MediaLibraryItem.TYPE_ARTIST -> if (big) UiTools.getDefaultArtistDrawableBig(it) else UiTools.getDefaultArtistDrawable(it)
        MediaLibraryItem.TYPE_MEDIA -> if (big) UiTools.getDefaultAudioDrawableBig(it) else UiTools.getDefaultAudioDrawable(it)
        MediaLibraryItem.TYPE_PLAYLIST -> if (big) UiTools.getDefaultPlaylistDrawableBig(it) else UiTools.getDefaultPlaylistDrawable(it)
        else -> null
    }
}

fun getMediaIconDrawable(context: Context?, type: Int, big: Boolean = false): BitmapDrawable? = context?.let {
    when (type) {
        MediaWrapper.TYPE_ALBUM -> if (big) UiTools.getDefaultAlbumDrawableBig(it) else UiTools.getDefaultAlbumDrawable(it)
        MediaWrapper.TYPE_ARTIST -> if (big) UiTools.getDefaultArtistDrawableBig(it) else UiTools.getDefaultArtistDrawable(it)
        MediaWrapper.TYPE_AUDIO -> if (big) UiTools.getDefaultAudioDrawableBig(it) else UiTools.getDefaultAudioDrawable(it)
        MediaWrapper.TYPE_VIDEO -> if (big) UiTools.getDefaultVideoDrawableBig(it) else UiTools.getDefaultAudioDrawable(it)
        MediaWrapper.TYPE_DIR -> if (big) UiTools.getDefaultFolderDrawableBig(it) else UiTools.getDefaultFolderDrawable(it)
        else -> null
    }
}

fun getMoviepediaIconDrawable(context: Context?, type: Long, big: Boolean = false): BitmapDrawable? = context?.let {
    when (type) {
        HEADER_MOVIES -> if (big) UiTools.getDefaultMovieDrawableBig(it) else UiTools.getDefaultMovieDrawable(it)
        HEADER_TV_SHOW -> if (big) UiTools.getDefaultTvshowDrawableBig(it) else UiTools.getDefaultTvshowDrawable(it)
        else -> null
    }
}

@TargetApi(Build.VERSION_CODES.LOLLIPOP)
fun getBitmapFromDrawable(context: Context, @DrawableRes drawableId: Int): Bitmap {
    val drawable = AppCompatResources.getDrawable(context, drawableId)

    return if (drawable is BitmapDrawable) {
        drawable.bitmap
    } else if (drawable is VectorDrawableCompat || drawable is VectorDrawable) {
        val bitmap = Bitmap.createBitmap(drawable.intrinsicWidth, drawable.intrinsicHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)

        bitmap
    } else {
        throw IllegalArgumentException("unsupported drawable type")
    }
}

fun getMediaIconDrawable(context: Context, type: Int): BitmapDrawable? = when (type) {
    MediaWrapper.TYPE_VIDEO -> UiTools.getDefaultVideoDrawable(context)
    else -> UiTools.getDefaultAudioDrawable(context)
}

fun getDummyItemIcon(context: Context, item:DummyItem) = when (item.id) {
    DUMMY_NEW_GROUP -> BitmapDrawable(context.resources, getBitmapFromDrawable(context, R.drawable.ic_add_to_group))
    else -> null
}

private var placeholderTvBg: Drawable? = null
@MainThread
@BindingAdapter("placeholder")
fun placeHolderView(v: View, item: Any?) {
    if (item == null) {
        if (placeholderTvBg === null) placeholderTvBg = ContextCompat.getDrawable(v.context, R.drawable.rounded_corners_grey)
        v.background = placeholderTvBg
    } else {
        v.background = null
    }
}

@MainThread
@BindingAdapter("placeholderImage")
fun placeHolderImageView(v: View, item: MediaLibraryItem?) {
    if (item == null) {
        v.background = ContextCompat.getDrawable(v.context, R.drawable.rounded_corners_grey)
    } else {
        v.background = UiTools.getDefaultAudioDrawable(v.context)
    }
}

@BindingAdapter("icvTitle")
fun imageCardViewTitle(v: View, title: String?) {
    if (v is ImageCardView) {
        v.titleText = title
    }
}

@BindingAdapter("icvContent")
fun imageCardViewContent(v: View, content: String?) {
    if (v is ImageCardView) {
        v.contentText = content
    }
}

@BindingAdapter(value = ["imageUri", "tv" ], requireAll = false)
fun downloadIcon(v: View, imageUri: Uri?, tv: Boolean = true) {
    if (isSchemeHttpOrHttps(imageUri?.scheme)) {
        v.scope.takeIf { it.isActive }?.launch {
            val image = HttpImageLoader.downloadBitmap(imageUri.toString())
            updateImageView(image, v, DataBindingUtil.findBinding(v), tv = tv)
        }
    }
}

@BindingAdapter(value = ["imageUrl", "tv" ], requireAll = false)
fun downloadIcon(v: View, imageUrl: String?, tv: Boolean = true) {
    if (imageUrl.isNullOrEmpty()) return
    val imageUri = imageUrl.toUri()
    if (isSchemeHttpOrHttps(imageUri.scheme)) {
        v.scope.takeIf { it.isActive }?.launch {
            val image = HttpImageLoader.downloadBitmap(imageUri.toString())
            updateImageView(image, v, DataBindingUtil.findBinding(v), tv = tv)
        }
    }
}


private suspend fun getImage(v: View, item: MediaLibraryItem, binding: ViewDataBinding?, imageWidth: Int = 0, tv: Boolean = false, card: Boolean = false) {
    var bindChanged = false
    val rebindCallbacks = if (binding !== null) object : OnRebindCallback<ViewDataBinding>() {
        override fun onPreBind(binding: ViewDataBinding): Boolean {
            if (!bindChanged && danThumbDiag(binding)) android.util.Log.i("DIAG_PLROW", "RELEGAT in timpul cautarii '${item.title}' -> rezultatul va fi aruncat", Throwable("cine releaga"))
            bindChanged = true
            return super.onPreBind(binding)
        }
    } else null
    if (binding !== null) {
        binding.executePendingBindings()
        binding.addOnRebindCallback(rebindCallbacks!!)
    }
    val width = resolveThumbWidth(v, imageWidth, tv)
    val danBindChangedBefore = bindChanged
    val danT0 = android.os.SystemClock.uptimeMillis()
    val image = if (!bindChanged) obtainBitmap(item, width) else null
    // Dan (2026-11-28): rezultatul se arunca DOAR daca randul arata acum ALTA piesa (derulare/reciclare). O
    // redesenare care pastreaza piesa (ex. actualizarea "piesa care canta" pe playlist, la ~1 s dupa deschidere)
    // nu mai arunca poza / cartonasul generic - pe Nokia/Mi Stick cautarea dura 0,5-1,2 s si randurile ramaneau goale.
    // loadImage pune v.tag = item.title la fiecare legare.
    val danApply = !bindChanged || v.tag == item.title
    val danMs = android.os.SystemClock.uptimeMillis() - danT0
    if (danThumbDiag(binding)) android.util.Log.i("DIAG_FMTHUMB",
            "async ${danMs}ms '${item.title}' id=${item.id} art=${(item as? MediaWrapper)?.artworkMrl != null} width=$width " +
            "bindChangedInainte=$danBindChangedBefore poza=${image?.let { "${it.width}x${it.height}" }} bindChangedDupa=$bindChanged " +
            "-> ${if (image != null && danApply) "AFISATA" else if (image == null) "FARA POZA" else "ARUNCATA (rand relegat)"}")
    if (org.videolan.tools.DanDiag.ART && item is MediaWrapper && ThumbnailsProvider.danIsAudioName(item)) android.util.Log.i("DIAG_ART",
            "CARD getImage '${item.title}' id=${item.id} tip=${item.type} art=${item.artworkMrl} poza=${image?.let { "${it.width}x${it.height}" }} relegat=$bindChanged")
    if (image == null && danApply) DanFmNoPicture.remember(item, binding)
    if (image == null && tv) {
        // Dan (2026-09-27): daca elementul are cartonas generic (imagine sau subtitrare), el a fost
        // deja pus in loadImage si trebuie sa RAMANA. Fara aceasta oprire, orice miniatura care nu
        // se poate face - poza de pe o gazda picata, format necitibil - il acoperea cu pictograma
        // implicita a programului, adica il stergea.
        if (danGenericCardRes(item) != null) {
            binding?.removeOnRebindCallback(rebindCallbacks!!)
            return
        }
        // binding is set to null to be sure to set the src and not the cover (background)
        if (danThumbDiag(binding)) android.util.Log.i("DIAG_PLROW", "GENERIC '${item.title}' -> ${if (danApply) "PUS" else "ARUNCAT (alta piesa)"}")
        if (danApply) updateImageViewTv(danGridIconRes(item), v)
        binding?.removeOnRebindCallback(rebindCallbacks!!)
        return
    }

    if (image == null) {
        //keep the default image
        // Dan (2026-09-27): la fel ca mai sus - cartonasul generic deja pus nu se mai atinge.
        if (danGenericCardRes(item) == null) {
            binding?.setVariable(BR.scaleType, if (danIsFmListMode(binding)) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.CENTER_INSIDE)   /* Dan (2026-12-05): modul lista umple patratul */
            if (danApply) binding?.setVariable(BR.showProgress, false)
        }
        binding?.removeOnRebindCallback(rebindCallbacks!!)
        return
    }

    if (danApply) updateImageView(image, v, binding, tv = tv, card = card)
    binding?.removeOnRebindCallback(rebindCallbacks!!)
}

private suspend fun getPlaylistOrGenreImage(v: View, item: MediaLibraryItem, binding: ViewDataBinding?, width: Int, card: Boolean) {
    var bindChanged = false
    val rebindCallbacks = if (binding !== null) object : OnRebindCallback<ViewDataBinding>() {
        override fun onPreBind(binding: ViewDataBinding): Boolean {
            bindChanged = true
            return super.onPreBind(binding)
        }
    } else null
    if (binding !== null) {
        binding.executePendingBindings()
        binding.addOnRebindCallback(rebindCallbacks!!)
    }

    var playlistImage = if (!bindChanged) {
        val tracks = withContext(Dispatchers.IO) { item.tracks.toList() }
        ThumbnailsProvider.getPlaylistOrGenreImage("${if (item is MediaWrapper && item.type == MediaWrapper.TYPE_PLAYLIST)"playlist" else "genre"}:${item.id}_$width", tracks, width)
    } else null
    if (playlistImage == null) return
    if (!bindChanged) updateImageView(playlistImage, v, binding, card = card)

    binding?.removeOnRebindCallback(rebindCallbacks!!)
}

/* Dan (2026-12-05): SETUL SEPARAT de cartonase generice pentru LISTE (file manager, playlist, celelalte liste TV) -
 * History are drumul lui (DanHistoryTvFragment.danSetGeneric) si ramane pe resursele originale. Copiile dan_list_card_*
 * pot fi inlocuite fara sa atinga History. Setarile "Miniaturi vectoriale" / "Rezolutie miniaturi" se aplica la fel
 * (cache-ul are cheia "resursa + latime"). Resursele fara copie raman pe original. */
/* Dan (2026-12-25): cartonasul generic din cartela "Now Playing" a sistemului / notificare, cand media nu are poza:
 * film, streaming sau (orice altceva) audio. Aceleasi desene ca in liste. Inlocuieste vechiul ic_no_media (roz "Audio"). */
const val DAN_CARD_PARAM = "dan_card"

/** "video" / "stream" / "audio"; [hasVideo] = piesa redata are pista video (tip inca necunoscut in biblioteca) */
fun danNowPlayingKind(mw: MediaWrapper?, hasVideo: Boolean = false): String = when {
    mw == null -> "audio"
    getTvIconRes(mw) == R.drawable.dan_card_stream || mw.type == MediaWrapper.TYPE_STREAM -> "stream"
    mw.type == MediaWrapper.TYPE_VIDEO || (hasVideo && mw.type != MediaWrapper.TYPE_AUDIO) -> "video"
    else -> "audio"
}

/** Patrat [size] x [size]; desenul de streaming e lat (3:2), deci se umple patratul si se taie egal in stanga / dreapta */
fun danNowPlayingCard(context: Context, kind: String?, size: Int = 512): Bitmap? {
    val res = when (kind) {
        "video" -> R.drawable.dan_list_card_video
        "stream" -> R.drawable.dan_card_stream
        else -> R.drawable.dan_list_card_audio
    }
    val drawable = AppCompatResources.getDrawable(context, res) ?: return null
    val w = if (drawable.intrinsicHeight > 0) size * drawable.intrinsicWidth / drawable.intrinsicHeight else size
    val left = (size - w) / 2
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    drawable.setBounds(left, 0, left + w, size)
    drawable.draw(Canvas(bitmap))
    return bitmap
}

@DrawableRes
/* Dan (2026-12-05): DOAR cele 4 miniaturi ale lui Dan (film, audio, imagine, subtitrare) au set separat; folder, retea,
 * necunoscut, album, artist, gen raman pe iconitele generice originale VLC. */
fun danListCardRes(@DrawableRes res: Int): Int = when (res) {
    R.drawable.ic_video_big -> R.drawable.dan_list_card_video
    R.drawable.ic_song_big -> R.drawable.dan_list_card_audio
    R.drawable.dan_card_image -> R.drawable.dan_list_card_image
    R.drawable.dan_card_subtitle -> R.drawable.dan_list_card_subtitle
    else -> res
}

/* Dan (2026-12-05): SURSA COMUNA grila / lista - imaginea de baza pusa de adaptorul file manager-ului in modul LISTA
 * (care nu trece pe drumul TV) vine din ACELEASI desene ca grila: getTvIconRes -> danListCardRes. O poza per desen,
 * la "Rezolutie miniaturi", tinuta in cache. */
fun danListCover(context: Context, item: MediaLibraryItem): BitmapDrawable =
        danListCoverRes(context, getTvIconRes(item))

/* Dan (2026-12-05): in modul lista - DOAR cele 4 miniaturi ale lui Dan (film, audio, imagine, subtitrare) din sursa comuna
 * cu grila; orice altceva (folder, retea, necunoscut ...) = iconita generica ORIGINALA, exact ca inainte de Nr.42. */
fun danListCoverOrOriginal(context: Context, item: MediaWrapper): BitmapDrawable? {
    // Dan (2026-12-24): file manager-ul clasic (lista si grila) - folder recunoscut ca DVD = iconul cu disc
    if (item.type == MediaWrapper.TYPE_DIR && org.videolan.vlc.util.DanDvdFolder.isDvdFolder(context, item.uri))
        return danListCoverRes(context, R.drawable.ic_folder_dvd_big)
    val icon = getTvIconRes(item)
    // Dan (2026-12-25): + cartonasul de streaming (si in modul lista)
    return if (danListCardRes(icon) != icon || icon == R.drawable.dan_card_stream) danListCover(context, item)
           else getMediaIconDrawable(context, item.type, true)
}

fun danListCoverRes(context: Context, @DrawableRes iconRes: Int): BitmapDrawable {
    val res = danListCardRes(iconRes)
    val bmp = danSmallGenericBitmap(context, res, vector = false) ?: run {
        val key = "dan_list_cover:$res"
        BitmapCache.getBitmapFromMemCache(key)
                ?: getBitmapFromDrawable(context, res).also { BitmapCache.addBitmapToMemCache(key, it) }
    }
    return BitmapDrawable(context.resources, bmp)
}

@MainThread
fun updateImageViewTv(@DrawableRes iconRes: Int, target: View) {
    val res = danListCardRes(iconRes)   /* Dan (2026-12-05): setul listelor */
    // Dan (2026-11-27): pictogramele-imagine (film/audio fara poza = webp 1536x1024) la rezolutia miniaturilor
    val small = danSmallGenericBitmap(target.context, res)
    when (target) {
        is ImageView -> {
            target.scaleType = ImageView.ScaleType.CENTER_CROP
            danApplyGeneric(target, res, small)
            target.visibility = View.VISIBLE
        }
        is ImageCardView -> {
            target.mainImageView.scaleType = ImageView.ScaleType.CENTER_CROP
            danApplyGeneric(target.mainImageView, res, small)
        }
    }
}


/* Dan (2026-11-30): cartonasul generic pus pe o vedere - poza din cache (small) sau vectorul direct (small == null).
 * Daca vederea arata deja EXACT acest cartonas (acelasi desen pus de aici, neinlocuit intre timp), nu se mai pune din nou:
 * la vector, o copie noua s-ar redesena; la poza, s-ar reface desenul ei. Tinut minte pe vedere (doar firul principal). */
private class DanGenericShown(val drawable: Drawable?, val res: Int, val bitmap: Bitmap?)
private val danGenericShown = java.util.WeakHashMap<ImageView, DanGenericShown>()

@MainThread
fun danApplyGeneric(iv: ImageView, @DrawableRes res: Int, small: Bitmap?) {
    val shown = danGenericShown[iv]
    if (shown != null && iv.drawable != null && shown.drawable === iv.drawable && shown.res == res && shown.bitmap === small) return
    if (small != null) iv.setImageBitmap(small) else iv.setImageResource(res)
    danGenericShown[iv] = DanGenericShown(iv.drawable, res, small)
}

/** Dan (2026-11-30): vederea arata acum un cartonas generic pus de danApplyGeneric (nu o poza). */
@MainThread
fun danShowsGeneric(iv: ImageView): Boolean = iv.drawable != null && danGenericShown[iv]?.drawable === iv.drawable

/* Dan (2026-11-30): bifa "Miniaturi vectoriale" (Setari -> Carduri si miniaturi) - bifat = vectorul direct, debifat =
 * vectorul desenat o data intr-o poza la "Rezolutie miniaturi", tinuta in cache. History are bifa lui. */
fun danVectorThumbs(context: Context): Boolean =
        Settings.getInstance(context).getBoolean(KEY_DAN_VECTOR_THUMBS, false)   // Dan (2026-12-18): implicit debifat

/* resursele care s-au dovedit vectori (BitmapFactory nu le citeste) - nu se mai incearca citirea lor ca imagine */
private val danVectorRes = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

/*
 * Dan (2026-11-27): CARTONASELE GENERICE LA REZOLUTIA MINIATURILOR. ic_video_big / ic_song_big / dan_card_subtitle /
 * dan_card_image sunt webp 1536x1024 in drawable-nodpi = 6 MB fiecare in RAM, pe un card de 228 px (VLC original:
 * vectori < 1 KB). Profilare .253: incarcarea lor 1,8-2,7 s pe firul principal + redecodari. Aici se decodeaza DIRECT
 * la latimea din Setari -> "Rezolutie miniaturi" (ThumbnailsProvider.REST_THUMB_WIDTH), o singura data pe tip si
 * latime, impartit de toate cardurile. History (DanHistoryTvFragment) are codul lui propriu - neatins, ramane mare.
 * Pictogramele vectoriale (XML) nu sunt imagini -> null -> drumul vechi, neschimbat.
 *
 * Dan (2026-11-30): din 27.11 cartonasele sunt VECTORI - citirea de mai jos esua la fiecare apel si cache-ul nu se mai
 * facea. Acum: vector = true -> null fara nicio citire (apelantul pune vectorul direct); vector = false -> vectorul
 * desenat O DATA pe o poza de [width] (inaltimea dupa proportia lui), tinuta in cache. Imaginile raman pe drumul vechi.
 */
fun danSmallGenericBitmap(context: Context, @DrawableRes res: Int, width: Int = ThumbnailsProvider.REST_THUMB_WIDTH,
                          vector: Boolean = danVectorThumbs(context)): Bitmap? {
    if (vector && res in danVectorRes) return null
    val w = width.coerceAtLeast(1)
    val key = "dan_generic_small:$res:$w"
    BitmapCache.getBitmapFromMemCache(key)?.let { return it }
    return try {
        if (res in danVectorRes || run {
                    val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeResource(context.resources, res, b)
                    b.outWidth <= 0 || b.outHeight <= 0
                }) {
            danVectorRes.add(res)
            if (vector) return null
            val d = AppCompatResources.getDrawable(context, res) ?: return null
            val iw = d.intrinsicWidth
            val ih = d.intrinsicHeight
            if (iw <= 0 || ih <= 0) return null
            val h = (ih.toLong() * w / iw).toInt().coerceAtLeast(1)
            val drawn = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, w, h)
            d.draw(Canvas(drawn))
            BitmapCache.addBitmapToMemCache(key, drawn)
            return drawn
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, res, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= w) sample *= 2
        val decoded = BitmapFactory.decodeResource(context.resources, res,
                BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false }) ?: return null
        val bmp = if (decoded.width > w) {
            val h = (decoded.height.toLong() * w / decoded.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, w, h, true).also { if (it !== decoded) decoded.recycle() }
        } else decoded
        BitmapCache.addBitmapToMemCache(key, bmp)
        bmp
    } catch (e: Exception) { null }
}

@MainThread
fun updateImageView(bitmap: Bitmap?, target: View, vdb: ViewDataBinding?, updateScaleType: Boolean = true, tv: Boolean = false, card: Boolean = false) {
    if (bitmap === null || bitmap.width <= 1 || bitmap.height <= 1) return
    if (vdb !== null && !tv) {
        vdb.setVariable(BR.scaleType, if (card || danIsFmListMode(vdb)) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER)   /* Dan (2026-12-05): modul lista umple patratul */
        vdb.setVariable(BR.cover, BitmapDrawable(target.resources, bitmap))
        vdb.setVariable(BR.protocol, null)
        vdb.setVariable(BR.showProgress, false)
    } else when (target) {
        is ImageView -> {
            if (updateScaleType) target.scaleType = if (tv) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            target.setImageBitmap(bitmap)
            target.visibility = View.VISIBLE
        }
        is TextView -> {
            ViewCompat.setBackground(target, BitmapDrawable(target.context.resources, bitmap))
            target.text = null
        }
        is ImageCardView -> {
            target.mainImageView.scaleType = ImageView.ScaleType.CENTER_CROP
            target.mainImage = BitmapDrawable(target.resources, bitmap)
        }
    }
}

private suspend fun findInLibrary(item: MediaLibraryItem, isMedia: Boolean): MediaLibraryItem {
    if (isMedia && item.id == 0L) {
        val mw = item as MediaWrapper
        val type = mw.type
        val isMediaFile = type == MediaWrapper.TYPE_AUDIO || type == MediaWrapper.TYPE_VIDEO
        val uri = mw.uri
        val scheme = try {
            uri.scheme
        } catch (e: NullPointerException) {
            ""
        }
        if (!isMediaFile && !(type == MediaWrapper.TYPE_DIR && "upnp" == scheme)) return item
        if (isMediaFile && "file" == scheme) return withContext(Dispatchers.IO) { sMedialibrary.getMedia(uri) }
                ?: item
    }
    return item
}

@MainThread
@BindingAdapter(value = ["constraintRatio", "coverWidth"], requireAll = false)
fun constraintRatio(v: View, isSquare: Boolean, imageWidth: Int = -2) {
    if (imageWidth != -2) {
        val layoutParams: ViewGroup.LayoutParams = v.layoutParams
        layoutParams.width = imageWidth
        v.layoutParams = layoutParams
    }
    val constraintLayout = v.parent as? ConstraintLayout
    constraintLayout?.let {
        val constraintSet = ConstraintSet()
        constraintSet.clone(constraintLayout)
        constraintSet.setDimensionRatio(v.id, if (isSquare) "1" else "16:10")
        constraintSet.applyTo(constraintLayout)
    }
}
// Dan (2026-11-25): diagnostic TEMPORAR (DanDiag.FM_THUMB) - doar randurile din lista file manager-ului TV.
/**
 * Dan (2026-11-26): file manager, carduri MARI - elementele care au iesit "fara poza" in folderul curent nu se mai
 * cauta din nou la fiecare aparitie a cardului. Activ doar cat file managerul e deschis (FileBrowserTvFragment
 * il porneste si il goleste la fiecare intrare in folder / iesire) - la urmatoarea intrare se verifica din nou.
 */
object DanFmNoPicture {
    @Volatile var active = false
    private val uris = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun key(item: MediaLibraryItem) = (item as? MediaWrapper)?.uri?.toString()
    private fun isFmCard(binding: ViewDataBinding?) = binding?.javaClass?.simpleName == "MediaBrowserTvItemBindingImpl"
    fun isFmCardActive(binding: ViewDataBinding?) = active && isFmCard(binding)
    fun isKnown(item: MediaLibraryItem, binding: ViewDataBinding?): Boolean =
            active && isFmCard(binding) && key(item)?.let { uris.contains(it) } == true
    fun remember(item: MediaLibraryItem, binding: ViewDataBinding?) {
        if (active && isFmCard(binding)) key(item)?.let { uris.add(it) }
    }
    @Volatile private var owner: Any? = null
    /** pornit de file manager la intrarea in folder (lista goala); oprit doar de acelasi ecran care l-a pornit */
    fun start(who: Any) { uris.clear(); owner = who; active = true }
    fun stop(who: Any) { if (owner === who) { uris.clear(); owner = null; active = false } }
}

private fun danIsFmList(binding: ViewDataBinding?) = binding?.javaClass?.simpleName?.startsWith("MediaBrowserTvItem") == true
/** Dan (2026-11-30): randul unei piese din ecranul de playlist (MediaListActivity). */
/** Dan (2026-12-05): file manager in modul LISTA (media_browser_tv_item_list). */
private fun danIsFmListMode(binding: ViewDataBinding?) = binding?.javaClass?.simpleName?.startsWith("MediaBrowserTvItemList") == true
private fun danIsPlaylistRow(binding: ViewDataBinding?) = binding?.javaClass?.simpleName?.startsWith("ActivityMediaListTvItem") == true

/** Dan (2026-11-28): log TEMPORAR - file manager (FM_THUMB) sau randurile playlistului (PL_THUMB). */
private fun danThumbDiag(binding: ViewDataBinding?) = (org.videolan.tools.DanDiag.FM_THUMB && danIsFmList(binding)) ||
        (org.videolan.tools.DanDiag.PL_THUMB && binding?.javaClass?.simpleName?.startsWith("ActivityMediaListTvItem") == true)

/* Dan (2026-12-05): iconita generica in GRILA - orice FOLDER (local sau de retea) primeste iconita de folder, ca in modul
 * lista (getDefaultFolderDrawableBig = ic_folder_big); doar SERVERUL insusi (smb://SERVER/, fara cale) pastreaza iconita de
 * retea. Restul = getTvIconRes, neschimbat. History nu trece pe aici. */
fun danGridIconRes(item: MediaLibraryItem): Int {
    val mw = item as? MediaWrapper
    if (mw != null && item.itemType == MediaLibraryItem.TYPE_MEDIA && mw.type == MediaWrapper.TYPE_DIR) {
        val path = mw.uri?.path
        val server = mw.uri?.scheme != "file" && (path.isNullOrEmpty() || path == "/")
        if (server) return R.drawable.ic_network_big
        // Dan (2026-12-24): folder recunoscut ca DVD - iconul cu disc
        if (org.videolan.vlc.util.DanDvdFolder.isDvdFolder(org.videolan.resources.AppContextProvider.appContext, mw.uri)) return R.drawable.ic_folder_dvd_big
        return R.drawable.ic_folder_big
    }
    return getTvIconRes(item)
}
