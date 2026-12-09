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
    /// The model the app transcribes with (E-022).
    private(set) var spec = ModelSpec.selected
    /// Ids of the models whose files are there (sizes only; `status` has the full check of the selected one).
    private(set) var installed: Set<String> = []
    private(set) var status: ModelStatus = .checking
    private(set) var busy: String?
    private(set) var result: TranscriptionResult?
    /// Pieces recognized so far while a long recording is being transcribed.
    private(set) var partial: [TranscriptPiece] = []
    var error: String?
    /// Find speakers along with the transcription (E-013).
    var recognizeSpeakers = true
    /// Picked files the user may delete after a successful import (the downloaded ZIP).
    private(set) var importedDownloads: [URL] = []

    /// Why the transcription may stop when the app is left, if the system does not keep it running.
    private(set) var backgroundNote: String?

    private let worker: AsrWorker
    private var checked = false
    private var transcription: Task<Void, Never>?
    private let background = ContinuedProcessing()

    init(worker: AsrWorker = .shared) {
        self.worker = worker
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
        let checking = spec
        Task {
            let result = Self.status(of: await worker.check())
            let ids = await worker.installedIds()
            // A tap on another model while the hashes were computed starts its own check: drop this one.
            guard spec == checking else { return }
            status = result
            installed = ids
        }
    }

    /// Switches the app to `newSpec`; the recordings use it from their next transcription on.
    func select(_ newSpec: ModelSpec) {
        guard newSpec != spec, !isWorking else { return }
        spec = newSpec
        importedDownloads = []
        status = .checking
        Task {
            await worker.select(newSpec)
            checkModel()
        }
    }

    /// Deletes the files of a model that is not selected (frees up to 1 GB).
    func delete(_ model: ModelSpec) {
        guard model != spec, !isWorking else { return }
        Task {
            do { try await worker.delete(model) } catch { self.error = "\(model.displayName) ließ sich nicht löschen: \(UserErrors.describe(error))" }
            installed = await worker.installedIds()
        }
    }

    /// Imports a model from picked files: the ZIP from the download page, its unpacked folder, or the model files.
    /// The names say which model it is (`ModelSpec.forImportName`); that model becomes the selected one.
    /// Otherwise the files go to the selected model.
    func importModel(_ urls: [URL]) {
        guard !urls.isEmpty, !isWorking else { return }
        let detected = Set(urls.compactMap { ModelSpec.forImportName($0.lastPathComponent)?.id })
        let target = detected.count == 1 ? ModelSpec.byId(detected.first) : nil
        status = .importing(0)
        error = nil
        importedDownloads = []
        let previous = spec
        Task {
            if let target, target != spec {
                await worker.select(target)
                spec = target
            }
            do {
                try await worker.install(urls) { fraction in
                    Task { @MainActor in self.updateImportProgress(fraction) }
                }
                importedDownloads = urls.filter { !$0.hasDirectoryPath }
            } catch {
                self.error = "Import fehlgeschlagen: \(UserErrors.describe(error))"
                // A failed import must not leave the app on a model that is not there.
                if spec != previous, await worker.check() != .ready {
                    await worker.select(previous)
                    spec = previous
                }
            }
            status = Self.status(of: await worker.check())
            installed = await worker.installedIds()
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
                self.error = UserErrors.describe(error)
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
            "Modell: \(result.modelName)",
            "Audio: \(String(format: "%.1f", result.audioSeconds)) s",
        ]
        if let load = result.loadMillis { lines.append("Modell laden: \(load) ms") }
        lines.append("Abschnitte: \(result.pieces.count)")
        lines.append("Transkription (inkl. Dekodieren): \(result.decodeMillis) ms (RTF \(String(format: "%.3f", result.realTimeFactor)))")
        if let speakers = result.speakers {
            lines.append("Sprecher: \(speakers.labels.count), Sprechererkennung \(speakers.diarizeMillis) ms (zusätzlich)")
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
