import ActivityKit
import SwiftUI
import WidgetKit

@main
struct OffscribeWidgets: WidgetBundle {
    var body: some Widget {
        RecordingLiveActivity()
    }
}

/// Lock screen and Dynamic Island while a recording runs (or, while connected for automatic transfer, its state).
/// Colors: system label colors on the system background, so text keeps its contrast in light and dark mode; red only
/// for the recording dot (an icon, 3:1 is enough) and for the "Nimmt auf" text on the always dark Dynamic Island.
struct RecordingLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: RecordingActivityAttributes.self) { context in
            LockScreenView(state: context.state)
                .padding(16)
                .activitySystemActionForegroundColor(.primary)
        } dynamicIsland: { context in
            let state = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    StateIcon(state: state, size: 36)
                        .padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(spacing: 2) {
                        Text(state.title)
                            .font(.headline)
                            .foregroundStyle(state.phase == .recording ? Color.red : .white)
                        Text(state.deviceName)
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.75))
                            .lineLimit(1)
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    ElapsedText(state: state)
                        .font(.title3.weight(.semibold).monospacedDigit())
                        .foregroundStyle(.white)
                        .padding(.trailing, 4)
                }
            } compactLeading: {
                StateIcon(state: state, size: 22)
            } compactTrailing: {
                ElapsedText(state: state, placeholder: state.phase == .connected ? "" : nil)
                    .font(.footnote.weight(.semibold).monospacedDigit())
                    .foregroundStyle(state.phase == .recording ? Color.red : .white)
                    .frame(maxWidth: 58, alignment: .trailing)
            } minimal: {
                StateIcon(state: state, size: 22)
            }
        }
    }
}

private struct LockScreenView: View {
    let state: RecordingActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 14) {
            StateIcon(state: state, size: 44)
            VStack(alignment: .leading, spacing: 2) {
                Text(state.title)
                    .font(.headline)
                    .foregroundStyle(.primary)
                Text(subtitle)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            if state.isRecording {
                ElapsedText(state: state)
                    .font(.system(size: 34, weight: .semibold).monospacedDigit())
                    .foregroundStyle(state.phase == .paused ? .secondary : .primary)
                    .frame(maxWidth: 140, alignment: .trailing)
            }
        }
        .accessibilityElement(children: .combine)
    }

    private var subtitle: String {
        var parts = [state.deviceName]
        if state.source == .recorder, let battery = state.batteryPercent { parts.append("Akku \(battery) %") }
        if state.phase == .waiting { return "Offscribe verbindet sich, sobald er in der Nähe ist" }
        return parts.joined(separator: " · ")
    }
}

/// Counts by itself (`Text(timerInterval:)`), also while the app sleeps; stands still while paused.
private struct ElapsedText: View {
    let state: RecordingActivityAttributes.ContentState
    var placeholder: String?

    var body: some View {
        if let range = state.timerRange {
            Text(timerInterval: range, pauseTime: state.phase == .paused ? state.pausedAt : nil, countsDown: false, showsHours: true)
                .multilineTextAlignment(.trailing)
        } else {
            Text(placeholder ?? "")
        }
    }
}

/// Red dot while recording, pause symbol while paused, the recorder while connected or waiting.
private struct StateIcon: View {
    let state: RecordingActivityAttributes.ContentState
    let size: CGFloat

    var body: some View {
        let symbol: String = switch state.phase {
        case .recording: state.source == .phone ? "mic.fill" : "record.circle.fill"
        case .paused: "pause.circle.fill"
        case .connected: "recordingtape"
        case .waiting: "antenna.radiowaves.left.and.right.slash"
        }
        let tint: Color = switch state.phase {
        case .recording: .red
        case .paused: .orange
        case .connected, .waiting: .teal
        }
        Image(systemName: symbol)
            .font(.system(size: size * 0.5, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(0.18), in: Circle())
            .accessibilityHidden(true)
    }
}
