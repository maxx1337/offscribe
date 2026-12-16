import Shared
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Plaud recorder: find, set up once with the Plaud login, connect, download, transcribe (E-016).
///
/// Order by what the user needs most (user, 2026-12-12): messages, the recorder with its controls, loading new
/// recordings, the recordings on the recorder, then settings (automatic transfer, recording mode) and last the rarely
/// used things (device details, recorder messages, disconnect, how it works).
struct PlaudView: View {
    @Bindable var model: PlaudModel
    var onOpenModelSetup: () -> Void
    @State private var confirmForget = false
    @State private var showReports = false
    @State private var showDetails = false
    private var idle: Bool { model.busy == nil && !model.refreshing }

    var body: some View {
        List {
            noticesSection
            if let connected = model.connected {
                PlaudRecorderSection(model: model, name: connected.name ?? "Plaud-Rekorder")
                transferSection
                recordingsSection
                PlaudAutoSyncSection(model: model)
                PlaudRecordingModeSection(model: model)
                moreSection
            } else {
                searchSection
                if model.autoSync != nil { PlaudAutoSyncSection(model: model) }
                if !model.setUpSerials.isEmpty {
                    Section {
                        Button("Plaud-Zugang vom iPhone löschen", role: .destructive) { confirmForget = true }
                    }
                    // E-035, step 1: shows the format of the stored ECC key (no secrets) so it can be checked.
                    if let note = model.eccKeyNote {
                        Section("ECC-Schlüssel (Firmware V1.1.6)") {
                            Text(note).font(.caption.monospaced()).textSelection(.enabled)
                        }
                    }
                }
                if !model.reports.isEmpty { Section { reportsGroup } }
            }
        }
        .navigationTitle("Plaud-Rekorder")
        // "Laden und abspielen": the recording opens on top of this screen; back returns here.
        .navigationDestination(item: $model.openRecording) { id in
            // A part of a joined recording shows inside the joined one (E-033).
            if let recording = model.recordings.recordings.first(where: { $0.id == id })
                ?? model.recordings.recordings.first(where: { $0.parts.contains { $0.id == id } }) {
                RecordingDetailView(recording: recording, audioURL: try? model.recordings.audioURL(recording.id), model: model.recordings,
                                    onOpenModelSetup: onOpenModelSetup)
            } else {
                OpeningRecordingPlaceholder(recordings: model.recordings)
            }
        }
        .onAppear { model.screenAppeared() }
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
        .alert("Plaud-Zugang löschen?", isPresented: $confirmForget) {
            Button("Löschen", role: .destructive) { model.forgetAccount() }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            let pending = model.undecryptedOriginals()
            Text("Signaturen und Schlüssel werden vom iPhone gelöscht. Danach ist eine neue Anmeldung bei Plaud nötig. Die Aufnahmen bleiben."
                 + (pending > 0 ? " Achtung: \(pending) Aufnahmen sind noch nicht entschlüsselt und lassen sich danach nicht mehr öffnen." : ""))
        }
    }

    /// Errors, results and a lost connection; while not connected also what runs (connecting, setting up). Empty
    /// when there is nothing to say, so the recorder stays at the top.
    @ViewBuilder private var noticesSection: some View {
        let showsBusy = model.connected == nil && model.busy != nil
        let showsLost = model.lost != nil && model.busy == nil && model.connected == nil
        if showsBusy || model.error != nil || model.info != nil || showsLost {
            Section {
                if showsBusy { busyRow }
                if let error = model.error { Text(error).foregroundStyle(.errorText) }
                if let info = model.info { Text(info).textSelection(.enabled) }
                if showsLost, let lost = model.lost {
                    HStack {
                        Button("Erneut verbinden mit \(lost.name ?? "Plaud")") { model.reconnect() }
                            .buttonStyle(.filled)
                        Spacer()
                        Button("OK") { model.dismissLost() }.buttonStyle(.borderless)
                    }
                }
            }
        }
    }

