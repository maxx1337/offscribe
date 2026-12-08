import LocalAuthentication
import Observation
import Shared
import SwiftUI

/// App lock (E-017): Face ID, Touch ID or the device code after every move to the background, content hidden in
/// the app switcher. The decisions live in the shared `AppLock`; this class only talks to LocalAuthentication.
@MainActor
@Observable
final class AppLockModel {
    private static let enabledKey = "appLockEnabled"
    private static let delayKey = "appLockDelay"
    private let lock: AppLock
    private var prompting = false
    /// Prompt by itself only after a cold start or a real trip to the background, not when the app's own
    /// prompt (which makes the scene inactive) was cancelled.
    private var autoPrompt = true

    private(set) var locked: Bool
    private(set) var enabled: Bool
    private(set) var deviceSecure: Bool
    private(set) var delay: AppLockDelay
    /// Error of the unlock prompt, shown on the lock screen.
    private(set) var message: String?
    /// Error of the prompt that switches the lock on, shown in the settings.
    private(set) var settingsMessage: String?
    /// The app is not active (app switcher, notification centre): hide the content if the lock is on.
    private(set) var obscured = false

    init() {
        let enabled = UserDefaults.standard.object(forKey: Self.enabledKey) as? Bool ?? true
        let delay = AppLockDelay.companion.fromCode(code: UserDefaults.standard.string(forKey: Self.delayKey))
        lock = AppLock(enabled: enabled, deviceSecure: Self.canAuthenticate(), delay: delay)
        locked = lock.locked
        self.enabled = lock.enabled
        deviceSecure = lock.deviceSecure
        self.delay = lock.delay
    }

    var biometryName: String {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        switch context.biometryType {
        case .faceID: return "Face ID"
        case .touchID: return "Touch ID"
        case .opticID: return "Optic ID"
        default: return "Gerätecode"
        }
    }

    /// Switching on asks first: only a prompt that succeeded turns the lock on, so nobody locks themselves out.
    /// Switching off needs no prompt; the switch is only reachable unlocked.
    func setEnabled(_ value: Bool) async {
        guard !locked, !prompting else { return }
        settingsMessage = nil
        if value {
            guard lock.deviceSecure else { return }
            prompting = true
            let (success, error) = await Self.evaluate(reason: "App-Sperre einschalten: einmal prüfen, ob das Entsperren klappt")
            prompting = false
            guard success else {
                settingsMessage = error
                sync()
                return
            }
        }
        lock.changeEnabled(value: value)
        UserDefaults.standard.set(value, forKey: Self.enabledKey)
        sync()
    }

    func setDelay(_ value: AppLockDelay) {
        guard !locked else { return }
        lock.changeDelay(value: value)
        UserDefaults.standard.set(value.code, forKey: Self.delayKey)
        sync()
    }

    func scenePhaseChanged(_ phase: ScenePhase) {
        switch phase {
        case .background:
            // The passcode sheet of the prompt only makes the app inactive; background means the user left.
            lock.onBackground(nowMillis: Self.now())
            autoPrompt = true
            obscured = true
        case .inactive:
            obscured = true
        case .active:
            lock.changeDeviceSecure(value: Self.canAuthenticate())
            lock.onForeground(nowMillis: Self.now())
            obscured = false
            sync()
            if locked && autoPrompt {
                autoPrompt = false
                Task { await prompt() }
            }
        @unknown default:
            break
        }
    }

    func prompt() async {
        guard locked, !prompting else { return }
        prompting = true
        message = nil
        defer { prompting = false }
        let (success, error) = await Self.evaluate(reason: "Aufnahmen und Transkripte sind geschützt")
        if success {
            lock.unlocked()
        } else {
            message = error
        }
        sync()
    }

    /// Face ID, Touch ID or the device code; the error is nil when the user cancelled.
    private static func evaluate(reason: String) async -> (Bool, String?) {
        await withCheckedContinuation { continuation in
            let context = LAContext()
            context.localizedCancelTitle = "Abbrechen"
            context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) { success, error in
                let text: String?
                if let error = error as? LAError, error.code == .userCancel || error.code == .systemCancel || error.code == .appCancel {
                    text = nil
                } else {
                    text = error?.localizedDescription
                }
                continuation.resume(returning: (success, text))
            }
        }
    }

    /// Hide the app: locked, or not active while the lock is on.
    var showsCover: Bool { locked || (obscured && lock.active) }

    private func sync() {
        locked = lock.locked
        enabled = lock.enabled
        deviceSecure = lock.deviceSecure
        delay = lock.delay
    }

    private static func canAuthenticate() -> Bool {
        LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
    }

    private static func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

/// Covers the whole app while locked or in the app switcher.
struct LockCover: View {
    let model: AppLockModel

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "lock.fill")
                .font(.largeTitle)
                .accessibilityHidden(true)
            // In the app switcher (not locked yet) only the name: a system alert may sit on top.
            Text(model.locked ? "Offscribe ist gesperrt" : "Offscribe")
                .font(.title2.bold())
            if model.locked {
                Text("Mit \(model.biometryName) oder dem Gerätecode entsperren.")
                    .multilineTextAlignment(.center)
                if let message = model.message {
                    Text(message).foregroundStyle(.red).multilineTextAlignment(.center)
                }
                Button("Entsperren") { Task { await model.prompt() } }
                    .buttonStyle(.borderedProminent)
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
    }
}

/// Puts the cover over the app and follows the scene phase. Lives below the App so that lock changes only
/// re-render this view, not the App body that builds ContentView.
struct LockGate<Content: View>: View {
    let model: AppLockModel
    @ViewBuilder let content: Content
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        ZStack {
            // While covered the app stays alive (state survives) but is hidden from VoiceOver.
            content
                .accessibilityHidden(model.showsCover)
                .disabled(model.showsCover)
            if model.showsCover {
                LockCover(model: model)
            }
        }
        // Initial call too: on a cold start the first prompt waits until the scene is active.
        .onChange(of: scenePhase, initial: true) { _, phase in model.scenePhaseChanged(phase) }
    }
}
