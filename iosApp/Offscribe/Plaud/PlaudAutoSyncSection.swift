import SwiftUI

/// "Automatisch übertragen" (E-025): switched on while connected; afterwards Offscribe waits for the recorder and
/// loads new recordings on its own. iOS sets the limits (see docs/entscheidungen.md, E-025); the long explanations fold
/// away under "So funktioniert es", the switches and the current state stay visible.
struct PlaudAutoSyncSection: View {
    @Bindable var model: PlaudModel
    @State private var showsHelp = false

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
                Toggle("Auch bei geschlossener App", isOn: Binding(
                    get: { model.beaconWake },
                    set: { model.setBeaconWake($0) }
                ))
                if model.beaconWake, let status = model.beaconStatus {
                    Text(status).font(.callout)
                }
                if model.beaconNeedsAlways {
                    // iOS shows its "Immer" prompt only once; after that only Settings can change it.
                    Button("Standort auf „Immer“ stellen") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                    Text("Öffnet die Einstellungen von Offscribe: dort Standort > „Immer“ wählen.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                DisclosureGroup("So funktioniert es", isExpanded: $showsHelp) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Offscribe bleibt mit dem Rekorder verbunden und lädt neue Aufnahmen auch im Hintergrund. Grenzen von iOS: "
                             + "Wischst du Offscribe im App-Umschalter weg, wartet die App nicht mehr, bis du sie wieder öffnest "
                             + "(außer „Auch bei geschlossener App“ ist an). "
                             + "Nach einem Neustart erst nach dem ersten Entsperren. Transkribiert wird, sobald du die App öffnest. "
                             + "Die Plaud-App kann sich währenddessen nicht verbinden.")
                        Text("Auch bei geschlossener App: Dein Rekorder sendet ein kurzes Funksignal, zum Beispiel wenn du eine "
                             + "Aufnahme startest. Daran erkennt das iPhone, dass er in der Nähe ist, und startet Offscribe, auch "
                             + "wenn du die App weggewischt hast (am iPhone noch nicht geprüft).")
                        Text("Warum der Standort? iOS lässt Apps solche Funksignale nur mit dem Standortzugriff „Immer“ erkennen. "
                             + "Offscribe fragt dabei nicht ab, wo du bist, und speichert nichts davon.")
                        Text("Offscribe schaltet das Funksignal dafür am Rekorder ein (dieselbe Einstellung wie „Autom. App-Übertragung“ "
                             + "in der Plaud-App) und beim Ausschalten wieder aus.")
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
            } else {
                Text("Neue Aufnahmen laden, sobald der Rekorder in der Nähe ist, ohne die App zu öffnen. Ältere Aufnahmen bleiben bei „Neue Aufnahmen laden“.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        } header: {
            Text("Einstellungen")
        }
    }
}
