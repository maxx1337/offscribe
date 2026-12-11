import Shared
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The list of all recordings (iPhone, Plaud, imported) with search; fixed buttons at the bottom start a recording
/// or import audio files from "Dateien" (E-021).
/// Tapping a recording opens it; everything else about it happens there.
struct RecordingsView: View {
    let model: RecordingsModel
    let onOpenModelSetup: () -> Void
    let onOpenPlaud: () -> Void

    /// Recording opened for playing and reading along.
    @State private var openId: String?
    /// Piece to open at (search hit); nil opens at the start.
    @State private var openPiece: Int?
    /// Search over all transcripts.
    @State private var query = ""
    @State private var period: SearchPeriod = .all
    @State private var personId: Int64?
    @State private var searchResult: SearchResult?
    /// The system's file picker for audio files.
    @State private var showsFilePicker = false
    /// Choosing recordings to join (E-033); the order is the tap order, the sheet sorts by time.
    @State private var selecting = false
    @State private var selected: [String] = []
    @State private var showsJoinSheet = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if !searching, model.modelReady == false, !model.recordings.isEmpty {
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
        // A running recording stays in view with its stop button, also while searching.
        .safeAreaInset(edge: .bottom) { recorderBar }
        .toolbar {
            if selecting {
                ToolbarItem(placement: .topBarLeading) { Button("Abbrechen", action: endSelection) }
            } else {
                if model.recordings.count >= Int(RecordingMerge.shared.MIN_PARTS), !searching {
                    ToolbarItem(placement: .topBarLeading) {
                        Button("Auswählen") { selecting = true }
                            .accessibilityHint("Mehrere Aufnahmen zum Verbinden auswählen")
                    }
                }
            }
        }
        .sheet(isPresented: $showsJoinSheet) {
            JoinSheet(
                recordings: orderedSelection,
                problem: { model.joinProblem($0) },
                onJoin: { ids, title in
                    let ok = model.join(ids, title: title)
                    if ok { endSelection() }
                    return ok
                }
            )
        }
        .onChange(of: model.recordings) { _, list in
            // Recordings that are gone (deleted, joined) drop out of the selection.
            let ids = Set(list.map(\.id))
            if selected.contains(where: { !ids.contains($0) }) { selected = selected.filter { ids.contains($0) } }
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
        .fileImporter(isPresented: $showsFilePicker, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls): model.importFiles(urls)
            case .failure(let error): model.error = UserErrors.describe(error)
            }
        }
        .navigationTitle(selecting ? "\(selected.count) ausgewählt" : "Aufnahmen")
        .navigationDestination(item: $openId) { id in
            // A part of a joined recording shows inside the joined one (E-033).
            if let recording = model.recordings.first(where: { $0.id == id })
                ?? model.recordings.first(where: { $0.parts.contains { $0.id == id } }) {
                RecordingDetailView(recording: recording, audioURL: try? model.audioURL(recording.id), model: model,
                                    onOpenModelSetup: onOpenModelSetup, startAtPiece: openPiece)
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .task { model.refresh() }
        // A just stopped or imported recording opens by itself: its transcript appears there, the list stays short.
        .onAppear { model.listVisible = true }
        .onDisappear { model.listVisible = false }
        .onChange(of: model.openRequest) { _, id in
            guard let id else { return }
            model.openRequest = nil
            openPiece = nil
            openId = id
        }
    }

    private var searching: Bool { !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    private func endSelection() {
        selecting = false
        selected = []
        showsJoinSheet = false
    }

    /// The chosen recordings by recording time, oldest first: the order the sheet proposes.
    private var orderedSelection: [StoredRecording] {
        model.recordings.filter { selected.contains($0.id) }.sorted { ($0.startedAt, $0.id) < ($1.startedAt, $1.id) }
    }

    private func toggle(_ id: String) {
        if let index = selected.firstIndex(of: id) { selected.remove(at: index) } else { selected.append(id) }
    }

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
        if let name = model.importer.fileName {
            importSection(name)
        }
        if let title = model.joiningTitle {
            joinSection(title)
        }
        if selecting {
            Text("Tippe die Aufnahmen an, die du verbinden möchtest. Die Reihenfolge legst du im nächsten Schritt fest.")
                .font(.callout)
                .foregroundStyle(.secondary)
        }
        if let error = model.error {
            NoticeBanner(text: error, onDismiss: { model.error = nil })
        } else if let error = model.recorder.error {
            NoticeBanner(text: error)
        } else if let info = model.info {
            NoticeBanner(text: info, isError: false, onDismiss: { model.info = nil })
        }
        if let note = model.recorder.note {
            NoticeBanner(text: note)
        }
        if let note = model.speakerDbNote {
            NoticeBanner(text: "\(note). Unter „Sprecher“ lässt sie sich löschen.")
        }
    }

    @ViewBuilder private var listContent: some View {
        if model.recordings.isEmpty && !model.recorder.isRecording {
            EmptyRecordingsView(modelReady: model.modelReady, onOpenModelSetup: onOpenModelSetup,
                                onRecord: { model.startRecording() }, onOpenPlaud: onOpenPlaud,
                                onImport: { showsFilePicker = true })
        }
        ForEach(model.recordings) { recording in
            row(recording)
        }
    }

    /// Bottom of the list: the button to record, or the running recording with time, level and stop.
    private var recorderBar: some View {
        VStack(alignment: .leading, spacing: 8) {
            if selecting && !model.recorder.isRecording {
                HStack(spacing: 12) {
                    Text(selected.count < Int(RecordingMerge.shared.MIN_PARTS) ? "Mindestens zwei Aufnahmen wählen" : "\(selected.count) Aufnahmen")
                        .font(.callout)
                    Spacer()
                    Button { showsJoinSheet = true } label: {
                        Label("Verbinden", systemImage: "arrow.triangle.merge").lineLimit(1)
                    }
                    .buttonStyle(.filled)
                    .disabled(selected.count < Int(RecordingMerge.shared.MIN_PARTS))
                }
                .controlSize(.large)
            } else if model.recorder.isRecording {
                HStack {
                    let time = TranscriptFormat.shared.timestamp(seconds: model.recorder.seconds)
                    let paused = model.recorder.isPaused
                    VStack(alignment: .leading, spacing: 2) {
                        Label(paused ? "Pausiert" : "Aufnahme läuft", systemImage: paused ? "pause.circle" : "record.circle")
                            .foregroundStyle(paused ? Color.warningText : Color.errorText)
                            .font(.headline)
                        Text(time)
                            .font(.system(.title, design: .monospaced))
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("\(paused ? "Pausiert" : "Aufnahme läuft"), \(time)")
                    Spacer()
                    Button {
                        if paused { model.recorder.resume() } else { model.recorder.pause() }
                    } label: {
                        Label(paused ? "Fortsetzen" : "Pausieren", systemImage: paused ? "play.fill" : "pause.fill")
                            .labelStyle(.iconOnly)
                    }
                    .buttonStyle(.tonal)
                    .accessibilityLabel(paused ? "Fortsetzen" : "Pausieren")
                    Button(role: .destructive) { model.stopRecording() } label: {
                        Label("Stoppen", systemImage: "stop.fill")
                    }
                    .buttonStyle(.filledDestructive)
                }
                ProgressView(value: AudioLevel.shared.meterFraction(dbfs: model.recorder.levelDb))
                    .tint(.red)
                    // The level changes many times a second: not read aloud.
                    .accessibilityHidden(true)
            } else {
                // Recording is the main action; importing sits next to it, in the secondary style.
                // With very large text the two don't fit side by side without breaking words: then stacked.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) { recordButtons }
                    VStack(spacing: 8) { recordButtons }
                }
                .controlSize(.large)
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 10)
        .background(.bar)
    }

    @ViewBuilder private var recordButtons: some View {
        Button { model.startRecording() } label: {
            Label("Aufnehmen", systemImage: "mic.fill").lineLimit(1).frame(maxWidth: .infinity)
        }
        .buttonStyle(.filled)
        Button { showsFilePicker = true } label: {
            Label("Importieren", systemImage: "square.and.arrow.down").lineLimit(1)
        }
        .buttonStyle(.tonal)
        .accessibilityHint("Audiodatei aus „Dateien“ übernehmen und transkribieren")
    }

    /// The running import: which file, how far, and a way to stop it.
    private func importSection(_ name: String) -> some View {
        let importer = model.importer
        let position = importer.count > 1 ? " (\(importer.index) von \(importer.count))" : ""
        return GroupBox {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: "square.and.arrow.down").foregroundStyle(.tint).accessibilityHidden(true)
                    Text("Importiere „\(name)“\(position)").font(.footnote).lineLimit(2)
                    Spacer()
                    Button("Abbrechen", role: .cancel) { importer.cancel() }
                }
                if let fraction = importer.fraction {
                    ProgressView(value: fraction)
                } else {
                    ProgressView().frame(maxWidth: .infinity)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// The running join: its title, how far the audio got, and a way to stop it.
    private func joinSection(_ title: String) -> some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: "arrow.triangle.merge").foregroundStyle(.tint).accessibilityHidden(true)
                    Text("Verbinde „\(title)“").font(.footnote).lineLimit(2)
                    Spacer()
                    Button("Abbrechen", role: .cancel) { model.cancelJoin() }
                }
                ProgressView(value: model.joinFraction)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func row(_ recording: StoredRecording) -> some View {
        let transcribing = model.transcribingId == recording.id
        let isSelected = selected.contains(recording.id)
        return Button {
            if selecting {
                toggle(recording.id)
            } else {
                openPiece = nil
                openId = recording.id
            }
        } label: {
            GroupBox {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline) {
                        if selecting {
                            Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                .font(.title3)
                                .foregroundStyle(isSelected ? Color.accentColor : .secondary)
                                .accessibilityHidden(true)
                        }
                        Text(recording.title).font(.headline)
                        Spacer()
                        if !selecting {
                            Image(systemName: "chevron.right").font(.footnote).foregroundStyle(.tertiary).accessibilityHidden(true)
                        }
                    }
                    Text(RecordingText.meta(recording, transcribing: transcribing))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .accessibilityLabel(RecordingText.spoken(RecordingText.meta(recording, transcribing: transcribing)))
                    if !transcribing, let note = recording.transcriptionNote {
                        Text(note).font(.caption).foregroundStyle(.errorText)
                    }
                    if transcribing {
                        // Only the progress here; the text grows on the recording's own screen.
                        TranscriptionProgressView(stage: model.stage, progress: model.progress)
                        if let note = model.backgroundNote {
                            Text(note).font(.caption).foregroundStyle(.warningText)
                        }
                    } else if let transcript = recording.transcript {
                        let text = TranscriptPieces.plain(transcript)
                        Text(text.isEmpty ? "(kein Text erkannt)" : text)
                            .font(.callout)
                            .lineLimit(2)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selecting && isSelected ? .isSelected : [])
        .accessibilityHint(selecting ? (isSelected ? "Abwählen" : "Zum Verbinden auswählen") : "Öffnet die Aufnahme")
        .contextMenu {
            if !selecting && !model.recorder.isRecording && model.joiningTitle == nil {
                Button {
                    selecting = true
                    if !selected.contains(recording.id) { selected.append(recording.id) }
                } label: {
                    Label("Zum Verbinden auswählen", systemImage: "arrow.triangle.merge")
                }
            }
        }
    }
}

/// Stage and progress bar of a running transcription, in a list row and on the recording's screen.
struct TranscriptionProgressView: View {
    let stage: String?
    let progress: Double?

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(stage ?? "Transkribiere …")
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            // Empty until the transcription proper starts (loading the model); the stage text says what happens.
            // The stage text carries the percentage for VoiceOver.
            ProgressView(value: progress ?? 0)
                .accessibilityHidden(true)
        }
    }
}

