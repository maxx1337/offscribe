import SwiftUI

/// Pages that open from the settings.
enum SettingsPage: Hashable { case plaud, speechModel, diagnostics }

/// Everything that is not used every day: app lock, recorder setup, speech model, diagnosis, privacy note.
struct SettingsView: View {
    let appLock: AppLockModel

    private var version: String? {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
    }

    var body: some View {
        List {
            Section("Sicherheit") {
                Toggle(isOn: Binding(get: { appLock.enabled && appLock.deviceSecure }, set: { appLock.setEnabled($0) })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("App-Sperre")
                        Text(appLock.deviceSecure ? "\(appLock.biometryName) oder Gerätecode nach jedem Wechsel in den Hintergrund"
                                                  : "Braucht einen Gerätecode in den iOS-Einstellungen")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .disabled(!appLock.deviceSecure)
            }
            Section("Aufnahmen") {
                NavigationLink(value: SettingsPage.plaud) {
                    entry("Plaud-Rekorder", "Rekorder verbinden und Aufnahmen aufs iPhone laden")
                }
                NavigationLink(value: SettingsPage.speechModel) {
                    entry("Sprachmodell", "Modell einrichten und eine Audiodatei testweise transkribieren")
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
