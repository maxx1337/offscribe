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
            } else {
                Text("Neue Aufnahmen laden, sobald der Rekorder in der Nähe ist, ohne die App zu öffnen. Ältere Aufnahmen bleiben bei „Neue Aufnahmen laden“.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
    }
}
