import Shared
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Transcribes an audio file on this iPhone, without network. For measuring speed and memory.
struct TranscriptionTestView: View {
    let model: TranscriptionTestModel
    /// Set by the deep link offscribe://modell-import: opens the file picker for the model.
    @Binding var modelImportRequested: Bool

    private enum PickerMode { case model, audio }
    /// Ogg/Opus files often carry no audio type the system knows, so name them explicitly.
    private static let audioTypes: [UTType] = [.audio] + ["ogg", "opus", "oga"].compactMap { UTType(filenameExtension: $0) }
    @State private var showPicker = false
    @State private var pickerMode = PickerMode.model
    @Environment(\.openURL) private var openURL

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Transkribiert eine Audiodatei (WAV, M4A, MP3, Ogg Opus, …, beliebig lang) auf diesem iPhone, ohne Netz. " +
                     "Dient zum Messen von Geschwindigkeit und Speicher. Aufnahmen vom Rekorder kommen später direkt hierher. " +
                     "Die Transkription läuft weiter, wenn du die App verlässt oder das iPhone sperrst; den Fortschritt zeigt iOS oben an.")
                    .font(.callout)
                    .foregroundStyle(.secondary)

                modelChoiceSection

                modelSection

                if let error = model.error {
                    Text(error).foregroundStyle(.errorText)
                }

                if !model.importedDownloads.isEmpty {
                    deleteDownloadsSection
                }

                Toggle("Sprecher erkennen", isOn: Binding(
                    get: { model.recognizeSpeakers },
                    set: { model.recognizeSpeakers = $0 }
                ))
                    .disabled(model.isWorking)
                Text(BundledModels.shared.SPEAKER_ATTRIBUTION)
                    .font(.caption).foregroundStyle(.secondary)

                Button("Audiodatei wählen") { open(.audio) }
                    .buttonStyle(.filled)
                    .frame(maxWidth: .infinity)
                    .disabled(model.status != .ready || model.isWorking)

                if let busy = model.busy {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text(busy)
                        Spacer()
                        if model.isTranscribing {
                            Button("Abbrechen", role: .cancel) { model.cancelTranscription() }
                        }
                    }
                    if let note = model.backgroundNote {
                        Text(note)
                            .font(.footnote)
                            .foregroundStyle(.warningText)
                    }
                }

                if !model.partial.isEmpty {
                    GroupBox("Bisher erkannt") {
                        Text(TranscriptPieces.withTimestamps(model.partial))
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }

                resultSection
            }
            .padding(20)
        }
        .navigationTitle("Sprachmodell")
        .navigationBarTitleDisplayMode(.inline)
        .fileImporter(
            isPresented: $showPicker,
            allowedContentTypes: pickerMode == .audio ? Self.audioTypes : [.data, .folder],
            allowsMultipleSelection: pickerMode == .model
        ) { result in
            guard case .success(let urls) = result else { return }
            switch pickerMode {
            case .model: model.importModel(urls)
            case .audio: if let url = urls.first { model.transcribe(url) }
            }
        }
        .task { model.checkModelOnce() }
        // Without the background task (backgroundNote set), iOS suspends the app when the screen locks: keep it on.
        .onChange(of: model.busy != nil && model.backgroundNote != nil, initial: true) { _, screenOn in
            ScreenAwake.set(.testTranscription, screenOn)
        }
        .onDisappear { ScreenAwake.set(.testTranscription, false) }
        .task(id: modelImportRequested) {
            guard modelImportRequested else { return }
            modelImportRequested = false
            // Let the navigation push finish, otherwise the picker may not appear.
            try? await Task.sleep(for: .milliseconds(500))
            if !model.isWorking { open(.model) }
        }
    }

    private func open(_ mode: PickerMode) {
        pickerMode = mode
        showPicker = true
    }

    /// The models to choose from (E-022): one is used for every transcription, the others can stay installed.
    private var modelChoiceSection: some View {
        GroupBox("Modell für alle Transkriptionen") {
            VStack(alignment: .leading, spacing: 12) {
                ForEach(ModelSpec.all) { spec in
                    let selected = spec == model.spec
                    let installed = model.installed.contains(spec.id)
                    HStack(alignment: .top, spacing: 12) {
                        Button {
                            model.select(spec)
                        } label: {
                            HStack(alignment: .top, spacing: 12) {
                                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                                    .foregroundStyle(selected ? Color.accentColor : .secondary)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(spec.displayName).foregroundStyle(.primary)
                                    Text(spec.summary).font(.footnote).foregroundStyle(.secondary)
                                    Text("\(spec.totalSize / 1_000_000) MB · \(installed ? "installiert" : "nicht installiert")")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                        .buttonStyle(.plain)
                        .disabled(model.isWorking)
                        .accessibilityAddTraits(selected ? [.isSelected] : [])
                        if installed && !selected {
                            Button("Löschen", role: .destructive) { model.delete(spec) }
                                .font(.footnote)
                                .disabled(model.isWorking)
                        }
                    }
                }
                Text("Neue Transkriptionen nutzen das gewählte Modell. Vorhandene Transkripte bleiben, bis du sie neu transkribierst.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder
    private var modelSection: some View {
        GroupBox(model.spec.displayName) {
            VStack(alignment: .leading, spacing: 10) {
                switch model.status {
                case .checking:
                    HStack(spacing: 8) { ProgressView(); Text("Prüfe Modelldateien …") }
                case .importing(let fraction):
                    Text("Importiere und prüfe … \(Int(fraction * 100)) %")
                    ProgressView(value: fraction)
                case .ready:
                    Label("Bereit, Prüfsummen stimmen.", systemImage: "checkmark.seal")
                case .missing, .corrupt:
                    if case .corrupt(let files) = model.status {
                        Text("Prüfsumme falsch: \(files.joined(separator: ", "))").foregroundStyle(.errorText)
                    } else {
                        Text("Dieses Modell ist noch nicht installiert (\(model.spec.totalSize / 1_000_000) MB).")
                    }
                    Text("Einmalig nötig: Die Download-Seite öffnet sich im Browser. Nach dem Download führt " +
                         "„Offscribe öffnen“ hierher zurück.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Button("Modell herunterladen") { openURL(model.spec.downloadURL) }
                        .buttonStyle(.filled)
                        .frame(maxWidth: .infinity)
                }
                HStack {
                    Button("Modell importieren") { open(.model) }
                        .disabled(model.isWorking)
                    Spacer()
                    Button("Erneut prüfen") { model.checkModel() }
                        .disabled(model.isWorking)
                }
                Text(model.spec.attribution)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var deleteDownloadsSection: some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 8) {
                Text("Modell importiert. Heruntergeladene Datei löschen? " +
                     model.importedDownloads.map(\.lastPathComponent).joined(separator: ", "))
                HStack {
                    Button("Löschen", role: .destructive) { model.deleteImportedDownloads() }
                    Spacer()
                    Button("Behalten") { model.keepImportedDownloads() }
                }
            }
        }
    }

    @ViewBuilder
    private var resultSection: some View {
        if let result = model.result, let summary = model.measurementSummary {
            GroupBox("Ergebnis") {
                VStack(alignment: .leading, spacing: 10) {
                    Text(result.text.isEmpty ? "(kein Text erkannt)" : result.text)
                        .textSelection(.enabled)
                    if let speakers = result.speakers {
                        Divider()
                        Text("Sprecher (Vorschläge, noch nicht bestätigt)").font(.subheadline.bold())
                        Text(speakers.description.isEmpty ? "Keine Sprache gefunden" : speakers.description)
                            .font(.footnote)
                        if let note = speakers.databaseNote {
                            Text(note).font(.footnote).foregroundStyle(.errorText)
                        }
                    }
                    if let speakerError = result.speakerError {
                        Text("Sprechererkennung: \(speakerError)").font(.footnote).foregroundStyle(.errorText)
                    }
                    Divider()
                    Text(summary)
                        .font(.footnote.monospaced())
                    // Only the numbers and the device, never the transcript.
                    Button("Messwerte kopieren") { UIPasteboard.general.string = summary }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }
}
