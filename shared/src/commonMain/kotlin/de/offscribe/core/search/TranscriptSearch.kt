package de.offscribe.core.search

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.speakers.RecordingSpeakerData

/**
 * One transcribed recording as the search sees it. [piecePersons] holds, per transcript piece, the confirmed
 * person (ID in the speaker database) who says it, or null; it is empty when the recording has no speakers.
 */
class SearchDocument(
    val recordingId: String,
    val title: String,
    val startedAtMillis: Long,
    val segments: List<TranscriptSegment>,
    val piecePersons: List<Long?>,
) {
    init {
        require(piecePersons.isEmpty() || piecePersons.size == segments.size) { "One person entry per piece" }
    }

    /** Folded texts, computed once per document (a search folds only the query). */
    internal val foldedSegments: List<TranscriptSearch.Folded> by lazy { segments.map { TranscriptSearch.fold(it.text) } }
    internal val foldedTitle: TranscriptSearch.Folded by lazy { TranscriptSearch.fold(title) }

    companion object {
        /** The document of a stored recording; [speakers] may be null (not recognized or unreadable). */
        fun of(info: RecordingInfo, segments: List<TranscriptSegment>, speakers: RecordingSpeakerData?): SearchDocument =
            of(info.id, info.title, info.startedAtMillis, segments, speakers)

        /** As above, from the parts (Swift keeps no [RecordingInfo] per list entry). */
        fun of(
            recordingId: String,
            title: String,
            startedAtMillis: Long,
            segments: List<TranscriptSegment>,
            speakers: RecordingSpeakerData?,
        ): SearchDocument {
            val persons = if (speakers == null) {
                emptyList()
            } else {
                segments.map { s -> speakers.speakerOf(s.startSeconds, s.endSeconds)?.let { speakers.speakers[it].personId } }
            }
            return SearchDocument(recordingId, title, startedAtMillis, segments, persons)
        }
    }
}

/** Rolling time windows for the date filter (no time zone needed). */
enum class SearchPeriod(val label: String, val days: Int?) {
    ALL("Alle", null),
    WEEK("7 Tage", 7),
    MONTH("30 Tage", 30),
    YEAR("12 Monate", 365);

    /** Earliest start time included, or null for no limit. */
    fun fromMillis(nowMillis: Long): Long? = days?.let { nowMillis - it * DAY_MILLIS }

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
    }
}

/** Narrows the hits: only pieces of [personId], only recordings started in [fromMillis, untilMillis]. */
class SearchFilter(val personId: Long? = null, val fromMillis: Long? = null, val untilMillis: Long? = null) {
    fun includes(startedAtMillis: Long): Boolean =
        (fromMillis == null || startedAtMillis >= fromMillis) && (untilMillis == null || startedAtMillis <= untilMillis)
}

/** Characters [start] until before [end] of a text. */
class TextRange(val start: Int, val end: Int) {
    override fun equals(other: Any?) = other is TextRange && other.start == start && other.end == end
    override fun hashCode() = start * 31 + end
    override fun toString() = "$start..<$end"
}

/**
 * A found place. [pieceIndex] is the transcript piece, or [TITLE] when only the title matches (open at the
 * start). [snippet] is the piece text, shortened around the first match; [highlights] mark the matches in it.
 */
class SearchHit(
    val recordingId: String,
    val title: String,
    val startedAtMillis: Long,
    val pieceIndex: Int,
    val startSeconds: Double,
    val snippet: String,
    val highlights: List<TextRange>,
) {
    companion object {
        const val TITLE = -1
    }
}

/** Hits, newest recording first and in transcript order within a recording; at most the requested number. */
class SearchResult(val hits: List<SearchHit>, val recordingCount: Int, val truncated: Boolean) {
    companion object {
        val EMPTY = SearchResult(emptyList(), 0, false)
    }
}

/**
 * Full-text search over all transcripts on the phone. Runs in memory over the transcripts the list already
 * loaded; nothing is stored. A piece matches when it contains every word of the query (words shorter than
 * [MIN_QUERY_LENGTH] are left out), ignoring case and the accents of Latin letters ("muller" and "MÜLLER" find
 * "Müller", "Strasse" finds "Straße", "dvorak" finds "Dvořák"; "Mueller" does not find "Müller").
 */
object TranscriptSearch {
    const val MIN_QUERY_LENGTH = 2
    const val DEFAULT_LIMIT = 300
    const val SNIPPET_LENGTH = 160

    /** The query's words, folded, without words shorter than [MIN_QUERY_LENGTH]; empty: nothing to search. */
    fun terms(query: String): List<String> =
        fold(query).text.split(WHITESPACE).filter { it.length >= MIN_QUERY_LENGTH }.distinct()

