package de.offscribe.android.recording

import android.content.Context
import android.net.Uri
import de.offscribe.android.asr.AsrModels
import de.offscribe.android.asr.TranscriptionJob
import de.offscribe.android.asr.TranscriptionService
import java.io.File

/** Glue between the recorder, the recording folder and the transcription job. */
object Recordings {
    /**
     * Folder of the checked speech model, set by the recordings screen after its check. Hashing the model takes
     * seconds, so the end of a recording only uses this result.
     */
    @Volatile var modelDir: File? = null

    /** Transcribe each phone recording right after it ends, if the model is there and nothing else runs. */
    @Volatile var transcribeAfterRecording: Boolean = true

    fun install() {
        PhoneRecorder.onFinished = { context, id ->
            if (transcribeAfterRecording) transcribe(context, id)
        }
    }

    /**
     * Starts transcribing recording [id] in the background; the transcript is saved next to the audio.
     * Returns false without a checked model or while another transcription runs.
     */
    fun transcribe(context: Context, id: String): Boolean {
        val dir = modelDir?.takeIf { it.isDirectory } ?: return false
        val store = RecordingStore(context)
        val recording = store.get(id) ?: return false
        val audio = store.audioFile(id)
        val started = TranscriptionJob.start(
            context, AsrModels.spec, dir, Uri.fromFile(audio), recording.info.title,
            // Speakers are not stored with recordings yet (E-013); skip the extra diarization time until they are.
            recognizeSpeakers = false, recordingId = id, transcriptFile = store.transcriptFile(id),
        )
        if (started) {
            // Allowed while the app is visible or still runs the recording service; otherwise it continues
            // without the service as long as Android keeps the process.
            runCatching { TranscriptionService.start(context) }
        }
        return started
    }
}
