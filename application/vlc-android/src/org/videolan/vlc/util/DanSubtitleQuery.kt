package org.videolan.vlc.util

import org.videolan.resources.opensubtitles.Data
import java.text.Normalizer
import java.util.Calendar
import kotlin.math.abs

/**
 * Dan (2026-12-28): bifa "Ignora anul" din Descarcare subtitrari. OpenSubtitles cauta DOAR in anul gasit in
 * text, iar anul din numele fisierului difera uneori de al lor (Avatar: Fire and Ash - 2025 in fisier, 2024
 * la ei) si filmul lipsea din rezultate.
 */
object DanSubtitleQuery {

    /** [title] = ce se trimite fara an (cu S01E02, daca exista), [year] = anul din numele fisierului. */
    data class Parsed(val title: String, val year: Int)

    private val YEAR = Regex("(?<=[ ._\\-(\\[])((?:19|20)\\d{2})(?=[ ._\\-)\\]]|$)")
    private val DATE_TAIL = Regex("^[ ._-]\\d{2}[ ._-]\\d{2}(?!\\d)")   // emisiuni zilnice: 2024.05.12
    private val EPISODE = Regex("(?i)(?<![a-z0-9])(s\\d{1,2}[ ._-]?e\\d{1,3}|\\d{1,2}x\\d{2,3})(?![a-z0-9])")
    private const val EDGE = " ._-([)]"

    /** null = numele nu are an (sau e doar anul, ca "1917.mkv") - se cauta exact ca inainte. */
    fun parse(name: String, maxYear: Int = Calendar.getInstance().get(Calendar.YEAR) + 1): Parsed? {
        val match = YEAR.findAll(name).lastOrNull {
            it.value.toInt() in 1900..maxYear && !DATE_TAIL.containsMatchIn(name.substring(it.range.last + 1))
                    && name.substring(0, it.range.first).any { c -> c.isLetterOrDigit() }
        } ?: return null
        val title = name.substring(0, match.range.first).trim { it in EDGE }
        val episode = if (EPISODE.containsMatchIn(title)) null else EPISODE.find(name, match.range.last + 1)?.value
        return Parsed(if (episode != null) "$title $episode" else title, match.value.toInt())
    }

    private fun plain(text: String?) = Normalizer.normalize(text.orEmpty(), Normalizer.Form.NFD).lowercase().filter { it.isLetterOrDigit() }

    /**
     * Rezultatele fara an + cele cu an (altfel "Hamlet" din 1996 se pierde printre celelalte), fara dubluri.
     * Intai acelasi titlu cu anul la cel mult un an diferenta, apoi acelasi titlu, apoi restul, in ordinea primita.
     */
    fun merge(parsed: Parsed, withoutYear: List<Data>, withYear: List<Data>): List<Data> {
        val wanted = plain(EPISODE.replace(parsed.title, ""))
        fun rank(data: Data): Int {
            val feature = data.attributes.featureDetails
            val sameTitle = plain(feature.title) == wanted || plain(feature.parentTitle) == wanted
            return when {
                !sameTitle -> 2
                feature.year?.let { abs(it - parsed.year) <= 1 } == true -> 0
                else -> 1
            }
        }
        return (withoutYear + withYear).distinctBy { it.attributes.subtitleId }.sortedBy { rank(it) }
    }
}
