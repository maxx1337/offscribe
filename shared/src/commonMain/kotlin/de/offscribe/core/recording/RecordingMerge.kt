package de.offscribe.core.recording

import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.speakers.JoinedSpeakers
import de.offscribe.core.speakers.RecordingSpeakerData
import de.offscribe.core.speakers.RecordingSpeakersCodec
import kotlin.math.abs
import kotlin.math.roundToLong

/** One recording inside a joined recording (E-033): where it starts there and how long it is. */
class RecordingPart(val id: String, val offsetSeconds: Double, val durationSeconds: Double) {
    init {
        require(RecordingFiles.isValidId(id)) { "Invalid part id" }
        require(offsetSeconds >= 0 && offsetSeconds.isFinite()) { "Invalid offset" }
        require(durationSeconds >= 0 && durationSeconds.isFinite()) { "Invalid duration" }
    }

    val endSeconds: Double get() = offsetSeconds + durationSeconds

    override fun equals(other: Any?) =
        other is RecordingPart && other.id == id && other.offsetSeconds == offsetSeconds && other.durationSeconds == durationSeconds
    override fun hashCode() = id.hashCode()
    override fun toString() = "RecordingPart($id, $offsetSeconds, $durationSeconds)"
}

/**
 * `teile.txt` of a joined recording: a version line, then one line per part in playing order:
 * id, offset seconds and duration seconds, separated by tabs.
 */
object RecordingPartsCodec {
    private const val HEADER = "offscribe-teile 1"

    fun encode(parts: List<RecordingPart>): String = buildString {
        appendLine(HEADER)
        for (p in parts) appendLine("${p.id}\t${p.offsetSeconds}\t${p.durationSeconds}")
    }

    /** @throws IllegalArgumentException if [text] is not a valid parts file. */
    @Throws(IllegalArgumentException::class)
    fun decode(text: String): List<RecordingPart> {
        val lines = text.lines()
        require(lines.firstOrNull() == HEADER) { "Not a parts file" }
        val parts = lines.drop(1).filter { it.isNotEmpty() }.map { line ->
            val f = line.split('\t')
            require(f.size == 3) { "Malformed line" }
            RecordingPart(
                f[0],
                requireNotNull(f[1].toDoubleOrNull()) { "Invalid offset" },
                requireNotNull(f[2].toDoubleOrNull()) { "Invalid duration" },
            )
        }
        require(parts.map { it.id }.toSet().size == parts.size) { "Part listed twice" }
        return parts
    }

    /** Null for a file that is not readable (the joined recording then shows no parts and cannot be split). */
    fun decodeOrNull(text: String): List<RecordingPart>? = runCatching { decode(text) }.getOrNull()
}

/** A file to write into a recording folder: name from [RecordingFiles], content as text; null content removes it. */
class RecordingFileContent(val name: String, val content: String?)

/** What the platform reads from one recording before joining it. */
class MergeSource(
    val info: RecordingInfo,
    /** 16-kHz samples the platform wrote of this recording into the joined `audio.wav`. */
    val sampleCount: Long,
    /** File contents, null when the file is not there. */
    val transcript: String?,
    val transcriptOriginal: String?,
    val speakers: String?,
    val marks: String?,
)

/** What the platform reads from one part before splitting a joined recording; [MISSING] for a part that is gone. */
class SplitSource private constructor(
    val transcript: String?,
    val transcriptOriginal: String?,
    val speakers: String?,
    val missing: Boolean,
) {
    constructor(transcript: String?, transcriptOriginal: String?, speakers: String?) : this(transcript, transcriptOriginal, speakers, false)

    companion object {
        /** The part's folder is gone: it gets nothing, the other parts still keep exactly their own time. */
        val MISSING = SplitSource(null, null, null, true)
    }
}

