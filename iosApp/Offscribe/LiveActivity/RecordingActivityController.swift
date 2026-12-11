import ActivityKit
import Foundation
import Observation
import Shared
import UIKit

/// Shows the running recording as a Live Activity (lock screen, Dynamic Island): a recording on the Plaud recorder or
/// with the iPhone microphone, with its running time. Only while a recording runs (user, 2026-12-11). Local only, no
/// push (rule 1).
///
/// iOS starts a Live Activity only while the app is in the foreground (`ActivityAuthorizationError.visibility`);
/// updating and ending also work in the background. A recording the recorder starts while Offscribe is in the
/// background therefore appears when the app is opened next.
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

    init(plaud: PlaudModel, phone: PhoneRecorder) {
        self.plaud = plaud
        self.phone = phone
        // An activity of an earlier run (the app was ended, or iOS relaunched it in the background): adopt the first,
        // since a background launch cannot start a new one; end the rest. `observe` ends it too if nothing records.
        let existing = Activity<RecordingActivityAttributes>.activities
        if let first = existing.first { adopt(first) }
        for extra in existing.dropFirst() { enqueue { await extra.end(nil, dismissalPolicy: .immediate) } }
        observe()
    }

    /// Re-evaluates whenever something the activity shows changes (Observation; the phone's level and seconds are
    /// not read, they change many times a second).
    private func observe() {
        let state = withObservationTracking {
            desiredState()
        } onChange: {
            Task { @MainActor [weak self] in self?.observe() }
        }
        apply(state)
    }

    /// The app came to the foreground: a start that iOS refused in the background can happen now.
    func appBecameActive() { apply(desiredState(), force: true) }

    /// What the activity should show now; nil ends it.
    private func desiredState() -> State? {
        if phone.isRecording, let start = phone.startedAt {
            return State(phase: .recording, source: .phone, deviceName: "iPhone-Mikrofon", timerStart: start)
        }
        guard let connected = plaud.connected, plaud.recorderRecording else { return nil }
        let name = connected.name ?? "Plaud-Rekorder"
        let battery = plaud.battery.map { Int($0.percent) }
        guard let clock = plaud.recordingClock else {
            return State(phase: .recording, source: .recorder, deviceName: name, batteryPercent: battery)
        }
        let now = Date()
        let elapsed = TimeInterval(clock.elapsedMillis(nowMillis: Int64(now.timeIntervalSince1970 * 1000))) / 1000
        return State(
            phase: clock.paused ? .paused : .recording, source: .recorder, deviceName: name,
            timerStart: now.addingTimeInterval(-elapsed), pausedAt: clock.paused ? now : nil, batteryPercent: battery
        )
    }

    private func apply(_ state: State?, force: Bool = false) {
        guard let state else {
            lastState = nil
            dismissedRecording = nil
            guard let activity else { return }
            self.activity = nil
            enqueue { await activity.end(nil, dismissalPolicy: .immediate) }
            return
        }
        if let dismissed = dismissedRecording, dismissed == Self.recordingKey(state) { return }
        dismissedRecording = nil
        guard force || !Self.sameContent(state, lastState) else { return }
        lastState = state
        let content = ActivityContent(state: state, staleDate: nil)
        if let activity, activity.activityState == .active || activity.activityState == .stale {
            enqueue { await activity.update(content) }
            return
        }
        activity = nil
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        do {
            adopt(try Activity.request(attributes: RecordingActivityAttributes(), content: content, pushType: nil))
        } catch {
            // Mostly `visibility` (app in the background): `appBecameActive` tries again. Nothing to tell the user.
            lastState = nil
        }
    }

    private func adopt(_ activity: Activity<RecordingActivityAttributes>) {
        self.activity = activity
        Task { @MainActor [weak self] in
            for await state in activity.activityStateUpdates where state == .dismissed {
                guard let self, self.activity?.id == activity.id else { return }
                // Swiped away by the user: keep it away for this recording, also when the app is opened again.
                self.dismissedRecording = self.lastState.map(Self.recordingKey)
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
              a.batteryPercent == b.batteryPercent, (a.timerStart == nil) == (b.timerStart == nil) else { return false }
        return abs(shown(a) - shown(b)) < 0.5
    }

    /// Running: the start; paused: the elapsed time; else 0.
    private static func shown(_ state: State) -> TimeInterval {
        guard let start = state.timerStart else { return 0 }
        if state.phase == .paused, let pausedAt = state.pausedAt { return pausedAt.timeIntervalSince(start) }
        return start.timeIntervalSince1970
    }
}
