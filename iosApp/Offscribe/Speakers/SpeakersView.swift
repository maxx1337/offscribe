import Foundation
import Observation
import Shared
import SwiftUI

/// Which speaker of which recording the "Wer ist S1?" sheet is about.
struct SpeakerEdit: Identifiable {
    let recordingId: String
    let row: SpeakerRow
    var id: String { "\(recordingId)/\(row.key)" }
}

/// Who is speaker `row`? A known person, or a new one. A voice print is only stored for a new person when the user
/// records their consent here (GDPR Art. 9); without it, only the name is used (E-015).
struct AssignSpeakerSheet: View {
    let row: SpeakerRow
    let people: [SpeakerProfile]
    let onPick: (Int64) -> Void
    let onNew: (String, String?) -> Void
    let onUnassign: () -> Void
    /// Other speakers of the recording that `row` may be joined with (same voice, split by the recognition).
    let others: [SpeakerRow]
    let onMerge: (SpeakerRow) -> Void

    @Environment(\.dismiss) private var dismiss
    /// nil = new person
    @State private var selected: Int64?
    @State private var name = ""
    @State private var consentGiven = false
    @State private var consentNote = ""

    init(
        row: SpeakerRow, people: [SpeakerProfile], onPick: @escaping (Int64) -> Void,
        onNew: @escaping (String, String?) -> Void, onUnassign: @escaping () -> Void,
        others: [SpeakerRow] = [], onMerge: @escaping (SpeakerRow) -> Void = { _ in }
    ) {
        self.row = row
        self.others = others
        self.onMerge = onMerge
        self.people = people
        self.onPick = onPick
        self.onNew = onNew
        self.onUnassign = onUnassign
        // nil = new person. Never preselect an arbitrary person: "Übernehmen" could teach that person a stranger's voice.
        let current = row.personId.map(\.int64Value).flatMap { id in people.contains { $0.id == id } ? id : nil }
        _selected = State(initialValue: current ?? row.suggestedPersonId?.int64Value)
    }

    private var valid: Bool {
        if selected != nil { return true }
        // Length limits are checked by the shared code; a too long name or note ends as an error message.
        return !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(people, id: \.id) { p in
                        choice(p.name + (p.recognizable ? "" : " (ohne Stimmabdruck)"), isOn: selected == p.id) { selected = p.id }
                    }
                    choice("Neue Person", isOn: selected == nil) { selected = nil }
                }
                if selected == nil {
                    Section {
                        TextField("Name", text: $name)
                        Toggle("Person hat eingewilligt, dass ihr Stimmabdruck gespeichert wird", isOn: $consentGiven)
                        if consentGiven {
                            TextField("Wie eingewilligt? (z. B. mündlich im Meeting)", text: $consentNote, axis: .vertical)
                        } else {
                            Text("Ohne Einwilligung wird nur der Name verwendet; die Person wird später nicht wiedererkannt.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
                if !others.isEmpty {
                    Section("Oder: dieselbe Stimme wie") {
                        ForEach(others, id: \.index) { other in
                            Button(other.confirmedName.map { "\(other.key) · \($0)" } ?? other.key) {
                                onMerge(other)
                                dismiss()
                            }
                        }
                    }
                }
                if !row.canLearn {
                    Text("Aus dieser Aufnahme wird kein Stimmabdruck mehr gelernt (schon zugeordnet, zu wenig Sprache " +
                         "oder Stimmdaten gelöscht). Nur der Name ändert sich.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                if row.confirmedName != nil {
                    Button("Zuordnung aufheben", role: .destructive) {
                        onUnassign()
                        dismiss()
                    }
                }
            }
            .navigationTitle("Wer ist \(row.key)?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Übernehmen") {
                        if let selected {
                            onPick(selected)
                        } else {
                            onNew(name, consentGiven ? consentNote.trimmingCharacters(in: .whitespacesAndNewlines) : nil)
                        }
                        dismiss()
                    }
                    .disabled(!valid)
                }
            }
        }
    }

    private func choice(_ title: String, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(title).foregroundStyle(.primary)
                Spacer()
                if isOn { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
        }
    }
}

/// The people in the speaker database: names, consent, voice prints, deleting (GDPR Art. 9, E-011, E-015).
@MainActor
@Observable
final class SpeakersModel {
    private(set) var people: [SpeakerProfile] = []
    /// The user's own person (E-028), or nil.
    private(set) var own: SpeakerProfile?
    /// Why the stored database cannot be used; then only "alle Stimmdaten löschen" is offered.
    private(set) var note: String?
    var error: String?
    var info: String?