/** The joined recording's files except `audio.wav`, which the platform writes. */
class MergeResult(
    val info: RecordingInfo,
    val parts: List<RecordingPart>,
    val files: List<RecordingFileContent>,
    /** Not every part had a transcript: the joined recording is transcribed as a whole. */
    val needsTranscription: Boolean,
)

/**
 * Joining recordings into one (E-033), without changing them: the joined recording is a new folder with the audio
 * one after the other (`audio.wav`, 16 kHz), the transcripts, speakers and marks moved by each part's offset, and
 * `teile.txt` with the parts. The parts stay as they are and are hidden from the list while the joined recording
 * exists. Splitting deletes the joined recording; before that, [split] carries the user's corrections and speaker
 * decisions back into the parts.
 *
 * Pure logic on file contents; the platform concatenates the audio and reads and writes the files.
 */
object RecordingMerge {
    const val MIN_PARTS = 2
    const val MAX_PARTS = 20
    const val SAMPLE_RATE = RecordingFiles.PHONE_SAMPLE_RATE

    /** Times within this distance count as the same (transcript times are written as decimal text). */
    private const val SAME_TIME_SECONDS = 0.002

    /**
     * Why the selection cannot be joined, or null. [count]: selected recordings; [joined]: some of them are joined
     * recordings themselves; [notReady]: some have no playable audio yet (Plaud download or decryption missing);
     * [busy]: one of them is being transcribed or recorded.
     */
    fun problem(count: Int, joined: Boolean, notReady: Boolean, busy: Boolean): String? = when {
        count < MIN_PARTS -> "Wähle mindestens zwei Aufnahmen."
        count > MAX_PARTS -> "Höchstens $MAX_PARTS Aufnahmen auf einmal."
        joined -> "Verbundene Aufnahmen lassen sich nicht noch einmal verbinden. Trenne sie zuerst."
        notReady -> "Eine Aufnahme ist noch nicht vollständig geladen oder entschlüsselt."
        busy -> "Eine der Aufnahmen wird gerade transkribiert. Warte, bis sie fertig ist."
        else -> null
    }

    /** Proposed order: by start time, oldest first. */
    fun defaultOrder(infos: List<RecordingInfo>): List<RecordingInfo> =
        infos.sortedWith(compareBy({ it.startedAtMillis }, { it.id }))

    /** Proposed title: the first part's title and how many follow, e.g. "Sitzung (+2)". */
    fun defaultTitle(titles: List<String>): String {
        val first = titles.firstOrNull() ?: return "Verbundene Aufnahme"
        val suffix = if (titles.size > 1) " (+${titles.size - 1})" else ""
        val room = TranscriptEdits.MAX_TITLE_LENGTH - suffix.length
        val head = if (first.length > room) first.take(room - 1).trimEnd() + "…" else first
        return head + suffix
    }

