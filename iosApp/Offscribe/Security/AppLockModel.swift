import Foundation
import LocalAuthentication
import Observation
import Shared
import SwiftUI

/// App lock (E-017): the rules live in the shared `AppLock`, this class asks iOS. Unlocking uses Face ID or
/// Touch ID with the device code as fallback (`.deviceOwnerAuthentication`), so nobody is locked out when the
/// sensor fails. Only the setting is stored (UserDefaults: an on/off flag and a delay, no user data).
@MainActor
@Observable
final class AppLockModel {
    private static let enabledKey = "appLock.enabled"
    private static let delayKey = "appLock.delay"

    private let lock: AppLock
    private let defaults: UserDefaults
    private var promptPending: Bool

    private(set) var locked: Bool
    private(set) var enabled: Bool
    private(set) var delay: AppLockDelay
    private(set) var authenticating = false
    var message: String?

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let lock = AppLock(
            enabled: defaults.bool(forKey: Self.enabledKey),
            delay: AppLockDelay.Companion.shared.fromCode(code: defaults.string(forKey: Self.delayKey))
        )
        self.lock = lock
        locked = lock.locked
        enabled = lock.enabled
        delay = lock.delay
        promptPending = lock.locked
    }

    /// Whether the iPhone has a passcode (and maybe Face ID) the app can ask for.
    var canAuthenticate: Bool {
        LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
    }

    func scenePhaseChanged(_ phase: ScenePhase) {
        switch phase {
        case .background:
            lock.onBackground(nowMillis: Self.now())
        case .active:
            if lock.onForeground(nowMillis: Self.now()), !lock.authenticating {
                // Changing back from the Face ID dialog also lands here: only prompt once per return.
                if promptPending { promptPending = false; unlock() }
            }
        default:
            break
        }
        publish()
    }

    /// Called when the app went to the background, so the next return prompts once.
    func notePromptOnReturn() {
        if lock.enabled { promptPending = true }
    }

    func unlock() {
        guard !lock.authenticating else { return }
        guard canAuthenticate else {
            // The passcode was removed in Settings: nothing to check against, so the lock goes off.
            lock.disable()
            save()
            message = "Der Gerätecode des iPhones ist aus, deshalb ist auch die App-Sperre aus."
            publish()
            return
        }
        authenticate(reason: "Offscribe entsperren") { [weak self] success, error in
            guard let self else { return }
            self.lock.authenticationFinished(success: success)
            self.message = success ? nil : error
            self.publish()
        }
    }

    /// Switches the lock on after one successful check, so the user knows it works.
    func enable(_ delay: AppLockDelay) {
        guard canAuthenticate else {
            message = "Richte zuerst einen Gerätecode (und Face ID) in den Einstellungen des iPhones ein."
            return
        }
        authenticate(reason: "App-Sperre einschalten") { [weak self] success, error in
            guard let self else { return }
            self.lock.authenticationFinished(success: success)
            if success {
                self.lock.enable(delay: delay)
                self.save()
                self.message = nil
            } else {
                self.message = error
            }
            self.publish()
        }
    }

    func disable() {
        lock.disable()
        save()
        message = nil
        publish()
    }

    func changeDelay(_ delay: AppLockDelay) {
        lock.changeDelay(delay: delay)
        save()
        publish()
    }

    private func authenticate(reason: String, done: @escaping @MainActor (Bool, String?) -> Void) {
        lock.authenticationStarted()
        publish()
        let context = LAContext()
        context.localizedCancelTitle = "Abbrechen"
        context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) { success, error in
            var text: String?
            if let error = error as? LAError, ![.userCancel, .systemCancel, .appCancel].contains(error.code) {
                text = error.localizedDescription
            }
            Task { @MainActor in done(success, text) }
        }
    }

    private func save() {
        defaults.set(lock.enabled, forKey: Self.enabledKey)
        defaults.set(lock.delay.code, forKey: Self.delayKey)
    }

    private func publish() {
        locked = lock.locked
        enabled = lock.enabled
        delay = lock.delay
        authenticating = lock.authenticating
    }

    /// Wall clock: keeps running while the iPhone sleeps. A clock set back counts as "long enough" (AppLock).
    private static func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
}

/// Covers the app while it is locked; recording and transcription keep running behind it.
struct LockView: View {
    let model: AppLockModel

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "lock.fill").font(.largeTitle)
            Text("Offscribe ist gesperrt").font(.title2.bold())
            Text("Aufnahmen und Transkription laufen im Hintergrund weiter.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            if let message = model.message {
                Text(message).foregroundStyle(.red).multilineTextAlignment(.center)
            }
            Button("Entsperren") { model.unlock() }
                .buttonStyle(.borderedProminent)
                .disabled(model.authenticating)
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
    }
}

/// Shown in the app switcher and while the app is inactive, so no transcript is visible there.
struct PrivacyCover: View {
    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "lock.fill").font(.largeTitle)
            Text("Offscribe").font(.title2.bold())
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
    }
}

/// Setting on the start screen.
struct AppLockSettingsView: View {
    let model: AppLockModel

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Toggle(isOn: Binding(
                get: { model.enabled },
                set: { on in if on { model.enable(model.delay) } else { model.disable() } }
            )) {
                VStack(alignment: .leading) {
                    Text("App-Sperre").font(.headline)
                    Text("Face ID, Touch ID oder Gerätecode").font(.caption).foregroundStyle(.secondary)
                }
            }
            if model.enabled {
                Picker("Sperren", selection: Binding(get: { model.delay }, set: { model.changeDelay($0) })) {
                    ForEach([AppLockDelay.immediately, .oneMinute, .fiveMinutes], id: \.self) { delay in
                        Text(delay.label).tag(delay)
                    }
                }
                .pickerStyle(.segmented)
            }
            if let message = model.message, !model.locked {
                Text(message).font(.callout).foregroundStyle(.red)
            }
        }
    }
}
