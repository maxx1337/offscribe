import SwiftUI

@main
struct OffscribeApp: App {
    @State private var appLock = AppLockModel()
    @Environment(\.scenePhase) private var scenePhase
    /// Built at launch, before any window: iOS may launch the app in the background for the waiting Plaud
    /// connection of automatic transfer (E-025, Bluetooth state restoration), and then shows no window.
    private let models = AppModels()

    var body: some Scene {
        WindowGroup {
            // The app body reads nothing that changes: ContentView (and its models) is built once.
            LockGate(model: appLock) {
                ContentView(appLock: appLock, recordings: models.recordings, plaud: models.plaud)
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                models.plaud.appBecameActive()
                models.liveActivity.appBecameActive()
            }
        }
    }
}

/// The models that live as long as the app: the recordings and the Plaud connection.
@MainActor
final class AppModels {
    let recordings: RecordingsModel
    let plaud: PlaudModel
    /// Lock screen and Dynamic Island while a recording runs.
    let liveActivity: RecordingActivityController

    init() {
        recordings = RecordingsModel()
        plaud = PlaudModel(recordings: recordings)
        liveActivity = RecordingActivityController(plaud: plaud, phone: recordings.recorder)
    }
}
