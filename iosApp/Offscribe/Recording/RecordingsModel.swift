import Foundation
import Observation
import Shared

/// State of the "Aufnahmen" screen: record with the iPhone, transcribe, list. Shares the recognizer with the
/// test screen ([AsrWorker.shared]), so the model is in memory only once.
@MainActor
@Observable
final class RecordingsModel {
    let recorder: PhoneRecorder
    /// Audio files from "Dateien" or the share sheet (E-021).
    let importer: AudioImporter
    private(set) var recordings: [StoredRecording] = []
    /// Nil while checking.
    private(set) var modelReady: Bool?
    private(set) var transcribingId: String?
    private(set) var stage: String?
    private(set) var partial: [TranscriptPiece] = []
    /// Share of the audio transcribed so far; nil before the transcription proper starts.
    private(set) var progress: Double?
    /// A recording to open now: the one the user just stopped or imported (a single file), so its transcript
    /// appears live on its own screen and not in the list. The list takes it and sets it back to nil.
    var openRequest: String?
    /// The list is on screen; only then does a finished recording or import open by itself.
    var listVisible = false
    /// Waits until the recording shows up in the list (the detail screen shows nothing for an unknown id).
    private var pendingOpen: (id: String, since: Date)?
    private(set) var backgroundNote: String?
    var error: String?
    /// Short note after a speaker decision, e.g. "Stimmabdruck ergänzt".
    var info: String?
    /// Speakers per recording id with names and suggestions (E-015). Rebuilt on every reload.
    private(set) var reviews: [String: SpeakerReview] = [:]
    /// Snapshot of the speaker database for the "Wer ist S1?" sheet; never changed after it is put here.
    private(set) var speakerDb: SpeakerDatabase?
    /// All transcripts for the search, rebuilt when the list is loaded.
    private(set) var searchDocuments: [SearchDocument] = []
    /// Counts rebuilds of `searchDocuments`, so a running search starts again.
    private(set) var searchRevision = 0
    /// Why the stored speaker database cannot be used.
    private(set) var speakerDbNote: String?
    /// Why the last transcription of a recording found no speakers (e.g. model missing).
    private(set) var speakerErrors: [String: String] = [:]
    /// Transcribe each recording right after it ends, if the model is there.
    var transcribeAfterRecording = true
    /// Title of the recordings being joined (E-033), nil when no join runs.
    private(set) var joiningTitle: String?
    /// Share of the joined audio written so far.
    private(set) var joinFraction: Double = 0
    private var joinTask: Task<Void, Never>?

    private let store: RecordingStore
    private let worker: AsrWorker
    private var transcription: Task<Void, Never>?
    private let background = ContinuedProcessing()
    /// Imported recordings waiting for the running transcription to end, oldest first.
    private var waiting: [String] = []

    init(store: RecordingStore = .app, worker: AsrWorker = .shared) {
        self.store = store
        self.worker = worker
        recorder = PhoneRecorder(store: store)
        importer = AudioImporter(store: store)
        // Half-built imports left behind when the app ended while importing. Synchronous, before a file opened
        // with the app can start an import.
        AudioImporter.clearTemp()
        // The same for joins (E-033).
        RecordingJoiner.clearTemp()
        // Decoded copies for playback left behind when the app ended while playing.
        Task.detached(priority: .utility) { RecordingPlayer.clearCache() }
        // Files of earlier shares (E-018), once the receiving app has had a day to read them.
        Task.detached(priority: .utility) { RecordingExport.clear(keep: RecordingExport.keepAtStart) }
        recorder.onFinished = { [weak self] id in
            guard let self else { return }
            self.openAfterReload(id)
            self.reload()
            if self.transcribeAfterRecording, self.modelReady == true, self.transcribingId == nil {
                self.transcribe(id)
            }
        }
        importer.onImported = { [weak self] id in
            guard let self else { return }
            self.reload()
            self.transcribeOrWait(id)
        }
        importer.onFinished = { [weak self] summary in
            self?.importFinished(summary)
        }
    }

