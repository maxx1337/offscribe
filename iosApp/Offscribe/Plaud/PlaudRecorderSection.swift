import Shared
import UIKit
import SwiftUI

/// The connected recorder at a glance: name, state, battery, round recording controls (E-024) and the recording
/// mode (E-030). Device details (firmware etc.) fold away, they are rarely needed.
struct PlaudRecorderSection: View {
    @Bindable var model: PlaudModel
    let name: String
    @State private var showsDetails = false

    private var canControl: Bool { model.busy == nil && !model.controlling }
    private static let modes: [RecordingMode] = [.performance, .adaptive, .energySaving]

    var body: some View {
        Section {
            VStack(spacing: 20) {
                header
                if model.recorderRecording, let clock = model.recordingClock {
                    RecordingElapsedView(clock: clock)
                }
                controls
            }
            .padding(.vertical, 8)
            modePicker
            if !model.status.isEmpty {
                DisclosureGroup("Gerätedetails", isExpanded: $showsDetails) {
                    ForEach(model.status, id: \.self) { line in
                        Text(line).font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
        } header: {
            Text("Rekorder")
        }
    }

    private var header: some View {
        HStack(spacing: 12) {
            Image(systemName: "recordingtape")
                .font(.title3)
                .foregroundStyle(.tint)
                .frame(width: 44, height: 44)
                .background(Color.accentColor.opacity(0.14), in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(name).font(.headline).lineLimit(1)
                RecorderStatePill(recording: model.recorderRecording, paused: model.recorderPaused)
            }
            Spacer(minLength: 8)
            BatteryBadge(battery: model.battery)
        }
    }

    private var controls: some View {
        HStack(alignment: .top, spacing: 40) {
            if !model.recorderRecording {
                RecorderControl(title: "Aufnahme starten", kind: .record) { model.startRecording() }
            } else {
                if model.recorderPaused {
                    RecorderControl(title: "Fortsetzen", kind: .resume) { model.resumeRecording() }
                        .disabled(model.recordingSessionId == nil)
                } else {
                    RecorderControl(title: "Pausieren", kind: .pause) { model.pauseRecording() }
                        .disabled(model.recordingSessionId == nil)
                }
                RecorderControl(title: "Beenden", kind: .stop) { model.stopRecording() }
            }
        }
        .frame(maxWidth: .infinity)
        .overlay(alignment: .topTrailing) {
            if model.controlling { ProgressView().accessibilityLabel("Rekorder antwortet") }
        }
        .disabled(!canControl)
    }

    private var modePicker: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Aufnahmemodus").font(.subheadline.weight(.semibold))
            Picker("Aufnahmemodus", selection: Binding(
                get: { model.recordingMode },
                set: { mode in if let mode { model.setRecordingMode(mode) } }
            )) {
                ForEach(Self.modes, id: \.self) { mode in
                    Text(Self.shortLabel(mode)).tag(Optional(mode))
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .disabled(!canControl || model.recorderRecording)
            Text(modeHint).font(.footnote).foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }

    private var modeHint: String {
        if model.recorderRecording { return "Den Modus kannst du ändern, wenn keine Aufnahme läuft." }
        switch model.recordingMode {
        case RecordingMode.performance: return "Beste Tonqualität."
        case RecordingMode.energySaving: return "Längere Laufzeit des Rekorders."
        case RecordingMode.adaptive: return "Der Rekorder wählt selbst."
        default: return "Leistung: beste Tonqualität. Sparmodus: längere Laufzeit. Adaptiv: wählt selbst."
        }
    }

    /// Short names that fit three segments on a small iPhone; the same words as on Android.
    private static func shortLabel(_ mode: RecordingMode) -> String {
        switch mode {
        case RecordingMode.performance: "Leistung"
        case RecordingMode.energySaving: "Sparmodus"
        default: "Adaptiv"
        }
    }
}

/// The running recording's time, large and centred like a stopwatch (tabular digits, so it does not jitter). Counts
/// once a second while running, stands still and dimmed while paused.
private struct RecordingElapsedView: View {
    let clock: RecordingClock

    var body: some View {
        if clock.paused {
            label(millis: clock.elapsedMillis(nowMillis: 0))
        } else {
            // Ticks on the recording's own second boundaries (from its start), like the recorder.
            TimelineView(.periodic(from: Date(timeIntervalSince1970: Double(clock.anchorMillis) / 1000), by: 1)) { context in
                label(millis: clock.elapsedMillis(nowMillis: Int64(context.date.timeIntervalSince1970 * 1000)))
            }
        }
    }

    private func label(millis: Int64) -> some View {
        Text(RecordingClock.Companion.shared.format(elapsedMillis: millis))
            .font(.system(.largeTitle, design: .rounded).weight(.semibold).monospacedDigit())
            .foregroundStyle(clock.paused ? .secondary : .primary)
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .frame(maxWidth: .infinity)
            .accessibilityLabel((clock.paused ? "Pausiert bei " : "Aufnahmezeit ")
                                + RecordingClock.Companion.shared.spoken(elapsedMillis: millis))
            .accessibilityAddTraits(.updatesFrequently)
    }
}

/// "Bereit", "Nimmt auf" (pulsing dot) or "Pausiert" as a small tinted capsule; the colors keep 4.5:1 on their wash.
private struct RecorderStatePill: View {
    let recording: Bool
    let paused: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let (text, icon, color): (String, String, Color) =
            paused ? ("Pausiert", "pause.circle.fill", .warningText)
            : recording ? ("Nimmt auf", "circle.fill", .errorText)
            : ("Bereit", "checkmark.circle.fill", .successText)
        Label {
            Text(text)
        } icon: {
            Image(systemName: icon)
                .imageScale(.small)
                .symbolEffect(.pulse, options: .repeating, isActive: recording && !paused && !reduceMotion)
        }
        .font(.footnote.weight(.semibold))
        .foregroundStyle(color)
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .background(color.opacity(0.14), in: Capsule())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Status: \(text)")
    }
}

/// A round transport button with its name below, like on a recorder: record (red dot in a ring), pause, resume, stop.
private struct RecorderControl: View {
    enum Kind { case record, pause, resume, stop }
    let title: String
    let kind: Kind
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 8) {
                disc.frame(width: 64, height: 64)
                Text(title)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(minWidth: 88)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressScaleStyle())
    }

    @ViewBuilder private var disc: some View {
        switch kind {
        case .record:
            ZStack {
                Circle().strokeBorder(Color.secondary, lineWidth: 3)
                Circle().fill(.recordFill).padding(9)
            }
        case .stop:
            Image(systemName: "stop.fill").font(.title2).foregroundStyle(.white)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(.recordFill, in: Circle())
        case .resume:
            Image(systemName: "play.fill").font(.title2).foregroundStyle(.labelOnAccent)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color.accentColor, in: Circle())
        case .pause:
            Image(systemName: "pause.fill").font(.title2).foregroundStyle(.primary)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Color(.tertiarySystemFill), in: Circle())
                .overlay(Circle().strokeBorder(Color.secondary, lineWidth: 1.5))
        }
    }
}

/// Shrinks a little while pressed; dims when disabled.
private struct PressScaleStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.94 : 1)
            .opacity(isEnabled ? 1 : 0.4)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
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
        // Fills need 3:1 against the row; the system green is too light on white.
        if battery.low { return .errorText }
        if battery.charging { return .successText }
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
