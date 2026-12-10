import CoreBluetooth
import Foundation
import Observation
import Shared
import UIKit

/// One recording on the recorder and how much of it the iPhone has.
struct DeviceRecordingRow: Identifiable, Equatable {
    var id: Int64 { sessionId }
    let sessionId: Int64
    let sizeBytes: Int64
    let onPhone: Int64
    /// The two list bytes whose meaning is unconfirmed (docs/plaud-protokoll.md), in wire order; shown to compare
    /// recordings with and without marks on the device.
    var attribute: Int32 = 0
    var scene: Int32 = 0
    /// The recording's folder once it is downloaded and decrypted: it opens in the player right away.
    var playableId: String? = nil
    var complete: Bool { onPhone >= sizeBytes }
    /// Empty recordings cannot be downloaded (`PlaudSync.pending` skips them).
    var selectable: Bool { !complete && sizeBytes > 0 }
}

/// The Plaud screen: find recorders, set up once with the Plaud login (E-016), connect, list and download into the
/// recording folder, decrypt, then hand each recording to the transcription. Read-only towards the recorder (hard
/// rule 2): nothing is ever deleted there.
@MainActor
@Observable
final class PlaudModel {
    private(set) var scanning = false
    private(set) var recorders: [FoundRecorder] = []
    private(set) var setUpSerials: Set<String> = []
    /// Showing Plaud's login page for this recorder.
    var loginFor: FoundRecorder?
    private(set) var connected: FoundRecorder?
    private(set) var rows: [DeviceRecordingRow]?
    private(set) var busy: String?
    private(set) var progress: Double?
    var error: String?
    var info: String?
    /// The connection to this recorder was lost: offer "Erneut verbinden".
    private(set) var lost: FoundRecorder?
    /// Session IDs the user ticked for "Auswahl laden".
    private(set) var selected: Set<Int64> = []
    /// "Laden und abspielen" finished: the Plaud screen opens this recording (folder name) in the player.
    var openRecording: String?
    /// The Plaud screen is on top; only then does a finished "Laden und abspielen" open the player.
    var screenVisible = false
    /// The recordings model, for the player opened from this screen.
    let recordings: RecordingsModel
    /// What the connected recorder reports about itself (`PlaudStatus.lines`).
    private(set) var status: [String] = []
    /// Packets the recorder sent on its own, newest first (`DeviceReportLog`, only in memory).
    private(set) var reports: [String] = []
    /// The list is being read again (manually or every `PlaudStatus.REFRESH_SECONDS` s).
    private(set) var refreshing = false
    /// The recorder reported a started recording (message 20) and no end yet (message 23).
    private(set) var recorderRecording = false
    private let reportLog = DeviceReportLog(limit: 50)
    private var refreshLoop: Task<Void, Never>?

    private let bluetooth = PlaudBluetooth()
    private let secrets: PlaudSecrets
    private let store: RecordingStore
    private let files: PlaudRecordingFiles
    private var downloader: PlaudDownloader?
    private var scanTask: Task<Void, Never>?
    private var scanGeneration = 0
    private var work: Task<Void, Never>?
    private let backgroundTime = BackgroundTime()

    init(recordings: RecordingsModel, store: RecordingStore = .app, secrets: PlaudSecrets = .app) {
        self.recordings = recordings
        self.store = store
        self.secrets = secrets
        files = PlaudRecordingFiles(store: store)
        setUpSerials = Set(secrets.account().map { Array($0.signatures.keys) } ?? [])
        bluetooth.onDiscover = { [weak self] recorder in
            guard let self else { return }
            self.recorders = (self.recorders.filter { $0.id != recorder.id } + [recorder]).sorted { $0.rssi > $1.rssi }
        }
    }

    func startScan() {
        guard scanTask == nil, busy == nil else { return }
        error = nil
        scanGeneration += 1
        let generation = scanGeneration
        scanTask = Task {
            switch await bluetooth.waitUntilReady() {
            case .poweredOn:
                scanning = true
                bluetooth.startScan()
                try? await Task.sleep(for: .seconds(20))
                bluetooth.stopScan()
            case .unauthorized:
                error = "Bluetooth ist für Offscribe nicht erlaubt (Einstellungen > Offscribe)."
            case .poweredOff:
                error = "Bluetooth ist ausgeschaltet."
            default:
                error = "Bluetooth ist nicht verfügbar."
            }
            // A newer scan may have started after this one was stopped.
            guard generation == scanGeneration else { return }
            scanning = false
            scanTask = nil
        }
    }

