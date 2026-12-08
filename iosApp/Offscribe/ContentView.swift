import Shared
import SwiftUI

/// Three tabs: recordings, speakers, settings. Plaud, speech model and diagnosis open from the settings.
struct ContentView: View {
    enum MainTab: Hashable { case recordings, speakers, settings }

    @State private var tab: MainTab = .recordings
    @State private var settingsPath: [SettingsPage] = []
    @State private var recordings: RecordingsModel
    @State private var plaud: PlaudModel
    @State private var speakers = SpeakersModel()
    @State private var transcription = TranscriptionTestModel()
    @State private var diagnostics = DiagnosticsModel()
    @State private var modelImportRequested = false
    let appLock: AppLockModel

    init(appLock: AppLockModel) {
        self.appLock = appLock
        let recordings = RecordingsModel()
        _recordings = State(initialValue: recordings)
        _plaud = State(initialValue: PlaudModel(recordings: recordings))
    }

    var body: some View {
        TabView(selection: $tab) {
            Tab("Aufnahmen", systemImage: "waveform", value: MainTab.recordings) {
                NavigationStack {
                    RecordingsView(model: recordings,
                                   onOpenModelSetup: { openSettings(.speechModel) },
                                   onOpenPlaud: { openSettings(.plaud) })
                }
            }
            Tab("Sprecher", systemImage: "person.2", value: MainTab.speakers) {
                NavigationStack {
                    SpeakersView(model: speakers)
                }
            }
            Tab("Einstellungen", systemImage: "gearshape", value: MainTab.settings) {
                NavigationStack(path: $settingsPath) {
                    SettingsView(appLock: appLock)
                        .navigationDestination(for: SettingsPage.self) { page in
                            switch page {
                            case .plaud:
                                PlaudView(model: plaud, onOpenRecordings: {
                                    settingsPath = []
                                    tab = .recordings
                                })
                            case .speechModel:
                                TranscriptionTestView(model: transcription, modelImportRequested: $modelImportRequested)
                            case .diagnostics:
                                DiagnosticsView(model: diagnostics)
                            }
                        }
                }
            }
        }
        .onOpenURL { url in
            // The link only opens the import screen and the file picker; it carries no data.
            guard DeepLink.isModelImport(url) else { return }
            openSettings(.speechModel)
            modelImportRequested = true
        }
    }

    private func openSettings(_ page: SettingsPage) {
        tab = .settings
        if settingsPath.last != page { settingsPath = [page] }
    }
}

enum DeepLink {
    static let scheme = "offscribe"
    static let modelImport = "modell-import"

    static func isModelImport(_ url: URL) -> Bool {
        url.scheme?.lowercased() == scheme && url.host()?.lowercased() == modelImport
    }
}

#Preview {
    ContentView(appLock: AppLockModel())
}