/// First start, or all recordings deleted: what Offscribe does and the three steps to the first transcript.
/// The speech model step shows as done once it is installed.
private struct EmptyRecordingsView: View {
    let modelReady: Bool?
    let onOpenModelSetup: () -> Void
    let onRecord: () -> Void
    let onOpenPlaud: () -> Void
    let onImport: () -> Void

    var body: some View {
        VStack(spacing: 16) {
            ContentUnavailableView {
                Label("Noch keine Aufnahmen", systemImage: "mic")
            } description: {
                Text("Offscribe schreibt Gespräche auf diesem iPhone mit, ohne Internet. Audio und Text bleiben hier.")
            }
            GroupBox {
                VStack(alignment: .leading, spacing: 14) {
                    Text("So geht’s los").font(.headline).accessibilityAddTraits(.isHeader)
                    step(1, done: modelReady == true, "Sprachmodell einrichten",
                         modelReady == true ? "Installiert." : "Einmalig, etwa 140 MB. Ohne Modell kannst du schon aufnehmen.",
                         action: modelReady == false ? ("Einrichten", onOpenModelSetup) : nil)
                    step(2, done: false, "Mit dem iPhone aufnehmen",
                         "Läuft auch bei gesperrtem Bildschirm weiter. Danach wird automatisch transkribiert.",
                         action: ("Aufnehmen", onRecord))
                    step(3, done: false, "Oder vom Plaud-Rekorder laden",
                         "Einmal verbinden, dann kommen Aufnahmen per Bluetooth aufs iPhone.",
                         action: ("Plaud verbinden", onOpenPlaud))
                    step(4, done: false, "Oder eine Audiodatei importieren",
                         "MP3, M4A, WAV, Ogg und mehr, aus „Dateien“ oder über „Teilen“ aus einer anderen App.",
                         action: ("Datei wählen", onImport))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }

    private func step(_ number: Int, done: Bool, _ title: String, _ text: String, action: (String, () -> Void)?) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: done ? "checkmark.circle.fill" : "\(number).circle")
                .font(.title2)
                .foregroundStyle(done ? Color.accentColor : .secondary)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline.bold())
                Text(text).font(.footnote).foregroundStyle(.secondary)
                if let action {
                    Button(action.0, action: action.1).font(.footnote.bold())
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityValue(done ? "erledigt" : "offen")
        }
    }
}

