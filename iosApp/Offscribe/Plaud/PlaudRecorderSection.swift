import Shared
import SwiftUI

/// The connected recorder at a glance: name, battery, what it does right now, recording control (E-024) and the
/// recording mode (E-030).
struct PlaudRecorderSection: View {
    @Bindable var model: PlaudModel
    let name: String

    private var canControl: Bool { model.busy == nil && !model.controlling }
    private static let modes: [RecordingMode] = [.performance, .adaptive, .energySaving]

    var body: some View {
        Section {
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).font(.headline)
                    Text(stateText)
                        .font(.subheadline)
                        .foregroundStyle(model.recorderRecording && !model.recorderPaused ? .red : .secondary)
                }
                Spacer()
                BatteryBadge(battery: model.battery)
            }
            HStack(spacing: 12) {
                if !model.recorderRecording {
                    Button { model.startRecording() } label: { Label("Aufnahme starten", systemImage: "record.circle") }
                        .buttonStyle(.borderedProminent)
                } else {
                    if model.recorderPaused {
                        Button { model.resumeRecording() } label: { Label("Fortsetzen", systemImage: "play.fill") }
                            .buttonStyle(.borderedProminent)
                            .disabled(model.recordingSessionId == nil)
                    } else {
                        Button { model.pauseRecording() } label: { Label("Pausieren", systemImage: "pause.fill") }
                            .buttonStyle(.bordered)
                            .disabled(model.recordingSessionId == nil)
                    }
                    Button(role: .destructive) { model.stopRecording() } label: { Label("Beenden", systemImage: "stop.fill") }
                        .buttonStyle(.borderedProminent)
                        .tint(.red)
                }
                if model.controlling { ProgressView() }
            }
            .disabled(!canControl)
            Picker("Aufnahmemodus", selection: Binding(
                get: { model.recordingMode },
                set: { mode in if let mode { model.setRecordingMode(mode) } }
            )) {
                ForEach(Self.modes, id: \.self) { mode in
                    Text(mode.label).tag(Optional(mode))
                }
            }
            .disabled(!canControl || model.recorderRecording)
            ForEach(model.status, id: \.self) { line in
                Text(line).font(.caption).foregroundStyle(.secondary)
            }
        } header: {
            Text("Rekorder")
        } footer: {
            Text(model.recorderRecording
                 ? "Den Aufnahmemodus kannst du ändern, wenn keine Aufnahme läuft."
                 : "Leistungsmodus: beste Tonqualität. Energiesparmodus: längere Laufzeit. Adaptiv: wählt selbst.")
        }
    }

    private var stateText: String {
        if model.recorderPaused { return "Aufnahme pausiert" }
        if model.recorderRecording { return "● Nimmt auf" }
        return "Verbunden"
    }
}

/// Battery symbol with fill level, a bolt while charging, red when low, and the percentage next to it.
struct BatteryBadge: View {
    let battery: RecorderBatteryState?

    var body: some View {
        HStack(spacing: 6) {
            BatteryShapeView(battery: battery)
                .frame(width: 34, height: 18)
            Text(battery.map { "\($0.percent) %" } ?? "–")
                .font(.subheadline.weight(.semibold).monospacedDigit())
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(battery?.text ?? "Akku unbekannt")
    }
}

private struct BatteryShapeView: View {
    let battery: RecorderBatteryState?

    private var fill: Color {
        guard let battery else { return .clear }
        if battery.low { return .red }
        if battery.charging { return .green }
        return .accentColor
    }

    var body: some View {
        GeometryReader { geo in
            let nub: CGFloat = 3
            let bodyWidth = geo.size.width - nub - 1
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: 4)
                    .stroke(Color.secondary, lineWidth: 1.6)
                    .frame(width: bodyWidth, height: geo.size.height)
                RoundedRectangle(cornerRadius: 1.5)
                    .fill(Color.secondary)
                    .frame(width: nub, height: geo.size.height * 0.4)
                    .offset(x: bodyWidth + 1)
                if let battery {
                    let inner = bodyWidth - 6
                    RoundedRectangle(cornerRadius: 2)
                        .fill(fill)
                        .frame(width: max(inner * CGFloat(min(max(battery.percent, 0), 100)) / 100, inner * 0.06),
                               height: geo.size.height - 6)
                        .offset(x: 3)
                    if battery.charging {
                        Image(systemName: "bolt.fill")
                            .font(.system(size: geo.size.height * 0.62, weight: .bold))
                            .foregroundStyle(.white)
                            .shadow(color: .black.opacity(0.35), radius: 0.5)
                            .frame(width: bodyWidth, height: geo.size.height)
                    }
                }
            }
        }
    }
}
