package de.offscribe.android.recording

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.offscribe.android.asr.AsrModels
import de.offscribe.android.errors.UserErrors
import de.offscribe.android.asr.TranscriptionJob
import de.offscribe.android.asr.TranscriptionJobState
import de.offscribe.android.speakers.SpeakerStore
import de.offscribe.core.recording.AudioImport
import de.offscribe.core.recording.RecordingMerge
import de.offscribe.core.recording.RecordingSource
import de.offscribe.core.recording.TranscriptEdits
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** The list has been read at least once (an empty list then really means no recordings). */
    val loaded: Boolean = false,
)

class RecordingsViewModel(application: Application) : AndroidViewModel(application) {
    private val store = RecordingStore(application)

    private val _state = MutableStateFlow(RecordingsState())
    val state: StateFlow<RecordingsState> = _state.asStateFlow()

    val recorder: StateFlow<RecorderState?> = PhoneRecorder.state
    val job: StateFlow<TranscriptionJobState?> = TranscriptionJob.state
    val importer: StateFlow<ImportState?> = AudioImporter.state
    val joiner: StateFlow<JoinState?> = RecordingJoiner.state

    /**
     * A recording to open now: the one the user just stopped or imported (a single file), so its transcript
     * appears live on its own screen and not in the list. Taken with [openHandled].
     */
    private val _openRequest = MutableStateFlow<String?>(null)
    val openRequest: StateFlow<String?> = _openRequest.asStateFlow()

    /** The list is on screen; only then does a finished recording or import open by itself. */
    @Volatile var listVisible = false

    /** Waits until the recording shows up in the list (the detail screen closes for an unknown id). */
    private var pendingOpen: Pair<String, Long>? = null

    fun openHandled() = _openRequest.update { null }

    /** Opens [id] after the next reload, if it will be transcribed now (model there, nothing else running). */
    private fun openAfterReload(id: String) {
        val busyElsewhere = TranscriptionJob.state.value?.let { it.running && it.recordingId != id } == true
        if (!Recordings.transcribeAfterRecording || _state.value.modelReady != true || busyElsewhere) return
        pendingOpen = id to System.currentTimeMillis()
    }

    init {
        Recordings.install(application)
        // Half-built imports left behind when the app ended while importing.
        viewModelScope.launch(Dispatchers.IO) { AudioImporter.clearTemp(application) }
        // The same for joins (E-033); never while one runs.
        viewModelScope.launch(Dispatchers.IO) { if (RecordingJoiner.state.value == null) RecordingJoiner.clearTemp(application) }
        // Decoded copies for playback left behind when the app ended while playing.
        viewModelScope.launch(Dispatchers.IO) { RecordingPlayer.clearCache(application) }
        // Files of earlier shares (E-018), once the receiving app has had a day to read them.
        viewModelScope.launch(Dispatchers.IO) { RecordingExport.clear(application, RecordingExport.KEEP_AT_START_MILLIS) }
        checkModel()
        refresh()
        // Reload when a recording or a transcription ends.
        // However it was stopped (button, notification, ended by itself): the stopped recording opens, then the reload.
        viewModelScope.launch {
            var runningId: String? = null
            PhoneRecorder.state.collect { s ->
                if (s?.running == true) {
                    runningId = s.id
                } else if (runningId != null) {
                    if (s != null && s.id == runningId && s.error == null) openAfterReload(s.id)
                    runningId = null
                    refresh()
                }
            }
        }
        viewModelScope.launch {
            TranscriptionJob.state.map { it?.running }.distinctUntilChanged().collect { if (it == false) refresh() }
        }
        // Each imported file shows up in the list at once; each finished run is reported once.
        viewModelScope.launch {
            AudioImporter.state.map { it?.imported }.distinctUntilChanged().collect { if (it != null && it > 0) refresh() }
        }
        viewModelScope.launch {
            AudioImporter.finished.collect { runs -> if (runs.isNotEmpty()) AudioImporter.takeFinished().forEach(::finishImport) }
        }
    }

    /** Imports audio files picked in the system's file picker (E-021). */
    fun importFiles(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        _state.update { it.copy(error = null) }
        AudioImporter.import(getApplication(), uris)
    }

    fun cancelImport() = AudioImporter.cancel()

    private fun finishImport(s: ImportState) {
        if (s.errors.isNotEmpty()) {
            val prefix = if (s.errors.size == 1) "Import fehlgeschlagen" else "${s.errors.size} Dateien nicht importiert"
            _state.update { it.copy(error = "$prefix: ${s.errors.joinToString("; ")}") }
        }
        val title = s.lastTitle
        if (s.imported == 1 && s.errors.isEmpty() && !s.cancelled) s.lastId?.let(::openAfterReload)
        val note = when {
            s.imported > 0 && title != null -> {
                // Waits for the model check if it is still running; without a model nothing is transcribed.
                val transcribing = Recordings.transcribeAfterRecording && _state.value.modelReady != false
                AudioImport.doneMessage(s.imported, title, transcribing)
            }
            s.cancelled -> "Import abgebrochen"
            else -> null
        }
        val skipped = if (s.skipped > 0) "Höchstens ${AudioImport.MAX_FILES} Dateien auf einmal; ${s.skipped} ausgelassen." else null
        listOfNotNull(note, skipped).joinToString(" ").takeIf { it.isNotEmpty() }?.let { text -> _state.update { it.copy(info = text) } }
        refresh()
    }

