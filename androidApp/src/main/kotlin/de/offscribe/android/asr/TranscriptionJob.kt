package de.offscribe.android.asr

import de.offscribe.core.recording.RecordingFiles
import de.offscribe.android.errors.UserErrors
import de.offscribe.android.recording.TranscriptionStatusFile
import de.offscribe.core.recording.TranscriptionOutcome
import de.offscribe.core.recording.TranscriptionStatus
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import de.offscribe.android.speakers.DiarizationCancelledException
import de.offscribe.android.speakers.LongFormDiarizer
import de.offscribe.android.speakers.SpeakerDiarizer
import de.offscribe.android.speakers.SpeakerModelLocator
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.asr.AsrModelSpec
import de.offscribe.core.asr.TranscriptSegment
import de.offscribe.core.recording.TranscriptCodec
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.RecordingSpeakerData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** State of the current (or last) transcription. */
data class TranscriptionJobState(
    val fileName: String,
    val running: Boolean,
    val stage: String,
    /** Share of the file decoded so far, when the duration is known. */
    val fraction: Float? = null,
    /** Pieces recognized so far. */
    val partial: List<TranscriptSegment> = emptyList(),
    val result: TranscriptionResult? = null,
    val error: String? = null,
    /** Set when a recording from the recording folder is transcribed (not a picked test file). */
    val recordingId: String? = null,
)

class TranscriptionCancelledException : Exception("Abgebrochen")

/**
 * The one transcription that may run at a time, owned by the process and not by a screen: it keeps going when
 * the user leaves the screen or the app. [TranscriptionService] keeps the process alive meanwhile (E-010).
 *
 * sherpa-onnx recognizers are not thread-safe and imports must not race a decode, so everything that touches
 * the recognizer or the model files runs on [worker].
 */
object TranscriptionJob {
    @OptIn(ExperimentalCoroutinesApi::class)
    val worker: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow<TranscriptionJobState?>(null)
    val state: StateFlow<TranscriptionJobState?> = _state.asStateFlow()

    val isRunning: Boolean get() = _state.value?.running == true

    @Volatile private var cancelRequested = false

    // Only touched on [worker].
    private var speechToText: SpeechToText? = null
    private var speechToTextDir: String? = null
    private var speakerDiarizer: SpeakerDiarizer? = null

    /**
     * Starts transcribing [uri]; returns false while another transcription runs.
     * With [transcriptFile], the result is saved there ([TranscriptCodec]) before the job reports the end, and the
     * recognized speakers next to it (`sprecher.tsv`, E-015; earlier decisions carried over, kept when none were recognized).
     */
    fun start(
        context: Context,
        model: AsrModelSpec,
        modelDir: File,
        uri: Uri,
        fileName: String,
        recognizeSpeakers: Boolean = true,
        recordingId: String? = null,
        transcriptFile: File? = null,
    ): Boolean {
        synchronized(this) {
            if (isRunning) return false
            cancelRequested = false
            _state.value = TranscriptionJobState(fileName, running = true, stage = "Lese Audio …", recordingId = recordingId)
        }
        val app = context.applicationContext
        // Kept next to the recording, so the list can say why a transcript is missing (also after the app was ended).
        val statusDir = transcriptFile?.parentFile
        fun status(outcome: TranscriptionOutcome?, message: String? = null) {
            statusDir ?: return
            runCatching { TranscriptionStatusFile.write(statusDir, outcome?.let { TranscriptionStatus(it, System.currentTimeMillis(), message) }) }
        }
        scope.launch {
            try {
                val result = withContext(worker) {
                    status(TranscriptionOutcome.RUNNING)
                    val result = run(app, model, modelDir, uri, fileName, recognizeSpeakers)
                    if (transcriptFile == null) return@withContext result
                    saveTranscript(transcriptFile, result.segments)
                    status(null)
                    // Speakers next to it, with earlier decisions carried over. Failing here must not cost the transcript.
                    val speakers = result.speakers?.diarization?.let { RecordingSpeakerData.of(it, DiarizationSettings.EMBEDDING_MODEL_ID) }
                    try {
                        SpeakerStore.saveAfterTranscription(transcriptFile.parentFile!!, speakers)
                        result
                    } catch (e: Exception) {
                        result.copy(speakers = null, speakerError = "Sprecher nicht gespeichert: ${UserErrors.describe(e)}")
                    }
                }
                _state.update { it?.copy(running = false, stage = "Fertig", fraction = 1f, result = result, partial = emptyList()) }
            } catch (e: TranscriptionCancelledException) {
                status(TranscriptionOutcome.CANCELLED)
                _state.update { it?.copy(running = false, stage = "Abgebrochen", error = "Transkription abgebrochen") }
            } catch (e: Exception) {
                val message = UserErrors.describe(e)
                status(TranscriptionOutcome.FAILED, message)
                _state.update { it?.copy(running = false, stage = "Fehler", error = message) }
            }
        }
        return true
    }

    /** Stops the running transcription at the next piece of audio. */
    fun cancel() {
        if (isRunning) cancelRequested = true
    }

