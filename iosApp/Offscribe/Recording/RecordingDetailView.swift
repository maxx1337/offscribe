import AVFoundation
import Observation
import Shared
import SwiftUI
import UIKit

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
    /// Loudness over time for the waveform; nil until computed after opening (or if that failed).
    private(set) var waveform: Waveform?
    /// Playback speed, one of `PlaybackSpeed.steps`.
    private(set) var speed: Double = 1.0

    private var player: AVAudioPlayer?
    private var temp: URL?
    private var ticker: Task<Void, Never>?
    /// Reads the waveform levels; cancelled by `close()`.
    private var levelsTask: Task<[Float]?, Never>?
    /// Set by `close()`; an `open()` still decoding cleans up after itself.
    private var closed = false
    /// Only a session this player activated is deactivated again (a phone recording may own it).
    private var activatedSession = false

    nonisolated static var cacheDir: URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("wiedergabe", isDirectory: true)
    }

    func open(_ url: URL) async {
        // Without the audio file (Plaud original not decrypted yet) AVAudioPlayer only says "OSStatus 2003334207".
        guard FileManager.default.fileExists(atPath: url.path) else {
            let original = url.deletingLastPathComponent().appendingPathComponent(RecordingFiles.shared.PLAUD_ORIGINAL)
            error = FileManager.default.fileExists(atPath: original.path) ? UserMessages.shared.AUDIO_NOT_READY : UserMessages.shared.AUDIO_MISSING
            return
        }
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
            player.enableRate = true
            player.prepareToPlay()
            self.player = player
            duration = player.duration
            preparing = nil
            ready = true
            // The player works already; the waveform follows without holding up `open()` (e.g. the seek to a search
            // hit). Without it the bar stays flat but seeking still works.
            let reading = Task.detached(priority: .utility) { Self.readLevels(playable) }
            levelsTask = reading
            Task { [weak self] in
                let levels = await reading.value
                guard let self, !self.closed, let levels else { return }
                self.waveform = Waveform(binsPerSecond: Int32(Waveform.companion.DEFAULT_BINS_PER_SECOND), levels: Self.kotlinFloats(levels))
            }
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
            player.rate = Float(speed)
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

    /// Jumps `delta` seconds forward (or back, if negative), kept inside the recording.
    func skip(by delta: Double) {
        guard let player else { return }
        seek(to: player.currentTime + delta, play: false)
    }

    /// Switches to the next of `PlaybackSpeed.steps`; takes effect at once while playing.
    func cycleSpeed() {
        speed = PlaybackSpeed.shared.next(current: speed)
        player?.rate = Float(speed)
    }

    func close() {
        closed = true
        levelsTask?.cancel()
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
                // Often enough for the word highlight (words last ~0.2–0.5 s).
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
    }

    private static func kotlinFloats(_ values: [Float]) -> KotlinFloatArray {
        let array = KotlinFloatArray(size: Int32(values.count))
        for (i, v) in values.enumerated() { array.set(index: Int32(i), value: v) }
        return array
    }

    /// RMS level per bin of 1/`DEFAULT_BINS_PER_SECOND` s (same as the shared `WaveformBuilder`), read from the
    /// playable file in pieces; nil if the file cannot be read.
    private nonisolated static func readLevels(_ url: URL) -> [Float]? {
        let rate = 16_000
        let perBin = rate / Int(Waveform.companion.DEFAULT_BINS_PER_SECOND)
        var levels: [Float] = []
        var sum: Double = 0
        var inBin = 0
        do {
            try AudioFileReader.read(url, sampleRate: Double(rate)) { samples in
                if Task.isCancelled { throw CancellationError() }
                for s in samples {
                    sum += Double(s) * Double(s)
                    inBin += 1
                    if inBin == perBin {
                        levels.append(Float(min((sum / Double(inBin)).squareRoot(), 1)))
                        sum = 0
                        inBin = 0
                    }
                }
            }
        } catch {
            return nil
        }
        if inBin * 4 >= perBin { levels.append(Float(min((sum / Double(inBin)).squareRoot(), 1))) }
        return levels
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
    /// The recording as it was when the screen opened; `recording` reads the model's current state.
    private let opened: StoredRecording
    let audioURL: URL?
    /// Transcribe, speakers, copy, delete.
    let model: RecordingsModel
    let onOpenModelSetup: () -> Void
    let startAtPiece: Int?

    @Environment(\.dismiss) private var dismiss
    @State private var showSpeakers = false
    @State private var speakerEdit: SpeakerEdit?
    @State private var confirmDelete = false
    @State private var confirmSplit = false
    @State private var showParts = false
    @State private var confirmRetranscribe = false

    @State private var player = RecordingPlayer()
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
    /// The transcript is scrolled to its end: new live text keeps the end in view.
    @State private var followsEnd = true
    /// The transcript is scrolled to its end right now (from the scroll geometry).
    @State private var atEnd = true

    init(recording: StoredRecording, audioURL: URL?, model: RecordingsModel, onOpenModelSetup: @escaping () -> Void,
         startAtPiece: Int? = nil) {
        opened = recording
        self.audioURL = audioURL
        self.model = model
        self.onOpenModelSetup = onOpenModelSetup
        self.startAtPiece = startAtPiece
        // Opened while it is being transcribed: the live text, without the old speakers' labels (see `rebuild`).
        let live = model.transcribingId == recording.id
        let segments = Self.segments(live ? model.partial : (recording.transcript ?? []))
        _follower = State(initialValue: TranscriptFollower(segments: segments))

        let raw = live ? [] : (model.reviews[recording.id]?.pieceLabels(segments: segments) ?? [])
        _labels = State(initialValue: raw.map { $0 as? String })
    }

    // Read from the model in this view's body, so the screen follows every reload (transcript saved, speaker
    // confirmed). The navigation destination that builds this view is not re-run on model changes, so values
    // handed in there stay as they were when the screen opened.

    /// The current state of the recording; the opened one until it shows up in the list.
    private var recording: StoredRecording { model.recordings.first { $0.id == opened.id } ?? opened }

    /// Speakers with names and suggestions, rebuilt by the model after each change.
    private var review: SpeakerReview? { model.reviews[opened.id] }

    private var recordingNow: Bool { model.recorder.isRecording }

    /// Nil while the recording is being transcribed (nothing to edit then).
    private var editing: RecordingsModel? { transcribing ? nil : model }

    /// Formats that make sense for this recording: transcript formats need text, audio a file.
    private var availableExports: [ExportKind] {
        // During a new transcription the stored text is about to be replaced: only the audio can be shared then.
        let hasTranscript = !transcribing && recording.transcript?.contains { !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } == true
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

    private var transcribing: Bool { model.transcribingId == recording.id }

    /// While transcribing, the pieces recognized so far (the list only shows the progress); otherwise the stored transcript.
    private var shownPieces: [TranscriptPiece] { transcribing ? model.partial : (recording.transcript ?? []) }

    private static func segments(_ pieces: [TranscriptPiece]) -> [TranscriptSegment] {
        pieces.map { $0.segment }
    }

    /// Follower and speaker labels for the pieces now shown (live text, or the new transcript once it is saved).
    private func rebuild(_ pieces: [TranscriptPiece]) {
        let segments = Self.segments(pieces)
        follower = TranscriptFollower(segments: segments)
        // The stored speakers belong to the stored transcript: no labels on the growing one.
        labels = transcribing ? [] : (review?.pieceLabels(segments: segments) ?? []).map { $0 as? String }
    }

    /// Transcribing makes sense when the audio is there and nothing else uses the recognizer or the microphone.
    private var canTranscribe: Bool {
        recording.audioReady && model.modelReady == true && !model.isTranscribing && !model.recorder.isRecording
    }

    private func transcribe() {
        if recording.edited { confirmRetranscribe = true } else { model.transcribe(recording.id) }
    }

    /// Date, length, source, status; progress of a running transcription; what is missing to transcribe.
    @ViewBuilder private var header: some View {
        if let error = model.error {
            NoticeBanner(text: error, onDismiss: { model.error = nil })
        } else if let info = model.info {
            NoticeBanner(text: info, isError: false, onDismiss: { model.info = nil })
        }
        Text(RecordingText.meta(recording, transcribing: transcribing))
            .font(.caption)
            .foregroundStyle(.secondary)
            .accessibilityLabel(RecordingText.spoken(RecordingText.meta(recording, transcribing: transcribing)))
        if transcribing {
            HStack(spacing: 12) {
                TranscriptionProgressView(stage: model.stage, progress: model.progress)
                Button("Abbrechen", role: .cancel) { model.cancelTranscription() }
                    .buttonStyle(.bordered)
            }
            if let note = model.backgroundNote {
                Text(note).font(.caption).foregroundStyle(.warningText)
            }
        }
        if !transcribing, let note = recording.transcriptionNote {
            Text(note).font(.caption).foregroundStyle(.errorText)
        }
        if recording.transcript == nil && !transcribing {
            if model.modelReady == false {
                HStack {
                    Text("Zum Transkribieren fehlt das Sprachmodell.").font(.callout)
                    Spacer()
                    Button("Einrichten", action: onOpenModelSetup)
                }
            } else if recording.audioReady {
                Button("Transkribieren", action: transcribe).disabled(!canTranscribe)
            }
        }
        if !transcribing, let speakerError = model.speakerErrors[recording.id] {
            Text("Sprecher: \(speakerError)").font(.caption).foregroundStyle(.secondary)
        }
        if !transcribing, let review, !review.rows().isEmpty {
            let rows = review.rows()
            let open = rows.filter { $0.confirmedName == nil }.count
            Button("Sprecher (\(rows.count))" + (open > 0 ? " · \(open) offen" : "")) { showSpeakers = true }
                .buttonStyle(.bordered)
        }
        if !recording.parts.isEmpty {
            Button("Teile (\(recording.parts.count))") { showParts = true }
                .buttonStyle(.bordered)
                .accessibilityHint("Zeigt die verbundenen Aufnahmen")
                .sheet(isPresented: $showParts) { partsSheet }
        }
    }

    /// The parts of a joined recording (E-033): tap to play from there, or split the recording again.
    private var partsSheet: some View {
        let parts = recording.parts
        let current = player.ready && player.playing
            ? RecordingMerge.shared.partAt(
                parts: parts.map { RecordingPart(id: $0.id, offsetSeconds: $0.offsetSeconds, durationSeconds: $0.durationSeconds) },
                seconds: player.position
            )?.intValue
            : nil
        return NavigationStack {
            List {
                Section {
                    ForEach(Array(parts.enumerated()), id: \.element.id) { index, part in
                        Button {
                            player.seek(to: part.offsetSeconds, play: true)
                            showParts = false
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(index + 1). \(part.title ?? "Aufnahme fehlt")")
                                    .foregroundStyle(.primary)
                                let range = "\(TranscriptFormat.shared.timestamp(seconds: part.offsetSeconds)) – " +
                                    TranscriptFormat.shared.timestamp(seconds: part.endSeconds)
                                Text(range + (part.startedAt.map { " · aufgenommen \($0.formatted(date: .numeric, time: .shortened))" } ?? ""))
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                        .disabled(!player.ready || recordingNow)
                        .listRowBackground(index == current ? Color.accentColor.opacity(0.15) : nil)
                        .accessibilityAddTraits(index == current ? .isSelected : [])
                        .accessibilityHint("Ab hier abspielen")
                    }
                } footer: {
                    Text("Diese Aufnahme ist aus \(parts.count) Aufnahmen verbunden. Die einzelnen bleiben erhalten.")
                }
                if !transcribing {
                    Section {
                        Button("In Teile trennen", systemImage: "arrow.triangle.branch") {
                            showParts = false
                            confirmSplit = true
                        }
                    }
                }
            }
            .navigationTitle("Teile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { showParts = false } }
            }
        }
        .presentationDetents([.medium, .large])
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
                Button("Original wiederherstellen") { confirmRestore = true }
                    .font(.caption)
                    .confirmationDialog("Original wiederherstellen?", isPresented: $confirmRestore, titleVisibility: .visible) {
                        Button("Wiederherstellen", role: .destructive) { editing?.restoreOriginal(recording.id) }
                    } message: {
                        Text("Deine Korrekturen an diesem Transkript gehen verloren.")
                    }
            }
        }
        if let preparing = player.preparing {
            HStack { ProgressView(); Text(preparing) }
        }
        if let error = player.error {
            NoticeBanner(text: error)
        }
        if audioURL == nil {
            NoticeBanner(text: "Audiodatei nicht gefunden.")
        }
        if exportBusy {
            HStack { ProgressView(); Text("Datei zum Teilen wird vorbereitet …").font(.caption) }
        }
        if let exportError {
            NoticeBanner(text: exportError, onDismiss: { self.exportError = nil })
        }
    }

    /// Waveform player; a note instead while a phone recording runs.
    @ViewBuilder private func playerControls(current: Int) -> some View {
        if recordingNow {
            Text("Während einer Aufnahme ist Abspielen nicht möglich.").font(.callout).foregroundStyle(.secondary)
        } else if player.ready {
            WaveformPlayerView(player: player, segments: Self.segments(shownPieces), currentPiece: current,
                               marks: recording.marksMillis.map { Double($0) / 1000 })
        }
        if !recording.marksMillis.isEmpty {
            // Marks set on the recorder: tap to play from there (also without a transcript).
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    Text("Markierungen:").font(.caption).foregroundStyle(.secondary)
                    ForEach(recording.marksMillis, id: \.self) { mark in
                        let time = TranscriptFormat.shared.timestamp(seconds: Double(mark) / 1000)
                        Button("⚑ \(time)") { player.seek(to: Double(mark) / 1000, play: true) }
                            .font(.callout)
                            .tint(.warningText)
                            .disabled(!player.ready || recordingNow)
                            .accessibilityLabel("Markierung bei \(time) abspielen")
                    }
                }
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
            .confirmationDialog("Teilen", isPresented: $choosingExport, titleVisibility: .visible) {
                ForEach(availableExports) { kind in
                    Button(kind.label) { share(kind) }
                }
                Button("Abbrechen", role: .cancel) {}
            } message: {
                Text("Die Datei verlässt Offscribe. Wohin, wählst du im nächsten Schritt; die Ziel-App kann sie behalten. Stimmabdrücke werden nie geteilt.")
            }
        }
        ToolbarItem(placement: .topBarTrailing) {
            Menu {
                if editing != nil {
                    Button("Titel ändern", systemImage: "pencil") {
                        newTitle = recording.title
                        titleError = false
                        renaming = true
                    }
                    if recording.transcript?.isEmpty == false {
                        Button(editMode ? "Korrigieren beenden" : "Text korrigieren", systemImage: "text.cursor") { editMode.toggle() }
                    }
                }
                if !transcribing, let transcript = recording.transcript, !transcript.isEmpty {
                    // The clipboard stays on the phone; the user decides where to paste it.
                    Button("Text kopieren", systemImage: "doc.on.doc") { UIPasteboard.general.string = transcriptText(transcript) }
                }
                if !transcribing && recording.audioReady {
                    Button(recording.transcript == nil ? "Transkribieren" : "Neu transkribieren", systemImage: "waveform") { transcribe() }
                        .disabled(!canTranscribe)
                }
                if !transcribing && !recording.parts.isEmpty {
                    Button("In Teile trennen", systemImage: "arrow.triangle.branch") { confirmSplit = true }
                }
                if !transcribing {
                    Button("Löschen", systemImage: "trash", role: .destructive) { confirmDelete = true }
                }
            } label: {
                Label("Weitere Aktionen", systemImage: "ellipsis.circle")
            }
            // Attached to the button so iOS shows the question as a popover at the "…" menu, not over the player.
            .confirmationDialog("Neu transkribieren?", isPresented: $confirmRetranscribe, titleVisibility: .visible) {
                Button("Neu transkribieren", role: .destructive) { model.transcribe(recording.id) }
            } message: {
                Text("Du hast dieses Transkript korrigiert. Ein neues Transkript ersetzt deine Korrekturen und die Originalfassung.")
            }
            .confirmationDialog(recording.parts.isEmpty ? "Aufnahme löschen?" : "Verbundene Aufnahme löschen?",
                                isPresented: $confirmDelete, titleVisibility: .visible) {
                if recording.parts.isEmpty {
                    Button("Löschen", role: .destructive) {
                        model.delete(recording.id)
                        dismiss()
                    }
                } else {
                    // A joined recording: delete it with its parts, or only split it, so nothing is lost by mistake.
                    Button("Alle \(recording.parts.count) löschen", role: .destructive) {
                        model.deleteWithParts(recording.id)
                        dismiss()
                    }
                    Button("Nur trennen") {
                        model.split(recording.id)
                        dismiss()
                    }
                }
            } message: {
                if recording.parts.isEmpty {
                    Text("Audio, Transkript und Sprecher der Aufnahme werden von diesem iPhone gelöscht. Das lässt sich nicht rückgängig machen.")
                } else {
                    Text("Damit werden auch die \(recording.parts.count) einzelnen Aufnahmen mit Audio, Transkript und Sprechern von diesem iPhone gelöscht. Das lässt sich nicht rückgängig machen. Möchtest du die einzelnen behalten, trenne die Aufnahme stattdessen.")
                }
            }
            .confirmationDialog("In \(recording.parts.count) Aufnahmen trennen?", isPresented: $confirmSplit, titleVisibility: .visible) {
                Button("Trennen") {
                    model.split(recording.id)
                    dismiss()
                }
            } message: {
                Text("Die verbundene Aufnahme wird entfernt, die einzelnen Aufnahmen erscheinen wieder in der Liste. Deine Korrekturen und Sprecher-Namen werden in die Teile übernommen.")
            }
        }
    }

    /// Transcript with a speaker label per piece when speakers were recognized (E-015).
    private func transcriptText(_ transcript: [TranscriptPiece]) -> String {
        guard let review else { return TranscriptPieces.withTimestamps(transcript) }
        return review.format(segments: transcript.map {
            $0.segment
        })
    }

    /// The sentences, tappable to play from there (or to correct them); follows new live text at the end.
    private func transcriptList(_ pieces: [TranscriptPiece], current: Int) -> some View {
        let marked = Set(PlaudMarks.shared.markedPieces(segments: Self.segments(pieces),
                                                         marksMillis: recording.marksMillis.map { KotlinLong(value: $0) })
            .map { $0.intValue })
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 2) {
                ForEach(Array(pieces.enumerated()), id: \.offset) { index, piece in
                    // The word being spoken stands out inside the highlighted piece (karaoke-style reading along).
                    let word = index == current && !editMode
                        ? Int(follower.wordIndexAt(index: Int32(index), positionSeconds: player.position)) : -1
                    pieceRow(index: index, piece: piece, highlighted: index == current, word: word, marked: marked.contains(index))
                }
            }
        }
        .onScrollGeometryChange(for: Bool.self) { geometry in
            geometry.contentOffset.y + geometry.containerSize.height >= geometry.contentSize.height - 80
        } action: { _, end in
            atEnd = end
        }
        // Only the user's own scrolling decides whether new text is followed, not the growing content.
        .onScrollPhaseChange { old, new in
            if new == .interacting { followsEnd = false }
            if new == .idle, old == .interacting || old == .decelerating { followsEnd = atEnd }
        }
    }

    /// `text` with word `word` of the follower's piece `index` on an accent fill (contrast as `FilledButtonStyle`).
    private func highlightedText(_ text: String, index: Int, word: Int) -> AttributedString {
        // word is -1 when no word is being spoken: then words is empty and must not be indexed (crash 2026-12-16).
        guard word >= 0 else { return AttributedString(text) }
        let words = follower.words(index: Int32(index))
        guard word < words.count else { return AttributedString(text) }
        // Kotlin positions count UTF-16 units, like NSString. Clamp and order them: the text may have been edited.
        let length = text.utf16.count
        let start = max(0, min(Int(words[word].start), length))
        let end = max(start, min(Int(words[word].end), length))
        // Round to character boundaries, so a position inside an emoji or umlaut pair cannot split it.
        func boundary(_ offset: Int) -> String.Index {
            offset >= length ? text.endIndex
                : text.rangeOfComposedCharacterSequence(at: String.Index(utf16Offset: offset, in: text)).lowerBound
        }
        let a = boundary(start)
        let b = max(a, boundary(end))
        var marked = AttributedString(String(text[a..<b]))
        marked.backgroundColor = Color.accentColor
        marked.foregroundColor = Color.labelOnAccent
        return AttributedString(String(text[..<a])) + marked + AttributedString(String(text[b...]))
    }

    private func pieceRow(index: Int, piece: TranscriptPiece, highlighted: Bool, word: Int, marked: Bool) -> some View {
        let label: String? = index < labels.count ? labels[index] : nil
        let time = TranscriptFormat.shared.timestamp(seconds: piece.startSeconds) + (label.map { " · \($0)" } ?? "")
        return Button {
            if editMode {
                editText = piece.text
                editIndex = index
            } else {
                player.seek(to: follower.seekTarget(index: Int32(index)), play: true)
            }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(time)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    if marked {
                        Text("⚑ Markierung").font(.caption).foregroundStyle(.warningText)
                    }
                }
                Text(highlightedText(piece.text, index: index, word: word))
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
        .accessibilityValue(marked ? "markiert" : "")
        .accessibilityHint(editMode ? "Satz korrigieren" : "Ab hier abspielen")
        .id(index)
    }

    var body: some View {
        let pieces = shownPieces
        let follower = follower
        // Live text: a sentence is marked only while playing (the start of the audio is not "current" then).
        let current = transcribing && !player.playing ? -1 : Int(follower.indexAt(positionSeconds: player.position))
        ScrollViewReader { proxy in
            VStack(alignment: .leading, spacing: 12) {
                header
                notices
                playerControls(current: current)
                if pieces.isEmpty {
                    if transcribing {
                        Text("Der Text erscheint hier, sobald die ersten Sätze erkannt sind.").font(.callout).foregroundStyle(.secondary)
                    } else {
                        Text("Noch kein Transkript. Zum Mitlesen erst transkribieren.").font(.callout)
                    }
                }
                transcriptList(pieces, current: current)
            }
            .padding(.horizontal)
            .onChange(of: pieces) { _, new in
                rebuild(new)
                // New live text keeps the end in view, unless the user scrolled up to read or is listening.
                if transcribing, followsEnd, !player.playing, !new.isEmpty {
                    withAnimation { proxy.scrollTo(new.count - 1, anchor: .bottom) }
                }
            }
            // A new review (speaker named or confirmed) after each reload: labels anew.
            .onChange(of: review.map(ObjectIdentifier.init)) { _, _ in rebuild(shownPieces) }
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
        .modifier(ExportPresenter(sharedFile: $sharedFile))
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
        .onDisappear { player.close() }
        .modifier(RecordingManagementPresenter(recording: recording, review: review, model: model,
                                               showSpeakers: $showSpeakers, speakerEdit: $speakerEdit))
    }
}

