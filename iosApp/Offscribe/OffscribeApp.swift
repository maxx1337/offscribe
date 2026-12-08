import SwiftUI

@main
struct OffscribeApp: App {
    @State private var appLock = AppLockModel()

    var body: some Scene {
        WindowGroup {
            // The app body reads nothing that changes: ContentView (and its models) is built once.
            LockGate(model: appLock) {
                ContentView(appLock: appLock)
            }
        }
    }
}