    fun search(
        documents: List<SearchDocument>,
        query: String,
        filter: SearchFilter = SearchFilter(),
        limit: Int = DEFAULT_LIMIT,
    ): SearchResult {
        val terms = terms(query)
        if (terms.isEmpty()) return SearchResult.EMPTY
        val hits = ArrayList<SearchHit>()
        var recordings = 0
        var truncated = false
        for (doc in documents.sortedWith(compareByDescending<SearchDocument> { it.startedAtMillis }.thenBy { it.recordingId })) {
            if (!filter.includes(doc.startedAtMillis)) continue
            val found = ArrayList<SearchHit>()
            doc.segments.forEachIndexed { index, segment ->
                if (filter.personId != null && doc.piecePersons.getOrNull(index) != filter.personId) return@forEachIndexed
                match(segment.text, doc.foldedSegments[index], terms)?.let { (snippet, highlights) ->
                    found += SearchHit(doc.recordingId, doc.title, doc.startedAtMillis, index, segment.startSeconds, snippet, highlights)
                }
            }
            // The title alone counts only without a speaker filter (a title has no speaker).
            if (found.isEmpty() && filter.personId == null) {
                match(doc.title, doc.foldedTitle, terms)?.let { (snippet, highlights) ->
                    found += SearchHit(doc.recordingId, doc.title, doc.startedAtMillis, SearchHit.TITLE, 0.0, snippet, highlights)
                }
            }
            if (found.isEmpty()) continue
            recordings++
            for (hit in found) {
                if (hits.size < limit) hits += hit else truncated = true
            }
        }
        return SearchResult(hits, recordings, truncated)
    }

    /** Snippet and highlights if [text] contains all [terms] (folded), else null. */
    private fun match(text: String, folded: Folded, terms: List<String>): Pair<String, List<TextRange>>? {
        val ranges = ArrayList<TextRange>()
        for (term in terms) {
            var from = folded.text.indexOf(term)
            if (from < 0) return null
            while (from >= 0) {
                ranges += folded.original(from, from + term.length)
                from = folded.text.indexOf(term, from + term.length)
            }
        }
        val merged = merge(ranges)
        return snippet(text, merged)
    }

    private fun merge(ranges: List<TextRange>): List<TextRange> {
        val sorted = ranges.sortedBy { it.start }
        val out = ArrayList<TextRange>()
        for (r in sorted) {
            val last = out.lastOrNull()
            if (last != null && r.start <= last.end) out[out.size - 1] = TextRange(last.start, maxOf(last.end, r.end)) else out += r
        }
        return out
    }

    /** The whole text when short, else a window around the first match cut at spaces, with "…" at cut ends. */
    private fun snippet(text: String, ranges: List<TextRange>): Pair<String, List<TextRange>> {
        if (text.length <= SNIPPET_LENGTH) return text to ranges
        val first = ranges.first()
        var start = (first.start - SNIPPET_LENGTH / 3).coerceAtLeast(0)
        var end = (start + SNIPPET_LENGTH).coerceAtMost(text.length)
        start = (end - SNIPPET_LENGTH).coerceAtLeast(0)
        // Whole words: move inward to the next space, but never past the first match.
        if (start > 0) text.indexOf(' ', start).takeIf { it in start until first.start }?.let { start = it + 1 }
        if (end < text.length) text.lastIndexOf(' ', end).takeIf { it >= first.end }?.let { end = it }
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        val shift = prefix.length - start
        // Matches cut by the snippet's edge keep their visible part.
        val inside = ranges.filter { it.end > start && it.start < end }
            .map { TextRange(maxOf(it.start, start) + shift, minOf(it.end, end) + shift) }
        return (prefix + text.substring(start, end) + suffix) to inside
    }

    /** Lower case without accents; [map] gives the original index of each folded character. */
    internal class Folded(val text: String, private val map: IntArray, private val original: String) {
        /**
         * The original range of folded [start] until [end]. A match that starts or ends inside an expanded
         * character ("ss" of "ß") covers the whole character, and combining accents after it belong to it.
         */
        fun original(start: Int, end: Int): TextRange {
            var e = map[end - 1] + 1
            while (e < original.length && isCombining(original[e])) e++
            return TextRange(map[start], e)
        }
    }

    internal fun fold(text: String): Folded {
        val out = StringBuilder(text.length)
        val map = ArrayList<Int>(text.length)
        text.forEachIndexed { i, c ->
            // Decomposed accents ("u" + U+0308) are dropped like the precomposed ones.
            if (isCombining(c)) return@forEachIndexed
            val f = FOLD[c] ?: c.lowercaseChar().let { FOLD[it] ?: it.toString() }
            for (ch in f) {
                out.append(ch)
                map += i
            }
        }
        return Folded(out.toString(), map.toIntArray(), text)
    }

    private fun isCombining(c: Char) = c in '\u0300'..'\u036F'


    private val WHITESPACE = Regex("\\s+")

    private val FOLD: Map<Char, String> = buildMap {
        fun put(chars: String, to: String) = chars.forEach { put(it, to) }
        put("àáâãäåāăą", "a")
        put("çćč", "c")
        put("ď", "d")
        put("èéêëēėęě", "e")
        put("ğ", "g")
        put("ìíîïīį", "i")
        put("ł", "l")
        put("ñńň", "n")
        put("òóôõöøōő", "o")
        put("ř", "r")
        put("śšş", "s")
        put("ť", "t")
        put("ùúûüūůű", "u")
        put("ýÿ", "y")
        put("źżž", "z")
        put("ß", "ss")
        put("æ", "ae")
        put("œ", "oe")
        // Typographic quotes and dashes like the plain ones.
        put("‘’‚", "'")
        put("“”„", "\"")
        put("–—", "-")
        put(" ", " ")
    }
}
