import Shared
import SwiftUI

struct ContentView: View {
    enum Screen: Hashable { case transcriptionTest }

    @State private var path: [Screen] = []
    @State private var transcription = TranscriptionTestModel()
    @State private var modelImportRequested = false

    var body: some View {
        NavigationStack(path: $path) {
            VStack(alignment: .leading, spacing: 12) {
                Text(Offscribe.shared.NAME)
                    .font(.largeTitle.bold())
                Text("Lokale Transkription. Keine Cloud.")
                    .font(.body)
                Button("Transkription testen") { path.append(.transcriptionTest) }
                    .buttonStyle(.borderedProminent)
                    .padding(.top, 12)
                Spacer()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(24)
            .navigationDestination(for: Screen.self) { _ in
                TranscriptionTestView(model: transcription, modelImportRequested: $modelImportRequested)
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
    ContentView()
}
