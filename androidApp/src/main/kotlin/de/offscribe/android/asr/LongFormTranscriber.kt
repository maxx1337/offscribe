package de.offscribe.android.asr

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import de.offscribe.core.asr.BundledModels
import de.offscribe.core.asr.LongFormSettings
import de.offscribe.core.asr.SampleRange
import de.offscribe.core.asr.SegmentPlanner
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.audio.PcmAudio
import de.offscribe.core.audio.Resampler
import java.io.Closeable
import java.security.MessageDigest

/**
 * Transcribes recordings of any length: audio is resampled to 16 kHz, Silero VAD cuts it at pauses
 * (pieces of at most [LongFormSettings.MAX_SPEECH_SECONDS]), and every piece plus a little context goes to
 * [stt] on its own. Memory stays flat: only the audio still needed for the next pieces is kept.
 *
 * Feed audio in order with [accept], then call [finish]. Not thread-safe.
 */
class LongFormTranscriber(
    assets: AssetManager,
    private val stt: SpeechToText,
    /** Gets every 16-kHz sample in order, e.g. for speaker diarization from the same decoding pass. */
    private val onAudio: (FloatArray) -> Unit = {},
    private val onSegment: (TranscriptSegment) -> Unit = {},
) : Closeable {
    private val rate = LongFormSettings.SAMPLE_RATE
    private val vad = Vad(
        assetManager = assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = VAD_ASSET,
                threshold = LongFormSettings.VAD_THRESHOLD,
                minSilenceDuration = LongFormSettings.MIN_SILENCE_SECONDS,
                minSpeechDuration = LongFormSettings.MIN_SPEECH_SECONDS,
                windowSize = LongFormSettings.VAD_WINDOW_SIZE,
                maxSpeechDuration = LongFormSettings.MAX_SPEECH_SECONDS,
            ),
            sampleRate = rate,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        ),
    )
    private val planner = SegmentPlanner(stt.paddingSamples)
    private val segments = mutableListOf<TranscriptSegment>()
    private var resampler: Resampler? = null

    // 16 kHz audio from absolute index historyStart on, for slicing pieces with context.
    private var history = FloatArray(rate * 60)
    private var historyStart = 0L
    private var historyLength = 0
    private val window = FloatArray(LongFormSettings.VAD_WINDOW_SIZE)
    private var windowFill = 0
    private var finished = false

    /** 16 kHz samples received so far. */
    var totalSamples = 0L
        private set

    val seconds: Double get() = totalSamples.toDouble() / rate

    init {
        verifyVadAsset(assets)
    }

    /** Adds mono audio at any sample rate (it must stay the same for one recording). */
    fun accept(samples: FloatArray, sampleRate: Int) {
        check(!finished) { "already finished" }
        val r = resampler ?: Resampler(sampleRate, rate).also { resampler = it }
        require(r.inputRate == sampleRate) { "Abtastrate wechselt mitten in der Aufnahme ($sampleRate statt ${r.inputRate} Hz)" }
        feed(r.process(samples))
    }

    /** Ends the recording; returns all pieces in order (also delivered one by one to onSegment). */
    fun finish(): List<TranscriptSegment> {
        check(!finished) { "already finished" }
        resampler?.let { feed(it.flush()) }
        finished = true
        if (windowFill > 0) vad.acceptWaveform(window.copyOf(windowFill))
        vad.flush()
        drainVad()
        planner.finish(totalSamples)?.let(::recognize)
        return segments.toList()
    }

    private fun feed(samples: FloatArray) {
        if (samples.isNotEmpty()) onAudio(samples)
        appendHistory(samples)
        totalSamples += samples.size
        // Silero works on fixed windows; keep the remainder for the next call.
        var pos = 0
        while (pos < samples.size) {
            val n = minOf(window.size - windowFill, samples.size - pos)
            samples.copyInto(window, windowFill, pos, pos + n)
            windowFill += n
            pos += n
            if (windowFill == window.size) {
                vad.acceptWaveform(window.copyOf())
                windowFill = 0
                drainVad()
            }
        }
    }

    private fun drainVad() {
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            if (segment.samples.isEmpty()) continue
            planner.add(segment.start.toLong(), segment.samples.size.toLong())?.let(::recognize)
        }
        trimHistory()
    }

    private fun recognize(range: SampleRange) {
        val from = maxOf(range.start, historyStart)
        val to = minOf(range.end, historyStart + historyLength)
        if (to <= from) return
        val audio = history.copyOfRange((from - historyStart).toInt(), (to - historyStart).toInt())
        val recognized = stt.transcribeTimed(PcmAudio(audio, rate))
        val start = from.toDouble() / rate
        val segment = TranscriptSegment(
            range.start.toDouble() / rate,
            range.end.toDouble() / rate,
            recognized.text,
            recognized.wordStarts.map { it + start },
        )
        segments += segment
        onSegment(segment)
    }

    private fun appendHistory(samples: FloatArray) {
        if (historyLength + samples.size > history.size) {
            history = history.copyOf(maxOf(history.size * 2, historyLength + samples.size))
        }
        samples.copyInto(history, historyLength)
        historyLength += samples.size
    }

    /**
     * Drops audio no future piece can need: before the pending piece's context, and, while nothing is pending,
     * anything older than the longest piece the VAD can still emit.
     */
    private fun trimHistory() {
        val margin = ((LongFormSettings.MAX_SPEECH_SECONDS + 10) * rate).toLong()
        val keepFrom = if (planner.hasPending) planner.keepFrom else maxOf(planner.keepFrom, totalSamples - margin)
        val drop = (keepFrom - historyStart).coerceIn(0, historyLength.toLong()).toInt()
        if (drop == 0) return
        history.copyInto(history, 0, drop, historyLength)
        historyLength -= drop
        historyStart += drop
    }

    override fun close() = vad.release()

    companion object {
        /** Asset path, from the build (androidApp/build.gradle.kts, task fetchSileroVad). */
        const val VAD_ASSET = "vad/silero_vad.onnx"

        @Volatile private var vadVerified = false

        /** The asset is checked once per process against [BundledModels.SILERO_VAD]. */
        private fun verifyVadAsset(assets: AssetManager) {
            if (vadVerified) return
            val expected = BundledModels.SILERO_VAD
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            assets.open(VAD_ASSET).use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    size += n
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            check(size == expected.size && hash == expected.sha256) { "Eingebautes VAD-Modell ist beschädigt ($hash)" }
            vadVerified = true
        }
    }
}
