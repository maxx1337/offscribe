package de.offscribe.android.speakers

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioRecord
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.errors.UserErrors
import de.offscribe.android.recording.PhoneRecorder
import de.offscribe.core.audio.AudioLevel
import de.offscribe.core.audio.Resampler
import de.offscribe.core.speakers.DiarizationSettings
import de.offscribe.core.speakers.OwnVoice
import de.offscribe.core.speakers.RecordingSpeakers
import de.offscribe.core.speakers.SpeakerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Steps of recording the own voice (E-028). */
sealed interface OwnVoiceStep {
    /** Explanation, name, start button; also the overview once a voice is saved. */
    data object Intro : OwnVoiceStep
    data class Recording(val seconds: Double = 0.0, val levelDb: Double = AudioLevel.FLOOR_DB) : OwnVoiceStep
    data object Processing : OwnVoiceStep
    data class Done(val name: String) : OwnVoiceStep
    data class Failed(val message: String) : OwnVoiceStep
}

data class OwnVoiceState(
    val step: OwnVoiceStep = OwnVoiceStep.Intro,
    /** The person who currently is "you", or null. */
    val own: SpeakerProfile? = null,
    /** Everyone in the database, to pick oneself if one was named in a recording already. */
    val people: List<SpeakerProfile> = emptyList(),
    /** Why the stored speaker database cannot be used; then nothing can be saved. */
    val databaseNote: String? = null,
    val info: String? = null,
)

/**
 * Records about half a minute of the user reading a text, finds the voice with the same speaker models as for
 * recordings, and saves it as the own voice ([OwnVoice]). Audio is kept in memory only and dropped afterwards.
 */
class OwnVoiceViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(OwnVoiceState())
    val state: StateFlow<OwnVoiceState> = _state.asStateFlow()

    @Volatile private var stopRequested = false
    @Volatile private var cancelled = false
    private var thread: Thread? = null

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val (db, note) = withContext(Dispatchers.IO) { SpeakerStore.load(getApplication()) }
            _state.update { it.copy(own = db.ownSpeaker, people = db.speakers, databaseNote = note) }
        }
    }

    /** Starts recording; [personId] is an existing person the user picked as themselves, or null for a new one. */
    fun start(name: String, personId: Long?) {
        val app = getApplication<Application>()
        if (_state.value.step is OwnVoiceStep.Recording || _state.value.step is OwnVoiceStep.Processing) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Ohne Mikrofon-Berechtigung kann Offscribe deine Stimme nicht aufnehmen. Du kannst sie in den Android-Einstellungen erlauben.")
            return
        }
        if (PhoneRecorder.isRecording) {
            fail("Gerade läuft eine Aufnahme. Stoppe sie zuerst, dann kannst du deine Stimme einsprechen.")
            return
        }
        stopRequested = false
        cancelled = false
        _state.update { it.copy(step = OwnVoiceStep.Recording(), info = null) }
        thread = Thread({
            val samples = try {
                record()
            } catch (e: Exception) {
                if (!cancelled) fail(describe(e))
                return@Thread
            }
            if (cancelled) return@Thread
            _state.update { it.copy(step = OwnVoiceStep.Processing) }
            try {
                save(samples, name, personId)
            } catch (e: Exception) {
                if (!cancelled) fail(describe(e))
            }
        }, "Offscribe-Stimme").also { it.start() }
    }

    /** "Fertig": stops the recording and evaluates it. */
    fun finish() {
        stopRequested = true
    }

    /** Stops and forgets the recording. */
    fun cancel() {
        cancelled = true
        stopRequested = true
        _state.update { it.copy(step = OwnVoiceStep.Intro) }
    }

    fun backToIntro() {
        _state.update { it.copy(step = OwnVoiceStep.Intro) }
        refresh()
    }

    fun remove() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { SpeakerStore.update(app) { db -> OwnVoice.remove(db, System.currentTimeMillis()) } }
            }
            outcome.onSuccess { _state.update { it.copy(info = "Deine Stimme ist gelöscht. Dein Name bleibt in den Transkripten.") } }
                .onFailure { e -> _state.update { it.copy(step = OwnVoiceStep.Failed(UserErrors.describe(e))) } }
            refresh()
        }
    }

    fun dismissInfo() = _state.update { it.copy(info = null) }

    override fun onCleared() {
        cancelled = true
        stopRequested = true
    }

    /** Our own exceptions (microphone, speaker model, saving) are already worded for the user. */
    private fun describe(e: Throwable): String = when {
        e is SpeakerModelMissingException || e is SpeakerDatabaseUnusableException -> e.message ?: UserErrors.describe(e)
        e is IOException && !UserErrors.isStorageFull(e) -> e.message ?: UserErrors.describe(e)
        else -> UserErrors.describe(e)
    }

    private fun fail(message: String) = _state.update { it.copy(step = OwnVoiceStep.Failed(message)) }

    /** 16-kHz mono samples until "Fertig", cancel or [OwnVoice.MAX_RECORDING_SECONDS]. */
    private fun record(): FloatArray {
        val rate = DiarizationSettings.SAMPLE_RATE
        val (mic, inputRate) = PhoneRecorder.openMicrophone()
        val resampler = if (inputRate != rate) Resampler(inputRate, rate) else null
        val out = FloatArray(OwnVoice.MAX_RECORDING_SECONDS * rate)
        var fill = 0
        try {
            val buffer = FloatArray(inputRate / 10)
            mic.startRecording()
            if (mic.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("Das Mikrofon ist belegt (z. B. durch ein Telefonat oder eine andere App)")
            }
            while (!stopRequested && fill < out.size) {
                val n = mic.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (n < 0) throw IOException("Mikrofon-Fehler ($n)")
                if (n == 0) continue
                val chunk = resampler?.process(buffer, n) ?: buffer.copyOf(n)
                val take = minOf(chunk.size, out.size - fill)
                chunk.copyInto(out, fill, 0, take)
                fill += take
                val level = AudioLevel.peakDbfs(buffer, 0, n)
                _state.update { s -> if (s.step is OwnVoiceStep.Recording) s.copy(step = OwnVoiceStep.Recording(fill.toDouble() / rate, level)) else s }
            }
        } finally {
            runCatching { mic.stop() }
            mic.release()
        }
        return out.copyOf(fill)
    }

    private fun save(samples: FloatArray, name: String, personId: Long?) {
        val app = getApplication<Application>()
        val models = SpeakerModelLocator.locate(app)
        val diarization = SpeakerDiarizer(models).use { d ->
            RecordingSpeakers().apply { add(d.diarize(samples, 0.0) { cancelled }) }.result()
        }
        if (cancelled) return
        val check = OwnVoice.check(diarization)
        OwnVoice.problem(check)?.let { fail(it); return }
        val cluster = (check as OwnVoice.Check.Ok).cluster
        val (_, person) = SpeakerStore.update(app) { db -> OwnVoice.enroll(db, personId, name, cluster, System.currentTimeMillis()) }
        _state.update { it.copy(step = OwnVoiceStep.Done(person.name)) }
        refresh()
    }
}
