package de.offscribe.android.speakers

import android.content.Context
import android.content.res.AssetManager
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import de.offscribe.core.asr.BundledModels
import de.offscribe.core.asr.ModelFile
import de.offscribe.core.speakers.ChunkSpeakers
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.RecordingDiarization
import de.offscribe.core.speakers.RecordingSpeakers
import de.offscribe.core.speakers.SpeakerTurn
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class SpeakerModelMissingException(message: String) : Exception(message)

class DiarizationCancelledException : Exception("Abgebrochen")

/**
 * Where the two speaker models are. sherpa-onnx reads either all files from the APK's assets or all from files,
 * so [assets] is set only when both are assets.
 */
class SpeakerModels(val assets: AssetManager?, val segmentation: String, val embedding: String)

/**
 * Finds the speaker models (E-013). pyannote community-1 segmentation (5.9 MB, E-026) is always in the APK.
 * CAM++ (28 MB) is in the APK of release builds only; debug builds use a copy pushed with adb to [devEmbeddingFile].
 * Every file is checked against [BundledModels] once per process before use.
 */
object SpeakerModelLocator {
    const val ASSET_DIR = "speakers"
    private val segmentation = BundledModels.PYANNOTE_SEGMENTATION
    private val embedding = BundledModels.CAMPPLUS_ZH_EN

    @Volatile private var located: SpeakerModels? = null

    /** adb target for debug builds: /sdcard/Android/data/<package>/files/models/speakers/<file>. */
    fun devEmbeddingFile(context: Context): File? =
        context.getExternalFilesDir("models")?.let { File(it, "$ASSET_DIR/${embedding.name}") }

    fun hasEmbeddingAsset(assets: AssetManager): Boolean = assets.list(ASSET_DIR)?.contains(embedding.name) == true

    @Synchronized
    fun locate(context: Context): SpeakerModels {
        // The adb copy of a debug build can vanish or change between runs: only reuse a result whose files still look right.
        located?.let { cached ->
            val embeddingFile = if (cached.assets == null) File(cached.embedding) else null
            if (embeddingFile == null || embeddingFile.length() == embedding.size) return cached
            located = null
        }
        val assets = context.assets
        verify(segmentation) { assets.open("$ASSET_DIR/${segmentation.name}") }
        val models = if (hasEmbeddingAsset(assets)) {
            verify(embedding) { assets.open("$ASSET_DIR/${embedding.name}") }
            SpeakerModels(assets, "$ASSET_DIR/${segmentation.name}", "$ASSET_DIR/${embedding.name}")
        } else {
            val dev = devEmbeddingFile(context)
            if (dev == null || !dev.isFile) {
                throw SpeakerModelMissingException(
                    "Sprechermodell fehlt. Diese Test-Version enthält es nicht; bitte per adb nach ${dev?.path ?: "(kein externer Speicher)"} kopieren.",
                )
            }
            verify(embedding) { dev.inputStream() }
            // File mode for both: copy the small segmentation model out of the APK (no backup, app-internal).
            val segFile = File(context.noBackupFilesDir, "$ASSET_DIR/${segmentation.name}")
            File(context.noBackupFilesDir, "$ASSET_DIR/model.int8.onnx").delete() // segmentation-3.0 before E-026
            if (!segFile.isFile || runCatching { verify(segmentation) { segFile.inputStream() } }.isFailure) {
                segFile.parentFile!!.mkdirs()
                assets.open("$ASSET_DIR/${segmentation.name}").use { input -> segFile.outputStream().use { input.copyTo(it) } }
                verify(segmentation) { segFile.inputStream() }
            }
            SpeakerModels(null, segFile.absolutePath, dev.absolutePath)
        }
        located = models
        return models
    }

    private fun verify(expected: ModelFile, open: () -> InputStream) {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        open().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                size += n
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (size != expected.size || hash != expected.sha256) {
            throw SpeakerModelMissingException("Sprechermodell ${expected.name} ist beschädigt oder falsch ($size Bytes, $hash)")
        }
    }
}

/**
 * Speaker diarization with sherpa-onnx: pyannote segmentation, CAM++ embeddings, FastClustering
 * ([DiarizationSettings], values from the benchmark). Not thread-safe.
 */
