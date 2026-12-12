package de.offscribe.android.asr

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import de.offscribe.core.asr.AsrModelKind
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.WordTiming
import de.offscribe.core.audio.PcmAudio
import de.offscribe.core.text.TranscriptText
import java.io.Closeable

/**
 * Offline speech recognition with sherpa-onnx, entirely on the device.
 *
 * [root] is a directory path, or an asset folder when [assets] is given (sherpa-onnx then reads the
 * model straight from the APK). The recognizer is not thread-safe: use one instance from one thread.
 *
 * [transcribe] decodes its input in one pass, and memory grows with the length. Recordings go through
 * [LongFormTranscriber], which hands over pieces of at most ~21 s; [MAX_SECONDS] guards direct calls.
 */
class SpeechToText(
    model: AsrModelSpec,
    root: String,
    assets: AssetManager? = null,
    numThreads: Int = DEFAULT_THREADS,
) : Closeable {
    private val recognizer: OfflineRecognizer

    /** Context [LongFormTranscriber] adds around each piece; depends on the model (E-022). */
    val paddingSamples: Long = model.paddingSamples

    init {
        fun path(name: String) = "$root/$name"
        val modelConfig = when (model.kind) {
            AsrModelKind.TRANSDUCER -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path(model.encoder),
                    decoder = path(model.decoder),
                    joiner = path(requireNotNull(model.joiner)),
                ),
                tokens = path(model.tokens),
                numThreads = numThreads,
                modelType = model.modelType,
                provider = "cpu",
                debug = false,
            )
            // Language fixed to German: the model does not detect it in sherpa-onnx (docs/benchmark.md).
            AsrModelKind.COHERE -> OfflineModelConfig(
                cohereTranscribe = OfflineCohereTranscribeModelConfig(
                    encoder = path(model.encoder),
                    decoder = path(model.decoder),
                    language = "de",
                    usePunct = true,
                    useItn = true,
                ),
                tokens = path(model.tokens),
                numThreads = numThreads,
                provider = "cpu",
                debug = false,
            )
        }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = model.featureDim),
            modelConfig = modelConfig,
            decodingMethod = "greedy_search",
        )
        recognizer = if (assets != null) OfflineRecognizer(assets, config) else OfflineRecognizer(config = config)
    }

    /** Transcribes mono audio at any sample rate (sherpa-onnx resamples to 16 kHz). */
    fun transcribe(audio: PcmAudio): String = transcribeTimed(audio).text

    /**
     * Like [transcribe], plus the start of each word in seconds from the start of [audio] (empty for models
     * without token times, e.g. Cohere; [WordTiming.fromTokens]).
     */
    fun transcribeTimed(audio: PcmAudio): RecognizedText {
        require(audio.durationSeconds <= MAX_SECONDS) {
            "Audio ist ${audio.durationSeconds.toInt()} s lang, der Test verarbeitet höchstens $MAX_SECONDS s am Stück"
        }
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(audio.samples, audio.sampleRate)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            val text = TranscriptText.normalize(result.text)
            val starts = WordTiming.fromTokens(result.tokens.toList(), result.timestamps.toList(), 0.0)
            return RecognizedText(text, starts)
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()

    /** Recognized text and the start of each of its words in seconds (may be empty). */
    class RecognizedText(val text: String, val wordStarts: List<Double>)

    companion object {
        const val DEFAULT_THREADS = 4
        const val MAX_SECONDS = 300
    }
}