    /// Imports audio files the user picked or shared to the app.
    func importFiles(_ urls: [URL], removeAfterwards: Bool = false) {
        guard !urls.isEmpty else { return }
        error = nil
        let accepted = importer.importFiles(urls, removeAfterwards: removeAfterwards)
        if accepted < urls.count {
            info = "Höchstens \(AudioImport.shared.MAX_FILES) Dateien auf einmal; der Rest wurde ausgelassen."
        }
    }

    private func importFinished(_ summary: ImportSummary) {
        if !summary.errors.isEmpty {
            let prefix = summary.errors.count == 1 ? "Import fehlgeschlagen" : "\(summary.errors.count) Dateien nicht importiert"
            error = "\(prefix): \(summary.errors.joined(separator: "; "))"
        }
        if summary.imported == 1, summary.errors.isEmpty, !summary.cancelled, let id = summary.lastId {
            openAfterReload(id)
        }
        if summary.imported > 0, let title = summary.lastTitle {
            info = AudioImport.shared.doneMessage(count: Int32(summary.imported), lastTitle: title,
                                                  transcribing: transcribeAfterRecording && modelReady != false)
        } else if summary.cancelled {
            info = "Import abgebrochen"
        }
        reload()
    }

    /// Opens `id` after the next reload, if it is transcribed now (model there, nothing else running).
    private func openAfterReload(_ id: String) {
        guard transcribeAfterRecording, modelReady == true, transcribingId == nil || transcribingId == id else { return }
        pendingOpen = (id, Date())
    }

    /// After an import: transcribe now, or after the running transcription. While the model is still being
    /// checked (cold start) the id waits; the check calls `startNextWaiting` when it is done.
    private func transcribeOrWait(_ id: String) {
        guard transcribeAfterRecording else { return }
        if !waiting.contains(id) { waiting.append(id) }
        startNextWaiting()
    }

    /// A Plaud recording loaded in the background (E-025): transcribe it now or after the running one.
    func enqueueTranscription(_ id: String) {
        reload()
        transcribeOrWait(id)
    }

    /// The next waiting import, once a transcription has ended or the model check is done.
    private func startNextWaiting() {
        guard transcription == nil, modelReady == true, !waiting.isEmpty else { return }
        transcribe(waiting.removeFirst())
    }

    /// Model check and list; called whenever the screen appears (the model may have been imported meanwhile).
    func refresh() {
        reload()
        Task {
            modelReady = await worker.isReady()
            startNextWaiting()
        }
    }

    func reload() {
        let skip = recorder.currentId
        let store = store
        Task.detached(priority: .userInitiated) {
            let list = store.list(skip: skip)
            await MainActor.run {
                self.recordings = list
                self.loadSpeakers()
                if let pending = self.pendingOpen {
                    if Date().timeIntervalSince(pending.since) > 15 {
                        self.pendingOpen = nil
                    } else if list.contains(where: { $0.id == pending.id }) {
                        self.pendingOpen = nil
                        if self.listVisible { self.openRequest = pending.id }
                    }
                }
            }
        }
    }

    /// Reads one recording again right away (the full `reload` runs in the background).
    private func refreshNow(_ id: String) {
        guard let index = recordings.firstIndex(where: { $0.id == id }), let fresh = store.get(id) else { return }
        recordings[index] = fresh
        loadSpeakers()
    }