    func stopScan() {
        scanTask?.cancel()
        scanTask = nil
        bluetooth.stopScan()
        scanning = false
    }

    /// Tap on a recorder: set up first if needed, then connect and list.
    func select(_ recorder: FoundRecorder) {
        guard busy == nil else { return }
        stopScan()
        guard recorder.protocolVersion == Int(PlaudAdvertisement.Companion.shared.PROTOCOL_RSA_SESSION) else {
            error = "Protokoll \(recorder.protocolVersion) wird noch nicht unterstützt (bisher nur 20 bestätigt). Bitte den Diagnosebericht schicken."
            return
        }
        if secrets.account()?.identity(serial: recorder.serial) == nil || !secrets.hasPrivateKey {
            error = nil
            info = nil
            loginFor = recorder
        } else {
            connect(recorder)
        }
    }

    /// The login view found the user token.
    func onToken(_ token: String) {
        guard let recorder = loginFor else { return }
        loginFor = nil
        busy = "Hole Schlüssel von Plaud …"
        work = Task {
            do {
                let account = try await PlaudKeySetupRunner.run(secrets: secrets, userToken: token, serial: recorder.serial,
                                                                undecryptedOriginals: undecryptedOriginals())
                setUpSerials = Set(account.signatures.keys)
                info = "Eingerichtet. Ab jetzt ohne Internet."
                busy = nil
                connect(recorder)
            } catch {
                busy = nil
                let text = UserErrors.describe(error)
                let isSetup = (error as NSError).userInfo["KotlinException"] is PlaudSetupException
                self.error = isSetup ? text : "Einrichtung fehlgeschlagen: \(text)"
            }
        }
    }

    func connect(_ recorder: FoundRecorder) {
        busy = "Verbinde mit \(recorder.name ?? "Plaud") …"
        selected = []
        error = nil
        lost = nil
        progress = nil
        work = Task {
            do {
                await closeDownloader()
                guard let identity = secrets.account()?.identity(serial: recorder.serial), let rsa = secrets.decryptor() else {
                    throw SpeechToTextError(message: "Nicht eingerichtet")
                }
                let link = try await bluetooth.connect(recorder)
                try Task.checkCancellation()
                let downloader = PlaudDownloader(link: link, identity: identity, rsa: rsa, protocolVersion: Int32(recorder.protocolVersion),
                                                 serial: recorder.serial, store: files)
                self.downloader = downloader
                downloader.setReportListener(listener: ReportRelay { [weak self] report, started, stopped in
                    self?.addReport(report, started: started, stopped: stopped)
                })
                busy = "Entsperre …"
                _ = try await downloader.unlock()
                status = downloader.statusLines()
                recorderRecording = false
                let listing = try await downloader.list()
                let rows = try await makeRows(downloader, listing, serial: recorder.serial)
                try Task.checkCancellation()
                self.rows = rows
                connected = recorder
                busy = nil
                startRefreshLoop()
            } catch {
                await closeDownloader()
                // Cancelled by the user: no error message (cancel() resets the screen).
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                busy = nil
                lost = recorder
                self.error = Self.connectHint(error)
            }
        }
    }