    func refresh() {
        let (db, note) = SpeakerStore.load()
        people = db.speakers
        own = db.ownSpeaker
        self.note = note
    }

    func rename(_ id: Int64, to name: String) {
        change("Name geändert") { db, now in _ = try db.rename(id: id, name: name, nowMillis: now) }
    }

    func giveConsent(_ id: Int64, note: String) {
        change("Einwilligung eingetragen. Der Stimmabdruck entsteht beim nächsten Bestätigen in einer Aufnahme.") { db, now in
            _ = try db.giveConsent(id: id, consent: try Consent(givenAtMillis: now, note: note.trimmingCharacters(in: .whitespacesAndNewlines)), nowMillis: now)
        }
    }

    func revokeConsent(_ id: Int64) {
        change("Einwilligung widerrufen, Stimmabdruck gelöscht") { db, now in _ = try db.revokeConsent(id: id, nowMillis: now) }
    }

    func resetVoicePrint(_ id: Int64) {
        change("Stimmabdruck gelöscht") { db, now in _ = try db.resetVoicePrint(id: id, nowMillis: now) }
    }

    func delete(_ id: Int64) {
        change("Person gelöscht. In Transkripten steht wieder S1, S2 …") { db, _ in _ = db.deleteSpeaker(id: id) }
    }

    func deleteAllVoiceData(store: RecordingStore = .app) {
        do {
            try SpeakerStore.deleteAllVoiceData(recordingDirs: store.allDirs())
            info = "Alle Stimmabdrücke und Stimmdaten der Aufnahmen gelöscht"
            error = nil
        } catch {
            self.error = UserErrors.describe(error)
        }
        refresh()
    }

    private func change(_ done: String, _ action: (SpeakerDatabase, Int64) throws -> Void) {
        do {
            try SpeakerStore.update { db in try action(db, SpeakerStore.nowMillis()) }
            info = done
            error = nil
        } catch {
            self.error = UserErrors.describe(error)
        }
        refresh()
    }
}

/// Navigation value for "Meine Stimme" from the speakers tab.
struct OwnVoicePage: Hashable {}

struct SpeakersView: View {
    let model: SpeakersModel

    private enum Action { case rename, consent, revoke, reset, delete }

    @State private var pending: (action: Action, person: SpeakerProfile)?
    @State private var text = ""
    @State private var confirmDeleteAll = false

