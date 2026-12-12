package de.offscribe.core.asr

/**
 * Small models that ship inside the app (E-009: under 10 MB, fetched at build time with a pinned hash,
 * never committed). The app checks them against these values before use, like downloaded models.
 */
object BundledModels {
    /** Shown next to the speaker recognition switch (CC BY 4.0 requires naming the source of the segmentation). */
    const val SPEAKER_ATTRIBUTION =
        "Sprechertrennung: pyannote speaker-diarization-community-1 (Segmentierung, CC BY 4.0, nach ONNX exportiert), " +
            "3D-Speaker CAM++ (Apache 2.0), sherpa-onnx."

    /**
     * Silero VAD (snakers4/silero-vad, MIT), as mirrored for sherpa-onnx:
     * huggingface.co/csukuangfj/vad at revision fba88cd2e921609e7675c3aaf51e0b9b295da4bc (same file as bench/).
     */
    val SILERO_VAD = ModelFile("silero_vad.onnx", 1_807_522, "a35ebf52fd3ce5f1469b2a36158dba761bc47b973ea3382b3186ca15b1f5af28")

    /**
     * Segmentation of pyannote speaker-diarization-community-1 (CC BY 4.0), our fp32 ONNX export for sherpa-onnx
     * (E-026): repo maxx1337/offscribe-models at commit f5d2ca08ad967cd99490e06253fb6d18f45172a3,
     * speakers/pyannote-community-1-segmentation/ (export script and source revision there; same file as
     * bench/offbench/config.py, SEGMENTATION_COMMUNITY1). Replaces segmentation-3.0 int8.
     */
    val PYANNOTE_SEGMENTATION = ModelFile("segmentation-community-1.onnx", 5_916_630, "4025bba0905b13ac24f2530aac4892c85a0371895ff40e2fb8347d172c9e401c")

    /**
     * 3D-Speaker CAM++ zh_en advanced (Apache-2.0), as mirrored for sherpa-onnx:
     * huggingface.co/csukuangfj/speaker-embedding-models at revision a8055d6daef723a6a4ecf4de233708575bf4994f
     * (same file as bench/, EMBEDDING_MODELS). 28 MB, above the 10-MB rule of E-009: only release builds carry it,
     * debug builds take a copy placed by hand (E-013, wish of the user 2026-12-07).
     */
    val CAMPPLUS_ZH_EN = ModelFile("3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx", 28_281_165, "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b")
}

/**
 * Settings for transcribing long recordings: Silero VAD cuts the audio at pauses, each piece is recognized
 * on its own, so memory no longer grows with the recording's length. Values from bench/offbench/asr.py and
 * bench/tools/longform_padding.py (docs/benchmark.md: ±0.3 s context lowers FastConformer's long-form WER 6.8 % → 6.0 %).
 */
object LongFormSettings {
    /** Silero VAD and the speech models work at 16 kHz. */
    const val SAMPLE_RATE = 16_000
    const val VAD_THRESHOLD = 0.5f
    const val MIN_SILENCE_SECONDS = 0.25f
    const val MIN_SPEECH_SECONDS = 0.25f
    /** Longer speech is split; keeps the recognizer's memory small (one pass over 219 s peaked at 1.9 GB on an iPhone 14). */
    const val MAX_SPEECH_SECONDS = 20f
    const val VAD_WINDOW_SIZE = 512
    /** Audio the VAD may hold before it must emit segments. */
    const val VAD_BUFFER_SECONDS = 60f
    /** Context added around each VAD segment, taken from the recording itself. */
    const val PADDING_SECONDS = 0.3

    val paddingSamples: Long get() = (PADDING_SECONDS * SAMPLE_RATE).toLong()
}

/** Half-open sample range [start, end). */
class SampleRange(val start: Long, val end: Long) {
    val length: Long get() = end - start

    override fun equals(other: Any?) = other is SampleRange && other.start == start && other.end == end
    override fun hashCode() = start.hashCode() * 31 + end.hashCode()
    override fun toString() = "[$start, $end)"
}