    /// Header fields and Ogg streams of a downloaded recording as text (`PlaudFileDetails`), to find the marks set
    /// with the recorder's button. Nil if the recording is not on the iPhone.
    func fileDetails(_ row: DeviceRecordingRow) async -> String? {
        guard let serial = connected?.serial, let dir = files.folder(serial: serial, sessionId: row.sessionId) else { return nil }
        let original = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL)
        let audio = dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO)
        return await Task.detached(priority: .userInitiated) { () -> String? in
            guard let handle = try? FileHandle(forReadingFrom: original) else { return nil }
            defer { try? handle.close() }
            let header = (try? handle.read(upToCount: Int(PlaudAudioHeader.Companion.shared.SIZE))) ?? Data()
            // Bounded: a very long recording is only read in part.
            let limit = Int(PlaudFileDetails.shared.MAX_OGG_BYTES)
            let oggHandle = try? FileHandle(forReadingFrom: audio)
            defer { try? oggHandle?.close() }
            let ogg = (try? oggHandle?.read(upToCount: limit)) ?? nil
            var text = PlaudFileDetails.shared.describe(header: KotlinByteArray(data: header), ogg: ogg.map { KotlinByteArray(data: $0) })
            if let ogg, ogg.count >= limit { text += "\n(nur die ersten \(limit / 1_000_000) MB gelesen)" }
            return text
        }.value
    }

    private static let reportTime: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss"
        return f
    }()

    private func addReport(_ description: String, started: Bool, stopped: Bool) {
        reportLog.addDescribed(description: description, timeLabel: Self.reportTime.string(from: Date()))
        reports = reportLog.entries
        if started { recorderRecording = true }
        if stopped {
            recorderRecording = false
            // A recording just ended on the recorder: show it in the list right away (refresh skips while busy).
            Task { self.refresh(manual: false) }
        }
    }

    /// For "Kopieren": oldest first, one line each.
    func reportsText() -> String { reportLog.text() }

    /// While connected: listen for what the recorder sends on its own (so the log shows when it arrives), and while
    /// the screen is shown and the app active, read the list again every `REFRESH_SECONDS` s so new recordings show up.
    private func startRefreshLoop() {
        guard refreshLoop == nil else { return }
        refreshLoop = Task { [weak self] in
            var sinceRefresh: Duration = .zero
            let clock = ContinuousClock()
            while !Task.isCancelled {
                guard let self, let recorder = self.connected, let downloader = self.downloader else { return }
                let started = clock.now
                if self.busy == nil && !self.refreshing {
                    do {
                        try await downloader.pollReports(windowMillis: 1000)
                    } catch {
                        guard !Task.isCancelled, !(error is CancellationError), self.downloader === downloader else { return }
                        await self.closeDownloader()
                        self.connected = nil
                        self.rows = nil
                        self.lost = recorder
                        self.error = (error as NSError).userInfo["KotlinException"] is PlaudLinkClosedException
                            ? UserMessages.shared.RECORDER_DISCONNECTED : UserErrors.describe(error)
                        return
                    }
                } else {
                    try? await Task.sleep(for: .seconds(1))
                }
                sinceRefresh += clock.now - started
                if sinceRefresh >= .seconds(Int(PlaudStatus.shared.REFRESH_SECONDS)) {
                    sinceRefresh = .zero
                    if self.screenVisible && UIApplication.shared.applicationState == .active { self.refresh(manual: false) }
                }
            }
        }
    }

    /// "Liste aktualisieren": reads the recorder's list again without reconnecting (only command 26). The automatic
    /// refresh (`manual` false) stays quiet unless the connection breaks.
    func refresh(manual: Bool = true) {
        guard let recorder = connected, let downloader, busy == nil, !refreshing else { return }
        refreshing = true
        if manual { error = nil }
        work = Task {
            defer { refreshing = false }
            do {
                let listing = try await downloader.refresh()
                let rows = try await makeRows(downloader, listing, serial: recorder.serial)
                guard !Task.isCancelled else { return }
                self.rows = rows
                selected.formIntersection(rows.map(\.sessionId))
            } catch {
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                let kotlin = (error as NSError).userInfo["KotlinException"]
                if kotlin is PlaudTimeoutException {
                    // The connection stays (a late answer is skipped); only a manual refresh says so.
                    if manual { self.error = "Der Rekorder hat auf die Liste nicht geantwortet. Nimmt er gerade auf?" }
                    return
                }
                await closeDownloader()
                connected = nil
                rows = nil
                lost = recorder
                self.error = kotlin is PlaudLinkClosedException
                    ? UserMessages.shared.RECORDER_DISCONNECTED
                    : "Liste nicht aktualisiert: \(UserErrors.describe(error))"
            }
        }
    }

    /// Ticks or unticks a recording for "Auswahl laden".
    func toggle(_ sessionId: Int64) {
        if selected.contains(sessionId) { selected.remove(sessionId) } else { selected.insert(sessionId) }
    }

    /// Downloads every recording the iPhone does not have completely. See `download`.
    func downloadAll() { download(only: nil, play: nil) }

    /// Downloads only the ticked recordings. See `download`.
    func downloadSelected() {
        guard !selected.isEmpty else { return }
        download(only: selected, play: nil)
    }

    /// "Laden und abspielen": a recording already on the iPhone opens right away; otherwise just this one is
    /// downloaded and decrypted, then opens in the player. No source describes a command that plays a file on the
    /// recorder (unbestätigt).
    func downloadAndPlay(_ row: DeviceRecordingRow) {
        if let ready = row.playableId {
            openRecording = ready
            return
        }
        download(only: [row.sessionId], play: row.sessionId)
    }

    /// Downloads the recordings the iPhone does not have completely (`only` limits them to these session IDs),
    /// decrypts them and starts transcribing; with `play`, opens that recording when it is ready. Asks iOS for
    /// time in the background: with `bluetooth-central` the Bluetooth transfer itself may go on there
    /// (unconfirmed on the device).
    private func download(only: Set<Int64>?, play: Int64?) {
        guard let recorder = connected, let downloader, busy == nil, !refreshing else { return }
        busy = "Lade …"
        error = nil
        info = nil
        progress = 0
        backgroundTime.begin("Plaud-Download")
        work = Task {
            defer { backgroundTime.end() }
            do {
                guard let rsa = secrets.decryptor() else { throw SpeechToTextError(message: "Schlüssel fehlt") }
                await convertLeftovers(serial: recorder.serial, rsa: rsa)
                let relay = ProgressRelay { [weak self] index, count, received, total in
                    self?.busy = "Lade Aufnahme \(index) von \(count) …"
                    self?.progress = total > 0 ? Double(received) / Double(total) : nil
                }
                let freeBytes = UserErrors.freeBytes()
                let result = if let only {
                    try await downloader.downloadOnly(sessionIds: only.sorted().map { KotlinLong(value: $0) }, freeBytes: freeBytes, progress: relay)
                } else {
                    try await downloader.downloadPending(freeBytes: freeBytes, progress: relay)
                }
                files.closeOutput()
                for recording in result.downloaded {
                    if let dir = files.folder(serial: recorder.serial, sessionId: recording.sessionId) {
                        await convertAndTranscribe(dir, rsa: rsa)
                    }
                }
                let pending = Int(result.pendingCount)
                info = switch (pending, only, play) {
                case (_, _, .some): info
                case (0, .none, _): "Alle Aufnahmen sind schon auf dem iPhone."
                case (0, .some, _): "Die Auswahl ist schon auf dem iPhone."
                default: "\(result.downloaded.count) von \(pending) Aufnahmen geladen."
                }
                if let failure = result.failure, result.outOfSpace {
                    // Nothing started: stay connected.
                    info = nil
                    error = failure
                } else if let failure = result.failure {
                    error = UserMessages.shared.withResumeHint(text: failure)
                    await closeDownloader()
                    lost = recorder
                    connected = nil
                    rows = nil
                } else if let listing = try? await downloader.list() {
                    let rows = try await makeRows(downloader, listing, serial: recorder.serial)
                    self.rows = rows
                    selected.subtract(rows.filter(\.complete).map(\.sessionId))
                    if let play {
                        if let id = rows.first(where: { $0.sessionId == play })?.playableId {
                            if screenVisible { openRecording = id }
                        } else {
                            info = "Die Aufnahme ist geladen, aber noch nicht abspielbar."
                        }
                    }
                } else if play != nil {
                    info = "Die Aufnahme ist geladen und steht in der Aufnahmeliste."
                }
            } catch {
                files.closeOutput()
                await closeDownloader()
                connected = nil
                rows = nil
                lost = recorder
                self.error = UserMessages.shared.withResumeHint(text: UserErrors.describe(error))
            }
            busy = nil
            progress = nil
        }
    }

    func cancel() {
        work?.cancel()
        // Also ends a connection attempt that has no downloader yet (resumes its continuation with an error).
        bluetooth.disconnect()
        Task {
            files.closeOutput()
            await closeDownloader()
            connected = nil
            rows = nil
            selected = []
            busy = nil
            progress = nil
        }
    }

    func disconnect() { cancel() }

    /// After a lost connection: connect to the same recorder again; the next download continues where it stopped.
    func reconnect() {
        guard let recorder = lost, busy == nil else { return }
        lost = nil
        error = nil
        select(recorder)
    }

    func dismissLost() {
        lost = nil
        error = nil
    }

    /// Forget account, key and signatures (setup again with the Plaud login). Recordings stay.
    func forgetAccount() {
        cancel()
        secrets.clear()
        reportLog.clear()
        reports = []
        setUpSerials = []
        info = "Plaud-Zugang gelöscht."
    }

    /// Downloaded originals without `audio.ogg`: they need the current key (forgetting it loses them).
    func undecryptedOriginals() -> Int {
        let files = FileManager.default
        return store.allPlaudInfos().filter { entry in
            files.fileExists(atPath: entry.dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL).path)
                && !files.fileExists(atPath: entry.dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO).path)
        }.count
    }

    private func closeDownloader() async {
        refreshLoop?.cancel()
        refreshLoop = nil
        guard let current = downloader else { return }
        downloader = nil
        _ = try? await current.close()
        bluetooth.disconnect()
    }

    private func makeRows(_ downloader: PlaudDownloader, _ listing: [DeviceRecording], serial: String) async throws -> [DeviceRecordingRow] {
        var rows: [DeviceRecordingRow] = []
        for recording in listing.sorted(by: { $0.sessionId > $1.sessionId }) {
            let onPhone = try await downloader.onPhone(recording: recording).int64Value
            var playableId: String?
            if onPhone >= recording.sizeBytes, let dir = files.folder(serial: serial, sessionId: recording.sessionId),
               FileManager.default.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO).path) {
                playableId = dir.lastPathComponent
            }
            rows.append(DeviceRecordingRow(sessionId: recording.sessionId, sizeBytes: recording.sizeBytes, onPhone: onPhone,
                                           attribute: recording.attribute, scene: recording.scene, playableId: playableId))
        }
        return rows
    }

    /// Recordings downloaded earlier whose decryption did not finish (app closed, error).
    private func convertLeftovers(serial: String, rsa: KeychainRsaDecryptor) async {
        let files = FileManager.default
        for (dir, info) in store.allPlaudInfos() where info.plaudSerial == serial {
            let hasOriginal = files.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL).path)
            let hasAudio = files.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO).path)
            if hasOriginal && !hasAudio {
                await convertAndTranscribe(dir, rsa: rsa)
            }
        }
    }

    private func convertAndTranscribe(_ dir: URL, rsa: KeychainRsaDecryptor) async {
        busy = "Entschlüssele …"
        progress = nil
        do {
            // Off the main actor: decrypting an hour takes a few seconds.
            _ = try await Task.detached(priority: .userInitiated) { try PlaudRecordingFiles.convert(dir, rsa: rsa) }.value
        } catch {
            if (error as NSError).userInfo["KotlinException"] is InvalidAudioException {
                self.error = UserErrors.describe(error)
            } else {
                self.error = "Aufnahme \(dir.lastPathComponent) ließ sich nicht entschlüsseln: " +
                    "\(UserMessages.shared.sentence(text: UserErrors.describe(error))) Das Original bleibt erhalten."
            }
            return
        }
        await recordings.transcribeIfIdle(dir.lastPathComponent)
    }

    private static func connectHint(_ error: Error) -> String {
        if let rejected = (error as NSError).userInfo["KotlinException"] as? PlaudHandshakeRejected {
            return UserMessages.shared.handshake(status: rejected.status)
        }
        return "Verbindung fehlgeschlagen: \(UserErrors.describe(error))"
    }
}