    /** Frees the recognizer, e.g. before the model files are replaced. Runs after any running transcription. */
    suspend fun releaseRecognizer() = withContext(worker) {
        speechToText?.close()
        speechToText = null
        speechToTextDir = null
        speakerDiarizer?.close()
        speakerDiarizer = null
    }

    /** Writes next to the target and renames, so a crash never leaves half a transcript. */
    private fun saveTranscript(file: File, segments: List<TranscriptSegment>) {
        // A new transcription replaces the user's corrections and the version they were made on. Removed first,
        // so a crash in between can never pair the new transcript with an old "original".
        val original = File(file.parentFile, RecordingFiles.TRANSCRIPT_ORIGINAL)
        if (original.exists() && !original.delete()) throw java.io.IOException("Alte Originalfassung ließ sich nicht entfernen")
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(TranscriptCodec.encode(segments))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw java.io.IOException("Transkript konnte nicht gespeichert werden")
        }
    }

    private fun stage(text: String, fraction: Float? = null) =
        _state.update { it?.copy(stage = text, fraction = fraction ?: it.fraction) }

    private fun run(
        context: Context,
        model: AsrModelSpec,
        dir: File,
        uri: Uri,
        fileName: String,
        recognizeSpeakers: Boolean,
    ): TranscriptionResult {
        var loadMillis: Long? = null
        if (speechToTextDir != dir.absolutePath) {
            speechToText?.close()
            speechToText = null
        }
        val stt = speechToText ?: run {
            stage("Lade Modell …")
            val start = SystemClock.elapsedRealtime()
            SpeechToText(model, dir.absolutePath).also {
                loadMillis = SystemClock.elapsedRealtime() - start
                speechToText = it
                speechToTextDir = dir.absolutePath
            }
        }
        // Speakers (E-013): from the same decoding pass. Without the model, transcription goes on without speakers.
        var speakerError: String? = null
        val diarizer = if (!recognizeSpeakers) null else try {
            speakerDiarizer ?: run {
                stage("Lade Sprechermodelle …")
                SpeakerDiarizer(SpeakerModelLocator.locate(context)).also { speakerDiarizer = it }
            }
        } catch (e: Exception) {
            speakerError = e.message ?: e.toString()
            null
        }
        var longFormDiarizer = diarizer?.let { d ->
            LongFormDiarizer(d, isCancelled = { cancelRequested }) { at -> stage("Erkenne Sprecher ab ${"%.0f".format(at)} s …") }
        }
        // A failing speaker step must not cost the transcript: note it and go on without speakers.
        fun speakersFailed(e: Exception) {
            if (e is TranscriptionCancelledException) throw e
            if (e is DiarizationCancelledException) throw TranscriptionCancelledException()
            speakerError = "Sprechererkennung fehlgeschlagen: ${e.message ?: e}"
            longFormDiarizer = null
        }
        // Decode, resample and cut at pauses piece by piece (LongFormTranscriber, E-009): no length limit.
        val start = SystemClock.elapsedRealtime()
        var lastPercent = -1
        val (segments, seconds) = LongFormTranscriber(
            context.assets,
            stt,
            onSegment = { segment -> _state.update { it?.copy(partial = it.partial + segment) } },
            onAudio = { samples ->
                try {
                    longFormDiarizer?.accept(samples)
                } catch (e: Exception) {
                    speakersFailed(e)
                }
            },
        ).use { transcriber ->
            AudioDecoder.decode(
                context,
                uri,
                onProgress = { fraction ->
                    val percent = (fraction * 100).toInt()
                    if (percent != lastPercent) {
                        lastPercent = percent
                        stage("Transkribiere … $percent % (${"%.0f".format(transcriber.seconds)} s Audio)", fraction.toFloat())
                    }
                },
                onChunk = { samples, rate ->
                    if (cancelRequested) throw TranscriptionCancelledException()
                    transcriber.accept(samples, rate)
                },
            )
            stage("Transkribiere letzten Abschnitt …")
            val pieces = transcriber.finish()
            if (transcriber.totalSamples == 0L) throw AudioDecodeException("Die Audiodatei ist leer")
            pieces to transcriber.seconds
        }
        val lfd = longFormDiarizer
        val speakers = if (lfd != null && diarizer != null) {
            if (cancelRequested) throw TranscriptionCancelledException()
            stage("Erkenne Sprecher im letzten Abschnitt …")
            try {
                SpeakerStore.recognize(context, lfd.finish(), diarizer.dimension, lfd.millis)
            } catch (e: Exception) {
                speakersFailed(e)
                null
            }
        } else {
            null
        }
        // Transcription time without speaker recognition, so the RTF stays comparable with the benchmark.
        val decodeMillis = SystemClock.elapsedRealtime() - start - (lfd?.millis ?: 0L)
        return TranscriptionResult(fileName, model.displayName, segments, seconds, loadMillis, decodeMillis, peakRssMb(), speakers, speakerError)
    }

    /** Peak resident memory of the app process (VmHWM), the figure the benchmark reports as "Peak RSS". */
    private fun peakRssMb(): Long? = runCatching {
        File("/proc/self/status").readLines().first { it.startsWith("VmHWM:") }
            .filter(Char::isDigit).toLong() / 1024
    }.getOrNull()
}
