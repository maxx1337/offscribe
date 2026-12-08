import AVFoundation
import Observation
import Shared
import SwiftUI

/// Plays a recording for reading along. WAV goes straight to AVAudioPlayer; Ogg Opus from Plaud cannot be played
/// by the system, so it is decoded once with the app's reader into a temporary 16 kHz WAV, deleted on `close()`.
@MainActor
@Observable
final class RecordingPlayer {
    private(set) var preparing: String?
    private(set) var ready = false
    private(set) var playing = false
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var error: String?

    private var player: AVAudioPlayer?
    private var temp: URL?
    private var ticker: Task<Void, Never>?
    /// Set by `close()`; an `open()` still decoding cleans up after itself.
    private var closed = false
    /// Only a session this player activated is deactivated again (a phone recording may own it).
    private var activatedSession = false

    nonisolated static var cacheDir: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("wiedergabe", isDirectory: true)
    }

    func open(_ url: URL) async {
        do {
            var playable = url
            if OggOpusFileReader.isOgg(url) {
                preparing = "Bereite Wiedergabe vor …"
                let id = url.deletingLastPathComponent().lastPathComponent
                playable = try await Task.detached(priority: .userInitiated) { try Self.decodeToWav(url, id: id) }.value
                temp = playable
            }
            if closed {
                cleanUpTemp()
                return
            }
            let player = try AVAudioPlayer(contentsOf: playable)
            player.prepareToPlay()
            self.player = player
            duration = player.duration
            preparing = nil
            ready = true
        } catch {
            preparing = nil
            if closed {
                cleanUpTemp()
                return
            }
            self.error = "Wiedergabe nicht möglich: \(UserErrors.describe(error))"
        }
    }

    func toggle() {
        guard let player else { return }
        if player.isPlaying {
            player.pause()
            playing = false
            ticker?.cancel()
        } else {
            do {
                try AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
                try AVAudioSession.sharedInstance().setActive(true)
                activatedSession = true
            } catch {
                self.error = "Wiedergabe gerade nicht möglich: \(UserErrors.describe(error))"
                return
            }
            if player.currentTime >= player.duration - 0.05 { player.currentTime = 0 }
            player.play()
            playing = true
            startTicker()
        }
    }

    func seek(to seconds: Double, play: Bool) {
        guard let player else { return }
        player.currentTime = max(0, min(seconds, player.duration))
        position = player.currentTime
        if play && !player.isPlaying { toggle() }
    }

    func close() {
        closed = true
        ticker?.cancel()
        player?.stop()
        player = nil
        playing = false
        cleanUpTemp()
        if activatedSession {
            activatedSession = false
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    private func cleanUpTemp() {
        if let temp { try? FileManager.default.removeItem(at: temp) }
        temp = nil
    }

    /// Decoded copies left behind when the app ended while playing (call at app start).
    nonisolated static func clearCache() {
        try? FileManager.default.removeItem(at: cacheDir)
    }

    private func startTicker() {
        ticker?.cancel()
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, let player = self.player else { return }
                self.position = player.currentTime
                if !player.isPlaying {
                    self.playing = false
                    if player.currentTime == 0 { self.position = self.duration }
                    return
                }
                try? await Task.sleep(for: .milliseconds(200))
            }
        }
    }

    private nonisolated static func decodeToWav(_ url: URL, id: String) throws -> URL {
        let dir = cacheDir
        // Leftovers of an earlier session (app ended while playing).
        try? FileManager.default.removeItem(at: dir)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let out = dir.appendingPathComponent("\(id).wav")
        let rate = Int32(RecordingFiles.shared.PHONE_SAMPLE_RATE)
        let writer = try WavFileWriter(url: out, sampleRate: rate)
        do {
            try AudioFileReader.read(url, sampleRate: Double(rate)) { samples in try writer.append(samples) }
            try writer.finish()
        } catch {
            try? writer.finish()
            try? FileManager.default.removeItem(at: out)
            throw error
        }
        return out
    }
}

/// One recording: play it and read along. The current piece is highlighted and kept in view while playing;
/// tapping a piece jumps there. `startAtPiece` opens at a piece (e.g. from the search).
struct RecordingDetailView: View {
    let recording: StoredRecording
    let audioURL: URL?
    let review: SpeakerReview?
    let recordingNow: Bool
    /// Nil while the recording is being transcribed (nothing to edit then).
    let editing: RecordingsModel?
    let startAtPiece: Int?

