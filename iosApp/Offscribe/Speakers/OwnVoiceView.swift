import AVFoundation
import Foundation
import Observation
import Shared
import SwiftUI

/// Records about half a minute of the user reading a text, finds the voice with the same speaker models as for
/// recordings, and saves it as the own voice (shared `OwnVoice`, E-028). The audio stays in memory and is dropped.
@MainActor
@Observable
final class OwnVoiceModel {
    enum Step: Equatable {
        case intro
        case recording
        case processing
        case done(name: String)
        case failed(String)
    }

    private(set) var step: Step = .intro
    private(set) var seconds: Double = 0
    private(set) var levelDb: Double = AudioLevel.shared.FLOOR_DB
    private(set) var own: SpeakerProfile?
    private(set) var people: [SpeakerProfile] = []
    /// Why the stored speaker database cannot be used; then nothing can be saved.
    private(set) var databaseNote: String?
    var info: String?

    private var capture: MicrophoneCapture?
    private var collector: SampleCollector?
    private var work: Task<Void, Never>?
    /// Set when the user leaves or cancels: an evaluation that is still running then saves nothing.
    private var cancelFlag: CancelFlag?
    private var interruptionObserver: NSObjectProtocol?

    func refresh() {
        let (db, note) = SpeakerStore.load()
        own = db.ownSpeaker
        people = db.speakers
        databaseNote = note
    }

