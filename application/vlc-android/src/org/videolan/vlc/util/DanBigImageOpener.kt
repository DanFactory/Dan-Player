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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.Display
import androidx.annotation.WorkerThread
import org.videolan.libvlc.LibVLC
import org.videolan.resources.VLCInstance
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * Dan (2026-09-27): deschiderea unei imagini mai mari decat ecranul.
 *
 * O poza de 3840 x 5760 inseamna ~88 MB pe un singur cadru, si VLC aloca mai multe cadre plus
 * un convertor. De acolo venea ecranul negru la pozele mari: alocarea eseua si lantul de filtre
 * era desfacut imediat dupa ce era construit.
 *
 * Nu exista un "reglaj de rezolutie maxima" de ridicat: limita din demuxorul de imagini e pe
 * octetii fisierului (134 MB), iar vout-ul GLES isi micsoreaza deja singur formatul la textura
 * maxima a placii. Ce lipsea era sa nu cerem de la inceput mai mult decat poate arata ecranul.
 *
 * Deci: se citeste doar antetul pozei (inJustDecodeBounds - zero memorie), si daca latura mare
 * trece de rezolutia ecranului se scrie o copie micsorata in cache-ul temporar si se deschide
 * aceea. Micsorarea se face cu sarire de pixeli (inSampleSize), deci nici aici nu se desface
 * poza intreaga in memorie.
 *
 * Pozele de pe retea se aduc o singura data local si se citesc de acolo - altfel ar fi doua
 * descarcari pentru aceeasi poza (una ca sa o masuram, una ca sa o citeasca VLC).
 *
 * Nu se atinge nimic altceva din redare: singurul efect e fisierul dat playerului, si numai
 * pentru imagini.
 */
object DanBigImageOpener {

    private const val TAG = "VLC/DanBigImage"
    private const val DIR_NAME = "dan_img_open"

    /* Cat se accepta sa se aduca de pe retea pentru o poza. */
    private const val MAX_FETCH_BYTES = 64L * 1024 * 1024

