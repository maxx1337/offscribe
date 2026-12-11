import AppIntents
import Foundation

/// What the buttons of the Live Activity do with the running recording.
enum RecordingControlAction: String, AppEnum, CaseIterable {
    case pause
    case resume
    case stop

    static var typeDisplayRepresentation: TypeDisplayRepresentation { "Aktion" }

    static var caseDisplayRepresentations: [RecordingControlAction: DisplayRepresentation] {
        [.pause: "Pausieren", .resume: "Fortsetzen", .stop: "Aufnahme beenden"]
    }
}

/// Pause, resume or stop the running recording from the lock screen or the Dynamic Island.
///
/// Compiled into the app and the widget extension (the extension needs the type for `Button(intent:)`). As a
/// `LiveActivityIntent` iOS runs it in the app's process, in the background, without opening the app (Apple,
/// "LiveActivityIntent"). The app sets `RecordingControlBridge.handler` at launch; in the extension it stays nil.
/// Nothing leaves the iPhone: the app only talks to its own microphone capture or to the recorder over Bluetooth.
/// Like the buttons of Voice Memos, they work without unlocking and without the app lock (E-017): they show nothing of
/// the recording and only pause or end it (E-032).
struct RecordingControlIntent: LiveActivityIntent {
    static var title: LocalizedStringResource { "Aufnahme steuern" }
    /// Only for the Live Activity's buttons, not offered in Shortcuts or Spotlight.
    static var isDiscoverable: Bool { false }

    @Parameter(title: "Aktion")
    var action: RecordingControlAction

    init() {}

    init(_ action: RecordingControlAction) {
        self.action = action
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        await RecordingControlBridge.handler?(action)
        return .result()
    }
}

/// Connects the intent with the app's recording models (set by `RecordingActivityController`).
@MainActor
enum RecordingControlBridge {
    static var handler: (@MainActor (RecordingControlAction) async -> Void)?
}
