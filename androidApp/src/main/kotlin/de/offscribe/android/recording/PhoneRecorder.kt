package de.offscribe.android.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.annotation.SuppressLint
import androidx.core.content.ContextCompat
import de.offscribe.android.errors.UserErrors
import de.offscribe.core.audio.AudioEnhancer
import de.offscribe.core.audio.AudioLevel
import de.offscribe.core.audio.Pcm16Wav
import de.offscribe.core.audio.Resampler
import de.offscribe.core.errors.StorageCheck
import de.offscribe.core.errors.StorageVerdict
import de.offscribe.core.recording.RecordingFiles
import de.offscribe.core.recording.RecordingInfo
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.recording.RecordingTitles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.ZonedDateTime

/** State of the running (or last) phone recording. */
data class RecorderState(
    val id: String,
    val title: String,
    val running: Boolean,
    val seconds: Double = 0.0,
    /** Loudest sample of the last ~0.1 s, in dBFS. */
    val levelDb: Double = AudioLevel.FLOOR_DB,
    val error: String? = null,
    /** E.g. little space left, or why the recording ended by itself. */
    val note: String? = null,
)

/** Why a recording did not start. */
sealed class StartResult {
    data object Started : StartResult()
    data object AlreadyRunning : StartResult()
    data class Refused(val message: String) : StartResult()
}

/**
 * Records the phone microphone straight into the ASR format (16 kHz mono PCM 16 bit, [Pcm16Wav]) in the
 * recording folder. Owned by the process, not by a screen; [RecordingService] keeps it alive with the screen off.
 * The WAV header is rewritten every few seconds, so a crash loses at most the last seconds.
 */
object PhoneRecorder {
    private const val RATE = RecordingFiles.PHONE_SAMPLE_RATE
    private const val HEADER_EVERY_BYTES = RATE * 2 * 5L

    private val _state = MutableStateFlow<RecorderState?>(null)
    val state: StateFlow<RecorderState?> = _state.asStateFlow()

    val isRecording: Boolean get() = _state.value?.running == true

    @Volatile private var stopRequested = false
    @Volatile private var autoStopped = false

    /**
     * Called on the recording thread when a recording ended and its file is complete, before [state] reports the
     * end. Must return quickly.
     */
    @Volatile var onFinished: ((context: Context, id: String) -> Unit)? = null

