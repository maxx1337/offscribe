import UIKit

/// Keeps the screen on while any part of the app needs it (transcription without background task, Bluetooth
/// download). Each part switches only its own reason, so one screen closing does not switch off another's need.
@MainActor
enum ScreenAwake {
    enum Reason: Hashable { case recordingsTranscription, testTranscription, plaudDownload }

    private static var reasons: Set<Reason> = []

    static func set(_ reason: Reason, _ on: Bool) {
        if on { reasons.insert(reason) } else { reasons.remove(reason) }
        UIApplication.shared.isIdleTimerDisabled = !reasons.isEmpty
    }
}
