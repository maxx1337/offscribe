import ActivityKit
import Foundation
import SwiftUI

/// The Live Activity of a running recording (lock screen, Dynamic Island), shared by the app and the widget extension.
/// After a recording on the recorder it follows the transfer to the iPhone (`TransferFollower`, E-032).
/// Plain Swift on purpose: the extension does not link the Kotlin framework. Everything stays on the iPhone: the
/// activity is started and updated locally, without push (rule 1 in CLAUDE.md).
struct RecordingActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        enum Phase: String, Codable, Hashable {
            /// A recording runs; the timer counts from `timerStart`.
            case recording
            /// A recording is paused; the timer stands at `pausedAt - timerStart`.
            case paused
            /// The recorder's recording ended and goes to the iPhone; `transferPercent` while known.
            case transferring
            /// The transfer ended: the recording is on the iPhone.
            case transferred
            /// The transfer stopped with an error; automatic transfer continues it later.
            case transferFailed

            var isTransfer: Bool { self == .transferring || self == .transferred || self == .transferFailed }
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
        /// Recent input levels, oldest first, 0 (silence) to `RecordingLevels.maxValue` (full scale). Only for
        /// recordings with the iPhone microphone: the recorder sends no level. Optional fields decode from the state
        /// of an older app version too.
        var levels: [UInt8]?
        /// The buttons can pause and resume (the recorder needs its session id for that). Stop is always offered.
        var canPause: Bool?
        /// Transfer progress 0…100 (whole percents keep the updates few), nil while waiting or unknown.
        var transferPercent: Int?
        /// What the transfer does right now ("Lade Aufnahme 1 von 2 …", "Entschlüssele …").
        var transferDetail: String?

        /// Short German status for the lock screen and VoiceOver.
        var title: String {
            switch phase {
            case .recording: "Nimmt auf"
            case .paused: "Pausiert"
            case .transferring: "Überträgt"
            case .transferred: "Auf dem iPhone"
            case .transferFailed: "Übertragung unterbrochen"
            }
        }

        /// The range for `Text(timerInterval:pauseTime:)`, which counts on its own without updates from the app.
        var timerRange: ClosedRange<Date>? {
            guard let timerStart else { return nil }
            return timerStart...Date.distantFuture
        }
    }
}

/// The level history of the Live Activity's waveform (like Voice Memos): one bar per `barSeconds`, the newest
/// `visibleBars` are shown. Kept small: the whole state must stay under 4 KB.
enum RecordingLevels {
    static let maxValue: UInt8 = 20
    static let visibleBars = 16
    static let barSeconds = 0.25
    /// Bars to the right of the newest one, drawn as dots (the part still to come).
    static let futureDots = 6

    /// dBFS (−60…0) to 0…`maxValue`.
    static func value(dbfs: Double) -> UInt8 {
        let fraction = min(1, max(0, (dbfs + 60) / 60))
        return UInt8((fraction * Double(maxValue)).rounded())
    }
}

extension Color {
    /// "Nimmt auf" on the Dynamic Island, which is always black: a light red with 6.9:1 there (WCAG AA). The app's
    /// `.errorText` lives in the app's asset catalog, which the extension does not have.
    static let islandRecording = Color(red: 1, green: 0x6B / 255, blue: 0x66 / 255)
}