    fun checkModel() {
        viewModelScope.launch {
            // Shares the job's worker: no hashing while an import replaces the files.
            val ready = withContext(TranscriptionJob.worker) { AsrModels.ready(getApplication()) }
                // The user may have picked another model while the hashes were computed (E-022).
                ?.takeIf { it.spec == AsrModels.selected(getApplication()) }
            Recordings.model = ready
            _state.update { it.copy(modelReady = ready != null) }
            // Imports that finished while the model was being checked (or before the app was unlocked).
            if (ready != null) withContext(Dispatchers.IO) { Recordings.startNextWaiting(getApplication()) }
        }
    }

    fun refresh() {
        viewModelScope.launch { reload() }
    }

    /** Reads the recordings and the speaker database again; returns when the state has the new list. */
    suspend fun reload() {
        val (list, db) = withContext(Dispatchers.IO) {
            store.list(skipId = PhoneRecorder.state.value?.takeIf { it.running }?.id) to SpeakerStore.load(getApplication())
        }
        _state.update { it.copy(recordings = list, speakerDb = db.first, speakerDbNote = db.second, loaded = true) }
        pendingOpen?.let { (id, since) ->
            if (System.currentTimeMillis() - since > OPEN_WINDOW_MILLIS) {
                pendingOpen = null
            } else if (list.any { it.info.id == id }) {
                pendingOpen = null
                if (listVisible) _openRequest.value = id
            }
        }
    }

    /** Call only with microphone permission granted, from the visible screen. */
    fun startRecording() {
        val app = getApplication<Application>()
        when (val result = PhoneRecorder.start(app, store)) {
            StartResult.Started -> {
                _state.update { it.copy(error = null) }
                RecordingService.start(app)
            }
            StartResult.AlreadyRunning -> Unit
            is StartResult.Refused -> _state.update { it.copy(error = result.message) }
        }
    }

    fun stopRecording() = PhoneRecorder.stop()

    /** The playable audio of a recording (`audio.wav`, or `audio.ogg` for Plaud). */
    fun audioFile(id: String) = store.audioFile(id)