    private func loadSpeakers() {
        let (db, note) = SpeakerStore.load()
        speakerDb = db
        speakerDbNote = note
        var reviews: [String: SpeakerReview] = [:]
        // With an unusable database, names cannot be shown: no labels rather than wrong ones (the note says why).
        for recording in recordings where note == nil {
            guard let text = recording.speakersText,
                  let data = try? RecordingSpeakersCodec.shared.decode(text: text),
                  let review = try? SpeakerReview(data: data, db: db)
            else { continue }
            reviews[recording.id] = review
        }
        self.reviews = reviews
        searchDocuments = recordings.compactMap { recording in
            guard let transcript = recording.transcript else { return nil }
            let segments = transcript.map { TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
            let speakers = recording.speakersText.flatMap { try? RecordingSpeakersCodec.shared.decode(text: $0) }
            return SearchDocument.Companion.shared.of(recordingId: recording.id, title: recording.title,
                                                     startedAtMillis: Int64(recording.startedAt.timeIntervalSince1970 * 1000),
                                                     segments: segments, speakers: speakers)
        }
        searchRevision += 1
    }

    /// Speaker `index` of recording `id` is the known person `personId` (accepting or correcting a suggestion).
    func assignSpeaker(_ id: String, index: Int, personId: Int64) {
        changeSpeakers(id) { data, db in
            try SpeakerAssignment.shared.assign(data: data, index: Int32(index), personId: personId, db: db, nowMillis: SpeakerStore.nowMillis())
        }
    }

    /// Speaker `index` of recording `id` is a new person; `consentNote` nil means: name only, no voice print.
    func assignNewSpeaker(_ id: String, index: Int, name: String, consentNote: String?) {
        changeSpeakers(id) { data, db in
            let now = SpeakerStore.nowMillis()
            let consent = try consentNote.map { try Consent(givenAtMillis: now, note: $0) }
            return try SpeakerAssignment.shared.assignNew(data: data, index: Int32(index), name: name, consent: consent, db: db, nowMillis: now)
        }
    }

    func unassignSpeaker(_ id: String, index: Int) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        do {
            try SpeakerStore.unassign(try store.dir(id), index: index)
            info = nil
        } catch {
            self.error = UserErrors.describe(error)
        }
        reload()
    }

    /// The user knows how many people spoke: join the most similar speakers until at most `count` are left.
    func limitSpeakers(_ id: String, to count: Int) {
        changeRecordingSpeakers(id) { data in
            let next = try data.reducedTo(count: Int32(count))
            let left = next.speakers.count
            let note = left > count
                ? "\(left) Sprecher bleiben: verschiedene bestätigte Personen werden nicht zusammengelegt"
                : "Jetzt \(left) Sprecher"
            return (next, note)
        }
    }

    /// Speakers `a` and `b` of recording `id` are the same voice.
    func mergeSpeakers(_ id: String, _ a: Int, _ b: Int) {
        changeRecordingSpeakers(id) { data in (try data.merged(a: Int32(a), b: Int32(b)), "Sprecher zusammengelegt") }
    }

