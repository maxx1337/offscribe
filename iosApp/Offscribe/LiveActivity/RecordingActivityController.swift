import ActivityKit
import Foundation
import Observation
import Shared
import UIKit
import UserNotifications

/// Shows the running recording as a Live Activity (lock screen, Dynamic Island): a recording on the Plaud recorder or
/// with the iPhone microphone, with its running time. Only while a recording runs (user, 2026-12-11). Local only, no
/// push (rule 1).
///
/// iOS starts a Live Activity only while the app is in the foreground (`ActivityAuthorizationError.visibility`);
/// updating and ending also work in the background. A recording the recorder starts while Offscribe is in the
/// background therefore appears when the app is opened next; a local notification says so, and tapping it opens the
/// app (E-032, user 2026-12-12). After a recording on the recorder the activity follows its transfer to the iPhone with
/// progress (`TransferFollower`), then shows the result for a few minutes.
@MainActor
final class RecordingActivityController {
    typealias State = RecordingActivityAttributes.ContentState

    private let plaud: PlaudModel
    private let phone: PhoneRecorder
    private var activity: Activity<RecordingActivityAttributes>?
    private var lastState: State?
    /// The user swiped the activity of this recording away: not shown again for it.
    private var dismissedRecording: String?
    /// Updates and ends reach ActivityKit one after another, in order.
    private var queue: Task<Void, Never>?
    /// Level history of the running iPhone recording for the waveform, oldest first.
    private var levels: [UInt8] = []
    /// Collects a level every `RecordingLevels.barSeconds` while the iPhone records.
    private var sampler: Task<Void, Never>?
    /// Follows the transfer after a recording on the recorder that the activity showed.
    private let follower = TransferFollower(graceMillis: TransferFollower.Companion.shared.GRACE_MILLIS)
    /// The recorder whose recording the activity showed, for the transfer states (the connection may end before).
    private var followedName: String?
    /// Evaluates again when the follower's wait for the download ends.
    private var followCheck: Task<Void, Never>?
    /// Progress updates go out at most every `transferUpdateSeconds`; this sends the latest one after the pause.
    private var transferThrottle: Task<Void, Never>?
    private var lastTransferUpdate = Date.distantPast
    private static let transferUpdateSeconds: TimeInterval = 2
    /// The notification "Rekorder nimmt auf" is shown for this recording (`recordingKey`).
    private var noticeFor: String?
    private var askedForNotifications = false

    init(plaud: PlaudModel, phone: PhoneRecorder) {
        self.plaud = plaud
        self.phone = phone
        // An activity of an earlier run (the app was ended, or iOS relaunched it in the background): adopt the first,
        // since a background launch cannot start a new one; end the rest. `observe` ends it too if nothing records.
        let existing = Activity<RecordingActivityAttributes>.activities
        if let first = existing.first { adopt(first) }
        for extra in existing.dropFirst() { enqueue { await extra.end(nil, dismissalPolicy: .immediate) } }
        // The buttons on the lock screen and in the Dynamic Island (RecordingControlIntent, run in this process).
        RecordingControlBridge.handler = { [weak self] action in await self?.perform(action) }
        observe()
    }

    /// A button of the Live Activity: acts on the iPhone recording if one runs, else on the recorder. The new state
    /// reaches the activity through `observe` (the recorder's once it has answered). The recorder takes one command
    /// at a time and none while a list or download runs: wait up to 10 s for that, else the tap is dropped.
    private func perform(_ action: RecordingControlAction) async {
        if phone.isRecording {
            switch action {
            case .pause: phone.pause()
            case .resume: phone.resume()
            case .stop: phone.stop()
            }
            return
        }
        for _ in 0..<40 {
            guard plaud.recorderRecording, plaud.connected != nil else { return }
            if plaud.busy == nil, !plaud.controlling { break }
            try? await Task.sleep(for: .milliseconds(250))
        }
        guard plaud.recorderRecording else { return }
        let paused = recorderPaused
        switch action {
        case .pause: if !paused { plaud.pauseRecording() }
        case .resume: if paused { plaud.resumeRecording() }
        case .stop: plaud.stopRecording()
        }
    }