    fun transcribe(id: String) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val started = withContext(Dispatchers.IO) { Recordings.transcribe(app, id) }
            if (!started) {
                _state.update {
                    it.copy(error = if (Recordings.model == null) "Erst das Sprachmodell importieren" else "Es läuft schon eine Transkription")
                }
            }
        }
    }

    fun cancelTranscription() {
        // Cancelling also stops the imports waiting for their turn; they stay in the list, not transcribed.
        Recordings.clearWaiting()
        TranscriptionJob.cancel()
    }

    /** Correct the text of piece [index]; the recognized version is kept at the first correction. */
    fun editPiece(id: String, index: Int, text: String) {
        // Shown at once, so reopening the piece shows the correction even before the file is written.
        _state.update { s ->
            s.copy(recordings = s.recordings.map { r ->
                val t = r.transcript
                if (r.info.id == id && t != null && index in t.indices) r.copy(transcript = TranscriptEdits.replaceText(t, index, text), edited = true) else r
            })
        }
        changeFiles(id) {
            val current = store.get(id)?.transcript ?: error("Kein Transkript")
            val edited = TranscriptEdits.replaceText(current, index, text)
            if (TranscriptEdits.differs(current, edited)) store.saveEditedTranscript(id, edited)
        }
    }

    fun restoreOriginal(id: String) = changeFiles(id) { store.restoreOriginalTranscript(id) }

    /** Returns false (and changes nothing) for an empty or too long title. */
    fun rename(id: String, title: String): Boolean {
        val clean = TranscriptEdits.normalizeTitle(title) ?: return false
        changeFiles(id) { store.rename(id, clean) }
        return true
    }

    private fun changeFiles(id: String, change: () -> Unit) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        viewModelScope.launch {
            // One change at a time: each reads the file the previous one wrote.
            val outcome = fileChanges.withLock { withContext(Dispatchers.IO) { runCatching { change() } } }
            outcome.onFailure { e -> _state.update { it.copy(error = UserErrors.describe(e)) } }
            refresh()
        }
    }

    private val fileChanges = Mutex()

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

    /** Why [ids] cannot be joined right now (E-033), or null. */
    fun joinProblem(ids: List<String>): String? {
        val selected = _state.value.recordings.filter { it.info.id in ids }
        val job = TranscriptionJob.state.value?.takeIf { it.running }
        return RecordingMerge.problem(
            count = ids.size,
            joined = selected.any { it.info.source == RecordingSource.JOINED },
            notReady = selected.size != ids.size || selected.any { it.plaud != null && it.plaud != PlaudFileState.READY },
            busy = job != null && job.recordingId in ids,
        ) ?: if (RecordingJoiner.state.value != null) "Es werden schon Aufnahmen verbunden." else null
    }

    /**
     * Joins [ids] in this order into one recording titled [title] (E-033). The new recording opens when it is
     * there; without a transcript for every part it is transcribed as a whole.
     */
    fun join(ids: List<String>, title: String): Boolean {
        val clean = TranscriptEdits.normalizeTitle(title) ?: return false
        joinProblem(ids)?.let { problem ->
            _state.update { it.copy(error = problem) }
            return true
        }
        val app = getApplication<Application>()
        _state.update { it.copy(error = null) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { RecordingJoiner.join(app, ids, clean) } }
            outcome.onSuccess { (id, needsTranscription) ->
                Recordings.dropWaiting(ids)
                pendingOpen = id to System.currentTimeMillis()
                val note = if (needsTranscription && Recordings.transcribeAfterRecording && _state.value.modelReady != false) {
                    "${ids.size} Aufnahmen verbunden. Nicht alle hatten ein Transkript: die verbundene wird jetzt transkribiert."
                } else {
                    "${ids.size} Aufnahmen verbunden"
                }
                _state.update { it.copy(info = note) }
                if (needsTranscription) withContext(Dispatchers.IO) { Recordings.transcribeOrWait(app, id) }
            }.onFailure { e ->
                if (e is JoinCancelledException) {
                    _state.update { it.copy(info = "Verbinden abgebrochen") }
                } else {
                    _state.update { it.copy(error = "Verbinden fehlgeschlagen: " + UserErrors.describe(e)) }
                }
            }
            reload()
        }
        return true
    }

    fun cancelJoin() = RecordingJoiner.cancel()

    /** Splits joined recording [id] into its parts again; corrections and speaker names go back into them. */
    fun split(id: String) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        val count = _state.value.recordings.firstOrNull { it.info.id == id }?.parts?.size ?: 0
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = fileChanges.withLock { withContext(Dispatchers.IO) { runCatching { RecordingJoiner.split(app, id) } } }
            outcome.onSuccess { _state.update { it.copy(info = "In $count Aufnahmen getrennt", error = null) } }
                .onFailure { e -> _state.update { it.copy(error = "Trennen fehlgeschlagen: " + UserErrors.describe(e)) } }
            reload()
        }
    }

    /** Deletes joined recording [id] together with its parts. */
    fun deleteWithParts(id: String) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { RecordingJoiner.deleteWithParts(app, id) } }
            outcome.onFailure { e -> _state.update { it.copy(error = UserErrors.describe(e)) } }
            reload()
        }
    }

    fun dismissError() = _state.update { it.copy(error = null, info = null) }

    /** The short note was shown (as a snackbar); an error stays. */
    fun dismissInfo() = _state.update { it.copy(info = null) }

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
                .onFailure { e -> _state.update { it.copy(error = UserErrors.describe(e)) } }
            refresh()
        }
    }

    /** The user knows how many people spoke: join the most similar speakers until at most [count] are left. */
    fun limitSpeakers(id: String, count: Int) = changeRecordingSpeakers(id) { data ->
        val next = data.reducedTo(count)
        next to if (next.speakers.size > count) {
            "${next.speakers.size} Sprecher bleiben: verschiedene bestätigte Personen werden nicht zusammengelegt"
        } else {
            "Jetzt ${next.speakers.size} Sprecher"
        }
    }

    /** Speakers [a] and [b] of recording [id] are the same voice. */
    fun mergeSpeakers(id: String, a: Int, b: Int) = changeRecordingSpeakers(id) { data ->
        data.merged(a, b) to "Sprecher zusammengelegt"
    }

    private fun changeRecordingSpeakers(id: String, change: (RecordingSpeakerData) -> Pair<RecordingSpeakerData, String>) {
        if (TranscriptionJob.state.value?.let { it.running && it.recordingId == id } == true) {
            _state.update { it.copy(error = "Die Aufnahme wird gerade transkribiert") }
            return
        }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    var note = ""
                    SpeakerStore.changeRecording(store.dir(id)) { data -> change(data).let { (next, n) -> note = n; next } }
                    note
                }
            }
            outcome.onSuccess { note -> _state.update { it.copy(info = note, error = null) } }
                .onFailure { e -> _state.update { it.copy(error = UserErrors.describe(e)) } }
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
                .onFailure { e -> _state.update { it.copy(error = UserErrors.describe(e)) } }
            refresh()
        }
    }

    private companion object {
        /** A recording that takes longer to show up in the list no longer opens by itself. */
        const val OPEN_WINDOW_MILLIS = 15_000L
    }
}