    var body: some View {
        List {
            ownVoiceSection
            Section {
                Text("Namen vergibst du in einer Aufnahme unter „Sprecher“. Ein Stimmabdruck wird nur mit Einwilligung " +
                     "der Person gespeichert und bleibt auf diesem iPhone. Widerruf löscht ihn sofort.")
                    .font(.callout)
                if let error = model.error {
                    Text(error).foregroundStyle(.errorText)
                } else if let info = model.info {
                    Text(info)
                }
                if let note = model.note {
                    Text("\(note). Änderungen sind erst nach dem Löschen wieder möglich.").foregroundStyle(.errorText)
                }
            }
            Section("Personen") {
                if model.people.isEmpty {
                    Text("Noch keine weiteren Personen. Öffne eine transkribierte Aufnahme und tippe auf „Sprecher“, um Stimmen einen Namen zu geben.").foregroundStyle(.secondary)
                }
                ForEach(model.people, id: \.id) { p in
                    person(p)
                }
            }
            Section {
                Button("Alle Stimmdaten löschen", role: .destructive) { confirmDeleteAll = true }
            }
        }
        .navigationTitle("Sprecher")
        .navigationBarTitleDisplayMode(.inline)
        .task { model.refresh() }
        // Also when coming back from "Meine Stimme".
        .onAppear { model.refresh() }
        .alert(title, isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } })) {
            if let pending {
                switch pending.action {
                case .rename:
                    TextField("Name", text: $text)
                case .consent:
                    TextField("Wie eingewilligt? (z. B. mündlich im Meeting)", text: $text)
                default:
                    EmptyView()
                }
                Button(buttonTitle(pending.action), role: isDestructive(pending.action) ? .destructive : nil) { perform(pending) }
                    .disabled(!valid(pending.action))
                Button("Abbrechen", role: .cancel) {}
            }
        } message: {
            if let pending { Text(message(pending.action, pending.person)) }
        }
        .confirmationDialog("Alle Stimmdaten löschen?", isPresented: $confirmDeleteAll, titleVisibility: .visible) {
            Button("Löschen", role: .destructive) { model.deleteAllVoiceData() }
        } message: {
            Text("Löscht alle Stimmabdrücke und die Stimmdaten in den Aufnahmen. Namen, Einwilligungen und Zuordnungen " +
                 "bleiben. Niemand wird mehr wiedererkannt, bis wieder Sprecher bestätigt werden.")
        }
    }

    private func person(_ p: SpeakerProfile) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(p.id == model.own?.id ? "\(p.name) (du)" : p.name).font(.headline)
            Text(PersonTexts.shared.consent(p: p, formatDate: { millis in
                Date(timeIntervalSince1970: Double(millis.int64Value) / 1000).formatted(date: .numeric, time: .omitted)
            }))
            .font(.caption).foregroundStyle(.secondary)
            Text(PersonTexts.shared.voicePrint(p: p)).font(.caption).foregroundStyle(.secondary)
        }
        .swipeActions {
            Button("Löschen", role: .destructive) { ask(.delete, p) }
        }
        .contextMenu {
            Button("Umbenennen") { ask(.rename, p) }
            if p.consent == nil {
                Button("Einwilligung eintragen") { ask(.consent, p) }
            } else {
                Button("Einwilligung widerrufen", role: .destructive) { ask(.revoke, p) }
            }
            if p.voicePrint != nil {
                Button("Stimmabdruck löschen", role: .destructive) { ask(.reset, p) }
            }
            Button("Person löschen", role: .destructive) { ask(.delete, p) }
        }
    }

    /// "Deine Stimme": the way to the own voice profile, at the top of the tab (E-028).
    private var ownVoiceSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Text("Deine Stimme").font(.headline).accessibilityAddTraits(.isHeader)
                Text(OwnVoice.shared.status(own: model.own, formatDate: OwnVoiceView.formatDate))
                    .font(.callout).foregroundStyle(.secondary)
            }
            NavigationLink(value: OwnVoicePage()) {
                Label(model.own?.voicePrint != nil ? "Ändern" : "Stimme einsprechen", systemImage: "mic.fill")
            }
            .disabled(model.note != nil)
        }
    }

    private func ask(_ action: Action, _ p: SpeakerProfile) {
        text = action == .rename ? p.name : ""
        pending = (action, p)
    }

    private var title: String {
        guard let pending else { return "" }
        switch pending.action {
        case .rename: return "Umbenennen"
        case .consent: return "Einwilligung eintragen"
        case .revoke: return "Einwilligung widerrufen?"
        case .reset: return "Stimmabdruck löschen?"
        case .delete: return "\(pending.person.name) löschen?"
        }
    }

    private func message(_ action: Action, _ p: SpeakerProfile) -> String {
        switch action {
        case .rename: return ""
        case .consent:
            return "\(p.name) willigt ein, dass ein Stimmabdruck auf diesem iPhone gespeichert wird, um die Person in Aufnahmen wiederzuerkennen."
        case .revoke: return "Der Stimmabdruck von \(p.name) wird sofort gelöscht. Der Name bleibt."
        case .reset: return "Die Einwilligung bleibt; ein neuer Abdruck entsteht beim nächsten Bestätigen."
        case .delete: return "Name, Einwilligung und Stimmabdruck werden gelöscht. In Transkripten steht dann wieder S1, S2 …"
        }
    }

    private func buttonTitle(_ action: Action) -> String {
        switch action {
        case .rename: return "Speichern"
        case .consent: return "Eintragen"
        case .revoke: return "Widerrufen"
        case .reset, .delete: return "Löschen"
        }
    }

    private func isDestructive(_ action: Action) -> Bool {
        action == .revoke || action == .reset || action == .delete
    }

    private func valid(_ action: Action) -> Bool {
        switch action {
        case .rename: return !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        default: return true
        }
    }

    private func perform(_ pending: (action: Action, person: SpeakerProfile)) {
        let id = pending.person.id
        switch pending.action {
        case .rename: model.rename(id, to: text)
        case .consent: model.giveConsent(id, note: text)
        case .revoke: model.revokeConsent(id)
        case .reset: model.resetVoicePrint(id)
        case .delete: model.delete(id)
        }
    }
}
