import Shared
import SwiftUI

/// Pages that open from the settings.
enum SettingsPage: Hashable { case plaud, speechModel, ownVoice, diagnostics }

/// Everything that is not used every day: app lock, recorder setup, speech model, diagnosis, privacy note.
struct SettingsView: View {
    let appLock: AppLockModel
    @AppStorage(RecordingSettings.noiseReductionKey) private var noiseReduction = true

    private var version: String? {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
    }

    private var lockOn: Bool { appLock.enabled && appLock.deviceSecure }

    var body: some View {
        List {
            Section("Sicherheit") {
                // Switching on asks for Face ID first; the switch follows only once that succeeded.
                Toggle(isOn: Binding(get: { lockOn }, set: { value in Task { await appLock.setEnabled(value) } })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("App-Sperre")
                        Text(appLock.deviceSecure ? "\(appLock.biometryName) oder Gerätecode, wenn du in die App zurückkehrst"
                                                  : "Braucht einen Gerätecode in den iOS-Einstellungen")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .disabled(!appLock.deviceSecure)
                if let message = appLock.settingsMessage {
                    Text("Nicht eingeschaltet: \(message)")
                        .font(.callout)
                        .foregroundStyle(.errorText)
                }
                if lockOn {
                    Picker("Sperren nach Verlassen der App", selection: Binding(get: { appLock.delay }, set: { appLock.setDelay($0) })) {
                        ForEach(AppLockDelay.companion.all, id: \.code) { option in
                            Text(option.label).tag(option)
                        }
                    }
                }
            }
            Section("Aufnahmen") {
                Toggle(isOn: $noiseReduction) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Rauschunterdrückung")
                        Text("Bei Aufnahmen mit dem iPhone: dämpft gleichmäßiges Rauschen wie Lüftung oder Brummen und hebt " +
                             "leise Stimmen an. Läuft nur auf dem iPhone. Gilt ab der nächsten Aufnahme, nicht für den Plaud-Rekorder.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                NavigationLink(value: SettingsPage.plaud) {
                    entry("Plaud-Rekorder", "Rekorder verbinden und Aufnahmen aufs iPhone laden")
                }
                NavigationLink(value: SettingsPage.speechModel) {
                    entry("Sprachmodell", "Modell einrichten und eine Audiodatei testweise transkribieren")
                }
                NavigationLink(value: SettingsPage.ownVoice) {
                    entry("Meine Stimme", "Einmal einsprechen, damit Offscribe dich in Aufnahmen erkennt")
                }
            }
            Section("Hilfe") {
                NavigationLink(value: SettingsPage.diagnostics) {
                    entry("Gerätediagnose", "Bluetooth-Bericht, falls der Rekorder nicht gefunden wird")
                }
            }
            Section {
                Text("Audio, Transkripte und Stimmabdrücke bleiben auf diesem iPhone. Eine Aufnahme verlässt es nur, " +
                     "wenn du sie selbst über „Teilen“ weitergibst. Stimmabdrücke werden nie geteilt.")
                    .font(.callout)
            } header: {
                Text("Datenschutz")
            } footer: {
                if let version { Text("Version \(version)") }
            }
        }
        .navigationTitle("Einstellungen")
    }

    private func entry(_ title: String, _ subtitle: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
            Text(subtitle).font(.caption).foregroundStyle(.secondary)
        }
    }
}
