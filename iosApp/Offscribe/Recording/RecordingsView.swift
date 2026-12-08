import Shared
import SwiftUI
import UIKit

/// Record with the iPhone, then transcribe; the list of all recordings (phone now, Plaud later).
struct RecordingsView: View {
    let model: RecordingsModel
    let onOpenModelSetup: () -> Void

    @State private var expanded: Set<String> = []
    @State private var pendingDelete: StoredRecording?
    @State private var editing: SpeakerEdit?
    /// Recording opened for playing and reading along.
    @State private var openId: String?
    /// Piece to open at (search hit); nil opens at the start.
    @State private var openPiece: Int?
    /// Search over all transcripts.
    @State private var query = ""
    @State private var period: SearchPeriod = .all
    @State private var personId: Int64?
    @State private var searchResult: SearchResult?
    /// Re-transcribing a corrected transcript asks first.
    @State private var pendingRetranscribe: StoredRecording?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                // A running recording keeps its stop button while searching; errors and progress stay visible.
                if !searching || model.recorder.isRecording {
                    recorderSection
                }
                if !searching, model.modelReady == false {
                    GroupBox {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("Aufnehmen geht schon. Zum Transkribieren fehlt noch das Sprachmodell.")
                            Button("Modell einrichten", action: onOpenModelSetup)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                statusContent
                if searching {
                    TranscriptSearchResults(query: query, result: searchResult, period: $period, personId: $personId,
                                            people: searchPeople) { hit in
                        openPiece = hit.pieceIndex >= 0 ? Int(hit.pieceIndex) : nil
                        openId = hit.recordingId
                    }
                } else {
                    listContent
                }
            }
            .padding(20)
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "In Transkripten suchen")
        .task(id: SearchKey(query: query, period: period, personId: activePersonId, revision: model.searchRevision)) {
            // The last hits stay until the new ones are there (no flashing while the list reloads).
            guard !TranscriptSearch.shared.terms(query: query).isEmpty else {
                searchResult = nil
                return
            }
            try? await Task.sleep(for: .milliseconds(200))
            guard !Task.isCancelled else { return }
            let filter = SearchFilter(personId: activePersonId.map { KotlinLong(value: $0) },
                                      fromMillis: period.fromMillis(nowMillis: Int64(Date().timeIntervalSince1970 * 1000)),
                                      untilMillis: nil)
            let job = SearchJob(documents: model.searchDocuments, query: query, filter: filter)
            let found = await Task.detached(priority: .userInitiated) { job.run() }.value
            guard !Task.isCancelled else { return }
            searchResult = found.result
        }
        .navigationTitle("Aufnahmen")
        .confirmationDialog("Neu transkribieren?", isPresented: Binding(get: { pendingRetranscribe != nil },
                                                                          set: { if !$0 { pendingRetranscribe = nil } }),
                            titleVisibility: .visible) {
            Button("Neu transkribieren", role: .destructive) {
                if let recording = pendingRetranscribe { model.transcribe(recording.id) }
                pendingRetranscribe = nil
            }
        } message: {
            Text("Du hast dieses Transkript korrigiert. Ein neues Transkript ersetzt deine Korrekturen und die Originalfassung.")
        }
        .navigationDestination(item: $openId) { id in
            if let recording = model.recordings.first(where: { $0.id == id }) {
                RecordingDetailView(recording: recording, audioURL: try? model.audioURL(id), review: model.reviews[id],
                                    recordingNow: model.recorder.isRecording,
                                    editing: model.transcribingId == id ? nil : model, startAtPiece: openPiece)
            }
        }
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
            Text("Audio, Transkript und Sprecher der Aufnahme werden von diesem iPhone gelöscht. Das lässt sich nicht rückgängig machen.")
        }
        .sheet(item: $editing) { edit in
            AssignSpeakerSheet(
                row: edit.row,
                people: model.speakerDb?.speakers ?? [],
                onPick: { personId in
                    model.assignSpeaker(edit.recordingId, index: Int(edit.row.index), personId: personId)
                },
                onNew: { name, consentNote in
                    model.assignNewSpeaker(edit.recordingId, index: Int(edit.row.index), name: name, consentNote: consentNote)
                },
                onUnassign: { model.unassignSpeaker(edit.recordingId, index: Int(edit.row.index)) }
            )
        }
    }

    private var searching: Bool { !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    /// Named people for the speaker filter (none while the speaker database is unusable).
    private var searchPeople: [SpeakerProfile] {
        guard model.speakerDbNote == nil else { return [] }
        return (model.speakerDb?.speakers ?? []).sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    /// The filter's person, if still in the database.
    private var activePersonId: Int64? {
        personId.flatMap { id in searchPeople.contains { $0.id == id } ? id : nil }
    }

    /// Progress, errors and notes; shown with the list and with the search.
    @ViewBuilder private var statusContent: some View {
        if let stage = model.stage {
            transcriptionSection(stage)
        }
        if let error = model.error ?? model.recorder.error {
            Text(error).foregroundStyle(.red)
        } else if let info = model.info {
            Text(info).font(.callout)
        }
        if let note = model.recorder.note {
            Text(note).foregroundStyle(.red)
        }
        if let note = model.speakerDbNote {
            Text("\(note). Unter „Sprecher“ lässt sie sich löschen.").foregroundStyle(.red)
        }
    }

    @ViewBuilder private var listContent: some View {
        if model.recordings.isEmpty {
            Text("Noch keine Aufnahmen. Aufnahmen bleiben auf diesem iPhone; die Aufnahme läuft auch bei gesperrtem Bildschirm weiter.")
                .font(.callout)
                .foregroundStyle(.secondary)
        }
        ForEach(model.recordings) { recording in
            row(recording)
        }
    }

    /// Transcript with a speaker label per piece when speakers were recognized (E-015).
    private func transcriptText(_ recording: StoredRecording, _ transcript: [TranscriptPiece]) -> String {
        guard let review = model.reviews[recording.id] else { return TranscriptPieces.withTimestamps(transcript) }
        return review.format(segments: transcript.map {
            TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text)
        })
    }

    private func speakerSection(_ recordingId: String, _ review: SpeakerReview) -> some View {
        let rows = review.rows()
        return VStack(alignment: .leading, spacing: 6) {
            Divider()
            Text("Sprecher").font(.subheadline.bold())
            ForEach(rows, id: \.index) { row in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(row.key)\(row.confirmedName.map { " · \($0)" } ?? "") · \(Int(row.speechSeconds)) s")
                            .font(.callout)
                        Text(row.status).font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if let suggested = row.suggestedPersonId {
                        Button("Bestätigen") {
                            model.assignSpeaker(recordingId, index: Int(row.index), personId: suggested.int64Value)
                        }
                    }
                    Button(row.confirmedName != nil || row.suggestedPersonId != nil ? "Ändern" : "Benennen") {
                        editing = SpeakerEdit(recordingId: recordingId, row: row)
                    }
                }
                .buttonStyle(.borderless)
            }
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
        let status: String
        switch recording.plaud {
        case .incomplete: status = "Übertragung unvollständig"
        case .notConverted: status = "nicht entschlüsselt"
        default: status = transcribing ? "wird transkribiert" : (recording.transcript == nil ? "nicht transkribiert" : "transkribiert")
        }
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

                if !transcribing, let note = recording.transcriptionNote {
                    Text(note).font(.caption).foregroundStyle(.red)
                }

                if let transcript = recording.transcript {
                    let text = isExpanded ? transcriptText(recording, transcript) : TranscriptPieces.plain(transcript)
                    Text(text.isEmpty ? "(kein Text erkannt)" : text)
                        .font(.callout)
                        .lineLimit(isExpanded ? nil : 2)
                        .textSelection(.enabled)
                    if isExpanded, !transcribing {
                        if let speakerError = model.speakerErrors[recording.id] {
                            Text("Sprecher: \(speakerError)").font(.caption).foregroundStyle(.secondary)
                        }
                        if let review = model.reviews[recording.id] {
                            speakerSection(recording.id, review)
                        }
                    }
                }
                if !transcribing && recording.audioReady {
                    Button(recording.transcript == nil ? "Abspielen" : "Abspielen und mitlesen") {
                        openPiece = nil
                        openId = recording.id
                    }
                        .buttonStyle(.borderedProminent)
                        .font(.callout)
                }
                HStack {
                    if !transcribing && recording.audioReady {
                        Button(recording.transcript == nil ? "Transkribieren" : "Neu transkribieren") {
                            if recording.edited { pendingRetranscribe = recording } else { model.transcribe(recording.id) }
                        }
                        .disabled(model.modelReady != true || model.isTranscribing || model.recorder.isRecording)
                    }
                    if isExpanded, let transcript = recording.transcript {
                        // The clipboard stays on the phone; the user decides where to paste it.
                        Button("Text kopieren") { UIPasteboard.general.string = transcriptText(recording, transcript) }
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

/// What a search depends on; a new value restarts it.
private struct SearchKey: Equatable {
    let query: String
    let period: SearchPeriod
    let personId: Int64?
    let revision: Int
}

/// One search, run off the main thread. Kotlin objects are immutable here and safe to read from any thread.
private struct SearchJob: @unchecked Sendable {
    let documents: [SearchDocument]
    let query: String
    let filter: SearchFilter

    func run() -> SearchFound {
        SearchFound(result: TranscriptSearch.shared.search(documents: documents, query: query, filter: filter,
                                                           limit: TranscriptSearch.shared.DEFAULT_LIMIT))
    }
}

private struct SearchFound: @unchecked Sendable {
    let result: SearchResult
}
