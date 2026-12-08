import SwiftUI

@main
struct OffscribeApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var appLock = AppLockModel()

    var body: some Scene {
        WindowGroup {
            ZStack {
                ContentView(appLock: appLock)
                    // While covered the app stays alive (state survives) but is hidden from VoiceOver.
                    .accessibilityHidden(appLock.showsCover)
                if appLock.showsCover {
                    LockCover(model: appLock)
                }
            }
            .task { if appLock.locked { await appLock.prompt() } }
        }
        .onChange(of: scenePhase) { _, phase in appLock.scenePhaseChanged(phase) }
    }
}