    /**
     * The joined recording [id] titled [title] from [sources] in playing order. Its start is the earliest start of
     * the parts. The transcript is joined only if every part has one; otherwise [MergeResult.needsTranscription].
     */
    @Throws(IllegalArgumentException::class)
    fun merge(id: String, title: String, startedAtMillis: Long, sources: List<MergeSource>): MergeResult {
        require(sources.size in MIN_PARTS..MAX_PARTS) { "Join 2 to $MAX_PARTS recordings" }
        require(sources.none { it.info.source == RecordingSource.JOINED }) { "Joined recordings cannot be joined again" }
        require(sources.map { it.info.id }.toSet().size == sources.size) { "A recording is listed twice" }
        require(sources.all { it.sampleCount >= 0 }) { "Invalid length" }
        val parts = mutableListOf<RecordingPart>()
        var samples = 0L
        for (s in sources) {
            parts += RecordingPart(s.info.id, samples.toDouble() / SAMPLE_RATE, s.sampleCount.toDouble() / SAMPLE_RATE)
            samples += s.sampleCount
        }
        val info = RecordingInfo(id, RecordingSource.JOINED, title, startedAtMillis)
        val files = mutableListOf(
            RecordingFileContent(RecordingFiles.INFO, RecordingInfoCodec.encode(info)),
            RecordingFileContent(RecordingFiles.PARTS, RecordingPartsCodec.encode(parts)),
        )
        val transcripts = sources.map { s -> s.transcript?.let { runCatching { TranscriptCodec.decode(it) }.getOrNull() } }
        val complete = transcripts.all { it != null }
        if (complete) {
            files += RecordingFileContent(RecordingFiles.TRANSCRIPT, TranscriptCodec.encode(shifted(transcripts.map { it!! }, parts)))
            if (sources.any { it.transcriptOriginal != null }) {
                val originals = sources.mapIndexed { i, s ->
                    s.transcriptOriginal?.let { runCatching { TranscriptCodec.decode(it) }.getOrNull() } ?: transcripts[i]!!
                }
                files += RecordingFileContent(RecordingFiles.TRANSCRIPT_ORIGINAL, TranscriptCodec.encode(shifted(originals, parts)))
            }
            val speakers = sources.mapIndexed { i, s ->
                JoinedSpeakers.Part(s.speakers?.let { runCatching { RecordingSpeakersCodec.decode(it) }.getOrNull() }, parts[i].offsetSeconds)
            }
            JoinedSpeakers.join(speakers)?.let { files += RecordingFileContent(RecordingFiles.SPEAKERS, RecordingSpeakersCodec.encode(it)) }
        }
        val marks = sources.flatMapIndexed { i, s ->
            val offset = (parts[i].offsetSeconds * 1000).roundToLong()
            s.marks?.let { RecordingMarksCodec.decodeOrNull(it) }.orEmpty().map { it + offset }
        }
        if (marks.isNotEmpty()) files += RecordingFileContent(RecordingFiles.MARKS, RecordingMarksCodec.encode(marks))
        return MergeResult(info, parts, files, needsTranscription = !complete)
    }

    private fun shifted(transcripts: List<List<TranscriptSegment>>, parts: List<RecordingPart>): List<TranscriptSegment> =
        transcripts.flatMapIndexed { i, segments ->
            val o = parts[i].offsetSeconds
            segments.map { TranscriptSegment(it.startSeconds + o, it.endSeconds + o, it.text) }
        }

    /** Ids of all recordings that belong to one of the joined recordings with these `teile.txt` contents. */
    fun hiddenIds(partsFiles: List<String>): Set<String> =
        partsFiles.flatMap { RecordingPartsCodec.decodeOrNull(it).orEmpty() }.map { it.id }.toSet()

    /** The part playing at [seconds] of the joined recording (index into [parts]), or null before the first. */
    fun partAt(parts: List<RecordingPart>, seconds: Double): Int? =
        parts.indices.lastOrNull { parts[it].offsetSeconds <= seconds }