/// Speakers sheet and naming a speaker; kept out of the detail view's body for the type checker.
private struct RecordingManagementPresenter: ViewModifier {
    let recording: StoredRecording
    let review: SpeakerReview?
    let model: RecordingsModel
    @Binding var showSpeakers: Bool
    @Binding var speakerEdit: SpeakerEdit?

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $showSpeakers) {
                NavigationStack {
                    List {
                        if let review {
                            ForEach(review.rows(), id: \.index) { row in
                                speakerRow(row)
                            }
                        }
                    }
                    .navigationTitle("Sprecher")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) { Button("Fertig") { showSpeakers = false } }
                        if let data = review?.data, data.canReduce {
                            ToolbarItem(placement: .cancellationAction) { speakerCountMenu(data.speakers.count) }
                        }
                    }
                    .sheet(item: $speakerEdit) { edit in
                        AssignSpeakerSheet(
                            row: edit.row,
                            people: model.speakerDb?.speakers ?? [],
                            onPick: { personId in
                                model.assignSpeaker(edit.recordingId, index: Int(edit.row.index), personId: personId)
                            },
                            onNew: { name, consentNote in
                                model.assignNewSpeaker(edit.recordingId, index: Int(edit.row.index), name: name, consentNote: consentNote)
                            },
                            onUnassign: { model.unassignSpeaker(edit.recordingId, index: Int(edit.row.index)) },
                            others: (review?.rows() ?? []).filter { other in
                                other.index != edit.row.index && review?.data.canMerge(a: edit.row.index, b: other.index) == true
                            },
                            onMerge: { other in
                                model.mergeSpeakers(edit.recordingId, Int(edit.row.index), Int(other.index))
                            }
                        )
                    }
                }
                .presentationDetents([.medium, .large])
            }
    }

    /// "Wie viele Personen sprechen?": the recognition sometimes splits one voice (room, distance); the most similar
    /// speakers are joined until the chosen number is left. Transcribing again restores the automatic result.
    private func speakerCountMenu(_ count: Int) -> some View {
        Menu("Zu viele?") {
            Section("Wie viele Personen sprechen?") {
                ForEach(Array(1..<count), id: \.self) { n in
                    Button(n == 1 ? "1 Person" : "\(n) Personen") { model.limitSpeakers(recording.id, to: n) }
                }
            }
        }
    }

    private func speakerRow(_ row: SpeakerRow) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("\(row.key)\(row.confirmedName.map { " · \($0)" } ?? "") · \(Int(row.speechSeconds)) s")
                    .font(.callout)
                Text(row.status).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if let suggested = row.suggestedPersonId {
                Button("Bestätigen") {
                    model.assignSpeaker(recording.id, index: Int(row.index), personId: suggested.int64Value)
                }
            }
            Button(row.confirmedName != nil || row.suggestedPersonId != nil ? "Ändern" : "Benennen") {
                speakerEdit = SpeakerEdit(recordingId: recording.id, row: row)
            }
        }
        .buttonStyle(.borderless)
    }
}

/// Share sheet (E-018); the format choice sits at the share button.
private struct ExportPresenter: ViewModifier {
    @Binding var sharedFile: SharedFile?

    func body(content: Content) -> some View {
        content
            .sheet(item: $sharedFile) { file in
                ShareSheet(url: file.url) { sharedFile = nil }.presentationDetents([.medium, .large])
            }
    }
}
