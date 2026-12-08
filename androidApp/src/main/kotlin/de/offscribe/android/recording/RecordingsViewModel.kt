package de.offscribe.android.recording

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.asr.AsrModels
import de.offscribe.android.asr.TranscriptionJob
import de.offscribe.android.asr.TranscriptionJobState
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.recording.Problem
import de.offscribe.core.recording.Problems
import de.offscribe.core.recording.StorageGuard
import de.offscribe.core.recording.StorageVerdict
import de.offscribe.core.speakers.Consent
import de.offscribe.core.speakers.RecordingSpeakerData
import de.offscribe.core.speakers.SpeakerAssignment
import de.offscribe.core.speakers.SpeakerDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RecordingsState(
    val recordings: List<StoredRecording> = emptyList(),
    /** null while the model is being checked. */
    val modelReady: Boolean? = null,
    val error: String? = null,
    /** Snapshot of the speaker database for names and suggestions; never changed after it is put here. */
    val speakerDb: SpeakerDatabase? = null,
    /** Why the stored speaker database cannot be used. */
    val speakerDbNote: String? = null,
    /** Short note after a speaker decision, e.g. "Stimmabdruck ergänzt". */
    val info: String? = null,
)

class RecordingsViewModel(application: Application) : AndroidViewModel(application) {
    private val store = RecordingStore(application)

    private val _state = MutableStateFlow(RecordingsState())
    val state: StateFlow<RecordingsState> = _state.asStateFlow()

    val recorder: StateFlow<RecorderState?> = PhoneRecorder.state
    val job: StateFlow<TranscriptionJobState?> = TranscriptionJob.state

    init {
        Recordings.install()
        checkModel()
        refresh()
        // Reload when a recording or a transcription ends.
        viewModelScope.launch {
            PhoneRecorder.state.map { it?.running }.distinctUntilChanged().collect { if (it == false) refresh() }
        }
        viewModelScope.launch {
            TranscriptionJob.state.map { it?.running }.distinctUntilChanged().collect { if (it == false) refresh() }
        }
    }

    fun checkModel() {
        viewModelScope.launch {
            // Shares the job's worker: no hashing while an import replaces the files.
            val dir = withContext(TranscriptionJob.worker) { AsrModels.readyDir(getApplication()) }
            Recordings.modelDir = dir
            _state.update { it.copy(modelReady = dir != null) }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val (list, db) = withContext(Dispatchers.IO) {
                store.list(skipId = PhoneRecorder.state.value?.takeIf { it.running }?.id) to SpeakerStore.load(getApplication())
            }
            _state.update { it.copy(recordings = list, speakerDb = db.first, speakerDbNote = db.second) }
        }
    }

    /** Call only with microphone permission granted, from the visible screen. */
    fun startRecording() {
        val app = getApplication<Application>()
        val free = ProblemText.freeBytes(app)
        if (StorageGuard.beforeRecording(free) == StorageVerdict.FULL) {
            _state.update { it.copy(error = StorageGuard.startMessage(free)) }
            return
        }
        if (PhoneRecorder.start(app, store)) {
            _state.update { it.copy(error = null, info = StorageGuard.startMessage(free)) }
            RecordingService.start(app)
        } else if (!PhoneRecorder.isRecording) {
            _state.update { it.copy(error = Problems.text(Problem.MICROPHONE_DENIED)) }
        }
    }

    fun stopRecording() = PhoneRecorder.stop()

    fun transcribe(id: String) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val started = withContext(Dispatchers.IO) { Recordings.transcribe(app, id) }
            if (!started) {
                _state.update {
                    it.copy(error = if (Recordings.modelDir == null) Problems.text(Problem.MODEL_MISSING) else "Es läuft schon eine Transkription")
                }
            }
        }
    }

    fun cancelTranscription() = TranscriptionJob.cancel()

    fun delete(id: String) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.delete(id) }
            refresh()
        }
    }

    fun dismissError() = _state.update { it.copy(error = null, info = null) }

    /** Speaker [index] of recording [id] is the known person [personId] (accepting or correcting a suggestion). */
    fun assignSpeaker(id: String, index: Int, personId: Long) =
        changeSpeakers(id) { data, db -> SpeakerAssignment.assign(data, index, personId, db, System.currentTimeMillis()).let { it.data to it.note } }

    /** Speaker [index] of recording [id] is a new person; [consent] null means: name only, no voice print. */
    fun assignNewSpeaker(id: String, index: Int, name: String, consent: Consent?) =
        changeSpeakers(id) { data, db ->
            SpeakerAssignment.assignNew(data, index, name, consent, db, System.currentTimeMillis()).let { it.data to it.note }
        }

    fun unassignSpeaker(id: String, index: Int) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { SpeakerStore.unassign(store.dir(id), index) } }
            outcome.onSuccess { _state.update { it.copy(info = null, error = null) } }
                .onFailure { e -> _state.update { it.copy(error = ProblemText.of(e)) } }
            refresh()
        }
    }

    private fun changeSpeakers(id: String, change: (RecordingSpeakerData, SpeakerDatabase) -> Pair<RecordingSpeakerData, String?>) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { SpeakerStore.updateRecording(app, store.dir(id), change) } }
            outcome.onSuccess { note -> _state.update { it.copy(info = note, error = null) } }
                .onFailure { e -> _state.update { it.copy(error = ProblemText.of(e)) } }
            refresh()
        }
    }
}
