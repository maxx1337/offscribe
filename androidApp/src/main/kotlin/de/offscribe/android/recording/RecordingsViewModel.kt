package de.offscribe.android.recording

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.asr.AsrModels
import de.offscribe.android.asr.TranscriptionJob
import de.offscribe.android.asr.TranscriptionJobState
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
            val list = withContext(Dispatchers.IO) { store.list(skipId = PhoneRecorder.state.value?.takeIf { it.running }?.id) }
            _state.update { it.copy(recordings = list) }
        }
    }

    /** Call only with microphone permission granted, from the visible screen. */
    fun startRecording() {
        val app = getApplication<Application>()
        if (PhoneRecorder.start(app, store)) {
            _state.update { it.copy(error = null) }
            RecordingService.start(app)
        } else if (!PhoneRecorder.isRecording) {
            _state.update { it.copy(error = "Ohne Mikrofon-Berechtigung kann Offscribe nicht aufnehmen") }
        }
    }

    fun stopRecording() = PhoneRecorder.stop()

    fun transcribe(id: String) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val started = withContext(Dispatchers.IO) { Recordings.transcribe(app, id) }
            if (!started) {
                _state.update {
                    it.copy(error = if (Recordings.modelDir == null) "Erst das Sprachmodell importieren" else "Es läuft schon eine Transkription")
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

    fun dismissError() = _state.update { it.copy(error = null) }
}