/**
 * Turns VAD segments into the ranges that go to the recognizer: each segment gets up to [padding] samples of
 * context on both sides, but never more than half of the pause to its neighbour, so no word is recognized twice.
 *
 * Segments must arrive in order. A segment is returned once its right neighbour (or the end) is known,
 * i.e. one segment late.
 */
class SegmentPlanner(private val padding: Long = LongFormSettings.paddingSamples) {
    private var pendingStart = -1L
    private var pendingEnd = -1L
    private var previousEnd = 0L
    private var first = true

    init {
        require(padding >= 0) { "padding must not be negative" }
    }

    /** Adds the next VAD segment; returns the previous one, padded. */
    fun add(start: Long, length: Long): SampleRange? {
        require(length > 0) { "empty segment" }
        require(pendingStart < 0 || start >= pendingStart) { "segments out of order" }
        val ready = if (pendingStart >= 0) emit(nextStart = start, totalSamples = Long.MAX_VALUE) else null
        pendingStart = start
        pendingEnd = start + length
        return ready
    }

    /** Ends the recording ([totalSamples] long); returns the last segment, padded, if any. */
    fun finish(totalSamples: Long): SampleRange? {
        if (pendingStart < 0) return null
        val ready = emit(nextStart = totalSamples, totalSamples = totalSamples)
        pendingStart = -1
        pendingEnd = -1
        return ready
    }

    /** A segment is waiting for its right neighbour. */
    val hasPending: Boolean get() = pendingStart >= 0

    /** Samples before this index are no longer needed for padding. */
    val keepFrom: Long
        get() = if (pendingStart < 0) previousEnd else maxOf(0, pendingStart - padding)

    private fun emit(nextStart: Long, totalSamples: Long): SampleRange {
        val gapBefore = if (first) pendingStart else (pendingStart - previousEnd) / 2
        val gapAfter = if (totalSamples == Long.MAX_VALUE) (nextStart - pendingEnd) / 2 else nextStart - pendingEnd
        val start = pendingStart - gapBefore.coerceIn(0, padding)
        val end = minOf(pendingEnd + gapAfter.coerceIn(0, padding), totalSamples)
        previousEnd = pendingEnd
        first = false
        return SampleRange(start, maxOf(end, start))
    }
}

/**
 * One recognized piece of a long recording. [wordStarts] holds, if the model gave token times (transducer models,
 * not Cohere), the start of each word of [text] in seconds from the beginning of the recording (see [WordTiming]);
 * empty otherwise. Times are never edited; after a correction they may no longer match the words.
 */
class TranscriptSegment(val startSeconds: Double, val endSeconds: Double, val text: String, val wordStarts: List<Double>) {
    constructor(startSeconds: Double, endSeconds: Double, text: String) : this(startSeconds, endSeconds, text, emptyList())

    /** The same piece [offsetSeconds] later (negative: earlier), word times included. */
    fun shifted(offsetSeconds: Double): TranscriptSegment =
        TranscriptSegment(startSeconds + offsetSeconds, endSeconds + offsetSeconds, text, wordStarts.map { it + offsetSeconds })

    /** The same piece and times with another text. */
    fun withText(newText: String): TranscriptSegment = TranscriptSegment(startSeconds, endSeconds, newText, wordStarts)
}

object TranscriptFormat {
    /** "m:ss" below an hour, "h:mm:ss" above. */
    fun timestamp(seconds: Double): String {
        val total = seconds.toLong().coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        fun two(v: Long) = v.toString().padStart(2, '0')
        return if (h > 0) "$h:${two(m)}:${two(s)}" else "$m:${two(s)}"
    }

    /** Plain text of all segments, one paragraph per segment, each with its start time. */
    fun withTimestamps(segments: List<TranscriptSegment>): String =
        segments.filter { it.text.isNotBlank() }.joinToString("\n") { "[${timestamp(it.startSeconds)}] ${it.text}" }

    /** All recognized text in one line. */
    fun plain(segments: List<TranscriptSegment>): String =
        segments.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
}