    /// `personId`: an existing person the user picked as themselves, or nil for a new one named `name`.
    func start(name: String, personId: Int64?, phoneRecording: Bool) async {
        guard step != .recording, step != .processing else { return }
        guard !phoneRecording else {
            step = .failed("Gerade läuft eine Aufnahme. Stoppe sie zuerst, dann kannst du deine Stimme einsprechen.")
            return
        }
        guard await AVAudioApplication.requestRecordPermission() else {
            step = .failed("Kein Zugriff aufs Mikrofon. Erlauben unter Einstellungen › Apps › Offscribe › Mikrofon.")
            return
        }
        guard capture == nil else { return }
        let rate = Int(DiarizationSettings.shared.SAMPLE_RATE)
        let collector = SampleCollector(sampleRate: rate, maxSeconds: Int(OwnVoice.shared.MAX_RECORDING_SECONDS))
        let capture = MicrophoneCapture()
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            try capture.start(sink: collector) { @Sendable update in
                Task { @MainActor [weak self] in self?.apply(update) }
            }
        } catch {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            step = .failed("Das Mikrofon ließ sich nicht starten: \(UserErrors.describe(error))")
            return
        }
        self.capture = capture
        self.collector = collector
        self.pendingName = name
        self.pendingPerson = personId
        seconds = 0
        info = nil
        step = .recording
        observeInterruptions()
    }

    private var pendingName = ""
    private var pendingPerson: Int64?

    /// "Fertig": stops the microphone and evaluates the audio.
    func finish() {
        guard step == .recording, let samples = stopCapture() else { return }
        step = .processing
        let name = pendingName
        let person = pendingPerson
        let flag = CancelFlag()
        cancelFlag = flag
        work = Task { [weak self] in
            let outcome = await Task.detached(priority: .userInitiated) { () -> Result<String, OwnVoiceError> in
                Self.evaluate(samples: samples, name: name, personId: person, cancelled: flag)
            }.value
            guard let self, !Task.isCancelled, !flag.isSet, self.step == .processing else { return }
            switch outcome {
            case .success(let saved): self.step = .done(name: saved)
            case .failure(let error): self.step = .failed(error.message)
            }
            self.refresh()
        }
    }

    /// Stops and forgets the recording (also when the screen closes).
    func cancel() {
        _ = stopCapture()
        cancelFlag?.set()
        cancelFlag = nil
        work?.cancel()
        work = nil
        step = .intro
    }

    /// Back to the start after a result or an error; never while recording or evaluating.
    func backToIntro() {
        if step != .recording && step != .processing { step = .intro }
        refresh()
    }

    func remove() {
        do {
            try SpeakerStore.update { db in try OwnVoice.shared.remove(db: db, nowMillis: SpeakerStore.nowMillis()) }
            info = "Deine Stimme ist gelöscht. Dein Name bleibt in den Transkripten."
        } catch {
            step = .failed(Self.describe(error))
        }
        refresh()
    }

    private func apply(_ update: MicrophoneCapture.Update) {
        guard step == .recording else { return }
        seconds = update.seconds
        levelDb = update.levelDb
        if seconds >= Double(OwnVoice.shared.MAX_RECORDING_SECONDS) { finish() }
    }

    /// The recorded samples, or nil if nothing was running.
    private func stopCapture() -> [Float]? {
        guard let capture, let collector else { return nil }
        self.capture = nil
        self.collector = nil
        stopObservingInterruptions()
        _ = try? capture.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        levelDb = AudioLevel.shared.FLOOR_DB
        return collector.samples
    }

    /// A phone call takes the microphone: start over, nothing is kept.
    private func observeInterruptions() {
        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { @Sendable note in
            let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            guard raw == AVAudioSession.InterruptionType.began.rawValue else { return }
            Task { @MainActor [weak self] in
                guard let self, self.step == .recording else { return }
                self.cancel()
                self.step = .failed("Unterbrochen (z. B. durch einen Anruf). Versuch es bitte noch einmal.")
            }
        }
    }

    private func stopObservingInterruptions() {
        if let interruptionObserver { NotificationCenter.default.removeObserver(interruptionObserver) }
        interruptionObserver = nil
    }

    struct OwnVoiceError: Error, Sendable {
        let message: String
    }

    /// Off the main actor: speaker models, diarization, check, saving. Only Sendable values go in and out.
    nonisolated private static func evaluate(
        samples: [Float], name: String, personId: Int64?, cancelled: CancelFlag
    ) -> Result<String, OwnVoiceError> {
        do {
            let diarizer = try SpeakerDiarizer(paths: try SpeakerModels.locate())
            let speakers = RecordingSpeakers()
            try speakers.add(chunk: diarizer.diarize(samples, offsetSeconds: 0))
            let check = OwnVoice.shared.check(diarization: speakers.result())
            if let problem = OwnVoice.shared.problem(check: check) { return .failure(OwnVoiceError(message: problem)) }
            guard let ok = check as? OwnVoiceCheckOk else { return .failure(OwnVoiceError(message: "Die Stimme ließ sich nicht auswerten.")) }
            let saved: String? = try SpeakerStore.update { db in
                // Checked under the store's lock: once the user left the screen, nothing is saved.
                if cancelled.isSet { return nil }
                return try OwnVoice.shared.enroll(
                    db: db, speakerId: personId.map { KotlinLong(value: $0) }, name: name,
                    cluster: ok.cluster, nowMillis: SpeakerStore.nowMillis()
                ).name
            }
            guard let saved else { return .failure(OwnVoiceError(message: "Abgebrochen.")) }
            return .success(saved)
        } catch {
            return .failure(OwnVoiceError(message: describe(error)))
        }
    }

    /// Our own errors (speaker store, models) are already worded for the user.
    nonisolated private static func describe(_ error: Error) -> String {
        if let own = error as? SpeakerStoreError { return own.message }
        return UserErrors.describe(error)
    }
}

/// A flag one side sets and the other reads, across threads.
final class CancelFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var value = false

    var isSet: Bool {
        lock.lock()
        defer { lock.unlock() }
        return value
    }

    func set() {
        lock.lock()
        value = true
        lock.unlock()
    }
}

/// "Meine Stimme" (E-028): read a short text aloud once, and Offscribe recognizes the user in recordings.
/// Opens from the speakers tab and from the settings.
struct OwnVoiceView: View {
    let model: OwnVoiceModel
    /// True while a phone recording runs: the microphone is busy.
    var phoneRecording = false

    @Environment(\.dismiss) private var dismiss
    @State private var redo = false
    @State private var name: String?
    /// .current: the current own person (if any); .new: a new person; .person(id): picked below the name.
    @State private var pick: Pick = .current
    @State private var confirmRemove = false

    enum Pick: Equatable { case current, new, person(Int64) }