    /* gif e scos INTENTIONAT: un gif animat ar fi inlocuit cu un singur cadru. */
    private val EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "avif", "tif", "tiff")

    /* Formate pe care Android le decodeaza dar VLC nu: tabelul demuxorului de imagini
     * (modules/demux/image.c) cunoaste XCF, PNG, GIF, TIFF, BMP, PCX, LBM, PNM, MXPEG, JPEG,
     * WEBP, BPG, SVG, TARGA - AVIF/HEIC/HEIF nu apar. Fara conversie fisierul nu e recunoscut
     * ca imagine, nu se gaseste nicio pista video si ramane playerul audio, cu ecran gol.
     * Deci pentru ele se scrie intotdeauna o copie JPEG/PNG, oricat de mici ar fi. */
    private val UNKNOWN_TO_VLC = setOf("avif", "heic", "heif")

    /* Ce a dat gres in sesiunea curenta nu se mai reincearca la fiecare deschidere. */
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * @return calea de deschis in locul celei primite, sau null ca sa se deschida cea originala.
     */
    @WorkerThread
    fun substitute(ctx: Context, uri: Uri): Uri? {
        val name = uri.lastPathSegment ?: uri.path ?: return null
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty() || ext !in EXTENSIONS) return null

        val key = uri.toString()
        if (key in failed) return null

        return try {
            prepare(ctx, uri, key, ext)
        } catch (e: Exception) {
            Log.w(TAG, "nu s-a putut pregati imaginea $key: $e")
            failed.add(key)
            null
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "memorie insuficienta pentru $key")
            failed.add(key)
            null
        }
    }

    private fun prepare(ctx: Context, uri: Uri, key: String, ext: String): Uri? {
        val dir = File(ctx.cacheDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) return null

        val stamp = java.security.MessageDigest.getInstance("MD5")
                .digest(key.toByteArray())
                .joinToString("") { "%02x".format(it) }

        val limit = screenLongestSide(ctx)

        /* Copia gata facuta se cauta PRIMA, inaintea oricarei atingeri de retea: altfel
         * originalul s-ar descarca din nou la fiecare deschidere, degeaba. */
        val smallJpg = File(dir, "$stamp.$limit.jpg")
        val smallPng = File(dir, "$stamp.$limit.png")
        if (smallJpg.exists()) return Uri.fromFile(smallJpg)
        if (smallPng.exists()) return Uri.fromFile(smallPng)

        /* Formatele pe care VLC nu le cunoaste se convertesc intotdeauna, oricat de mici ar fi:
         * fara conversie nu se vede nimic, nici mare nici mic. */
        var mustConvert = ext in UNKNOWN_TO_VLC

        val isLocal = uri.scheme.isSchemeFile()

        /* Fisierul de pe disc de la care se porneste. */
        val source: File
        if (isLocal) {
            source = File(uri.path ?: return null)
            if (!source.exists()) return null
        } else {
            /* Dan (2026-12-19): copia adusa pastreaza terminatia reala (".src.jpg", ".src.png"...) - motorul
             * recunoaste dupa ea JPEG-urile fara antet JFIF/Exif ca poze (modules/demux/image.c, IsJpegByExt). */
            source = File(dir, "$stamp.src.$ext")
            if (!source.exists() && !fetch(ctx, uri, key, dir, stamp, source)) return null
        }

        /* Dan (2026-12-19): motorul VLC 3 citeste doar WebP-ul simplu (cu pierderi, bucata "VP8 ").
         * WebP fara pierderi ("VP8L") sau extins ("VP8X": transparenta, animatie, date) nu e recunoscut
         * ("cannot identify audio or video codec") desi Android il citeste (miniatura exista) -> mereu copie
         * convertita, ca la AVIF/HEIC. Un WebP animat se deschide ca imagine fixa. */
        if (ext == "webp" && !mustConvert) mustConvert = !isSimpleWebp(source)

        /* Doar antetul: afla dimensiunile fara sa aloce nimic. */
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            failed.add(key)
            return null
        }

        if (!mustConvert && max(bounds.outWidth, bounds.outHeight) <= limit) {
            /* Incape pe ecran si VLC il poate citi: nu se schimba nimic. Local se deschide
             * originalul, de pe retea fisierul deja adus (ca sa nu se descarce a doua oara). */
            return if (isLocal) null else Uri.fromFile(source)
        }

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > limit) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeFile(source.absolutePath, opts)
        if (bitmap == null) {
            failed.add(key)
            return null
        }

        /* JPEG pierde transparenta, deci pozele cu transparenta se salveaza PNG. */
        val alpha = bitmap.hasAlpha()
        val dest = if (alpha) smallPng else smallJpg
        val format = if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val partial = File(dir, dest.name + ".part")
        val written = try {
            FileOutputStream(partial).use { bitmap.compress(format, 95, it) }
        } catch (e: Exception) {
            Log.w(TAG, "nu s-a putut scrie copia micsorata: $e")
            false
        }
        bitmap.recycle()

        if (!written || !partial.renameTo(dest)) {
            partial.delete()
            failed.add(key)
            return null
        }

        Log.i(TAG, "imagine pregatita pentru deschidere: $ext " +
                "${bounds.outWidth}x${bounds.outHeight} -> /$sample (ecran $limit)" +
                if (mustConvert) " [convertita, VLC nu citeste $ext]" else "")

        /* Originalul adus de pe retea nu mai e folosit la nimic; copia de aici e suficienta. */
        if (!isLocal) source.delete()

        return Uri.fromFile(dest)
    }

    /** WebP simplu = "RIFF" ... "WEBP" "VP8 " (singurul fel citit de motorul VLC 3). Antet necitit -> false (se converteste). */
    private fun isSimpleWebp(f: File): Boolean = try {
        val h = ByteArray(16)
        val n = java.io.FileInputStream(f).use { it.read(h) }
        n >= 16 && String(h, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(h, 8, 8, Charsets.ISO_8859_1) == "WEBPVP8 "
    } catch (e: Exception) { false }

    private fun fetch(ctx: Context, uri: Uri, key: String, dir: File, stamp: String,
                      source: File): Boolean {
        val libVlc = VLCInstance.getInstance(ctx) as? LibVLC ?: return false
        val partial = File(dir, source.name + ".part")
        if (!libVlc.fetchToFile(uri.toString(), partial.absolutePath, MAX_FETCH_BYTES)) {
            failed.add(key)
            return false
        }
        if (!partial.renameTo(source)) {
            partial.delete()
            return false
        }
        return true
    }

    /** Latura mare a ecranului fizic - dincolo de ea nu se vede nimic in plus. */
    private fun screenLongestSide(ctx: Context): Int {
        var side = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val manager = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                manager?.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.let {
                    side = max(it.physicalWidth, it.physicalHeight)
                }
            } catch (e: Exception) {
                Log.w(TAG, "nu s-a putut citi rezolutia ecranului: $e")
            }
        }
        if (side <= 0) {
            val metrics = ctx.resources.displayMetrics
            side = max(metrics.widthPixels, metrics.heightPixels)
        }
        return side.coerceAtLeast(1920)
    }
}
