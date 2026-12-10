import Shared
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Plaud recorder: find, set up once with the Plaud login, connect, download, transcribe (E-016).
struct PlaudView: View {
    @Bindable var model: PlaudModel
    var onOpenRecordings: () -> Void
    var onOpenModelSetup: () -> Void
    @State private var confirmForget = false
    @State private var details: FileDetails?

    private struct FileDetails: Identifiable {
        let id = UUID()
        let title: String
        let text: String
    }
    @State private var showReports = false
    private var idle: Bool { model.busy == nil && !model.refreshing }

    var body: some View {
        List {
            Section {
                Text("Lädt Aufnahmen per Bluetooth vom Rekorder aufs iPhone und transkribiert sie hier. Offscribe löscht nichts auf dem Rekorder. Vorher die Plaud-App schließen und am Rekorder „Sync in idle“ ausschalten. Wechselst du die App, lädt Offscribe weiter, solange iOS es zulässt; sonst geht es beim nächsten Mal an derselben Stelle weiter.")
                    .font(.callout)
                if let busy = model.busy {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack { ProgressView(); Text(busy) }
                        if let progress = model.progress { ProgressView(value: progress) }
                        Button("Abbrechen") { model.cancel() }
                    }
                }
                if let error = model.error { Text(error).foregroundStyle(.red) }
                if let info = model.info { Text(info) }
                if let lost = model.lost, model.busy == nil, model.connected == nil {
                    HStack {
                        Button("Erneut verbinden mit \(lost.name ?? "Plaud")") { model.reconnect() }
                            .buttonStyle(.borderedProminent)
                        Button("OK") { model.dismissLost() }
                    }
                }
            }
            if let connected = model.connected {
                Section("Verbunden: \(connected.name ?? "Plaud-Rekorder")") {
                    ForEach(model.status, id: \.self) { line in
                        Text(line).font(.caption).foregroundStyle(.secondary)
                    }
                    if model.recorderRecording {
                        Label("Rekorder nimmt gerade auf", systemImage: "record.circle").foregroundStyle(.red)
                    }
                    Button("Neue Aufnahmen laden") { model.downloadAll() }
                        .disabled(!idle)
                    if !model.selected.isEmpty {
                        Button("Auswahl laden (\(model.selected.count))") { model.downloadSelected() }
                            .disabled(!idle)
                    }
                    HStack {
                        Button("Liste aktualisieren") { model.refresh() }.disabled(!idle)
                        if model.refreshing { ProgressView() }
                    }
                    Button("Trennen") { model.disconnect() }
                    Button("Zur Aufnahmeliste", action: onOpenRecordings)
                }
                Section {
                    let rows = model.rows ?? []
                    if rows.isEmpty { Text("Keine Aufnahmen auf dem Rekorder.") }
                    ForEach(rows) { row in recordingRow(row) }
                } header: {
                    Text("Auf dem Rekorder")
                } footer: {
                    if model.rows?.contains(where: \.selectable) == true {
                        Text("Kreis antippen, um nur einzelne Aufnahmen zu laden.")
                    }
                }
            } else {
                Section("Rekorder") {
                    if model.scanning {
                        HStack { ProgressView(); Button("Suche stoppen") { model.stopScan() } }
                    } else {
                        Button("Rekorder suchen") { model.startScan() }.disabled(model.busy != nil)
                    }
                    if !model.scanning && model.recorders.isEmpty {
                        Text("Noch kein Rekorder gefunden. Rekorder aufwecken (Taste drücken).").font(.caption)
                    }
                    ForEach(model.recorders) { recorder in
                        Button { model.select(recorder) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(recorder.name ?? "Plaud-Rekorder").font(.headline)
                                Text("Seriennummer …\(recorder.serial.suffix(4)) · Protokoll \(recorder.protocolVersion) · \(recorder.rssi) dBm")
                                    .font(.caption)
                                Text(model.setUpSerials.contains(recorder.serial) ? "Eingerichtet: tippen zum Verbinden" : "Tippen zum Einrichten (einmalig mit Plaud-Login)")
                                    .font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        .disabled(model.busy != nil)
                    }
                }
                if !model.setUpSerials.isEmpty {
                    Section {
                        Button("Plaud-Zugang vom iPhone löschen", role: .destructive) { confirmForget = true }
                    }
                }
            }
            // What the recorder sent on its own (battery, status), newest first: helps to learn how it reports a
            // started recording. "Kopieren" for a bug report (local clipboard only).
            if !model.reports.isEmpty {
                Section {
                    DisclosureGroup("Meldungen des Rekorders (\(model.reports.count))", isExpanded: $showReports) {
                        ForEach(Array(model.reports.enumerated()), id: \.offset) { _, line in
                            Text(line).font(.caption2.monospaced()).foregroundStyle(.secondary)
                        }
                        Button("Kopieren") {
                            // Local only: no Universal Clipboard to other devices (hard rule 1).
                            UIPasteboard.general.setItems([[UTType.plainText.identifier: model.reportsText()]],
                                                          options: [.localOnly: true])
                        }
                    }
                }
            }
        }
        .navigationTitle("Plaud-Rekorder")
        // "Laden und abspielen": the recording opens on top of this screen; back returns here.
        .navigationDestination(item: $model.openRecording) { id in
            if let recording = model.recordings.recordings.first(where: { $0.id == id }) {
                RecordingDetailView(recording: recording, audioURL: try? model.recordings.audioURL(id), model: model.recordings,
                                    onOpenModelSetup: onOpenModelSetup)
            } else {
                OpeningRecordingPlaceholder(recordings: model.recordings)
            }
        }
        .onAppear { model.screenVisible = true }
        .onDisappear { model.screenVisible = false }
        // A Bluetooth download stops when the iPhone locks with the app in front; keep the screen on meanwhile.
        .onChange(of: model.busy != nil) { _, busy in ScreenAwake.set(.plaudDownload, busy) }
        .onDisappear { ScreenAwake.set(.plaudDownload, false) }
        .sheet(item: $model.loginFor) { _ in
            NavigationStack {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Einmalig: Offscribe holt mit deiner Anmeldung die Signatur für den Rekorder und deinen Schlüssel. Danach braucht die App kein Internet mehr. Es werden keine Aufnahmen übertragen.")
                        .font(.caption)
                        .padding()
                    PlaudLoginView { token in model.onToken(token) }
                }
                .navigationTitle("Bei Plaud anmelden")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { model.loginFor = nil } }
                }
            }
        }
        .sheet(item: $details) { shown in
            NavigationStack {
                ScrollView {
                    Text(shown.text).font(.caption.monospaced()).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading).padding()
                }
                .navigationTitle("Dateidetails \(shown.title)")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Schließen") { details = nil } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Kopieren") {
                            UIPasteboard.general.string = shown.text
                            details = nil
                        }
                    }
                }
            }
        }
        .alert("Plaud-Zugang löschen?", isPresented: $confirmForget) {
            Button("Löschen", role: .destructive) { model.forgetAccount() }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            let pending = model.undecryptedOriginals()
            Text("Signaturen und Schlüssel werden vom iPhone gelöscht. Danach ist eine neue Anmeldung bei Plaud nötig. Die Aufnahmen bleiben."
                 + (pending > 0 ? " Achtung: \(pending) Aufnahmen sind noch nicht entschlüsselt und lassen sich danach nicht mehr öffnen." : ""))
        }
    }

    private func recordingRow(_ row: DeviceRecordingRow) -> some View {
        let title = Date(timeIntervalSince1970: TimeInterval(row.sessionId)).formatted(date: .numeric, time: .shortened)
        let selected = model.selected.contains(row.sessionId)
        return HStack(spacing: 12) {
            if row.complete {
                Image(systemName: "checkmark.circle.fill").foregroundStyle(.secondary).accessibilityHidden(true)
            } else if !row.selectable {
                Image(systemName: "circle").imageScale(.large).hidden()
            } else {
                Button { model.toggle(row.sessionId) } label: {
                    Image(systemName: selected ? "checkmark.circle.fill" : "circle").imageScale(.large)
                }
                .buttonStyle(.borderless)
                .disabled(!idle)
                .accessibilityLabel("\(title) auswählen")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
            VStack(alignment: .leading) {
                Text(title)
                Text("\(Self.size(row.sizeBytes)) · \(Self.status(row))").font(.caption).foregroundStyle(.secondary)
                Text(String(format: "Zusatzbytes %02X %02X", row.attribute & 0xFF, row.scene & 0xFF))
                    .font(.caption2).foregroundStyle(.secondary)
                // Header and Ogg streams of the downloaded file, to find where the recorder stores marks.
                if row.complete {
                    Button("Dateidetails") {
                        Task {
                            let text = await model.fileDetails(row) ?? "Die Aufnahme ist nicht auf dem iPhone."
                            details = FileDetails(title: title, text: text)
                        }
                    }
                    .buttonStyle(.borderless)
                    .font(.caption2)
                }
            }
            Spacer()
            if row.sizeBytes > 0 {
                Button(row.playableId != nil ? "Abspielen" : "Laden und abspielen") { model.downloadAndPlay(row) }
                    .buttonStyle(.borderless)
                    .font(.callout)
                    .disabled(!idle)
            }
        }
    }

    private static func size(_ bytes: Int64) -> String {
        bytes >= 1_000_000 ? String(format: "%.1f MB", Double(bytes) / 1e6) : "\(bytes / 1000) kB"
    }

    private static func status(_ row: DeviceRecordingRow) -> String {
        if row.complete { return "auf dem iPhone" }
        if row.onPhone > 0 { return "teilweise geladen (\(row.onPhone * 100 / max(row.sizeBytes, 1)) %)" }
        return "neu"
    }
}

/// Shown while the recordings list is read again after a download; says so if the recording still is not there.
private struct OpeningRecordingPlaceholder: View {
    let recordings: RecordingsModel
    @State private var missing = false

    var body: some View {
        Group {
            if missing {
                ContentUnavailableView("Aufnahme nicht gefunden", systemImage: "waveform.slash",
                                       description: Text("Sie steht in der Aufnahmeliste, sobald sie entschlüsselt ist."))
            } else {
                ProgressView()
            }
        }
        .task {
            recordings.reload()
            try? await Task.sleep(for: .seconds(5))
            missing = true
        }
    }
}
