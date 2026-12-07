import Foundation
import Observation

/// State of the "Aufnahmen" screen: record with the iPhone, transcribe, list. Shares the recognizer with the
/// test screen ([AsrWorker.shared]), so the model is in memory only once.
@MainActor
@Observable
final class RecordingsModel {
    let recorder: PhoneRecorder
    private(set) var recordings: [StoredRecording] = []
    /// Nil while checking.
    private(set) var modelReady: Bool?
    private(set) var transcribingId: String?
    private(set) var stage: String?
    private(set) var partial: [TranscriptPiece] = []
    private(set) var backgroundNote: String?
    var error: String?
    /// Transcribe each recording right after it ends, if the model is there.
    var transcribeAfterRecording = true

    private let store: RecordingStore
    private let worker: AsrWorker
    private var transcription: Task<Void, Never>?
    private let background = ContinuedProcessing()

    init(store: RecordingStore = .app, worker: AsrWorker = .shared) {
        self.store = store
        self.worker = worker
        recorder = PhoneRecorder(store: store)
        recorder.onFinished = { [weak self] id in
            guard let self else { return }
            self.reload()
            if self.transcribeAfterRecording, self.modelReady == true, self.transcribingId == nil {
                self.transcribe(id)
            }
        }
    }

    /// Model check and list; called whenever the screen appears (the model may have been imported meanwhile).
    func refresh() {
        reload()
        Task {
            modelReady = await worker.check() == .ready
        }
    }

    func reload() {
        let skip = recorder.currentId
        let store = store
        Task.detached(priority: .userInitiated) {
            let list = store.list(skip: skip)
            await MainActor.run { self.recordings = list }
        }
    }

    func startRecording() {
        Task { await recorder.start() }
    }

    func stopRecording() {
        recorder.stop()
    }

    var isTranscribing: Bool { transcription != nil }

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
        error = nil
        switch background.begin(title: "Transkription", subtitle: recording.title, onExpire: { [weak self] in
            self?.cancelTranscription()
        }) {
        case .available: backgroundNote = nil
        case .unavailable(let reason): backgroundNote = "Läuft nur, solange die App offen ist (\(reason))."
        }
        let store = store
        transcription = Task {
            var success = false
            do {
                // Speakers are not stored with recordings yet (E-013); skip the extra diarization time until they are.
                let result = try await worker.transcribe(url, recognizeSpeakers: false, stage: { stage in
                    Task { @MainActor in self.updateStage(stage) }
                }, progress: { fraction in
                    Task { @MainActor in self.background.update(fraction: fraction, subtitle: "\(Int(fraction * 100)) %") }
                }, piece: { piece in
                    Task { @MainActor in self.addPartial(piece) }
                })
                try store.saveTranscript(result.pieces, for: id)
                success = true
            } catch is CancellationError {
                self.error = "Transkription abgebrochen"
            } catch {
                self.error = error.localizedDescription
            }
            background.end(success: success)
            transcribingId = nil
            stage = nil
            partial = []
            transcription = nil
            reload()
        }
    }

    func cancelTranscription() {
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
            self.error = "Löschen fehlgeschlagen: \(error.localizedDescription)"
        }
        reload()
    }

    private func updateStage(_ text: String) {
        if transcribingId != nil { stage = text }
    }

    private func addPartial(_ piece: TranscriptPiece) {
        if transcribingId != nil { partial.append(piece) }
    }
}
