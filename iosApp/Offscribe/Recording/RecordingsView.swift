import Shared
import SwiftUI
import UIKit

/// Record with the iPhone, then transcribe; the list of all recordings (phone now, Plaud later).
struct RecordingsView: View {
    let model: RecordingsModel
    let onOpenModelSetup: () -> Void

    @State private var expanded: Set<String> = []
    @State private var pendingDelete: StoredRecording?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                recorderSection

                if model.modelReady == false {
                    GroupBox {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Aufnehmen geht schon. Zum Transkribieren fehlt noch das Sprachmodell.")
                            Button("Modell einrichten", action: onOpenModelSetup)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }

                if let stage = model.stage {
                    transcriptionSection(stage)
                }

                if let error = model.error ?? model.recorder.error {
                    Text(error).foregroundStyle(.red)
                }

                if model.recordings.isEmpty {
                    Text("Noch keine Aufnahmen. Aufnahmen bleiben auf diesem iPhone; die Aufnahme läuft auch bei gesperrtem Bildschirm weiter.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                ForEach(model.recordings) { recording in
                    row(recording)
                }
            }
            .padding(20)
        }
        .navigationTitle("Aufnahmen")
        .navigationBarTitleDisplayMode(.inline)
        .task { model.refresh() }
        // Without the background task (backgroundNote set), iOS suspends the app when the screen locks: keep it on.
        .onChange(of: model.isTranscribing && model.backgroundNote != nil, initial: true) { _, screenOn in
            UIApplication.shared.isIdleTimerDisabled = screenOn
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .confirmationDialog(
            "Aufnahme löschen?",
            isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } }),
            titleVisibility: .visible,
            presenting: pendingDelete
        ) { recording in
            Button("Löschen", role: .destructive) { model.delete(recording.id) }
        } message: { _ in
            Text("Audio und Transkript werden von diesem iPhone gelöscht. Das lässt sich nicht rückgängig machen.")
        }
    }

    private var recorderSection: some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 10) {
                if model.recorder.isRecording {
                    Label("Aufnahme läuft", systemImage: "record.circle")
                        .foregroundStyle(.red)
                        .font(.headline)
                    Text(TranscriptFormat.shared.timestamp(seconds: model.recorder.seconds))
                        .font(.system(size: 44, weight: .light, design: .monospaced))
                    ProgressView(value: AudioLevel.shared.meterFraction(dbfs: model.recorder.levelDb))
                        .tint(.red)
                    Button(role: .destructive) { model.stopRecording() } label: {
                        Text("Stoppen").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                } else {
                    Text("Mit dem iPhone aufnehmen").font(.headline)
                    Text("16 kHz mono, direkt im Format der Spracherkennung. Danach wird automatisch transkribiert, " +
                         "wenn das Sprachmodell installiert ist.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Button { model.startRecording() } label: {
                        Label("Aufnahme starten", systemImage: "mic").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func transcriptionSection(_ stage: String) -> some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    ProgressView()
                    Text(stage).font(.footnote)
                    Spacer()
                    Button("Abbrechen", role: .cancel) { model.cancelTranscription() }
                }
                if let note = model.backgroundNote {
                    Text(note).font(.footnote).foregroundStyle(.orange)
                }
                if !model.partial.isEmpty {
                    Text(TranscriptPieces.withTimestamps(model.partial))
                        .font(.callout)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func row(_ recording: StoredRecording) -> some View {
        let transcribing = model.transcribingId == recording.id
        let isExpanded = expanded.contains(recording.id)
        let status = transcribing ? "wird transkribiert" : (recording.transcript == nil ? "nicht transkribiert" : "transkribiert")
        let source = recording.source == .phone ? "iPhone" : "Plaud"
        return GroupBox {
            VStack(alignment: .leading, spacing: 8) {
                Button {
                    if isExpanded { expanded.remove(recording.id) } else { expanded.insert(recording.id) }
                } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(recording.title).font(.headline)
                        Text("\(recording.startedAt.formatted(date: .numeric, time: .shortened)) · " +
                             "\(TranscriptFormat.shared.timestamp(seconds: recording.durationSeconds)) · \(source) · \(status)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)

                if let transcript = recording.transcript {
                    let text = isExpanded ? TranscriptPieces.withTimestamps(transcript) : TranscriptPieces.plain(transcript)
                    Text(text.isEmpty ? "(kein Text erkannt)" : text)
                        .font(.callout)
                        .lineLimit(isExpanded ? nil : 2)
                        .textSelection(.enabled)
                }
                HStack {
                    if !transcribing {
                        Button(recording.transcript == nil ? "Transkribieren" : "Neu transkribieren") {
                            model.transcribe(recording.id)
                        }
                        .disabled(model.modelReady != true || model.isTranscribing || model.recorder.isRecording)
                    }
                    if isExpanded, let transcript = recording.transcript {
                        // The clipboard stays on the phone; the user decides where to paste it.
                        Button("Text kopieren") { UIPasteboard.general.string = TranscriptPieces.withTimestamps(transcript) }
                    }
                    Spacer()
                    if !transcribing {
                        Button("Löschen", role: .destructive) { pendingDelete = recording }
                    }
                }
                .font(.callout)
            }
        }
    }
}