    private var selectedId: Int64? {
        switch pick {
        case .current: return model.own?.id
        case .new: return nil
        case .person(let id): return id
        }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                switch model.step {
                case .intro:
                    if let info = model.info {
                        Text(info).font(.callout).padding(12)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(.green.opacity(0.15), in: RoundedRectangle(cornerRadius: 12))
                    }
                    if let own = model.own, !redo {
                        overview(own)
                    } else {
                        intro
                    }
                case .recording:
                    recording
                case .processing:
                    VStack(spacing: 16) {
                        ProgressView().controlSize(.large)
                        Text("Einen Moment, deine Stimme wird ausgewertet …")
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 48)
                case .done(let saved):
                    done(saved)
                case .failed(let message):
                    failed(message)
                }
            }
            .padding()
        }
        .navigationTitle("Meine Stimme")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { model.backToIntro() }
        // Leaving the screen stops a running recording; the audio is never kept.
        .onDisappear { model.cancel() }
        .confirmationDialog("Deine Stimme löschen?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) {
                redo = false
                model.remove()
            }
        } message: {
            Text("Offscribe erkennt dich dann nicht mehr von selbst. Dein Name bleibt in den Transkripten, in denen du schon bestätigt bist.")
        }
    }

    private func heading(_ text: String) -> some View {
        Text(text).font(.title2.bold()).accessibilityAddTraits(.isHeader)
    }

    private func overview(_ own: SpeakerProfile) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            heading(own.voicePrint != nil ? "Deine Stimme ist eingerichtet" : "Deine Stimme fehlt noch")
            Text(OwnVoice.shared.status(own: own, formatDate: Self.formatDate))
            Text("In Aufnahmen steht dein Name, sobald Offscribe deine Stimme sicher erkennt. Stimmt etwas nicht, " +
                 "änderst du es in der Aufnahme unter „Sprecher“.")
                .font(.callout)
            privacyNote
            Button {
                redo = true
            } label: {
                Label("Neu einsprechen", systemImage: "mic.fill").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).controlSize(.large)
            .disabled(model.databaseNote != nil)
            Button("Stimme löschen", role: .destructive) { confirmRemove = true }
                .frame(maxWidth: .infinity)
                .disabled(model.databaseNote != nil)
        }
    }

    private var intro: some View {
        let shownName = name ?? model.own?.name ?? ""
        let trimmed = shownName.trimmingCharacters(in: .whitespacesAndNewlines)
        let valid = !trimmed.isEmpty && trimmed.count <= Int(SpeakerDatabase.companion.MAX_NAME_LENGTH) && model.databaseNote == nil
        return VStack(alignment: .leading, spacing: 16) {
            heading("Damit Offscribe dich erkennt")
            VStack(alignment: .leading, spacing: 10) {
                numbered(1, "Du liest einen kurzen Text vor. Das dauert etwa 30 Sekunden.")
                numbered(2, "Offscribe merkt sich, wie deine Stimme klingt.")
                numbered(3, "In deinen Aufnahmen steht dann von selbst dein Name, auch in denen, die du schon hast.")
            }
            privacyNote
            TextField("Dein Name", text: Binding(get: { shownName }, set: { name = $0 }))
                .textContentType(.name)
                .textFieldStyle(.roundedBorder)
            if !model.people.isEmpty {
                Text("Hast du dich schon in einer Aufnahme benannt? Dann tippe auf deinen Namen, damit es eine Person bleibt:")
                    .font(.callout)
                FlowChips(people: model.people, selected: selectedId) { p in
                    // Tapping the picked name again means "I am someone new".
                    if selectedId == p.id {
                        pick = .new
                    } else {
                        pick = .person(p.id)
                        name = p.name
                    }
                }
            }
            Text("Tipp: Such dir einen ruhigen Ort und sprich so laut wie in einem Gespräch.")
                .font(.callout).foregroundStyle(.secondary)
            if let note = model.databaseNote {
                Text("\(note). Lösche unter „Sprecher“ alle Stimmdaten, dann geht es wieder.").foregroundStyle(.red)
            }
            Button {
                Task { await model.start(name: shownName, personId: selectedId, phoneRecording: phoneRecording) }
            } label: {
                Label("Los geht’s", systemImage: "mic.fill").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).controlSize(.large)
            .disabled(!valid)
            Text("Mit „Los geht’s“ bist du einverstanden, dass Offscribe einen Abdruck deiner Stimme auf diesem iPhone speichert.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func numbered(_ n: Int, _ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text("\(n).").font(.headline).foregroundStyle(.tint)
            Text(text)
        }
    }

    private var privacyNote: some View {
        VStack(alignment: .leading, spacing: 4) {
            Label("Bleibt auf deinem iPhone", systemImage: "lock.fill").font(.subheadline.bold())
            Text("Deine Stimme wird nur hier gespeichert und nie geteilt. Die Aufnahme zum Vorlesen wird sofort wieder " +
                 "verworfen. Du kannst deine Stimme jederzeit löschen.")
                .font(.callout)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.tint.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
        .accessibilityElement(children: .combine)
    }

    private var recording: some View {
        let target = Double(OwnVoice.shared.TARGET_SECONDS)
        let enough = model.seconds >= Double(OwnVoice.shared.MIN_RECORDING_SECONDS)
        let time = TranscriptFormat.shared.timestamp(seconds: model.seconds)
        return VStack(alignment: .leading, spacing: 16) {
            heading("Lies bitte laut vor")
            Text(OwnVoice.shared.READING_TEXT)
                .font(.title3)
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.secondary.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
            Text(enough ? "\(time) · Du kannst jetzt auf „Fertig“ tippen." : "\(time) · Lies einfach weiter …")
            ProgressView(value: min(model.seconds / target, 1))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text("Lautstärke").font(.caption).foregroundStyle(.secondary)
                ProgressView(value: AudioLevel.shared.meterFraction(dbfs: model.levelDb))
                    .tint(.orange)
            }
            .accessibilityHidden(true)
            HStack(spacing: 12) {
                Button("Abbrechen") { model.cancel() }
                    .buttonStyle(.bordered).controlSize(.large).frame(maxWidth: .infinity)
                Button("Fertig") { model.finish() }
                    .buttonStyle(.borderedProminent).controlSize(.large).frame(maxWidth: .infinity)
                    .disabled(!enough)
            }
        }
    }

    private func done(_ saved: String) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            heading("Geschafft!")
            Text("Offscribe erkennt dich ab jetzt als \(saved), auch in Aufnahmen, die du schon hast.")
            Text("Stimmt einmal etwas nicht, änderst du es in der Aufnahme unter „Sprecher“. Jede Bestätigung dort macht " +
                 "die Erkennung noch etwas besser.")
                .font(.callout)
            Button {
                redo = false
                dismiss()
            } label: {
                Text("Fertig").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).controlSize(.large)
        }
    }

    private func failed(_ message: String) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            heading("Das hat nicht geklappt")
            Text(message)
            Button {
                model.backToIntro()
            } label: {
                Text("Nochmal versuchen").frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent).controlSize(.large)
            Button("Zurück") { dismiss() }.frame(maxWidth: .infinity)
        }
    }

    static func formatDate(_ millis: KotlinLong) -> String {
        Date(timeIntervalSince1970: Double(millis.int64Value) / 1000).formatted(date: .numeric, time: .omitted)
    }
}

/// The people as tappable names that wrap onto new lines.
private struct FlowChips: View {
    let people: [SpeakerProfile]
    let selected: Int64?
    let onTap: (SpeakerProfile) -> Void

    var body: some View {
        WrappingLayout(spacing: 8) {
            ForEach(people, id: \.id) { p in
                let isOn = p.id == selected
                Button {
                    onTap(p)
                } label: {
                    Label(p.name, systemImage: isOn ? "checkmark" : "person")
                }
                .buttonStyle(.bordered)
                .tint(isOn ? .accentColor : .secondary)
                .accessibilityAddTraits(isOn ? .isSelected : [])
            }
        }
    }
}

/// Lays out views in rows, starting a new row when the width is used up.
private struct WrappingLayout: Layout {
    var spacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, rowHeight: CGFloat = 0, widest: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > 0, x + size.width > width {
                y += rowHeight + spacing
                x = 0
                rowHeight = 0
            }
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
            widest = max(widest, x - spacing)
        }
        return CGSize(width: min(widest, width), height: y + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, rowHeight: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x > bounds.minX, x + size.width > bounds.maxX {
                y += rowHeight + spacing
                x = bounds.minX
                rowHeight = 0
            }
            view.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
            x += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}