    /**
     * Files to write into each part (index as in [parts]) before the joined recording is deleted, so nothing the
     * user did in the joined recording is lost:
     *
     * - Transcript: when the part's transcript has the same pieces (same times) as the joined one within the part,
     *   corrected texts are written to the part; its recognized version is kept as `transkript-original.tsv` like
     *   any correction. When the part has no transcript (the joined recording was transcribed as a whole), it gets
     *   the joined transcript within its time. When the joined recording was transcribed again (other times), the
     *   part keeps its own transcript.
     * - Speakers: see [JoinedSpeakers.splitBack]; only written with a transcript to go with.
     *
     * [joinedTranscript], [joinedSpeakers]: contents of the joined recording's files, null when not there.
     * [sources]: one per part of `teile.txt`, [SplitSource.MISSING] for a part whose folder is gone.
     */
    fun split(
        parts: List<RecordingPart>,
        joinedTranscript: String?,
        joinedSpeakers: String?,
        sources: List<SplitSource>,
    ): List<List<RecordingFileContent>> {
        require(parts.size == sources.size) { "One source per part" }
        val joined = joinedTranscript?.let { runCatching { TranscriptCodec.decode(it) }.getOrNull() }
        val speakers = joinedSpeakers?.let { runCatching { RecordingSpeakersCodec.decode(it) }.getOrNull() }
        // A joined speaker's embedding goes to one part only: the one where it speaks most.
        val mainPart = speakers?.let { data ->
            data.speakers.indices.associateWith { j ->
                parts.indices.maxByOrNull { p ->
                    data.turns.filter { it.speaker == j }.sumOf { t ->
                        (minOf(t.endSeconds, end(parts, p)) - maxOf(t.startSeconds, parts[p].offsetSeconds)).coerceAtLeast(0.0)
                    }
                }
            }
        }
        return parts.mapIndexed { p, part ->
            val source = sources[p].takeUnless { it.missing } ?: return@mapIndexed emptyList()
            val files = mutableListOf<RecordingFileContent>()
            val own = source.transcript?.let { runCatching { TranscriptCodec.decode(it) }.getOrNull() }
            val start = part.offsetSeconds
            val stop = end(parts, p)
            val slice = joined?.filter { it.startSeconds >= start - SAME_TIME_SECONDS && it.startSeconds < stop - SAME_TIME_SECONDS }
                ?.map { TranscriptSegment(it.startSeconds - start, it.endSeconds - start, it.text) }
            var hasTranscript = own != null
            if (slice != null) {
                if (own == null) {
                    files += RecordingFileContent(RecordingFiles.TRANSCRIPT, TranscriptCodec.encode(slice))
                    hasTranscript = true
                } else if (sameTimes(own, slice) && TranscriptEdits.differs(own, slice)) {
                    val original = source.transcriptOriginal?.let { runCatching { TranscriptCodec.decode(it) }.getOrNull() }
                    // The part's own times stay exactly as they were; only the texts change.
                    val corrected = own.mapIndexed { i, o -> TranscriptSegment(o.startSeconds, o.endSeconds, slice[i].text) }
                    if (original != null && !TranscriptEdits.differs(original, corrected)) {
                        // Back to the recognized version ("Original wiederherstellen" in the joined recording).
                        files += RecordingFileContent(RecordingFiles.TRANSCRIPT, source.transcriptOriginal)
                        files += RecordingFileContent(RecordingFiles.TRANSCRIPT_ORIGINAL, null)
                    } else {
                        if (source.transcriptOriginal == null) {
                            files += RecordingFileContent(RecordingFiles.TRANSCRIPT_ORIGINAL, TranscriptCodec.encode(own))
                        }
                        files += RecordingFileContent(RecordingFiles.TRANSCRIPT, TranscriptCodec.encode(corrected))
                    }
                }
            }
            if (speakers != null && hasTranscript) {
                val ownSpeakers = source.speakers?.let { runCatching { RecordingSpeakersCodec.decode(it) }.getOrNull() }
                // Own speakers only belong to the own transcript; a part without one takes the joined speakers.
                val base = if (own != null) ownSpeakers else null
                if (own == null || base != null) {
                    JoinedSpeakers.splitBack(speakers, start, stop, base) { j -> mainPart?.get(j) == p }
                        ?.takeIf { base == null || it != base }
                        ?.let { files += RecordingFileContent(RecordingFiles.SPEAKERS, RecordingSpeakersCodec.encode(it)) }
                }
            }
            files
        }
    }

    /** End of part [p] in the joined recording; the last part takes everything after its start. */
    private fun end(parts: List<RecordingPart>, p: Int): Double =
        if (p == parts.lastIndex) Double.MAX_VALUE else parts[p + 1].offsetSeconds

    private fun sameTimes(a: List<TranscriptSegment>, b: List<TranscriptSegment>): Boolean =
        a.size == b.size && a.indices.all {
            abs(a[it].startSeconds - b[it].startSeconds) < SAME_TIME_SECONDS && abs(a[it].endSeconds - b[it].endSeconds) < SAME_TIME_SECONDS
        }
}