    private func changeRecordingSpeakers(
        _ id: String, _ change: (RecordingSpeakerData) throws -> (RecordingSpeakerData, String)
    ) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        do {
            var note = ""
            try SpeakerStore.changeRecording(try store.dir(id)) { data in
                let (next, n) = try change(data)
                note = n
                return next
            }
            info = note
            error = nil
        } catch {
            self.error = UserErrors.describe(error)
        }
        reload()
    }

    private func changeSpeakers(_ id: String, _ change: (RecordingSpeakerData, SpeakerDatabase) throws -> AssignResult) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        do {
            info = try SpeakerStore.updateRecording(try store.dir(id), change)
            error = nil
        } catch {
            self.error = UserErrors.describe(error)
        }
        reload()
    }

    func startRecording() {
        Task { await recorder.start() }
    }

    func stopRecording() {
        recorder.stop()
    }

    var isTranscribing: Bool { transcription != nil }

    /// Correct the text of piece [index]; the recognized version is kept at the first correction.
    func editPiece(_ id: String, index: Int, text: String) {
        changeFiles(id) {
            guard let pieces = store.get(id)?.transcript else { throw SpeechToTextError(message: "Kein Transkript") }
            let current = pieces.map { TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
            let edited = TranscriptEdits.shared.replaceText(segments: current, index: Int32(index), text: text)
            if TranscriptEdits.shared.differs(a: current, b: edited) { try store.saveEditedTranscript(edited, for: id) }
        }
    }

    func restoreOriginal(_ id: String) {
        changeFiles(id) { try store.restoreOriginalTranscript(for: id) }
    }

    /// Returns false (and changes nothing) for an empty or too long title.
    func rename(_ id: String, title: String) -> Bool {
        guard let clean = TranscriptEdits.shared.normalizeTitle(input: title) else { return false }
        changeFiles(id) { try store.rename(id, title: clean) }
        return true
    }

    private func changeFiles(_ id: String, _ change: () throws -> Void) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        do {
            try change()
        } catch {
            self.error = UserErrors.describe(error)
        }
        reload()
    }

    /// The playable audio of a recording (`audio.wav`, or `audio.ogg` for Plaud).
    func audioURL(_ id: String) throws -> URL { try store.audioURL(id) }

    func transcribe(_ id: String) {
        guard transcription == nil else {
            error = "Es läuft schon eine Transkription"
            return
        }
        guard modelReady == true else {
            error = "Erst das Sprachmodell importieren"
            return
        }
        guard let recording = recordings.first(where: { $0.id == id }) ?? store.get(id),
              let url = try? store.audioURL(id)
        else { return }
        transcribingId = id
        stage = "Lese Audio …"
        partial = []
        progress = nil
        error = nil
        switch background.begin(title: "Transkription", subtitle: recording.title, onExpire: { [weak self] in
            self?.cancelTranscription()
        }) {
        case .available: backgroundNote = nil
        case .unavailable(let reason): backgroundNote = "Läuft nur, solange die App offen ist (\(reason))."
        }
        let store = store
        // Kept next to the recording, so the list can say why a transcript is missing (also after the app was ended).
        store.setTranscriptionStatus(.running, for: id)
        transcription = Task {
            var success = false
            do {
                // Speakers are stored next to the transcript (sprecher.tsv) and named in the list (E-015).
                let result = try await worker.transcribe(url, recognizeSpeakers: true, stage: { stage in
                    Task { @MainActor in self.updateStage(stage) }
                }, progress: { fraction in
                    Task { @MainActor in
                        self.background.update(fraction: fraction, subtitle: "\(Int(fraction * 100)) %")
                        if self.transcribingId == id { self.progress = fraction }
                    }
                }, piece: { piece in
                    Task { @MainActor in self.addPartial(piece) }
                })
                try store.saveTranscript(result.pieces, for: id)
                store.setTranscriptionStatus(nil, for: id)
                // Speakers next to it, with earlier decisions carried over. Failing here must not cost the transcript.
                speakerErrors[id] = result.speakerError
                do {
                    try SpeakerStore.saveAfterTranscription(result.speakers?.recordingFile, in: try store.dir(id))
                } catch {
                    speakerErrors[id] = "Sprecher nicht gespeichert: \(UserErrors.describe(error))"
                }
                success = true
            } catch is CancellationError {
                store.setTranscriptionStatus(.cancelled, for: id)
                self.error = "Transkription abgebrochen"
            } catch {
                let message = UserErrors.describe(error)
                store.setTranscriptionStatus(.failed, message: message, for: id)
                self.error = message
            }
            background.end(success: success)
            // This recording at once, before the screen stops showing the job: otherwise its open screen briefly
            // shows the state from before (no transcript, "unterbrochen") until the reload below is done.
            refreshNow(id)
            transcribingId = nil
            stage = nil
            partial = []
            progress = nil
            transcription = nil
            reload()
            startNextWaiting()
        }
    }

    /// After a Plaud download: transcribe [id] if the model is there and nothing else runs; otherwise it waits
    /// in the list for "Transkribieren".
    func transcribeIfIdle(_ id: String) async {
        reload()
        // The model may have been switched in the settings since the last check (cheap when already checked).
        modelReady = await worker.isReady()
        guard transcribeAfterRecording, modelReady == true, transcription == nil, !recorder.isRecording else { return }
        transcribe(id)
    }

    func cancelTranscription() {
        // Cancelling also stops the imports waiting for their turn; they stay in the list, not transcribed.
        waiting.removeAll()
        transcription?.cancel()
    }

    func delete(_ id: String) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        do {
            try store.delete(id)
        } catch {
            self.error = "Löschen fehlgeschlagen: \(UserErrors.describe(error))"
        }
        reload()
    }

    /// Why [ids] cannot be joined right now (E-033), or nil.
    func joinProblem(_ ids: [String]) -> String? {
        let selected = recordings.filter { ids.contains($0.id) }
        if let problem = RecordingMerge.shared.problem(
            count: Int32(ids.count),
            joined: selected.contains { $0.source == .joined },
            notReady: selected.count != ids.count || selected.contains { !$0.audioReady },
            busy: transcribingId.map { ids.contains($0) } ?? false
        ) { return problem }
        return joiningTitle != nil ? "Es werden schon Aufnahmen verbunden." : nil
    }

    /// Joins [ids] in this order into one recording titled [title] (E-033). The new recording opens when it is
    /// there; without a transcript for every part it is transcribed as a whole. False for an unusable title.
    func join(_ ids: [String], title: String) -> Bool {
        guard let clean = TranscriptEdits.shared.normalizeTitle(input: title) else { return false }
        if let problem = joinProblem(ids) {
            error = problem
            return true
        }
        let parts = ids.compactMap { id in recordings.first { $0.id == id } }
            .map { RecordingJoiner.Part(id: $0.id, durationSeconds: $0.durationSeconds) }
        let store = store
        error = nil
        joiningTitle = clean
        joinFraction = 0
        joinTask = Task {
            let job = Task.detached(priority: .userInitiated) { [weak self] in
                try RecordingJoiner.join(parts, title: clean, store: store) { value in
                    Task { @MainActor in self?.joinFraction = value }
                }
            }
            do {
                let result = try await withTaskCancellationHandler {
                    try await job.value
                } onCancel: {
                    job.cancel()
                }
                // The parts need no transcription of their own any more.
                waiting.removeAll { ids.contains($0) }
                pendingOpen = (result.id, Date())
                let transcribing = result.needsTranscription && transcribeAfterRecording && modelReady != false
                info = transcribing
                    ? "\(ids.count) Aufnahmen verbunden. Nicht alle hatten ein Transkript: die verbundene wird jetzt transkribiert."
                    : "\(ids.count) Aufnahmen verbunden"
                if result.needsTranscription { transcribeOrWait(result.id) }
            } catch is CancellationError {
                info = "Verbinden abgebrochen"
            } catch {
                self.error = "Verbinden fehlgeschlagen: \(UserErrors.describe(error))"
            }
            joiningTitle = nil
            joinTask = nil
            reload()
        }
        return true
    }

    func cancelJoin() {
        joinTask?.cancel()
    }

    /// Splits joined recording [id] into its parts again; corrections and speaker names go back into them.
    func split(_ id: String) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        let count = recordings.first { $0.id == id }?.parts.count ?? 0
        let store = store
        // Off the main actor: many files, and the speaker lock may be held by a save right now.
        Task {
            do {
                try await Task.detached(priority: .userInitiated) { try RecordingJoiner.split(id, store: store) }.value
                info = "In \(count) Aufnahmen getrennt"
                error = nil
            } catch {
                self.error = "Trennen fehlgeschlagen: \(UserErrors.describe(error))"
            }
            reload()
        }
    }

    /// Deletes joined recording [id] together with its parts.
    func deleteWithParts(_ id: String) {
        guard transcribingId != id else {
            error = "Die Aufnahme wird gerade transkribiert"
            return
        }
        let store = store
        Task {
            do {
                try await Task.detached(priority: .userInitiated) { try RecordingJoiner.deleteWithParts(id, store: store) }.value
            } catch {
                self.error = "Löschen fehlgeschlagen: \(UserErrors.describe(error))"
            }
            reload()
        }
    }

    private func updateStage(_ text: String) {
        if transcribingId != nil { stage = text }
    }

    private func addPartial(_ piece: TranscriptPiece) {
        if transcribingId != nil { partial.append(piece) }
    }
}