    /** Starts a new recording, unless one runs, the microphone permission is missing or the storage is full. */
    fun start(context: Context, store: RecordingStore): StartResult {
        val app = context.applicationContext
        if (isRecording) return StartResult.AlreadyRunning
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return StartResult.Refused("Ohne Mikrofon-Berechtigung kann Offscribe nicht aufnehmen")
        }
        val freeBytes = UserErrors.freeBytes(app)
        val note = when (val verdict = StorageCheck.beforeRecording(freeBytes)) {
            is StorageVerdict.Blocked -> return StartResult.Refused(verdict.message)
            is StorageVerdict.Ok -> verdict.warning
        }
        val now = ZonedDateTime.now()
        val id = RecordingFiles.createId(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second)
        val title = RecordingTitles.phone(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute)
        synchronized(this) {
            if (isRecording) return StartResult.AlreadyRunning
            stopRequested = false
            autoStopped = false
            _state.value = RecorderState(id, title, running = true, note = note)
        }
        val thread = Thread({
            var wrote = false
            var error: String? = null
            try {
                store.create(RecordingInfo(id, RecordingSource.PHONE, title, System.currentTimeMillis()))
                wrote = record(app, store.audioFile(id), RecordingSettings.noiseReductionOn(app))
            } catch (e: Exception) {
                error = UserErrors.describe(e)
            }
            if (wrote) {
                // Still "running" here, so RecordingService is in the foreground while the follow-up starts.
                runCatching { onFinished?.invoke(app, id) }
            } else {
                runCatching { store.delete(id) }
                if (error == null) error = "Es wurde nichts aufgenommen"
            }
            // The start warning (little space) is stale now; a note why the recording ended by itself stays.
            _state.update { it?.copy(running = false, error = error, note = if (autoStopped) it.note else null) }
        }, "Offscribe-Aufnahme")
        thread.priority = Thread.MAX_PRIORITY
        thread.start()
        return StartResult.Started
    }

    /** Ends the recording; the file is complete once [state] reports `running = false`. */
    fun stop() {
        if (isRecording) stopRequested = true
    }

    /** Returns false if nothing was recorded. [enhance]: noise reduction and level (E-031). */
    private fun record(context: Context, file: File, enhance: Boolean): Boolean {
        val (record, inputRate) = openMicrophone()
        val resampler = if (inputRate != RATE) Resampler(inputRate, RATE) else null
        val enhancer = if (enhance) AudioEnhancer(RATE) else null
        var dataBytes = 0L
        try {
            RandomAccessFile(file, "rw").use { out ->
                out.setLength(0)
                out.write(Pcm16Wav.header(RATE, 0))
                var headerAt = 0L
                fun writeOut(samples: FloatArray) {
                    if (samples.isEmpty()) return
                    val bytes = Pcm16Wav.encode(samples)
                    out.write(bytes)
                    dataBytes += bytes.size
                }
                fun write(raw: FloatArray) = writeOut(enhancer?.process(raw) ?: raw)
                fun writeHeader() {
                    out.seek(0)
                    out.write(Pcm16Wav.header(RATE, dataBytes))
                    out.seek(Pcm16Wav.HEADER_SIZE + dataBytes)
                    headerAt = dataBytes
                }

                val buffer = FloatArray(inputRate / 10) // 100 ms
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IOException("Das Mikrofon ist belegt (z. B. durch ein Telefonat oder eine andere App)")
                }
                while (!stopRequested) {
                    val n = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (n < 0) throw IOException("Mikrofon-Fehler ($n)")
                    if (n == 0) continue
                    write(resampler?.process(buffer, n) ?: buffer.copyOf(n))
                    if (dataBytes - headerAt >= HEADER_EVERY_BYTES) {
                        writeHeader()
                        // Every ~5 s: end cleanly while the file can still be completed.
                        if (StorageCheck.mustStopRecording(UserErrors.freeBytes(context))) {
                            autoStopped = true
                            _state.update { it?.copy(note = "Aufnahme beendet: Der Speicher ist fast voll.") }
                            break
                        }
                    }
                    val level = AudioLevel.peakDbfs(buffer, 0, n)
                    _state.update { it?.copy(seconds = dataBytes / 2.0 / RATE, levelDb = level) }
                }
                resampler?.let { write(it.flush()) }
                enhancer?.let { writeOut(it.flush()) }
                writeHeader()
                out.fd.sync()
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
        _state.update { it?.copy(seconds = dataBytes / 2.0 / RATE, levelDb = AudioLevel.FLOOR_DB) }
        return dataBytes > 0
    }

    /**
     * 16 kHz directly where the phone offers it (no resampling), otherwise 48 or 44.1 kHz, converted while
     * recording. VOICE_RECOGNITION is the source meant for speech recognition: no automatic gain or noise
     * effects that change from phone to phone.
     */
    @SuppressLint("MissingPermission") // checked by the callers (start(), OwnVoiceRecorder)
    internal fun openMicrophone(): Pair<AudioRecord, Int> {
        for (source in listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            for (rate in listOf(RATE, 48_000, 44_100)) {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                if (min <= 0) continue
                val record = runCatching {
                    AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, rate * 4))
                }.getOrNull() ?: continue
                if (record.state == AudioRecord.STATE_INITIALIZED) return record to rate
                record.release()
            }
        }
        throw IOException("Das Mikrofon lässt sich nicht öffnen")
    }
}