    @State private var player = RecordingPlayer()
    @State private var dragging: Double?
    /// Built once when the screen opens, not on every position update.
    @State private var follower: TranscriptFollower
    @State private var labels: [String?]
    @State private var editMode = false
    @State private var editIndex: Int?
    @State private var editText = ""
    @State private var renaming = false
    @State private var newTitle = ""
    @State private var titleError = false
    @State private var pendingTitleError = false
    @State private var confirmRestore = false
    @State private var choosingExport = false
    @State private var sharedFile: SharedFile?
    @State private var exportError: String?
    @State private var exportBusy = false

    init(recording: StoredRecording, audioURL: URL?, review: SpeakerReview?, recordingNow: Bool, editing: RecordingsModel?,
         startAtPiece: Int? = nil) {
        self.recording = recording
        self.audioURL = audioURL
        self.review = review
        self.recordingNow = recordingNow
        self.editing = editing
        self.startAtPiece = startAtPiece
        let segments = (recording.transcript ?? []).map {
            TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text)
        }
        _follower = State(initialValue: TranscriptFollower(segments: segments))
        let raw = review?.pieceLabels(segments: segments) ?? []
        _labels = State(initialValue: raw.map { $0 as? String })
    }

    /// Formats that make sense for this recording: transcript formats need text, audio a file.
    private var availableExports: [ExportKind] {
        let hasTranscript = recording.transcript?.contains { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } == true
        let hasAudio = audioURL.map { FileManager.default.fileExists(atPath: $0.path) } ?? false
        return ExportKind.allCases.filter { $0.needsTranscript ? hasTranscript : hasAudio }
    }

    /// Only on the user's tap (E-018): write the file, then open the share sheet.
    private func share(_ kind: ExportKind) {
        exportBusy = true
        Task {
            defer { exportBusy = false }
            do {
                sharedFile = SharedFile(url: try await RecordingExport.prepare(recording, review: review, audioURL: audioURL, kind: kind))
            } catch {
                exportError = "Teilen nicht möglich: " + UserErrors.describe(error)
            }
        }
    }

    /// Notes above the player: edit hints, preparation, errors.
    @ViewBuilder private var notices: some View {
        if editMode {
            Text("Tippe auf einen Satz, um ihn zu korrigieren.").font(.caption)
        }
        if recording.edited, editing != nil {
            HStack {
                Text("Von dir korrigiert.").font(.caption)
                Spacer()
                Button("Original wiederherstellen") { confirmRestore = true }.font(.caption)
            }
        }
        if let preparing = player.preparing {
            HStack { ProgressView(); Text(preparing) }
        }
        if let error = player.error {
            Text(error).foregroundStyle(.red)
        }
        if audioURL == nil {
            Text("Audiodatei nicht gefunden.").foregroundStyle(.red)
        }
        if exportBusy {
            HStack { ProgressView(); Text("Datei zum Teilen wird vorbereitet …").font(.caption) }
        }
        if let exportError {
            Text(exportError).foregroundStyle(.red)
        }
    }

    /// Slider, play button and times; a note instead while a phone recording runs.
    @ViewBuilder private var playerControls: some View {
        if recordingNow {
            Text("Während einer Aufnahme ist Abspielen nicht möglich.").font(.callout).foregroundStyle(.secondary)
        } else if player.ready {
            let total = max(player.duration, 0.001)
            Slider(value: Binding(get: { dragging ?? player.position }, set: { dragging = $0 }), in: 0...total) { editing in
                if !editing, let target = dragging {
                    player.seek(to: target, play: player.playing)
                    dragging = nil
                }
            }
            .accessibilityLabel("Position in der Aufnahme")
            HStack {
                Text(TranscriptFormat.shared.timestamp(seconds: dragging ?? player.position)).monospacedDigit()
                Spacer()
                Button(player.playing ? "Pause" : "Abspielen") { player.toggle() }
                    .buttonStyle(.borderedProminent)
                Spacer()
                Text(TranscriptFormat.shared.timestamp(seconds: player.duration)).monospacedDigit()
            }
        }
    }

    @ToolbarContentBuilder private var toolbarItems: some ToolbarContent {
        ToolbarItem(placement: .topBarTrailing) {
            Button {
                exportError = nil
                choosingExport = true
            } label: {
                Label("Teilen", systemImage: "square.and.arrow.up")
            }
            .disabled(editMode || exportBusy || availableExports.isEmpty)
        }
        if editing != nil {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Menu("Bearbeiten") {
                    Button("Titel ändern") {
                        newTitle = recording.title
                        titleError = false
                        renaming = true
                    }
                    if recording.transcript?.isEmpty == false {
                        Button(editMode ? "Korrigieren beenden" : "Text korrigieren") { editMode.toggle() }
                    }
                }
            }
        }
    }

    var body: some View {
        let pieces = recording.transcript ?? []
        let follower = follower
        let current = Int(follower.indexAt(positionSeconds: player.position))
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: 12) {
                notices
                playerControls
                if pieces.isEmpty {
                    Text("Noch kein Transkript. Zum Mitlesen erst transkribieren.").font(.callout)
                }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        ForEach(Array(pieces.enumerated()), id: \.offset) { index, piece in
                            let highlighted = index == current
                            let label = index < labels.count ? labels[index] : nil
                            Button {
                                if editMode {
                                    editText = piece.text
                                    editIndex = index
                                } else {
                                    player.seek(to: follower.seekTarget(index: Int32(index)), play: true)
                                }
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(TranscriptFormat.shared.timestamp(seconds: piece.startSeconds) + (label.map { " · \($0)" } ?? ""))
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                    Text(piece.text)
                                        .font(.body)
                                        .foregroundStyle(.primary)
                                        .multilineTextAlignment(.leading)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(8)
                                .background(highlighted ? Color.accentColor.opacity(0.18) : Color.clear)
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                            }
                            .buttonStyle(.plain)
                            .disabled(!editMode && (!player.ready || recordingNow))
                            .accessibilityAddTraits(highlighted ? .isSelected : [])
                            .id(index)
                        }
                    }
                }
            }
            .padding(.horizontal)
            .onChange(of: current) { _, index in
                if player.playing && index >= 0 { withAnimation { proxy.scrollTo(index, anchor: .center) } }
            }
            .onChange(of: recordingNow) { _, now in if now { player.close() } }
            .onChange(of: editing == nil) { _, locked in
                // Transcription started for this recording: nothing to edit any more.
                if locked {
                    editMode = false
                    editIndex = nil
                    renaming = false
                }
            }
            .onChange(of: renaming) { _, open in
                // Shown only after the title alert has closed (SwiftUI drops an alert presented during another's dismissal).
                if !open && pendingTitleError { pendingTitleError = false; titleError = true }
            }
            .task {
                guard let audioURL, !recordingNow else { return }
                await player.open(audioURL)
                if let start = startAtPiece, start >= 0, start < pieces.count {
                    player.seek(to: follower.seekTarget(index: Int32(start)), play: false)
                    proxy.scrollTo(start, anchor: .top)
                }
            }
        }
        .navigationTitle(recording.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { toolbarItems }
        .modifier(ExportPresenter(choosing: $choosingExport, sharedFile: $sharedFile, kinds: availableExports, onPick: share))
        .alert("Satz korrigieren", isPresented: Binding(get: { editIndex != nil }, set: { if !$0 { editIndex = nil } })) {
            TextField("Text", text: $editText, axis: .vertical)
            Button("Speichern") {
                if let index = editIndex { editing?.editPiece(recording.id, index: index, text: editText) }
                editIndex = nil
            }
            Button("Abbrechen", role: .cancel) { editIndex = nil }
        }
        .alert("Titel der Aufnahme", isPresented: $renaming) {
            TextField("Titel", text: $newTitle)
            Button("Speichern") {
                if editing?.rename(recording.id, title: newTitle) == false { pendingTitleError = true }
            }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("1 bis \(TranscriptEdits.shared.MAX_TITLE_LENGTH) Zeichen.")
        }
        .alert("Titel nicht gespeichert", isPresented: $titleError) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Der Titel muss 1 bis \(TranscriptEdits.shared.MAX_TITLE_LENGTH) Zeichen lang sein.")
        }
        .confirmationDialog("Original wiederherstellen?", isPresented: $confirmRestore, titleVisibility: .visible) {
            Button("Wiederherstellen", role: .destructive) { editing?.restoreOriginal(recording.id) }
        } message: {
            Text("Deine Korrekturen an diesem Transkript gehen verloren.")
        }
        .onDisappear { player.close() }
    }
}

/// Format choice and share sheet (E-018), kept out of the detail view's body for the type checker.
private struct ExportPresenter: ViewModifier {
    @Binding var choosing: Bool
    @Binding var sharedFile: SharedFile?
    let kinds: [ExportKind]
    let onPick: (ExportKind) -> Void

    func body(content: Content) -> some View {
        content
            .confirmationDialog("Teilen", isPresented: $choosing, titleVisibility: .visible) {
                ForEach(kinds) { kind in
                    Button(kind.label) { onPick(kind) }
                }
                Button("Abbrechen", role: .cancel) {}
            } message: {
                Text("Die Datei verlässt Offscribe. Wohin, wählst du im nächsten Schritt; die Ziel-App kann sie behalten. Stimmabdrücke werden nie geteilt.")
            }
            .sheet(item: $sharedFile) { file in
                ShareSheet(url: file.url) { sharedFile = nil }.presentationDetents([.medium, .large])
            }
    }
}
