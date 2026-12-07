import Shared
import SwiftUI
import UIKit

/// "Gerätediagnose": finds Plaud recorders, shows what they advertise and, on request, their GATT layout.
/// Read-only, like the Android screen (docs/geraetediagnose.md).
struct DiagnosticsView: View {
    @Bindable var model: DiagnosticsModel
    @State private var copied = false

    var body: some View {
        List {
            Section {
                Text("Sucht per Bluetooth nach Plaud-Rekordern und zeigt, was sie senden. Die Diagnose liest nur und verändert nichts am Gerät. Rekorder vorher aufwecken und die Plaud-App schließen.")
                    .font(.callout)
                HStack {
                    if model.scanning {
                        Button("Suche stoppen") { model.stopScan() }
                            .buttonStyle(.bordered)
                        ProgressView()
                            .padding(.leading, 4)
                    } else {
                        Button("Suche starten") { model.startScan() }
                            .buttonStyle(.borderedProminent)
                            .disabled(model.probing != nil)
                    }
                    Spacer()
                    Button(copied ? "Kopiert" : "Bericht kopieren") {
                        UIPasteboard.general.string = model.report()
                        copied = true
                    }
                    .buttonStyle(.bordered)
                }
                Toggle("Alle Bluetooth-Geräte zeigen", isOn: $model.showAllDevices)
                if let error = model.error {
                    Text(error).foregroundStyle(.red)
                }
                if !model.scanning, model.visible.isEmpty, !model.devices.isEmpty {
                    Text("Kein Plaud-Gerät gefunden (\(model.otherDeviceCount) andere Geräte in der Nähe).")
                }
                if copied {
                    Text("Bericht in der Zwischenablage. Die Seriennummer ist darin gekürzt.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            ForEach(model.visible, id: \.observation.deviceId) { diagnosis in
                DeviceRow(
                    diagnosis: diagnosis,
                    gatt: model.gatt[diagnosis.observation.deviceId],
                    probing: model.probing == diagnosis.observation.deviceId,
                    probeDisabled: model.probing != nil,
                    onProbe: { model.probeServices(diagnosis.observation.deviceId) }
                )
            }
        }
        .navigationTitle("Gerätediagnose")
        .navigationBarTitleDisplayMode(.inline)
        .onDisappear { model.stopScan() }
    }
}

private struct DeviceRow: View {
    let diagnosis: DeviceDiagnosis
    let gatt: GattReport?
    let probing: Bool
    let probeDisabled: Bool
    let onProbe: () -> Void

    private var verdictColor: Color {
        switch diagnosis.verdict {
        case Verdict.supported: .green
        case Verdict.unverifiedProtocol, Verdict.unknownFormat: .orange
        default: .secondary
        }
    }

    var body: some View {
        let observation = diagnosis.observation
        VStack(alignment: .leading, spacing: 4) {
            Text(observation.name ?? "(ohne Namen)").font(.headline)
            Text(diagnosis.verdict.label).font(.subheadline.bold()).foregroundStyle(verdictColor)
            if let ad = diagnosis.advertisement {
                Text("Seriennummer \(ad.serial) · Projekt \(ad.project) · Protokoll \(ad.protocolVersion)")
                    .font(.footnote)
            }
            Text("Signal \(observation.rssi) dBm · \(observation.deviceId)")
                .font(.caption)
                .foregroundStyle(.secondary)
            ForEach(diagnosis.findings, id: \.self) { Text("• \($0)").font(.caption) }
            ForEach(manufacturerLines, id: \.self) {
                Text($0).font(.caption.monospaced()).textSelection(.enabled)
            }
            if diagnosis.verdict != Verdict.notPlaud {
                HStack {
                    Button("Dienste prüfen", action: onProbe)
                        .buttonStyle(.bordered)
                        .disabled(probeDisabled)
                    if probing { ProgressView().padding(.leading, 4) }
                }
                .padding(.top, 4)
            }
            if let gatt {
                ForEach(PlaudDiagnostics.shared.gattFindings(report: gatt), id: \.self) { Text("• \($0)").font(.caption) }
                ForEach(gatt.services, id: \.uuid) { service in
                    let characteristics = service.characteristics
                        .map { "\(PlaudDiagnostics.shared.shortUuid(uuid: $0.uuid)) \($0.properties.sorted())" }
                        .joined(separator: ", ")
                    Text("Dienst \(PlaudDiagnostics.shared.shortUuid(uuid: service.uuid)): \(characteristics)")
                        .font(.caption.monospaced())
                }
            }
        }
        .padding(.vertical, 4)
    }

    private var manufacturerLines: [String] {
        diagnosis.observation.manufacturerData
            .sorted { $0.key.intValue < $1.key.intValue }
            .map { id, value in
                let label = id.intValue == Int(ScanObservation.Companion.shared.MALFORMED_COMPANY_ID)
                    ? "ohne ID" : String(format: "0x%04x", id.intValue)
                return "\(label): \(value.hex)"
            }
    }
}
