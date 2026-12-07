import Foundation
import Observation

enum ModelStatus: Equatable, Sendable {
    case checking
    case importing(Double)
    case missing([String])
    case corrupt([String])
    case ready
}

/// State of the "Transkription testen" screen. Heavy work runs on [AsrWorker].
@MainActor
@Observable
final class TranscriptionTestModel {
    let spec = ModelSpec.fastConformerDe
    private(set) var status: ModelStatus = .checking
    private(set) var busy: String?
    private(set) var result: TranscriptionResult?
    /// Pieces recognized so far while a long recording is being transcribed.
    private(set) var partial: [TranscriptPiece] = []
    var error: String?
    /// Find speakers along with the transcription (E-012).
    var recognizeSpeakers = true
    /// Picked files the user may delete after a successful import (the downloaded ZIP).
    private(set) var importedDownloads: [URL] = []

    /// Why the transcription may stop when the app is left, if the system does not keep it running.
    private(set) var backgroundNote: String?

    private let worker: AsrWorker
    private var checked = false
    private var transcription: Task<Void, Never>?
    private let background = ContinuedProcessing()

    init() {
        worker = AsrWorker(spec: spec, modelDir: AsrWorker.defaultModelDir(for: spec))
    }

    var isWorking: Bool {
        if busy != nil { return true }
        if case .importing = status { return true }
        return false
    }

    func checkModelOnce() {
        guard !checked else { return }
        checked = true
        checkModel()
    }

    func checkModel() {
        status = .checking
        error = nil
        Task {
            status = Self.status(of: await worker.check())
        }
    }

    /// Imports the model from picked files: the ZIP from the download page, its unpacked folder, or the model files.
    func importModel(_ urls: [URL]) {
        guard !urls.isEmpty, !isWorking else { return }
        status = .importing(0)
        error = nil
        importedDownloads = []
        Task {
            do {
                try await worker.install(urls) { fraction in
                    Task { @MainActor in self.updateImportProgress(fraction) }
                }
                importedDownloads = urls.filter { !$0.hasDirectoryPath }
            } catch {
                self.error = "Import fehlgeschlagen: \(error.localizedDescription)"
            }
            status = Self.status(of: await worker.check())
        }
    }

    private func updateImportProgress(_ fraction: Double) {
        if case .importing = status { status = .importing(fraction) }
    }

    /// Deletes the downloaded files the model was imported from (the copy inside the app stays).
    func deleteImportedDownloads() {
        var failed: [String] = []
        for url in importedDownloads {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            do { try FileManager.default.removeItem(at: url) } catch { failed.append(url.lastPathComponent) }
        }
        importedDownloads = []
        error = failed.isEmpty ? nil : "Konnte nicht löschen: \(failed.joined(separator: ", ")). Bitte in der Dateien-App löschen."
    }

    func keepImportedDownloads() {
        importedDownloads = []
    }

    func transcribe(_ url: URL) {
        guard status == .ready, !isWorking else { return }
        busy = "Lese Audio …"
        error = nil
        result = nil
        partial = []
        // The work starts here in any case; the background task only keeps it going when the app is left (E-010).
        switch background.begin(title: "Transkription", subtitle: url.lastPathComponent, onExpire: { [weak self] in
            self?.cancelTranscription()
        }) {
        case .available: backgroundNote = nil
        case .unavailable(let reason):
            backgroundNote = "Läuft nur, solange die App offen ist (\(reason))."
        }
        transcription = Task {
            var success = false
            do {
                result = try await worker.transcribe(url, recognizeSpeakers: recognizeSpeakers, stage: { stage in
                    Task { @MainActor in self.updateBusy(stage) }
                }, progress: { fraction in
                    Task { @MainActor in self.background.update(fraction: fraction, subtitle: "\(Int(fraction * 100)) %") }
                }, piece: { piece in
                    Task { @MainActor in self.addPartial(piece) }
                })
                partial = []
                success = true
            } catch is CancellationError {
                self.error = "Transkription abgebrochen"
            } catch {
                self.error = error.localizedDescription
            }
            background.end(success: success)
            busy = nil
            transcription = nil
        }
    }

    /// Stops the running transcription at the next piece of audio; what was recognized so far stays visible.
    func cancelTranscription() {
        transcription?.cancel()
    }

    var isTranscribing: Bool { transcription != nil }

    private func addPartial(_ piece: TranscriptPiece) {
        if busy != nil { partial.append(piece) }
    }

    private func updateBusy(_ stage: String) {
        if busy != nil { busy = stage }
    }

    var measurementSummary: String? {
        guard let result else { return nil }
        var lines = [
            "Datei: \(result.fileName)",
            "Audio: \(String(format: "%.1f", result.audioSeconds)) s",
        ]
        if let load = result.loadMillis { lines.append("Modell laden: \(load) ms") }
        lines.append("Abschnitte: \(result.pieces.count)")
        lines.append("Transkription (inkl. Dekodieren): \(result.decodeMillis) ms (RTF \(String(format: "%.3f", result.realTimeFactor)))")
        if let speakers = result.speakers {
            lines.append("Sprecher: \(speakers.labels.count), davon \(speakers.diarizeMillis) ms Sprechererkennung")
        }
        if let peak = result.peakMemoryMb { lines.append("Speicher-Spitze (RSS): \(peak) MB") }
        lines.append("Gerät: \(AsrWorker.deviceDescription)")
        return lines.joined(separator: "\n")
    }

    private static func status(of check: ModelCheck) -> ModelStatus {
        switch check {
        case .ready: .ready
        case .missing(let files): .missing(files)
        case .corrupt(let files): .corrupt(files)
        }
    }
}
