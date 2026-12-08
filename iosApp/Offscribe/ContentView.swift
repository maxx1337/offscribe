import Shared
import SwiftUI

struct ContentView: View {
    enum Screen: Hashable { case recordings, plaud, speakers, transcriptionTest, diagnostics }

    @State private var path: [Screen] = []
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
        NavigationStack(path: $path) {
            VStack(alignment: .leading, spacing: 12) {
                Text(Offscribe.shared.NAME)
                    .font(.largeTitle.bold())
                Text("Lokale Transkription. Keine Cloud.")
                    .font(.body)
                Button("Aufnahmen") { path.append(.recordings) }
                    .buttonStyle(.borderedProminent)
                    .padding(.top, 12)
                Button("Plaud-Rekorder") { path.append(.plaud) }
                    .buttonStyle(.bordered)
                Button("Sprecher") { path.append(.speakers) }
                    .buttonStyle(.bordered)
                Button("Transkription testen") { path.append(.transcriptionTest) }
                    .buttonStyle(.bordered)
                Button("Gerätediagnose") { path.append(.diagnostics) }
                    .buttonStyle(.bordered)
                Toggle(isOn: Binding(get: { appLock.enabled && appLock.deviceSecure }, set: { appLock.setEnabled($0) })) {
                    VStack(alignment: .leading) {
                        Text("App-Sperre")
                        Text(appLock.deviceSecure ? "\(appLock.biometryName) oder Gerätecode nach jedem Wechsel in den Hintergrund"
                                                  : "Braucht einen Gerätecode in den iOS-Einstellungen")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                .disabled(!appLock.deviceSecure)
                .padding(.top, 12)
                Spacer()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(24)
            .navigationDestination(for: Screen.self) { screen in
                switch screen {
                case .recordings:
                    RecordingsView(model: recordings, onOpenModelSetup: { path.append(.transcriptionTest) })
                case .plaud:
                    PlaudView(model: plaud, onOpenRecordings: { path.append(.recordings) })
                case .speakers:
                    SpeakersView(model: speakers)
                case .transcriptionTest:
                    TranscriptionTestView(model: transcription, modelImportRequested: $modelImportRequested)
                case .diagnostics:
                    DiagnosticsView(model: diagnostics)
                }
            }
        }
        .onOpenURL { url in
            // The link only opens the import screen and the file picker; it carries no data.
            guard DeepLink.isModelImport(url) else { return }
            if path.last != .transcriptionTest { path = [.transcriptionTest] }
            modelImportRequested = true
        }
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
