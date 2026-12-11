import ActivityKit
import Foundation

/// The Live Activity of a running recording (lock screen, Dynamic Island), shared by the app and the widget extension.
/// Plain Swift on purpose: the extension does not link the Kotlin framework. Everything stays on the iPhone: the
/// activity is started and updated locally, without push (rule 1 in CLAUDE.md).
struct RecordingActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        enum Phase: String, Codable, Hashable {
            /// A recording runs; the timer counts from `timerStart`.
            case recording
            /// A recording is paused; the timer stands at `pausedAt - timerStart`.
            case paused
            /// Connected to the recorder of automatic transfer, nothing recording.
            case connected
            /// Automatic transfer waits for the recorder (out of range or switched off).
            case waiting
        }

        enum Source: String, Codable, Hashable {
            case recorder
            case phone
        }

        var phase: Phase
        var source: Source
        /// Name of the recorder ("PLAUD NOTE") or "iPhone".
        var deviceName: String
        /// Start of the running time, moved later by each pause (elapsed = now - timerStart).
        var timerStart: Date?
        /// Set while paused.
        var pausedAt: Date?
        /// Battery of the recorder in percent, if known.
        var batteryPercent: Int?

        var isRecording: Bool { phase == .recording || phase == .paused }

        /// Short German status for the lock screen and VoiceOver.
        var title: String {
            switch phase {
            case .recording: "Nimmt auf"
            case .paused: "Pausiert"
            case .connected: "Verbunden"
            case .waiting: "Wartet auf den Rekorder"
            }
        }

        /// The range for `Text(timerInterval:pauseTime:)`, which counts on its own without updates from the app.
        var timerRange: ClosedRange<Date>? {
            guard isRecording, let timerStart else { return nil }
            return timerStart...Date.distantFuture
        }
    }
}
