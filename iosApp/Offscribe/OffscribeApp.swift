import SwiftUI

@main
struct OffscribeApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var lock = AppLockModel()

    var body: some Scene {
        WindowGroup {
            ZStack {
                // Stays in place under the lock screen, so screens keep their state; hidden from VoiceOver while locked.
                ContentView(lock: lock)
                    .accessibilityHidden(lock.locked)
                if lock.locked {
                    LockView(model: lock)
                } else if lock.enabled && scenePhase != .active {
                    PrivacyCover()
                }
            }
            .onChange(of: scenePhase, initial: true) { _, phase in
                if phase == .background { lock.notePromptOnReturn() }
                lock.scenePhaseChanged(phase)
            }
        }
    }
}