/// Texts about a recording, the same in the list and on the recording's own screen.
enum RecordingText {
    static func status(_ recording: StoredRecording, transcribing: Bool) -> String {
        switch recording.plaud {
        case .incomplete: return "Übertragung unvollständig"
        case .notConverted: return "nicht entschlüsselt"
        default: return transcribing ? "wird transkribiert" : (recording.transcript == nil ? "nicht transkribiert" : "transkribiert")
        }
    }

    /// For VoiceOver: pauses instead of the middle dot.
    static func spoken(_ text: String) -> String { text.replacingOccurrences(of: " · ", with: ", ") }

    static func meta(_ recording: StoredRecording, transcribing: Bool) -> String {
        let source = switch recording.source {
        case .phone: "iPhone"
        case .plaud: "Plaud"
        case .imported: "Import"
        case .joined: "Verbunden aus \(recording.parts.count)"
        }
        return "\(recording.startedAt.formatted(date: .numeric, time: .shortened)) · " +
            "\(TranscriptFormat.shared.timestamp(seconds: recording.durationSeconds)) · \(source) · \(status(recording, transcribing: transcribing))" +
            (PlaudMarks.shared.countLabel(count: Int32(recording.marksMillis.count)).map { " · \($0)" } ?? "")
    }
}

/// Order and title before joining (E-033). The order starts by recording time; drag the handles or use the
/// VoiceOver actions to move a recording. Says plainly that the single recordings stay and can be split off again.
private struct JoinSheet: View {
    let recordings: [StoredRecording]
    let problem: ([String]) -> String?
    /// False for an unusable title (the sheet stays open).
    let onJoin: ([String], String) -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var order: [StoredRecording] = []
    @State private var title = ""
    /// The last proposed title; once the text differs, the user wrote their own.
    @State private var proposed = ""
    @State private var titleError = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("Die Aufnahmen werden in dieser Reihenfolge zu einer verbunden, mit Transkript und Sprechern. " +
                         "Die einzelnen Aufnahmen bleiben erhalten: Du kannst die verbundene jederzeit wieder trennen.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                Section {
                    TextField("Titel", text: $title)
                        .onChange(of: title) { _, _ in titleError = false }
                    if titleError {
                        Text("Bitte 1 bis \(TranscriptEdits.shared.MAX_TITLE_LENGTH) Zeichen.").font(.footnote).foregroundStyle(.errorText)
                    }
                } header: {
                    Text("Titel")
                }
                Section {
                    ForEach(Array(order.enumerated()), id: \.element.id) { index, recording in
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(index + 1). \(recording.title)").lineLimit(2)
                            Text(detail(recording)).font(.caption).foregroundStyle(.secondary)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityAction(named: "Nach oben") { move(index, by: -1) }
                        .accessibilityAction(named: "Nach unten") { move(index, by: 1) }
                    }
                    .onMove { from, to in
                        order.move(fromOffsets: from, toOffset: to)
                        proposeTitle()
                    }
                } header: {
                    Text("Reihenfolge")
                } footer: {
                    Text(footer)
                }
                if let blocked = problem(order.map(\.id)) {
                    Section { Text(blocked).foregroundStyle(.errorText) }
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("Aufnahmen verbinden")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Verbinden") {
                        if !onJoin(order.map(\.id), title) { titleError = true }
                    }
                    .disabled(problem(order.map(\.id)) != nil)
                }
            }
            .onAppear {
                if order.isEmpty {
                    order = recordings
                    proposeTitle()
                }
            }
            .onChange(of: recordings) { _, fresh in
                // A recording that disappears while the sheet is open (deleted elsewhere) drops out of the order.
                let ids = Set(fresh.map(\.id))
                if order.contains(where: { !ids.contains($0.id) }) { order = order.filter { ids.contains($0.id) } }
            }
        }
    }

    private func detail(_ recording: StoredRecording) -> String {
        "\(recording.startedAt.formatted(date: .numeric, time: .shortened)) · " +
            TranscriptFormat.shared.timestamp(seconds: recording.durationSeconds) +
            (recording.transcript == nil ? " · nicht transkribiert" : "")
    }

    private var footer: String {
        let total = TranscriptFormat.shared.timestamp(seconds: order.reduce(0) { $0 + $1.durationSeconds })
        let untranscribed = order.contains { $0.transcript == nil }
            ? ". Nicht alle sind transkribiert: die verbundene Aufnahme wird danach als Ganzes transkribiert." : ""
        return "Gesamtlänge \(total)\(untranscribed)"
    }

    private func move(_ index: Int, by step: Int) {
        let target = index + step
        guard order.indices.contains(index), order.indices.contains(target) else { return }
        order.swapAt(index, target)
        proposeTitle()
    }

    /// The proposed title follows the first recording until the user writes their own.
    private func proposeTitle() {
        guard title == proposed else { return }
        proposed = RecordingMerge.shared.defaultTitle(titles: order.map(\.title))
        title = proposed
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