class SpeakerDiarizer(models: SpeakerModels, numThreads: Int = DEFAULT_THREADS) : Closeable {
    private val rate = DiarizationSettings.SAMPLE_RATE
    private val embeddingConfig = SpeakerEmbeddingExtractorConfig(model = models.embedding, numThreads = numThreads)
    private val diarization = OfflineSpeakerDiarization(
        assetManager = models.assets,
        config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = models.segmentation),
                numThreads = numThreads,
            ),
            embedding = embeddingConfig,
            clustering = FastClusteringConfig(numClusters = -1, threshold = DiarizationSettings.CLUSTER_THRESHOLD),
            minDurationOn = DiarizationSettings.MIN_DURATION_ON,
            minDurationOff = DiarizationSettings.MIN_DURATION_OFF,
        ),
    )
    private val extractor = SpeakerEmbeddingExtractor(models.assets, embeddingConfig)

    /** Length of an embedding (192 for CAM++); the speaker database is created with it. */
    val dimension: Int = extractor.dim()

    /** Diarizes 16-kHz audio of one chunk; turn times are relative to the chunk. */
    fun diarize(samples: FloatArray, offsetSeconds: Double, isCancelled: () -> Boolean = { false }): ChunkSpeakers {
        if (samples.isEmpty()) return ChunkSpeakers(offsetSeconds, emptyList(), emptyMap())
        val turns = diarization.process(samples).map { SpeakerTurn(it.start.toDouble(), it.end.toDouble(), it.speaker) }
        return ChunkSpeakers.compute(offsetSeconds, turns) { turn ->
            if (isCancelled()) throw DiarizationCancelledException()
            embed(samples, turn)
        }
    }

    /** Embedding of the audio of [turn] within [samples], or null if the turn has no audio there. */
    fun embed(samples: FloatArray, turn: SpeakerTurn): FloatArray? {
        val from = (turn.startSeconds * rate).toInt().coerceIn(0, samples.size)
        val to = (turn.endSeconds * rate).toInt().coerceIn(from, samples.size)
        if (to <= from) return null
        return embed(samples.copyOfRange(from, to))
    }

    fun embed(samples: FloatArray): FloatArray {
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(samples, rate)
            stream.inputFinished()
            return extractor.compute(stream)
        } finally {
            stream.release()
        }
    }

    override fun close() {
        diarization.release()
        extractor.release()
    }

    companion object {
        const val DEFAULT_THREADS = 4
    }
}

/**
 * Finds the speakers of a recording of any length: 16-kHz audio is collected in chunks of [chunkSeconds]
 * ([DiarizationSettings.CHUNK_SECONDS]), each chunk is diarized when full, and [RecordingSpeakers] joins the
 * chunks' speakers. Memory: one chunk. Feed audio in order with [accept], then call [finish]. Not thread-safe.
 */
class LongFormDiarizer(
    private val diarizer: SpeakerDiarizer,
    chunkSeconds: Int = DiarizationSettings.CHUNK_SECONDS,
    /** Checked before each chunk and each embedding; when true, diarization stops with [DiarizationCancelledException]. */
    private val isCancelled: () -> Boolean = { false },
    /** Called before a chunk is diarized, with the chunk's start in seconds (for progress display). */
    private val onChunk: (Double) -> Unit = {},
) {
    private val rate = DiarizationSettings.SAMPLE_RATE
    private val chunk = FloatArray(chunkSeconds * rate)
    private var fill = 0
    private var offset = 0L
    private val speakers = RecordingSpeakers()

    /** Time spent diarizing so far. */
    var millis = 0L
        private set

    fun accept(samples: FloatArray) {
        var pos = 0
        while (pos < samples.size) {
            val n = minOf(chunk.size - fill, samples.size - pos)
            samples.copyInto(chunk, fill, pos, pos + n)
            fill += n
            pos += n
            if (fill == chunk.size) process()
        }
    }

    fun finish(): RecordingDiarization {
        if (fill > 0) process()
        return speakers.result()
    }

    private fun process() {
        val start = offset.toDouble() / rate
        onChunk(start)
        if (isCancelled()) throw DiarizationCancelledException()
        val audio = if (fill == chunk.size) chunk else chunk.copyOf(fill)
        val t0 = SystemClock.elapsedRealtime()
        speakers.add(diarizer.diarize(audio, start, isCancelled))
        millis += SystemClock.elapsedRealtime() - t0
        offset += fill
        fill = 0
    }
}
