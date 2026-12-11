import ActivityKit
import Foundation
import SwiftUI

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

        /// Short German status for the lock screen and VoiceOver.
        var title: String {
            switch phase {
            case .recording: "Nimmt auf"
            case .paused: "Pausiert"
            }
        }

        /// The range for `Text(timerInterval:pauseTime:)`, which counts on its own without updates from the app.
        var timerRange: ClosedRange<Date>? {
            guard let timerStart else { return nil }
            return timerStart...Date.distantFuture
        }
    }
}

extension Color {
    /// "Nimmt auf" on the Dynamic Island, which is always black: a light red with 6.9:1 there (WCAG AA). The app's
    /// `.errorText` lives in the app's asset catalog, which the extension does not have.
    static let islandRecording = Color(red: 1, green: 0x6B / 255, blue: 0x66 / 255)
}
