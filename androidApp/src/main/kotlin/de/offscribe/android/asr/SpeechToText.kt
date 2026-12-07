package de.offscribe.android.asr

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.audio.PcmAudio
import de.offscribe.core.text.TranscriptText
import java.io.Closeable

/**
 * Offline speech recognition with sherpa-onnx, entirely on the device.
 *
 * [root] is a directory path, or an asset folder when [assets] is given (sherpa-onnx then reads the
 * model straight from the APK). The recognizer is not thread-safe: use one instance from one thread.
 *
 * Spike scope: the whole input is decoded in one pass. Long recordings need VAD segmentation first
 * (roadmap, phase 2); until then [MAX_SECONDS] guards against running out of memory.
 */
class SpeechToText(
    model: AsrModelSpec,
    root: String,
    assets: AssetManager? = null,
    numThreads: Int = DEFAULT_THREADS,
) : Closeable {
    private val recognizer: OfflineRecognizer

    init {
        fun path(name: String) = "$root/$name"
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path(model.encoder),
                    decoder = path(model.decoder),
                    joiner = path(model.joiner),
                ),
                tokens = path(model.tokens),
                numThreads = numThreads,
                modelType = model.modelType,
                provider = "cpu",
                debug = false,
            ),
            decodingMethod = "greedy_search",
        )
        recognizer = if (assets != null) OfflineRecognizer(assets, config) else OfflineRecognizer(config = config)
    }

    /** Transcribes mono audio at any sample rate (sherpa-onnx resamples to 16 kHz). */
    fun transcribe(audio: PcmAudio): String {
        require(audio.durationSeconds <= MAX_SECONDS) {
            "Audio ist ${audio.durationSeconds.toInt()} s lang, der Test verarbeitet höchstens $MAX_SECONDS s am Stück"
        }
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(audio.samples, audio.sampleRate)
            recognizer.decode(stream)
            return TranscriptText.normalize(recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()

    companion object {
        const val DEFAULT_THREADS = 4
        const val MAX_SECONDS = 300
    }
}