/// Time in the background for a running download (`UIApplication.beginBackgroundTask`); iOS ends it when the
/// time is up, the Bluetooth background mode may still wake the app for incoming packets.
@MainActor
private final class BackgroundTime {
    private var id: UIBackgroundTaskIdentifier = .invalid

    func begin(_ name: String) {
        guard id == .invalid else { return }
        id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            MainActor.assumeIsolated { self?.end() }
        }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}

/// Kotlin report callback → main-actor closure (the downloader calls it on the main thread). Only the text crosses
/// over: `DeviceReport` is not `Sendable`.
private final class ReportRelay: NSObject, PlaudDownloaderReportListener {
    private let action: @MainActor (String, Bool, Bool) -> Void

    init(_ action: @escaping @MainActor (String, Bool, Bool) -> Void) {
        self.action = action
    }

    func report(report: DeviceReport) {
        let action = action
        let description = report.describe()
        let started = report.recordingStarted
        let stopped = report.recordingStopped
        MainActor.assumeIsolated { action(description, started, stopped) }
    }
}

/// Kotlin progress callback → main-actor closure.
private final class ProgressRelay: NSObject, PlaudDownloaderProgress {
    private let action: @MainActor (Int, Int, Int64, Int64) -> Void

    init(_ action: @escaping @MainActor (Int, Int, Int64, Int64) -> Void) {
        self.action = action
    }

    func update(index: Int32, count: Int32, received: Int64, total: Int64) {
        let action = action
        MainActor.assumeIsolated { action(Int(index), Int(count), received, total) }
    }
}
