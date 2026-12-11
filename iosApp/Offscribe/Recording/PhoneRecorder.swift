import AVFoundation
import Foundation
import Observation
import Shared

/// Records with the iPhone microphone into the recording folder (16 kHz mono WAV, the ASR format).
/// Keeps recording with the screen locked thanks to the audio background mode (Info.plist, project.yml).
@MainActor
@Observable
final class PhoneRecorder {
    private(set) var isRecording = false
    private(set) var seconds: Double = 0
    private(set) var levelDb: Double = AudioLevel.shared.FLOOR_DB
    /// Id of the running recording; the list leaves it out.
    private(set) var currentId: String?
    /// Start of the running time for the Live Activity's timer: when the recording started, moved later by each pause.
    private(set) var startedAt: Date?
    /// The running recording is paused (nothing is written, the microphone stays open).
    private(set) var isPaused = false
    /// When the pause began.
    private(set) var pausedAt: Date?
    /// Loudest level since the last `takePeakDb()`, for the Live Activity's waveform. Not observed: changes constantly.
    @ObservationIgnored private var peakDb: Double = AudioLevel.shared.FLOOR_DB
    var error: String?
    /// E.g. little space left, or why the recording ended by itself.
    private(set) var note: String?
    private var lastSpaceCheck: Double = 0

    /// Called with the id when a recording with audio in it has ended.
    var onFinished: ((String) -> Void)?

    private let store: RecordingStore
    private var capture: MicrophoneCapture?
    private var interruptionObserver: NSObjectProtocol?

    init(store: RecordingStore = .app) {
        self.store = store
    }

    func start() async {
        guard !isRecording, capture == nil else { return }
        error = nil
        note = nil
        let space = StorageCheck.shared.beforeRecording(freeBytes: UserErrors.freeBytes())
        if let blocked = space as? StorageVerdict.Blocked {
            error = blocked.message
            return
        }
        note = (space as? StorageVerdict.Ok)?.warning
        guard await AVAudioApplication.requestRecordPermission() else {
            error = "Kein Zugriff aufs Mikrofon. Erlauben unter Einstellungen › Apps › Offscribe › Mikrofon."
            return
        }
        guard !isRecording, capture == nil else { return }

        let now = Date()
        let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: now)
        let year = Int32(c.year ?? 2000), month = Int32(c.month ?? 1), day = Int32(c.day ?? 1)
        let hour = Int32(c.hour ?? 0), minute = Int32(c.minute ?? 0), second = Int32(c.second ?? 0)
        let id = RecordingFiles.shared.createId(year: year, month: month, day: day, hour: hour, minute: minute, second: second)
        let title = RecordingTitles.shared.phone(year: year, month: month, day: day, hour: hour, minute: minute)

        let capture = MicrophoneCapture()
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            try store.create(id: id, title: title, startedAt: now)
            try capture.start(url: store.audioURL(id), enhance: RecordingSettings.noiseReduction) { @Sendable update in
                Task { @MainActor [weak self] in self?.apply(update) }
            }
        } catch {
            try? store.delete(id)
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            self.error = "Aufnahme ließ sich nicht starten: \(UserErrors.describe(error))"
            return
        }
        self.capture = capture
        currentId = id
        startedAt = now
        isPaused = false
        pausedAt = nil
        seconds = 0
        lastSpaceCheck = 0
        isRecording = true
        observeInterruptions()
    }

    /// Pauses the running recording; the time stands still.
    func pause() {
        guard isRecording, !isPaused, let capture else { return }
        capture.setPaused(true)
        isPaused = true
        let now = Date()
        pausedAt = now
        startedAt = now.addingTimeInterval(-seconds)
        levelDb = AudioLevel.shared.FLOOR_DB
    }

    /// Continues a paused recording in the same file.
    func resume() {
        guard isRecording, isPaused, let capture else { return }
        capture.setPaused(false)
        // The timer counts from the written seconds, like the time in the app, so pauses add no drift.
        startedAt = Date().addingTimeInterval(-seconds)
        isPaused = false
        pausedAt = nil
    }

    /// The loudest level since the last call (silence while paused), then starts over.
    func takePeakDb() -> Double {
        defer { peakDb = AudioLevel.shared.FLOOR_DB }
        return isPaused ? AudioLevel.shared.FLOOR_DB : peakDb
    }

    /// Ends the recording and completes the file.
    func stop() {
        guard let capture, let id = currentId else { return }
        self.capture = nil
        // The start warning (little space) is stale now.
        note = nil
        stopObservingInterruptions()
        var recorded = 0.0
        do {
            recorded = try capture.stop()
        } catch {
            self.error = "Aufnahme beendet mit Fehler: \(UserErrors.describe(error))"
            recorded = store.get(id)?.durationSeconds ?? 0
        }
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        isRecording = false
        currentId = nil
        startedAt = nil
        isPaused = false
        pausedAt = nil
        levelDb = AudioLevel.shared.FLOOR_DB
        peakDb = AudioLevel.shared.FLOOR_DB
        if recorded > 0 {
            onFinished?(id)
        } else {
            try? store.delete(id)
            if error == nil { error = "Es wurde nichts aufgenommen" }
        }
    }

    private func apply(_ update: MicrophoneCapture.Update) {
        guard isRecording else { return }
        seconds = update.seconds
        // Updates of buffers from before the pause may still arrive: the level stays at silence while paused.
        guard !isPaused else { return }
        levelDb = update.levelDb
        peakDb = max(peakDb, update.levelDb)
        // Every ~5 s: end cleanly while the file can still be completed.
        if seconds - lastSpaceCheck >= 5 {
            lastSpaceCheck = seconds
            if StorageCheck.shared.mustStopRecording(freeBytes: UserErrors.freeBytes()) {
                stop()
                note = "Aufnahme beendet: Der Speicher ist fast voll."
            }
        }
    }

    /// A phone call or another app takes the microphone: keep what was recorded so far.
    private func observeInterruptions() {
        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { @Sendable note in
            let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            guard raw == AVAudioSession.InterruptionType.began.rawValue else { return }
            Task { @MainActor [weak self] in
                guard let self, self.isRecording else { return }
                self.stop()
                self.error = "Aufnahme unterbrochen (z. B. durch einen Anruf) und gespeichert."
            }
        }
    }

    private func stopObservingInterruptions() {
        if let interruptionObserver { NotificationCenter.default.removeObserver(interruptionObserver) }
        interruptionObserver = nil
    }
}