    private var busyRow: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) { ProgressView(); Text(model.busy ?? "") }
            if let progress = model.progress { ProgressView(value: progress) }
            Button("Abbrechen") { model.cancel() }.buttonStyle(.borderless)
        }
        .padding(.vertical, 4)
    }

    /// Recordings on the recorder that "Neue Aufnahmen laden" would load (not on the iPhone, not deleted there).
    private var newCount: Int { model.rows?.filter { $0.selectable && !$0.deleted }.count ?? 0 }

    /// The main job of the screen: load what is new. Shows the progress instead while loading.
    private var transferSection: some View {
        Section {
            if model.busy != nil {
                busyRow
            } else {
                if model.rows != nil && newCount == 0 && model.selected.isEmpty {
                    Label("Alle Aufnahmen sind auf dem iPhone.", systemImage: "checkmark.circle")
                        .foregroundStyle(.secondary)
                } else {
                    Button { model.downloadAll() } label: {
                        Label(newCount > 0 ? "\(newCount) neue Aufnahme\(newCount == 1 ? "" : "n") laden" : "Neue Aufnahmen laden",
                              systemImage: "arrow.down.circle.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.filled)
                    .disabled(!idle)
                }
                if !model.selected.isEmpty {
                    Button { model.downloadSelected() } label: {
                        Label("Auswahl laden (\(model.selected.count))", systemImage: "checklist")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.tonal)
                    .disabled(!idle)
                }
            }
        } header: {
            Text("Übertragung")
        }
    }

    private var recordingsSection: some View {
        Section {
            let rows = model.rows ?? []
            if rows.isEmpty { Text("Keine Aufnahmen auf dem Rekorder.").foregroundStyle(.secondary) }
            ForEach(rows) { row in recordingRow(row) }
        } header: {
            HStack {
                Text("Auf dem Rekorder")
                Spacer()
                if model.refreshing {
                    ProgressView().accessibilityLabel("Liste wird aktualisiert")
                } else {
                    Button { model.refresh() } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                    .disabled(!idle)
                    .accessibilityLabel("Liste aktualisieren")
                }
            }
        } footer: {
            if model.rows?.contains(where: \.selectable) == true {
                Text("Kreis antippen, um nur einzelne Aufnahmen zu laden.")
            }
        }
    }

    /// Rarely needed: device details, what the recorder sent on its own, disconnecting, how it works.
    private var moreSection: some View {
        Section {
            if !model.status.isEmpty {
                DisclosureGroup("Gerätedetails", isExpanded: $showDetails) {
                    ForEach(model.status, id: \.self) { line in
                        Text(line).font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            if !model.reports.isEmpty { reportsGroup }
            Button("Verbindung trennen") { model.disconnect() }
        } header: {
            Text("Rekorder")
        } footer: {
            Text(Self.howItWorks)
        }
    }

    private var searchSection: some View {
        Section {
            if model.scanning {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Suche Rekorder …")
                    Spacer()
                    Button("Stoppen") { model.stopScan() }.buttonStyle(.borderless)
                }
            } else {
                Button { model.startScan() } label: {
                    Label("Rekorder suchen", systemImage: "magnifyingglass").frame(maxWidth: .infinity)
                }
                .buttonStyle(.filled)
                .disabled(model.busy != nil)
            }
            if !model.scanning && model.recorders.isEmpty {
                Text("Noch kein Rekorder gefunden. Rekorder aufwecken (Taste drücken).")
                    .font(.callout).foregroundStyle(.secondary)
            }
            ForEach(model.recorders) { recorder in
                Button { model.select(recorder) } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "recordingtape")
                            .foregroundStyle(.tint)
                            .frame(width: 36, height: 36)
                            .background(Color.accentColor.opacity(0.14), in: Circle())
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(recorder.name ?? "Plaud-Rekorder").font(.headline).foregroundStyle(.primary)
                            Text(model.setUpSerials.contains(recorder.serial) ? "Eingerichtet: tippen zum Verbinden" : "Tippen zum Einrichten (einmalig mit Plaud-Login)")
                                .font(.callout).foregroundStyle(.secondary)
                            Text("Seriennummer …\(recorder.serial.suffix(4)) · Protokoll \(recorder.protocolVersion) · \(recorder.rssi) dBm")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                            .accessibilityHidden(true)
                    }
                }
                .disabled(model.busy != nil)
            }
        } header: {
            Text("Rekorder verbinden")
        } footer: {
            Text(Self.howItWorks)
        }
    }

    /// What the recorder sent on its own (battery, status), newest first: helps to learn how it reports a started
    /// recording. "Kopieren" for a bug report (local clipboard only).
    private var reportsGroup: some View {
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

    private static let howItWorks = "Offscribe lädt Aufnahmen per Bluetooth vom Rekorder aufs iPhone und transkribiert sie hier. "
        + "Auf dem Rekorder wird nichts gelöscht. Vorher die Plaud-App schließen und am Rekorder „Sync in idle“ ausschalten. "
        + "Wechselst du die App, lädt Offscribe weiter, solange iOS es zulässt; sonst geht es beim nächsten Mal an derselben Stelle weiter."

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
        if row.deleted { return "gelöscht, wird nicht automatisch geladen" }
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