    /// Paused as the activity shows it: from the clock if there is one, else from the recorder's last message.
    private var recorderPaused: Bool { plaud.recordingClock?.paused ?? plaud.recorderPaused }

    /// Re-evaluates whenever something the activity shows changes (Observation; the phone's level and seconds are
    /// not read, they change many times a second: the sampler sends the level once a second).
    private func observe() {
        let state = withObservationTracking {
            desiredState()
        } onChange: {
            Task { @MainActor [weak self] in self?.observe() }
        }
        updateSampler()
        apply(state)
        scheduleFollowCheck()
        askForNotificationsIfNeeded()
    }

    /// The follower waits a while for the download after a stop: evaluate again when that wait ends.
    private func scheduleFollowCheck() {
        followCheck?.cancel()
        followCheck = nil
        guard let at = follower.nextCheckMillis()?.int64Value else { return }
        let delay = max(0, Double(at - Self.nowMillis()) / 1000) + 0.1
        followCheck = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self else { return }
            self.apply(self.desiredState())
            self.scheduleFollowCheck()
        }
    }

    /// The notification for a recording started in the background needs permission. Asked once, in the foreground,
    /// when automatic transfer is on (only then can the recorder start one while Offscribe is in the background).
    private func askForNotificationsIfNeeded() {
        guard !askedForNotifications, plaud.autoSync != nil,
              UIApplication.shared.applicationState == .active else { return }
        askedForNotifications = true
        Task { await RecordingNotice.askIfUndecided() }
    }

    /// Runs the level sampler while the iPhone records. Each bar is the loudest level of its quarter second; the
    /// activity gets them once a second (four bars at a time): iOS throttles Live Activities that update more often.
    private func updateSampler() {
        guard phone.isRecording else {
            sampler?.cancel()
            sampler = nil
            levels = []
            return
        }
        guard sampler == nil else { return }
        levels = []
        _ = phone.takePeakDb()
        let barsPerUpdate = max(1, Int((1 / RecordingLevels.barSeconds).rounded()))
        sampler = Task { @MainActor [weak self] in
            var tick = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(RecordingLevels.barSeconds))
                guard !Task.isCancelled, let self, self.phone.isRecording else { return }
                if !self.phone.isPaused {
                    self.levels.append(RecordingLevels.value(dbfs: self.phone.takePeakDb()))
                    if self.levels.count > RecordingLevels.visibleBars {
                        self.levels.removeFirst(self.levels.count - RecordingLevels.visibleBars)
                    }
                }
                tick += 1
                // Only updates: a start refused in the background is tried again by `appBecameActive`, not every second.
                if tick % barsPerUpdate == 0, self.activity != nil { self.apply(self.desiredState()) }
            }
        }
    }

    /// The app came to the foreground: a start that iOS refused in the background can happen now.
    func appBecameActive() {
        apply(desiredState(), force: true)
        askForNotificationsIfNeeded()
    }

    /// What the activity should show now; nil ends it.
    private func desiredState() -> State? {
        if phone.isRecording, let start = phone.startedAt {
            return State(
                phase: phone.isPaused ? .paused : .recording, source: .phone, deviceName: "iPhone-Mikrofon",
                timerStart: start, pausedAt: phone.pausedAt, levels: levels, canPause: true
            )
        }
        let recording = plaud.connected != nil && plaud.recorderRecording
        let transfer = follower.update(
            recording: recording, connected: plaud.connected != nil,
            autoTransfer: plaud.autoSync != nil && plaud.autoSync?.serial == plaud.connected?.serial,
            downloading: plaud.downloading, finishedDownloads: Int32(plaud.downloadsEnded),
            lastFailed: plaud.lastDownloadFailed, nowMillis: Self.nowMillis()
        )
        guard let connected = plaud.connected, plaud.recorderRecording else { return transferState(transfer) }
        let name = connected.name ?? "Plaud-Rekorder"
        let battery = plaud.battery.map { Int($0.percent) }
        // Pause and resume need the recorder's session id (from its start or pause message).
        let canPause = plaud.recordingSessionId != nil
        guard let clock = plaud.recordingClock else {
            return State(
                phase: recorderPaused ? .paused : .recording, source: .recorder, deviceName: name,
                batteryPercent: battery, canPause: canPause
            )
        }
        let now = Date()
        let elapsed = TimeInterval(clock.elapsedMillis(nowMillis: Int64(now.timeIntervalSince1970 * 1000))) / 1000
        return State(
            phase: clock.paused ? .paused : .recording, source: .recorder, deviceName: name,
            timerStart: now.addingTimeInterval(-elapsed), pausedAt: clock.paused ? now : nil, batteryPercent: battery,
            canPause: canPause
        )
    }

    /// The activity's state for the transfer after the recorder's recording, nil when there is nothing to show.
    private func transferState(_ phase: TransferPhase) -> State? {
        if phase == .idle {
            followedName = nil
            return nil
        }
        let name = followedName ?? plaud.connected?.name ?? "Plaud-Rekorder"
        let battery = plaud.battery.map { Int($0.percent) }
        if phase == .waiting {
            return State(
                phase: .transferring, source: .recorder, deviceName: name, batteryPercent: battery,
                transferDetail: "Wartet auf die Übertragung …"
            )
        }
        if phase == .transferring {
            // Decrypting has no progress of its own: the download before it is complete.
            let percent = plaud.progress.map { Int(($0 * 100).rounded(.down)) } ?? 100
            return State(
                phase: .transferring, source: .recorder, deviceName: name, batteryPercent: battery,
                transferPercent: min(100, max(0, percent)), transferDetail: plaud.busy ?? "Lade …"
            )
        }
        followedName = nil
        if phase == .failed {
            return State(
                phase: .transferFailed, source: .recorder, deviceName: name,
                transferDetail: "Geht beim nächsten Verbinden weiter"
            )
        }
        let active = UIApplication.shared.applicationState == .active
        return State(
            phase: .transferred, source: .recorder, deviceName: name,
            transferDetail: active ? "Wird transkribiert" : "Transkription beim Öffnen der App"
        )
    }

    private func apply(_ state: State?, force: Bool = false) {
        guard let state else {
            lastState = nil
            dismissedRecording = nil
            transferThrottle?.cancel()
            RecordingNotice.remove(&noticeFor)
            guard let activity else { return }
            self.activity = nil
            enqueue { await activity.end(nil, dismissalPolicy: .immediate) }
            return
        }
        if let dismissed = dismissedRecording, dismissed == Self.recordingKey(state) { return }
        dismissedRecording = nil
        guard force || !Self.sameContent(state, lastState) else { return }
        if state.phase == .transferred || state.phase == .transferFailed {
            finish(state)
            return
        }
        if state.phase == .transferring, lastState?.phase == .transferring, !force,
           Date().timeIntervalSince(lastTransferUpdate) < Self.transferUpdateSeconds {
            // Only the percentage moved, and the last update is recent: send the newest state a little later.
            if transferThrottle == nil {
                transferThrottle = Task { @MainActor [weak self] in
                    try? await Task.sleep(for: .seconds(Self.transferUpdateSeconds))
                    guard !Task.isCancelled, let self else { return }
                    self.transferThrottle = nil
                    self.apply(self.desiredState())
                }
            }
            return
        }
        transferThrottle?.cancel()
        transferThrottle = nil
        if state.phase == .transferring { lastTransferUpdate = Date() }
        lastState = state
        let content = ActivityContent(state: state, staleDate: nil)
        if let activity, activity.activityState == .active || activity.activityState == .stale {
            enqueue { await activity.update(content) }
            shown(state)
            return
        }
        activity = nil
        if state.phase == .transferring {
            // The activity ended in between: iOS would not start a new one in the background, and none is wanted.
            follower.forget()
            lastState = nil
            return
        }
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do {
            adopt(try Activity.request(attributes: RecordingActivityAttributes(), content: content, pushType: nil))
            shown(state)
        } catch {
            // Mostly `visibility` (app in the background): `appBecameActive` tries again; for the recorder a
            // notification says that a recording runs. Tapping it opens the app, which then shows the activity.
            lastState = nil
            if state.source == .recorder, UIApplication.shared.applicationState != .active {
                RecordingNotice.post(for: Self.recordingKey(state), deviceName: state.deviceName, shown: &noticeFor)
            }
        }
    }

    /// The activity shows `state`: a recording of the recorder is followed to its transfer; the notification is moot.
    private func shown(_ state: State) {
        RecordingNotice.remove(&noticeFor)
        guard state.source == .recorder, state.phase == .recording || state.phase == .paused else { return }
        follower.recordingShown()
        followedName = state.deviceName
    }

    /// The transfer ended: show the result for a while, then iOS removes the activity.
    private func finish(_ state: State) {
        transferThrottle?.cancel()
        transferThrottle = nil
        lastState = nil
        guard let activity else { return }
        self.activity = nil
        let content = ActivityContent(state: state, staleDate: nil)
        enqueue { await activity.end(content, dismissalPolicy: .after(Date().addingTimeInterval(Self.resultSeconds))) }
    }

    /// How long the result of a transfer stays on the lock screen.
    private static let resultSeconds: TimeInterval = 10 * 60

    private static func nowMillis() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    private func adopt(_ activity: Activity<RecordingActivityAttributes>) {
        self.activity = activity
        Task { @MainActor [weak self] in
            for await state in activity.activityStateUpdates where state == .dismissed {
                guard let self, self.activity?.id == activity.id else { return }
                // Swiped away by the user: keep it away for this recording, also when the app is opened again.
                self.dismissedRecording = self.lastState.map(Self.recordingKey)
                self.follower.forget()
                self.activity = nil
                self.lastState = nil
            }
        }
    }

    private func enqueue(_ work: @escaping @MainActor () async -> Void) {
        let previous = queue
        queue = Task { @MainActor in
            await previous?.value
            await work()
        }
    }

    /// Which recording a state belongs to (a pause moves the start, so not the start); forgotten when it ends.
    private static func recordingKey(_ state: State) -> String { state.source.rawValue + "|" + state.deviceName }

    /// The same recording evaluated again is no change: running, its start moves by milliseconds; paused, start and
    /// pause move together while the shown time stays.
    private static func sameContent(_ a: State, _ b: State?) -> Bool {
        guard let b, a.phase == b.phase, a.source == b.source, a.deviceName == b.deviceName,
              a.batteryPercent == b.batteryPercent, a.levels == b.levels, a.canPause == b.canPause,
              a.transferPercent == b.transferPercent, a.transferDetail == b.transferDetail,
              (a.timerStart == nil) == (b.timerStart == nil) else { return false }
        return abs(shown(a) - shown(b)) < 0.5
    }

    /// Running: the start; paused: the elapsed time; else 0.
    private static func shown(_ state: State) -> TimeInterval {
        guard let start = state.timerStart else { return 0 }
        if state.phase == .paused, let pausedAt = state.pausedAt { return pausedAt.timeIntervalSince(start) }
        return start.timeIntervalSince1970
    }
}

/// "Rekorder nimmt auf" as a local notification, when the recorder starts a recording while Offscribe is in the
/// background and iOS refuses the Live Activity there. Local only (rule 1); without sound; it names only the recorder.
@MainActor
private enum RecordingNotice {
    static let identifier = "plaud.recorder-recording"

    static func askIfUndecided() async {
        let center = UNUserNotificationCenter.current()
        guard await center.notificationSettings().authorizationStatus == .notDetermined else { return }
        _ = try? await center.requestAuthorization(options: [.alert])
    }

    /// Once per recording (`key`); `shown` remembers it.
    static func post(for key: String, deviceName: String, shown: inout String?) {
        guard shown != key else { return }
        shown = key
        let content = UNMutableNotificationContent()
        content.title = "Rekorder nimmt auf"
        content.body = "\(deviceName): Tippe, um die Aufnahme als Live-Aktivität zu sehen."
        content.interruptionLevel = .active
        let request = UNNotificationRequest(identifier: identifier, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request) { _ in }
    }

    /// The activity shows the recording now, or it ended: take the notification away.
    static func remove(_ shown: inout String?) {
        guard shown != nil else { return }
        shown = nil
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [identifier])
    }
}
