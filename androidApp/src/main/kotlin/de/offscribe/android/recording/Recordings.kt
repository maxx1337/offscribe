package de.offscribe.android.recording

import android.content.Context
import android.net.Uri
import de.offscribe.android.asr.TranscriptionJob
import de.offscribe.android.asr.TranscriptionService
import de.offscribe.core.asr.AsrModelSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/** A speech model whose files were checked. */
data class ReadyModel(val spec: AsrModelSpec, val dir: File)

/** Glue between the recorder, the recording folder and the transcription job. */
object Recordings {
    /**
     * The selected speech model and its checked folder, set by the recordings screen after its check (and reset
     * when the user picks another model). Hashing the model takes seconds, so the end of a recording only uses this.
     */
    @Volatile var model: ReadyModel? = null

    /** Transcribe each phone recording right after it ends, if the model is there and nothing else runs. */
    @Volatile var transcribeAfterRecording: Boolean = true

    /** Imported recordings waiting for the running transcription to end (E-021), oldest first. */
    private val waiting = ArrayDeque<String>()
    private var installed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun install(context: Context) {
        val app = context.applicationContext
        PhoneRecorder.onFinished = { ctx, id ->
            if (transcribeAfterRecording) transcribe(ctx, id)
        }
        AudioImporter.onImported = { ctx, id -> transcribeOrWait(ctx, id) }
        synchronized(waiting) {
            if (installed) return
            installed = true
        }
        // When a transcription ends, the next waiting import starts.
        scope.launch {
            TranscriptionJob.state.map { it?.running == true }.distinctUntilChanged().collect { running ->
                if (!running) startNextWaiting(app)
            }
        }
    }

    /**
     * After an import: transcribe now, or after the running transcription. While the model is still being checked
     * (cold start, app lock) the id waits; [startNextWaiting] runs again once the check is done.
     */
    fun transcribeOrWait(context: Context, id: String) {
        if (!transcribeAfterRecording) return
        synchronized(waiting) { waiting.addLast(id) }
        startNextWaiting(context)
    }

    /** Waiting transcriptions are dropped (the user cancelled); the recordings stay "nicht transkribiert". */
    fun clearWaiting() = synchronized(waiting) { waiting.clear() }

    /** Joined recordings' parts (E-033) need no transcription of their own any more. */
    fun dropWaiting(ids: Collection<String>) = synchronized(waiting) { waiting.removeAll { it in ids } }

    /** Number of imports waiting to be transcribed. */
    val waitingCount: Int get() = synchronized(waiting) { waiting.size }

    fun startNextWaiting(context: Context) {
        while (true) {
            val id = synchronized(waiting) {
                // Without a checked model the ids keep waiting (the check sets model and calls this again).
                if (TranscriptionJob.isRunning || model == null) return
                waiting.removeFirstOrNull()
            } ?: return
            if (transcribe(context, id)) return
            // Lost a race against another start: try again when that one ends. Otherwise (deleted, no model) skip it.
            if (TranscriptionJob.isRunning) {
                synchronized(waiting) { waiting.addFirst(id) }
                return
            }
        }
    }

    /**
     * Starts transcribing recording [id] in the background; the transcript is saved next to the audio.
     * Returns false without a checked model or while another transcription runs.
     */
    fun transcribe(context: Context, id: String): Boolean {
        val ready = model?.takeIf { it.dir.isDirectory } ?: return false
        val store = RecordingStore(context)
        val recording = store.get(id) ?: return false
        val audio = store.audioFile(id)
        val started = TranscriptionJob.start(
            context, ready.spec, ready.dir, Uri.fromFile(audio), recording.info.title,
            // Speakers are stored next to the transcript (sprecher.tsv) and named in the list (E-015).
            recognizeSpeakers = true, recordingId = id, transcriptFile = store.transcriptFile(id),
        )
        if (started) {
            // Allowed while the app is visible or still runs the recording service; otherwise it continues
            // without the service as long as Android keeps the process.
            runCatching { TranscriptionService.start(context) }
        }
        return started
    }
}
