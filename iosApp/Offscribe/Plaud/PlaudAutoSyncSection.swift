import SwiftUI

/// "Automatisch übertragen" (E-025): switched on while connected; afterwards Offscribe waits for the recorder and
/// loads new recordings on its own. iOS sets the limits (see docs/entscheidungen.md, E-025), shown here in short.
struct PlaudAutoSyncSection: View {
    @Bindable var model: PlaudModel

    var body: some View {
        Section {
            Toggle(isOn: Binding(
                get: { model.autoSync != nil },
                set: { on in if on { model.enableAutoSync() } else { model.disableAutoSync() } }
            )) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Automatisch übertragen")
                    if let auto = model.autoSync {
                        Text(auto.name ?? "Plaud-Rekorder").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .disabled(model.autoSync == nil && (model.connected == nil || model.busy != nil))
            if model.autoSync != nil {
                Text(model.autoStatus ?? "Wartet auf den Rekorder …")
                    .font(.callout)
                Text("Offscribe bleibt mit dem Rekorder verbunden und lädt neue Aufnahmen auch im Hintergrund. Grenzen von iOS: "
                     + "Wischst du Offscribe im App-Umschalter weg, wartet die App nicht mehr, bis du sie wieder öffnest. "
                     + "Nach einem Neustart erst nach dem ersten Entsperren. Transkribiert wird, sobald du die App öffnest. "
                     + "Die Plaud-App kann sich währenddessen nicht verbinden.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Toggle("Über den Beacon wecken", isOn: Binding(
                    get: { model.beaconWake },
                    set: { model.setBeaconWake($0) }
                ))
                if model.beaconWake, let status = model.beaconStatus {
                    Text(status).font(.callout)
                }
                Text("Weckt Offscribe, wenn der Rekorder sein Funksignal (iBeacon) sendet, laut Apple auch nach dem Wegwischen "
                     + "(noch ungeprüft). Der Rekorder sendet es nur, solange in der Plaud-App „Autom. App-Übertragung“ an ist. Braucht Standort „Immer“; "
                     + "Offscribe liest dabei keinen Ort und speichert nichts davon.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                Text("Neue Aufnahmen laden, sobald der Rekorder in der Nähe ist, ohne die App zu öffnen. Ältere Aufnahmen bleiben bei „Neue Aufnahmen laden“.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }
}
