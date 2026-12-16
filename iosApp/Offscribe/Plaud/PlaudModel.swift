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
    /// Deleted in Offscribe and not loaded again since: automatic transfer leaves it (E-025, Nachtrag 2026-12-12).
    var deleted = false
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
    /// Fields of the stored ECC key (E-035, no secrets) and its public key; read when shown, it changes only on setup.
    var eccKeyNote: String? {
        _ = setUpSerials // re-read after a setup or reset
        return secrets.eccKeyJson().flatMap { EccKeyProbe.note(json: $0) }
    }
    /// Showing Plaud's login page for this recorder.
    var loginFor: FoundRecorder?
    private(set) var connected: FoundRecorder? {
        // Connected: the recorder does not advertise now, the quiet scan of automatic transfer can rest.
        didSet { if connected != nil { bluetooth.autoScan = false } }
    }
    /// The saved recorder, seen by the quiet scan under a new identifier (its address changed). Tried next; saved only
    /// after a successful unlock, so a copied advertisement cannot replace the real recorder for good.
    private var autoCandidate: FoundRecorder?
    private(set) var rows: [DeviceRecordingRow]?
    private(set) var busy: String?
    private(set) var progress: Double?
    /// A download runs (with the decryption after it), the downloads ended so far and whether the last one failed: the Live Activity follows the transfer after a
    /// recording on the recorder until it ends (`TransferFollower`, E-032).
    private(set) var downloading = false
    private(set) var downloadsEnded = 0
    private(set) var lastDownloadFailed = false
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
    /// The running recording is paused (21, until 22 or 23).
    private(set) var recorderPaused = false
    /// `session_id` of the running recording, for pause and resume.
    private(set) var recordingSessionId: Int64?
    /// Elapsed time of the running recording, from messages 20–23; nil when none runs or it is unknown.
    private(set) var recordingClock: RecordingClock?
    /// Battery of the connected recorder (command 9), nil until known.
    private(set) var battery: RecorderBatteryState?
    /// Recording mode of the connected recorder (setting 0x20), nil until known.
    private(set) var recordingMode: RecordingMode?
    /// A control command (start, pause, stop, mode) is on its way.
    private(set) var controlling = false
    private let reportLog = DeviceReportLog(limit: 50)
    private var refreshLoop: Task<Void, Never>?
    /// "Automatisch übertragen" is on for this recorder (E-025); nil when off.
    private(set) var autoSync: AutoSyncRecorder?
    /// What automatic transfer does right now, for the Plaud screen.
    private(set) var autoStatus: String?
    private let autoPolicy = AutoSyncPolicy()
    /// Waiting for the recorder, connecting or waiting for the next attempt; nil while connected or off.
    private var autoTask: Task<Void, Never>?
    /// Bumped whenever the waiting attempt is replaced; a late answer of an older one is ignored.
    private var autoGeneration = 0
    /// `autoTask` only waits for the next attempt (not for the recorder): opening the app or screen replaces it.
    private var autoRetryScheduled = false
    /// The auto task is unlocking and listing (`busy` is set): withdrawing it must also end the session.
    private var autoConnecting = false
    /// "Auch bei geschlossener App" (E-027): wake through the recorder's iBeacon, on top of the waiting connection.
    private(set) var beaconWake = UserDefaults.standard.bool(forKey: "plaud.beaconWake")
    /// What the beacon watch does right now (permission missing, waiting, last seen).
    private(set) var beaconStatus: String?
    /// "Auch bei geschlossener App" is on, but location is not "Immer": the section offers a button to Settings.
    private(set) var beaconNeedsAlways = false
    private let beacons = PlaudBeaconWatch()
    private var beaconError: String?
    /// The last write of the recorder's signal setting failed (shown until the next one succeeds).
    private var signalError: String?
    /// Beacons come every ~10 s while the recorder sends them: forget failures at most every 10 min because of them.
    /// Kept in UserDefaults, because each beacon may be a fresh background launch.
    private var lastBeaconResume: Date? {
        get { UserDefaults.standard.object(forKey: "plaud.lastBeaconResume") as? Date }
        set { UserDefaults.standard.set(newValue, forKey: "plaud.lastBeaconResume") }
    }
    /// Ends the background time of the latest beacon; replaced by each new one.
    private var beaconTimer: Task<Void, Never>?
    /// "Trennen" or "Abbrechen" with automatic transfer on: kept in UserDefaults, so that a relaunch for the beacon or
    /// the waiting connection does not connect against the user's wish. Cleared when the Plaud screen is opened.
    private var autoPausedByUser: Bool {
        get { UserDefaults.standard.bool(forKey: "plaud.autoPausedByUser") }
        set { UserDefaults.standard.set(newValue, forKey: "plaud.autoPausedByUser") }
    }
    /// Loaded in the background: transcribed when the app is opened (iOS allows the long task only from the front).
    /// Kept in UserDefaults, because iOS may end the app before it is opened again.
    private var transcribeWhenActive: [String] {
        get { UserDefaults.standard.stringArray(forKey: Self.transcribeLaterKey) ?? [] }
        set { UserDefaults.standard.set(newValue, forKey: Self.transcribeLaterKey) }
    }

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
            if self.scanning {
                self.recorders = (self.recorders.filter { $0.id != recorder.id } + [recorder]).sorted { $0.rssi > $1.rssi }
            }
            self.autoRecorderSeen(recorder)
        }
        bluetooth.onRestore = { [weak self] ids in self?.restored(ids) }
        beacons.onNear = { [weak self] in self?.beaconSeen() }
        beacons.onChange = { [weak self] failure in
            guard let self else { return }
            if let failure {
                // Not registered again right away (a lasting failure would loop); the next launch tries again.
                self.beaconError = failure
                if self.beaconWake { self.beaconStatus = failure }
            } else {
                self.beaconError = nil
                self.updateBeaconWatch()
            }
        }
        if autoPausedByUser { autoPolicy.userDisconnected() }
        autoSync = AutoSyncRecorder.Companion.shared.decode(text: UserDefaults.standard.string(forKey: Self.autoSyncKey))
        // Created at launch (also a background launch for the waiting connection or a beacon): wait for the recorder.
        updateBeaconWatch()
        armAutoSync()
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
                // The search may have seen the saved recorder under a new identifier: automatic transfer takes it now.
                if autoCandidate != nil { retryWithCandidate() }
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
        guard PlaudAdvertisement.Companion.shared.isSupportedVersion(protocolVersion: Int32(recorder.protocolVersion)) else {
            error = "Protokoll \(recorder.protocolVersion) wird noch nicht unterstützt (20 bis 29 gehen). Bitte den Diagnosebericht schicken."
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
                let outcome = try await PlaudKeySetupRunner.run(secrets: secrets, userToken: token, serial: recorder.serial,
                                                                undecryptedOriginals: undecryptedOriginals())
                setUpSerials = Set(outcome.account.signatures.keys)
                info = "Eingerichtet. Ab jetzt ohne Internet.\n\n\(outcome.eccNote)"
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
        // A manual connection replaces the waiting one of automatic transfer (bluetooth.connect withdraws it).
        cancelAutoTask()
        busy = "Verbinde mit \(recorder.name ?? "Plaud") …"
        selected = []
        error = nil
        lost = nil
        progress = nil
        work = Task {
            do {
                await closeDownloader()
                let link = try await bluetooth.connect(recorder)
                let rows = try await openSession(recorder, link: link)
                busy = nil
                if autoConnected {
                    autoPolicy.resume()
                    autoPausedByUser = false
                    autoStatus = Self.autoConnectedText
                    loadNewAutomatically(rows)
                }
            } catch {
                await closeDownloader()
                // Cancelled by the user: no error message (cancel() resets the screen).
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                busy = nil
                lost = recorder
                self.error = Self.connectHint(error)
                // The manual attempt withdrew the waiting connection of automatic transfer: wait again.
                armAutoSync()
            }
        }
    }

    /// Unlocks the recorder on `link`, reads its list and starts listening; afterwards `connected` is set.
    private func openSession(_ recorder: FoundRecorder, link: CallbackPlaudLink) async throws -> [DeviceRecordingRow] {
        try Task.checkCancellation()
        guard let identity = secrets.account()?.identity(serial: recorder.serial), let rsa = secrets.decryptor() else {
            throw SpeechToTextError(message: "Nicht eingerichtet")
        }
        let downloader = PlaudDownloader(link: link, identity: identity, rsa: rsa, protocolVersion: Int32(recorder.protocolVersion),
                                         serial: recorder.serial, store: files,
                                         ecc: CryptoKitEccP256.from(json: secrets.eccKeyJson()))
        self.downloader = downloader
        downloader.setReportListener(listener: ReportRelay { [weak self] event in
            self?.addReport(event)
        })
        busy = "Entsperre …"
        _ = try await downloader.unlock()
        status = downloader.statusLines()
        recorderRecording = false
        recorderPaused = false
        recordingSessionId = nil
        recordingClock = nil
        battery = nil
        recordingMode = nil
        let listing = try await downloader.list()
        let rows = try await makeRows(downloader, listing, serial: recorder.serial)
        try Task.checkCancellation()
        self.rows = rows
        connected = recorder
        // Not awaited: a background wake has only seconds, the automatic download comes first.
        applyRecorderSignalNow()
        Task { await readRecorderState(downloader) }
        startRefreshLoop()
        return rows
    }

    private static let reportTime: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "HH:mm:ss"
        return f
    }()

    private func addReport(_ event: RecorderEvent) {
        reportLog.addDescribed(description: event.description, timeLabel: Self.reportTime.string(from: Date()))
        reports = reportLog.entries
        if let battery = event.battery { self.battery = battery }
        if event.paused { recorderPaused = true }
        if event.resumed || event.started || event.stopped { recorderPaused = false }
        if let id = event.sessionId { recordingSessionId = id }
        recordingClock = RecordingClock.Companion.shared.next(
            clock: recordingClock, started: event.started, paused: event.paused, resumed: event.resumed,
            stopped: event.stopped, sessionId: event.sessionId.map { KotlinLong(value: $0) }, nowMillis: Self.nowMillis()
        )
        // Pause and resume also say that a recording runs (Offscribe may have connected during it).
        if event.started || event.paused || event.resumed { recorderRecording = true }
        if event.stopped {
            recordingSessionId = nil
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
            var sinceAutoRefresh: Duration = .zero
            let clock = ContinuousClock()
            while !Task.isCancelled {
                guard let self, let recorder = self.connected, let downloader = self.downloader else { return }
                let started = clock.now
                if self.busy == nil && !self.refreshing {
                    do {
                        try await downloader.pollReports(windowMillis: 1000)
                    } catch {
                        guard !Task.isCancelled, !(error is CancellationError), self.downloader === downloader else { return }
                        let auto = self.autoConnected
                        await self.closeDownloader()
                        self.connected = nil
                        self.rows = nil
                        if auto {
                            self.autoConnectionLost()
                            return
                        }
                        self.lost = recorder
                        self.error = (error as NSError).userInfo["KotlinException"] is PlaudLinkClosedException
                            ? UserMessages.shared.RECORDER_DISCONNECTED : UserErrors.describe(error)
                        // A manual connection to another recorder ended: automatic transfer waits again.
                        self.armAutoSync()
                        return
                    }
                } else {
                    try? await Task.sleep(for: .seconds(1))
                }
                sinceRefresh += clock.now - started
                sinceAutoRefresh += clock.now - started
                if sinceRefresh >= .seconds(Int(PlaudStatus.shared.REFRESH_SECONDS)) {
                    sinceRefresh = .zero
                    if self.screenVisible && UIApplication.shared.applicationState == .active {
                        sinceAutoRefresh = .zero
                        self.refresh(manual: false)
                    }
                }
                // Automatic transfer in the background: the recorder's "recording ended" (23) triggers a refresh; this
                // slower one also catches a missed message (the recorder's packets keep waking the app).
                if sinceAutoRefresh >= .seconds(Int(AutoSyncPolicy.Companion.shared.IDLE_REFRESH_SECONDS)) {
                    sinceAutoRefresh = .zero
                    if self.autoConnected { self.refresh(manual: false) }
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
                refreshing = false
                loadNewAutomatically(rows)
                // The battery with each refresh (read-only, E-030), after the list: it must not hold anything up.
                Task { _ = try? await downloader.battery() }
            } catch {
                guard !Task.isCancelled, !(error is CancellationError) else { return }
                let kotlin = (error as NSError).userInfo["KotlinException"]
                if kotlin is PlaudTimeoutException {
                    // The connection stays (a late answer is skipped); only a manual refresh says so.
                    if manual { self.error = "Der Rekorder hat auf die Liste nicht geantwortet. Nimmt er gerade auf?" }
                    return
                }
                let auto = autoConnected
                await closeDownloader()
                connected = nil
                rows = nil
                if auto {
                    autoConnectionLost()
                    return
                }
                lost = recorder
                self.error = kotlin is PlaudLinkClosedException
                    ? UserMessages.shared.RECORDER_DISCONNECTED
                    : "Liste nicht aktualisiert: \(UserErrors.describe(error))"
                armAutoSync()
            }
        }
    }

    /// Battery and recording mode after connecting. Short on purpose: a recorder that does not answer keeps them unknown.
    private func readRecorderState(_ downloader: PlaudDownloader) async {
        _ = try? await downloader.battery()
        let mode = try? await downloader.recordingMode()
        guard self.downloader === downloader else { return }
        recordingMode = mode
    }

    // MARK: - Recording control and mode (E-024, E-030). Answers reach addReport, which updates the state.

    func startRecording() {
        control("Aufnahme starten") { _ = try await $0.startRecording() }
    }

    func pauseRecording() {
        guard let id = recordingSessionId else { return }
        control("Pausieren") { try await $0.pauseRecording(sessionId: id) }
    }

    func resumeRecording() {
        guard let id = recordingSessionId else { return }
        control("Fortsetzen") { try await $0.resumeRecording(sessionId: id) }
    }

    func stopRecording() {
        control("Aufnahme beenden") { _ = try await $0.stopRecording() }
    }

    func setRecordingMode(_ mode: RecordingMode) {
        control("Aufnahmemodus") { [weak self] downloader in
            try await downloader.setRecordingMode(mode: mode)
            self?.recordingMode = mode
        }
    }

    /// One control command at a time, only while connected and nothing else runs.
    private func control(_ what: String, _ action: @escaping @MainActor (PlaudDownloader) async throws -> Void) {
        guard let downloader, connected != nil, busy == nil, !controlling else { return }
        controlling = true
        error = nil
        Task {
            defer { controlling = false }
            do {
                try await action(downloader)
            } catch {
                guard !(error is CancellationError), self.downloader === downloader else { return }
                if (error as NSError).userInfo["KotlinException"] is PlaudTimeoutException {
                    self.error = "\(what): Der Rekorder hat nicht geantwortet."
                } else {
                    self.error = "\(what) fehlgeschlagen: \(UserErrors.describe(error))"
                }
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
    private func download(only: Set<Int64>?, play: Int64?, auto: Bool = false) {
        guard let recorder = connected, let downloader, busy == nil, !refreshing else { return }
        busy = "Lade …"
        error = nil
        info = nil
        progress = 0
        backgroundTime.begin("Plaud-Download")
        downloading = true
        work = Task {
            var failed = false
            defer {
                downloading = false
                lastDownloadFailed = failed
                downloadsEnded += 1
                backgroundTime.end("Plaud-Download")
            }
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
                    try await downloader.downloadPending(deleted: store.deletedPlaud(), freeBytes: freeBytes, progress: relay)
                }
                files.closeOutput()
                for recording in result.downloaded {
                    if let dir = files.folder(serial: recorder.serial, sessionId: recording.sessionId) {
                        await convertAndTranscribe(dir, rsa: rsa)
                    }
                }
                let pending = Int(result.pendingCount)
                info = switch (pending, only, play) {
                case _ where auto:
                    result.downloaded.isEmpty ? info : "Automatisch geladen: \(result.downloaded.count == 1 ? "1 neue Aufnahme" : "\(result.downloaded.count) neue Aufnahmen")."
                case (_, _, .some): info
                case (0, .none, _): "Alle Aufnahmen sind schon auf dem iPhone."
                case (0, .some, _): "Die Auswahl ist schon auf dem iPhone."
                default: "\(result.downloaded.count) von \(pending) Aufnahmen geladen."
                }
                if let failure = result.failure, result.outOfSpace {
                    // Nothing started: stay connected.
                    failed = true
                    info = nil
                    error = failure
                } else if let failure = result.failure, auto {
                    // The partial file stays; the next automatic attempt continues there.
                    failed = true
                    await closeDownloader()
                    connected = nil
                    rows = nil
                    busy = nil
                    progress = nil
                    autoFailed(failure, recorderRecording: false)
                    return
                } else if let failure = result.failure {
                    failed = true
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
                failed = true
                files.closeOutput()
                await closeDownloader()
                connected = nil
                rows = nil
                if auto, !Task.isCancelled {
                    busy = nil
                    progress = nil
                    autoFailed(UserErrors.describe(error), recorderRecording: false)
                    return
                }
                lost = recorder
                self.error = UserMessages.shared.withResumeHint(text: UserErrors.describe(error))
            }
            busy = nil
            progress = nil
            if auto, connected != nil { autoStatus = Self.autoConnectedText }
            // A manual download ended the connection: automatic transfer waits for the recorder again.
            if connected == nil { armAutoSync() }
        }
    }

    func cancel() {
        if autoSync != nil {
            // "Abbrechen" or "Trennen" wins over automatic transfer until the Plaud screen is opened again.
            autoPolicy.userDisconnected()
            autoPausedByUser = true
            cancelAutoTask()
            autoStatus = "Pausiert, bis du den Plaud-Bildschirm wieder öffnest."
        }
        work?.cancel()
        bluetooth.autoScan = false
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

    /// The Plaud screen appeared: the user's go for automatic transfer after a "Trennen" or too many failures.
    func screenAppeared() {
        screenVisible = true
        reloadRowsFromPhone()
        guard autoSync != nil else { return }
        autoPolicy.resume()
        autoPausedByUser = false
        replaceScheduledRetry()
        armAutoSync()
    }

    func dismissLost() {
        lost = nil
        error = nil
    }

    /// Forget account, key and signatures (setup again with the Plaud login). Recordings stay.
    func forgetAccount() {
        disableAutoSync()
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
        let deleted = store.deletedPlaud()
        for recording in listing.sorted(by: { $0.sessionId > $1.sessionId }) {
            let onPhone = try await downloader.onPhone(recording: recording).int64Value
            var playableId: String?
            if onPhone >= recording.sizeBytes, let dir = files.folder(serial: serial, sessionId: recording.sessionId),
               FileManager.default.fileExists(atPath: dir.appendingPathComponent(RecordingFiles.shared.PLAUD_AUDIO).path) {
                playableId = dir.lastPathComponent
            }
            rows.append(DeviceRecordingRow(sessionId: recording.sessionId, sizeBytes: recording.sizeBytes, onPhone: onPhone,
                                           attribute: recording.attribute, scene: recording.scene, playableId: playableId,
                                           deleted: onPhone < recording.sizeBytes && deleted.contains(serial: serial, sessionId: recording.sessionId)))
        }
        return rows
    }

    /// The iPhone side of the rows again, without asking the recorder: a recording deleted in the list meanwhile shows
    /// as loadable right away instead of "auf dem iPhone" until the next refresh.
    private func reloadRowsFromPhone() {
        guard let recorder = connected, let downloader, let current = rows, busy == nil, !refreshing else { return }
        Task {
            let listing = current.map { DeviceRecording(sessionId: $0.sessionId, sizeBytes: $0.sizeBytes, scene: $0.scene, attribute: $0.attribute) }
            guard let fresh = try? await makeRows(downloader, listing, serial: recorder.serial),
                  connected?.serial == recorder.serial, rows == current else { return }
            rows = fresh
        }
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
            // Version 2 files (firmware V1.1.6) need the account's ECC key (E-035).
            let ecc = CryptoKitEccP256.from(json: secrets.eccKeyJson())
            _ = try await Task.detached(priority: .userInitiated) { try PlaudRecordingFiles.convert(dir, rsa: rsa, ecc: ecc) }.value
        } catch {
            if (error as NSError).userInfo["KotlinException"] is InvalidAudioException {
                self.error = UserErrors.describe(error)
            } else {
                self.error = "Aufnahme \(dir.lastPathComponent) ließ sich nicht entschlüsseln: " +
                    "\(UserMessages.shared.sentence(text: UserErrors.describe(error))) Das Original bleibt erhalten."
            }
            return
        }
        // In the background iOS does not allow the long transcription task: start it when the app is opened.
        if UIApplication.shared.applicationState != .active {
            transcribeWhenActive.append(dir.lastPathComponent)
            return
        }
        await recordings.transcribeIfIdle(dir.lastPathComponent)
    }

    // MARK: - Automatic transfer (E-025)

    /// Switches automatic transfer on for the connected recorder. Recordings on it now count as old.
    func enableAutoSync() {
        guard let recorder = connected, let rows else { return }
        let listing = rows.map { DeviceRecording(sessionId: $0.sessionId, sizeBytes: $0.sizeBytes, scene: $0.scene, attribute: $0.attribute) }
        let auto = AutoSyncRecorder(serial: recorder.serial, address: recorder.id.uuidString, name: recorder.name,
                                    protocolVersion: Int32(recorder.protocolVersion),
                                    newerThan: AutoSyncRecorder.Companion.shared.newerThan(listing: listing))
        UserDefaults.standard.set(auto.encode(), forKey: Self.autoSyncKey)
        autoSync = auto
        autoPolicy.resume()
        autoPausedByUser = false
        autoStatus = Self.autoConnectedText
        info = "Automatisch übertragen ist an."
        updateBeaconWatch()
        applyRecorderSignalNow()
    }

    func disableAutoSync() {
        UserDefaults.standard.removeObject(forKey: Self.autoSyncKey)
        autoPausedByUser = false
        autoSync = nil
        autoStatus = nil
        autoCandidate = nil
        bluetooth.autoScan = false
        // Switch the recorder's signal off again while still connected (stopAutoWaiting keeps an open connection).
        applyRecorderSignalNow()
        stopAutoWaiting()
        updateBeaconWatch()
    }

    /// Switches waking through the recorder's beacon on or off (asks for location "Immer" when switched on). The
    /// recorder's own setting follows now if connected, otherwise at the next connection (E-029).
    func setBeaconWake(_ on: Bool) {
        beaconWake = on
        UserDefaults.standard.set(on, forKey: "plaud.beaconWake")
        beaconError = nil
        if on, beacons.authorization != .authorizedAlways { beacons.requestAlways() }
        updateBeaconWatch()
        applyRecorderSignalNow()
    }

    /// The recorder's "Autom. App-Übertragung" (its signal) as last confirmed by it: "serial\t0|1".
    private var recorderSignal: (serial: String, on: Bool)? {
        get {
            let parts = UserDefaults.standard.string(forKey: "plaud.recorderSignal")?.split(separator: "\t") ?? []
            guard parts.count == 2 else { return nil }
            return (String(parts[0]), parts[1] == "1")
        }
        set {
            UserDefaults.standard.set(newValue.map { "\($0.serial)\t\($0.on ? 1 : 0)" }, forKey: "plaud.recorderSignal")
        }
    }

    /// What the recorder's signal setting should be, for which serial: on while "Auch bei geschlossener App" is on;
    /// off again only if Offscribe wrote "on" before (even if the Plaud app had it on already: Offscribe cannot read it).
    private var recorderSignalTarget: (serial: String, on: Bool)? {
        if let auto = autoSync, beaconWake { return (auto.serial, true) }
        if let last = recorderSignal, last.on { return (last.serial, false) }
        return nil
    }

    /// While connected: writes the signal setting (the switch was just flipped, or the session just opened). During a
    /// download the write waits for it (the shared core runs one exchange at a time).
    private func applyRecorderSignalNow() {
        guard let downloader, let connected else { return }
        Task { await applyRecorderSignal(downloader, serial: connected.serial) }
    }

    /// Writes the recorder's signal setting if it should change (command 8, setting 0x31, E-029). "On" is written at
    /// every connection, as the Plaud app does: the Plaud app may have switched it off in between.
    private func applyRecorderSignal(_ downloader: PlaudDownloader, serial: String) async {
        guard let target = recorderSignalTarget, target.serial == serial else { return }
        if !target.on, recorderSignal?.on != true { return }
        do {
            let confirmed = try await downloader.setAutoTransfer(on: target.on).boolValue
            recorderSignal = (serial, confirmed)
            signalError = nil
        } catch {
            // Closed or cancelled in between (disconnect, "Abbrechen"): the next connection tries again, no message.
            guard !(error is CancellationError), self.downloader === downloader else { return }
            signalError = "Der Rekorder ließ sich nicht umstellen: \(UserErrors.describe(error)) Nächster Versuch beim nächsten Verbinden."
        }
        updateBeaconWatch()
    }

    /// Starts or stops the region monitoring to match the switches and the permission.
    private func updateBeaconWatch() {
        let authorization = beacons.authorization
        beaconNeedsAlways = false
        guard beaconWake, let auto = autoSync else {
            beacons.stop()
            beaconStatus = nil
            return
        }
        guard beacons.available else {
            beacons.stop()
            beaconStatus = "Dieses iPhone kann den Rekorder nicht an seinem Funksignal erkennen."
            return
        }
        switch authorization {
        case .authorizedAlways:
            guard beacons.watch(serial: auto.serial) else {
                beaconStatus = "Bei diesem Rekorder geht das Starten bei geschlossener App nicht."
                return
            }
            let signalOn = recorderSignal.map { $0.serial == auto.serial && $0.on } ?? false
            beaconStatus = signalError ?? beaconError ?? (signalOn
                ? "Bereit. Offscribe startet, sobald der Rekorder sein Signal sendet."
                : "Das Funksignal wird beim nächsten Verbinden am Rekorder eingeschaltet.")
        case .authorizedWhenInUse:
            // Monitoring needs "Immer"; with "Beim Verwenden" (or "Einmal erlauben") iOS would not wake the app.
            beacons.stop()
            beaconNeedsAlways = true
            beaconStatus = "Standortzugriff steht auf „Beim Verwenden“ oder „Einmal“. Damit Offscribe auch geschlossen starten kann, braucht iOS „Immer“."
        case .notDetermined:
            // Never asked, or reset (e.g. after "Einmal erlauben"): ask again; iOS shows it only while the app is open.
            beacons.requestAlways()
            beaconStatus = "Bitte beantworte die Frage zum Standortzugriff."
        case .restricted:
            beacons.stop()
            beaconStatus = "Standortzugriff ist auf diesem iPhone gesperrt (z. B. Bildschirmzeit). Ohne ihn geht das Starten bei geschlossener App nicht."
        default:
            beacons.stop()
            beaconNeedsAlways = true
            beaconStatus = "Standortzugriff ist aus. Damit Offscribe auch geschlossen starten kann, braucht iOS „Immer“."
        }
    }

    /// The recorder's beacon is in range: connect now (iOS gives a background launch only seconds).
    private func beaconSeen() {
        guard beaconWake, autoSync != nil else { return }
        beaconStatus = "Rekorder zuletzt um \(Date().formatted(date: .omitted, time: .shortened)) erkannt."
        guard connected == nil, busy == nil, loginFor == nil, !autoPausedByUser else { return }
        if lastBeaconResume.map({ Date().timeIntervalSince($0) > 600 }) ?? true {
            lastBeaconResume = Date()
            // Like Android's presence event: the recorder is near, earlier failures no longer count (a "Trennen" does).
            autoPolicy.recorderAppeared()
            replaceScheduledRetry()
        }
        // Nothing to do: paused, or the waiting connection is already out (it wakes the app on its own).
        if autoPolicy.paused || (autoTask != nil && !autoRetryScheduled) { return }
        backgroundTime.begin("Plaud-Beacon")
        beaconTimer?.cancel()
        beaconTimer = Task {
            try? await Task.sleep(for: .seconds(25))
            guard !Task.isCancelled else { return }
            backgroundTime.end("Plaud-Beacon")
        }
        armAutoSync(ignoreDelay: UIApplication.shared.applicationState != .active)
    }

    /// The app came to the front (or was opened): forget earlier failures and wait for the recorder again.
    func appBecameActive() {
        let waiting = transcribeWhenActive
        transcribeWhenActive = []
        for id in waiting { recordings.enqueueTranscription(id) }
        guard autoSync != nil else { return }
        autoPolicy.recorderAppeared()
        replaceScheduledRetry()
        armAutoSync()
    }

    /// iOS relaunched the app for the waiting connection (state restoration): wait for it again.
    private func restored(_ ids: [UUID]) {
        guard let autoSync, ids.contains(where: { $0.uuidString == autoSync.address }) else { return }
        armAutoSync()
    }

    /// Waits for the recorder of automatic transfer without a time limit (iOS keeps the request in the background and
    /// wakes the app when the recorder is in range), then connects, unlocks, lists and loads new recordings.
    /// `ignoreDelay`: in the background the waiting connection itself is the pause between attempts.
    private func armAutoSync(ignoreDelay: Bool = false) {
        guard let auto = autoSync else { return }
        // Look out for the recorder (and a changed address) also while a retry waits; not after "Trennen".
        if connected == nil, !autoPausedByUser { bluetooth.autoScan = true }
        guard connected == nil, busy == nil, loginFor == nil, autoTask == nil else { return }
        guard let saved = UUID(uuidString: auto.address) else { return }
        let candidate = autoCandidate
        let id = candidate?.id ?? saved
        let decision = autoPolicy.decide(nowMillis: Self.nowMillis())
        if decision is AutoSyncPolicyDecisionPaused { return }
        if let later = decision as? AutoSyncPolicyDecisionLater, !ignoreDelay {
            scheduleAutoRetry(at: later.atMillis)
            return
        }
        let recorder = FoundRecorder(id: id, name: candidate?.name ?? auto.name, serial: auto.serial,
                                     protocolVersion: candidate?.protocolVersion ?? Int(auto.protocolVersion), rssi: 0)
        autoGeneration += 1
        let generation = autoGeneration
        autoTask = Task {
            guard await bluetooth.waitUntilReady() == .poweredOn else {
                autoStatus = "Bluetooth ist aus. Automatisch übertragen wartet."
                autoTask = nil
                return
            }
            autoStatus = "Wartet auf den Rekorder …"
            do {
                let link = try await bluetooth.connect(recorder, waitForever: true)
                guard generation == autoGeneration, !Task.isCancelled else { return }
                // A few seconds for unlock and list while iOS woke the app for the connection.
                backgroundTime.begin("Plaud-Verbindung")
                defer { backgroundTime.end("Plaud-Verbindung") }
                busy = "Verbinde automatisch …"
                error = nil
                lost = nil
                autoConnecting = true
                defer { autoConnecting = false }
                let rows = try await openSession(recorder, link: link)
                guard generation == autoGeneration else { return }
                busy = nil
                autoTask = nil
                if let candidate, autoCandidate?.id == candidate.id { adoptCandidate(candidate) }
                autoPolicy.succeeded()
                autoStatus = Self.autoConnectedText
                loadNewAutomatically(rows)
            } catch {
                guard generation == autoGeneration, !Task.isCancelled, !(error is CancellationError) else { return }
                await closeDownloader()
                busy = nil
                autoTask = nil
                if candidate != nil {
                    // Back to the saved identifier; a fresh scan reports the recorder again if it is around.
                    autoCandidate = nil
                    bluetooth.restartAutoScan()
                }
                let rejected = (error as NSError).userInfo["KotlinException"] as? PlaudHandshakeRejected
                autoFailed(Self.connectHint(error), recorderRecording: rejected?.status == 2)
            }
        }
    }

    /// The quiet scan of automatic transfer found the recorder (E-025). Its Bluetooth address changes now and then
    /// (docs/plaud-protokoll.md), and iOS then gives it a new identifier: the waiting connection to the old one would
    /// never complete. So connect to the one just seen, and keep it for next time.
    private func autoRecorderSeen(_ recorder: FoundRecorder) {
        guard let auto = autoSync, recorder.serial == auto.serial, recorder.id.uuidString != auto.address,
              recorder.id != autoCandidate?.id
        else { return } // Same identifier: the waiting connection (or the scheduled retry) covers it.
        autoCandidate = recorder
        // Remembered even when busy now; tried when the search ends, or now if nothing else runs.
        guard !scanning else { return }
        retryWithCandidate()
    }

    /// Withdraws the waiting connection to the old identifier and tries the one just seen.
    private func retryWithCandidate() {
        guard autoCandidate != nil, connected == nil, busy == nil, loginFor == nil, !autoPausedByUser else { return }
        // Failures so far were tries at the old identifier: they no longer count ("Trennen" still does).
        autoPolicy.recorderAppeared()
        stopAutoWaiting()
        armAutoSync(ignoreDelay: true)
    }

    /// The recorder unlocked under the new identifier: keep it for the waiting connection from now on.
    private func adoptCandidate(_ candidate: FoundRecorder) {
        autoCandidate = nil
        guard let auto = autoSync, candidate.serial == auto.serial else { return }
        let moved = AutoSyncRecorder(serial: auto.serial, address: candidate.id.uuidString, name: candidate.name ?? auto.name,
                                     protocolVersion: Int32(candidate.protocolVersion), newerThan: auto.newerThan)
        UserDefaults.standard.set(moved.encode(), forKey: Self.autoSyncKey)
        autoSync = moved
    }

    /// Withdraws the waiting connection, a scheduled retry or a connection still being unlocked. An established
    /// connection stays (see `cancel`).
    private func stopAutoWaiting() {
        let connecting = autoConnecting
        cancelAutoTask()
        if connecting {
            // The auto task returns without cleaning up (its generation is old): end the half-open session here.
            Task {
                await closeDownloader()
                connected = nil
                rows = nil
                busy = nil
                progress = nil
            }
        } else if connected == nil, busy == nil {
            bluetooth.disconnect()
        }
    }

    private func cancelAutoTask() {
        autoGeneration += 1
        autoTask?.cancel()
        autoTask = nil
        autoRetryScheduled = false
    }

    /// A pending retry would only wait out the old delay: the user's go starts the next attempt now.
    private func replaceScheduledRetry() {
        if autoRetryScheduled { cancelAutoTask() }
    }

    private func autoFailed(_ message: String, recorderRecording: Bool) {
        let decision = autoPolicy.failed(nowMillis: Self.nowMillis(), recorderRecording: recorderRecording)
        let reason = UserMessages.shared.sentence(text: message)
        if let later = decision as? AutoSyncPolicyDecisionLater {
            autoStatus = "\(reason) Nächster Versuch ab \(Self.clock(later.atMillis))."
            scheduleAutoRetry(at: later.atMillis)
        } else if decision is AutoSyncPolicyDecisionPaused {
            autoStatus = "\(reason) Pausiert nach \(AutoSyncPolicy.Companion.shared.MAX_FAILURES) Versuchen, bis du Offscribe öffnest"
                + (beaconWake ? " oder der Rekorder nach frühestens 10 min wieder erkannt wird." : ".")
        } else {
            armAutoSync()
        }
    }

    /// In the background iOS gives the app only seconds: wait at most 20 s there, then arm the waiting connection
    /// again (it completes when the recorder advertises). In the foreground the full delay.
    private func scheduleAutoRetry(at atMillis: Int64) {
        cancelAutoTask()
        let generation = autoGeneration
        let active = UIApplication.shared.applicationState == .active
        let wait = max(0, atMillis - Self.nowMillis())
        backgroundTime.begin("Plaud-Wiederholung")
        autoRetryScheduled = true
        autoTask = Task {
            defer { backgroundTime.end("Plaud-Wiederholung") }
            try? await Task.sleep(for: .milliseconds(active ? wait : min(wait, 20_000)))
            guard generation == autoGeneration, !Task.isCancelled else { return }
            autoTask = nil
            autoRetryScheduled = false
            armAutoSync(ignoreDelay: !active)
        }
    }

    /// Loads the recordings started since automatic transfer was switched on, if any are missing on the iPhone.
    private func loadNewAutomatically(_ rows: [DeviceRecordingRow]) {
        // The recorder reported a running recording (20 without 23): its listed size still grows. 23 refreshes again.
        guard let autoSync, connected?.serial == autoSync.serial, !recorderRecording else { return }
        // Recordings the user deleted here stay deleted (E-025, Nachtrag 2026-12-12).
        let ids = rows.filter { $0.sessionId > autoSync.newerThan && $0.selectable && !$0.deleted }.map(\.sessionId)
        guard !ids.isEmpty else { return }
        autoStatus = ids.count == 1 ? "Lädt 1 neue Aufnahme automatisch …" : "Lädt \(ids.count) neue Aufnahmen automatisch …"
        download(only: Set(ids), play: nil, auto: true)
    }

    /// The connection of automatic transfer ended (out of range, recorder off): wait for the recorder again.
    private func autoConnectionLost() {
        guard autoSync != nil else { return }
        autoStatus = "Rekorder außer Reichweite. Wartet auf ihn …"
        armAutoSync()
    }

    private var autoConnected: Bool { autoSync != nil && connected?.serial == autoSync?.serial }

    private static let autoSyncKey = "plaud.autoSync"
    private static let transcribeLaterKey = "plaud.transcribeWhenActive"
    private static let autoConnectedText = "Verbunden. Neue Aufnahmen werden automatisch geladen."

    private static func nowMillis() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    private static func clock(_ millis: Int64) -> String {
        Date(timeIntervalSince1970: Double(millis) / 1000).formatted(date: .omitted, time: .shortened)
    }

    private static func connectHint(_ error: Error) -> String {
        if let rejected = (error as NSError).userInfo["KotlinException"] as? PlaudHandshakeRejected {
            return UserMessages.shared.handshake(status: rejected.status)
        }
        return "Verbindung fehlgeschlagen: \(UserErrors.describe(error))"
    }
}

/// Time in the background (`UIApplication.beginBackgroundTask`), one task per name: a download, the connection of
/// automatic transfer and its retry can overlap and end independently. iOS ends a task when the time is up; the
/// Bluetooth background mode may still wake the app for incoming packets.
@MainActor
private final class BackgroundTime {
    private var ids: [String: UIBackgroundTaskIdentifier] = [:]

    func begin(_ name: String) {
        guard ids[name] == nil else { return }
        ids[name] = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            MainActor.assumeIsolated { self?.end(name) }
        }
    }

    func end(_ name: String) {
        guard let id = ids.removeValue(forKey: name), id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
    }
}

/// Kotlin report callback → main-actor closure (the downloader calls it on the main thread). Only the text crosses
/// over: `DeviceReport` is not `Sendable`.
private final class ReportRelay: NSObject, PlaudDownloaderReportListener {
    private let action: @MainActor (RecorderEvent) -> Void

    init(_ action: @escaping @MainActor (RecorderEvent) -> Void) {
        self.action = action
    }

    func report(report: DeviceReport) {
        let action = action
        let event = RecorderEvent(
            description: report.describe(),
            started: report.recordingStarted,
            stopped: report.recordingStopped,
            paused: report.recordingPaused,
            resumed: report.recordingResumed,
            sessionId: report.recordingSessionId?.int64Value,
            battery: report.battery.map { RecorderBatteryState(percent: Int($0.percent), charging: $0.charging) }
        )
        MainActor.assumeIsolated { action(event) }
    }
}

/// What a recorder report says, as plain Swift values (`DeviceReport` is not `Sendable`).
struct RecorderEvent: Sendable {
    let description: String
    let started: Bool
    let stopped: Bool
    let paused: Bool
    let resumed: Bool
    let sessionId: Int64?
    let battery: RecorderBatteryState?
}

/// The recorder's battery (command 9) for the screen.
struct RecorderBatteryState: Sendable, Equatable {
    let percent: Int
    let charging: Bool
    /// Below 20 % and not charging: shown in red.
    var low: Bool { percent < 20 && !charging }
    var text: String { "Akku \(percent) %" + (charging ? ", lädt" : "") }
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
