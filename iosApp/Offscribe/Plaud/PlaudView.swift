import Shared
import SwiftUI

/// Plaud recorder: find, set up once with the Plaud login, connect, download, transcribe (E-016).
struct PlaudView: View {
    @Bindable var model: PlaudModel
    var onOpenRecordings: () -> Void
    @State private var confirmForget = false

    var body: some View {
        List {
            Section {
                Text("Lädt Aufnahmen per Bluetooth vom Rekorder aufs iPhone und transkribiert sie hier. Offscribe löscht nichts auf dem Rekorder. Vorher die Plaud-App schließen und am Rekorder „Sync in idle“ ausschalten.")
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
                    Button("Neue Aufnahmen laden") { model.downloadAll() }
                        .disabled(model.busy != nil)
                    Button("Trennen") { model.disconnect() }
                    Button("Zur Aufnahmeliste", action: onOpenRecordings)
                }
                Section("Auf dem Rekorder") {
                    let rows = model.rows ?? []
                    if rows.isEmpty { Text("Keine Aufnahmen auf dem Rekorder.") }
                    ForEach(rows) { row in
                        VStack(alignment: .leading) {
                            Text(Date(timeIntervalSince1970: TimeInterval(row.sessionId)).formatted(date: .numeric, time: .shortened))
                            Text("\(Self.size(row.sizeBytes)) · \(Self.status(row))").font(.caption).foregroundStyle(.secondary)
                        }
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
        }
        .navigationTitle("Plaud-Rekorder")
        // A Bluetooth download stops when the iPhone locks with the app in front; keep the screen on meanwhile.
        .onChange(of: model.busy != nil) { _, busy in UIApplication.shared.isIdleTimerDisabled = busy }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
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

    private static func size(_ bytes: Int64) -> String {
        bytes >= 1_000_000 ? String(format: "%.1f MB", Double(bytes) / 1e6) : "\(bytes / 1000) kB"
    }

    private static func status(_ row: DeviceRecordingRow) -> String {
        if row.complete { return "auf dem iPhone" }
        if row.onPhone > 0 { return "teilweise geladen (\(row.onPhone * 100 / max(row.sizeBytes, 1)) %)" }
        return "neu"
    }
}
