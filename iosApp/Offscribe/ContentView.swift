import Shared
import SwiftUI

/// Four tabs: recordings, the Plaud recorder, speakers, settings. The recorder has its own tab, so back from it never
/// lands in the settings (user, 2026-12-11). Speech model and diagnosis open from the settings.
struct ContentView: View {
    enum MainTab: Hashable { case recordings, recorder, speakers, settings }

    @State private var tab: MainTab = .recordings
    @State private var settingsPath: [SettingsPage] = []
    @State private var recordings: RecordingsModel
    @State private var plaud: PlaudModel
    @State private var speakers = SpeakersModel()
    @State private var ownVoice = OwnVoiceModel()
    @State private var transcription = TranscriptionTestModel()
    @State private var diagnostics = DiagnosticsModel()
    @State private var modelImportRequested = false
    let appLock: AppLockModel

    init(appLock: AppLockModel, recordings: RecordingsModel, plaud: PlaudModel) {
        self.appLock = appLock
        _recordings = State(initialValue: recordings)
        _plaud = State(initialValue: plaud)
    }

    var body: some View {
        TabView(selection: $tab) {
            Tab("Aufnahmen", systemImage: "waveform", value: MainTab.recordings) {
                NavigationStack {
                    RecordingsView(model: recordings,
                                   onOpenModelSetup: { openSettings(.speechModel) },
                                   onOpenPlaud: { tab = .recorder })
                }
            }
            Tab("Rekorder", systemImage: "recordingtape", value: MainTab.recorder) {
                NavigationStack {
                    PlaudView(model: plaud,
                              onOpenRecordings: { tab = .recordings },
                              onOpenModelSetup: { openSettings(.speechModel) })
                }
            }
            Tab("Sprecher", systemImage: "person.2", value: MainTab.speakers) {
                NavigationStack {
                    SpeakersView(model: speakers)
                        .navigationDestination(for: OwnVoicePage.self) { _ in
                            OwnVoiceView(model: ownVoice, phoneRecording: recordings.recorder.isRecording)
                        }
                }
            }
            Tab("Einstellungen", systemImage: "gearshape", value: MainTab.settings) {
                NavigationStack(path: $settingsPath) {
                    SettingsView(appLock: appLock)
                        .navigationDestination(for: SettingsPage.self) { page in
                            switch page {
                            case .speechModel:
                                TranscriptionTestView(model: transcription, modelImportRequested: $modelImportRequested)
                            case .ownVoice:
                                OwnVoiceView(model: ownVoice, phoneRecording: recordings.recorder.isRecording)
                            case .diagnostics:
                                DiagnosticsView(model: diagnostics)
                            }
                        }
                }
            }
        }
        // Without the background task (backgroundNote set), iOS suspends the app when the screen locks: keep it on
        // while transcribing, on whichever screen (the list or the recording's own).
        .onChange(of: keepsScreenOn, initial: true) { _, screenOn in
            ScreenAwake.set(.recordingsTranscription, screenOn)
        }
        .onOpenURL { url in
            // An audio file opened with or shared to Offscribe (E-021): import it like one from "Dateien".
            // Copies iOS made in the app's inbox are deleted once read.
            if url.isFileURL {
                recordings.importFiles([url], removeAfterwards: DeepLink.isInboxCopy(url))
                tab = .recordings
                return
            }
            // The link only opens the import screen and the file picker; it carries no data.
            guard DeepLink.isModelImport(url) else { return }
            openSettings(.speechModel)
            modelImportRequested = true
        }
    }

    private var keepsScreenOn: Bool { recordings.isTranscribing && recordings.backgroundNote != nil }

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

    /// A file iOS copied into Documents/Inbox for the app (not opened in place in another app's folder).
    static func isInboxCopy(_ url: URL) -> Bool {
        guard let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else { return false }
        let inbox = documents.appendingPathComponent("Inbox", isDirectory: true).standardizedFileURL.resolvingSymlinksInPath().path
        return url.standardizedFileURL.resolvingSymlinksInPath().path.hasPrefix(inbox + "/")
    }
}

#Preview {
    let models = AppModels()
    ContentView(appLock: AppLockModel(), recordings: models.recordings, plaud: models.plaud)
}
