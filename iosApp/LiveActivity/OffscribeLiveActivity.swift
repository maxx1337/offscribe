import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct OffscribeWidgets: WidgetBundle {
    var body: some Widget {
        RecordingLiveActivity()
    }
}

/// Lock screen and Dynamic Island while a recording runs: state, time, the level as a waveform (iPhone microphone
/// only, like Voice Memos) and buttons to pause, resume and stop (`RecordingControlIntent`, runs in the app).
/// After a recording on the recorder: its transfer to the iPhone with progress, then the result (E-032).
/// Colors: system label colors on the system background, so text keeps its contrast in light and dark mode; system red
/// only for icons and the waveform (graphics, 3:1 is enough), `islandRecording` for red on the always black island.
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
                            .foregroundStyle(state.phase == .recording ? Color.islandRecording : .white)
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                        Text(state.deviceName)
                            .font(.caption)
                            .foregroundStyle(.white.opacity(0.75))
                            .lineLimit(1)
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Group {
                        if state.phase.isTransfer {
                            PercentText(state: state)
                        } else {
                            ElapsedText(state: state)
                        }
                    }
                    .font(.title3.weight(.semibold).monospacedDigit())
                    .foregroundStyle(.white)
                    .padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    if state.phase.isTransfer {
                        TransferProgress(state: state, onBlack: true)
                            .padding(.horizontal, 4)
                    } else {
                        HStack(spacing: 12) {
                            if let levels = state.levels {
                                LevelWaveform(levels: levels, paused: state.phase == .paused, onBlack: true)
                                    .frame(height: 32)
                            }
                            Spacer(minLength: 0)
                            ControlButtons(state: state, size: 40, onBlack: true)
                        }
                        .padding(.horizontal, 4)
                    }
                }
            } compactLeading: {
                StateIcon(state: state, size: 22)
            } compactTrailing: {
                Group {
                    if state.phase.isTransfer {
                        PercentText(state: state)
                    } else {
                        ElapsedText(state: state)
                    }
                }
                .font(.footnote.weight(.semibold).monospacedDigit())
                .foregroundStyle(state.phase == .recording ? Color.islandRecording : .white)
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
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 6) {
                Text(state.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                Text("·")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                Text(subtitle)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                Spacer(minLength: 0)
            }
            .accessibilityElement(children: .combine)
            if state.phase.isTransfer {
                HStack(spacing: 12) {
                    StateIcon(state: state, size: 44)
                    TransferProgress(state: state, onBlack: false)
                    PercentText(state: state)
                        .font(.title2.weight(.semibold).monospacedDigit())
                        .foregroundStyle(.primary)
                        .frame(minWidth: 56, alignment: .trailing)
                }
            } else {
                HStack(spacing: 12) {
                    if let levels = state.levels {
                        LevelWaveform(levels: levels, paused: state.phase == .paused, onBlack: false)
                            .frame(height: 40)
                    } else {
                        StateIcon(state: state, size: 44)
                    }
                    Spacer(minLength: 0)
                    ElapsedText(state: state)
                        .font(.title.weight(.semibold).monospacedDigit())
                        .foregroundStyle(state.phase == .paused ? .secondary : .primary)
                        .minimumScaleFactor(0.6)
                        .lineLimit(1)
                        .frame(maxWidth: 90, alignment: .trailing)
                    ControlButtons(state: state, size: 40, onBlack: false)
                }
            }
        }
    }

    private var subtitle: String {
        var parts = [state.deviceName]
        if state.source == .recorder, let battery = state.batteryPercent { parts.append("Akku \(battery) %") }
        return parts.joined(separator: " · ")
    }
}

/// The transfer: a bar while it runs (moving without a known percentage), the step below it, the result after it.
private struct TransferProgress: View {
    let state: RecordingActivityAttributes.ContentState
    let onBlack: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if state.phase == .transferring {
                // Empty while waiting for the download: no number rather than a wrong one.
                ProgressView(value: Double(state.transferPercent ?? 0), total: 100)
                    .tint(onBlack ? .white : .accentColor)
                    .accessibilityHidden(true)
            }
            if let detail = state.transferDetail {
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(onBlack ? Color.white.opacity(0.75) : .secondary)
                    .lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// "42 %" while transferring, a sign once it ended.
private struct PercentText: View {
    let state: RecordingActivityAttributes.ContentState

    var body: some View {
        switch state.phase {
        case .transferring:
            Text(state.transferPercent.map { "\($0) %" } ?? "")
        case .transferred:
            Image(systemName: "checkmark").accessibilityLabel("Fertig")
        default:
            Image(systemName: "exclamationmark").accessibilityLabel("Unterbrochen")
        }
    }
}

/// Counts by itself (`Text(timerInterval:)`), also while the app sleeps; stands still while paused.
private struct ElapsedText: View {
    let state: RecordingActivityAttributes.ContentState

    var body: some View {
        if let range = state.timerRange {
            Text(timerInterval: range, pauseTime: state.phase == .paused ? state.pausedAt : nil, countsDown: false, showsHours: true)
                .multilineTextAlignment(.trailing)
        } else {
            // The start is not known yet (the recorder sent no time): no number rather than a wrong one.
            Text("")
        }
    }
}

/// The level of the last seconds as bars, like Voice Memos: newest on the right, dots for the part still to come.
/// Gray while paused. Decoration only: VoiceOver reads the state and the time instead.
private struct LevelWaveform: View {
    let levels: [UInt8]
    let paused: Bool
    let onBlack: Bool

    var body: some View {
        let bars = Array(levels.suffix(RecordingLevels.visibleBars))
        let dots = RecordingLevels.visibleBars + RecordingLevels.futureDots - bars.count
        let barColor: Color = paused ? (onBlack ? .white.opacity(0.5) : .secondary) : (onBlack ? .islandRecording : .red)
        let dotColor: Color = onBlack ? .white.opacity(0.45) : .secondary
        GeometryReader { geometry in
            let height = geometry.size.height
            HStack(alignment: .center, spacing: 2) {
                ForEach(Array(bars.enumerated()), id: \.offset) { _, level in
                    let fraction = CGFloat(level) / CGFloat(RecordingLevels.maxValue)
                    Capsule()
                        .fill(barColor)
                        .frame(width: 2.5, height: max(3, height * fraction))
                }
                ForEach(0..<max(0, dots), id: \.self) { _ in
                    Circle()
                        .fill(dotColor)
                        .frame(width: 2.5, height: 2.5)
                }
            }
            .frame(maxHeight: .infinity)
        }
        .frame(width: CGFloat(RecordingLevels.visibleBars + RecordingLevels.futureDots) * 4.5)
        .accessibilityHidden(true)
    }
}

/// Pause or resume (when possible) and stop. iOS runs the intent in the app, in the background.
private struct ControlButtons: View {
    let state: RecordingActivityAttributes.ContentState
    let size: CGFloat
    let onBlack: Bool

    var body: some View {
        HStack(spacing: 10) {
            if state.canPause == true {
                let paused = state.phase == .paused
                Button(intent: RecordingControlIntent(paused ? .resume : .pause)) {
                    Image(systemName: paused ? "play.fill" : "pause.fill")
                        .font(.system(size: size * 0.4, weight: .semibold))
                        .foregroundStyle(onBlack ? Color.white : Color.primary)
                        .frame(width: size, height: size)
                        .background(onBlack ? Color.white.opacity(0.22) : Color.primary.opacity(0.12), in: Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(paused ? "Fortsetzen" : "Pausieren")
            }
            Button(intent: RecordingControlIntent(.stop)) {
                // Like Voice Memos: a red square in a ring.
                RoundedRectangle(cornerRadius: size * 0.08)
                    .fill(onBlack ? Color.islandRecording : Color.red)
                    .frame(width: size * 0.4, height: size * 0.4)
                    .frame(width: size, height: size)
                    .overlay(Circle().strokeBorder(onBlack ? Color.white : Color.primary, lineWidth: 2.5))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Aufnahme beenden")
        }
    }
}

/// Red dot (or microphone) while recording, pause symbol while paused, arrow, check or warning for the transfer.
private struct StateIcon: View {
    let state: RecordingActivityAttributes.ContentState
    let size: CGFloat

    var body: some View {
        let symbol: String = switch state.phase {
        case .recording: state.source == .phone ? "mic.fill" : "record.circle.fill"
        case .paused: "pause.circle.fill"
        case .transferring: "arrow.down.circle.fill"
        case .transferred: "checkmark.circle.fill"
        case .transferFailed: "exclamationmark.triangle.fill"
        }
        let tint: Color = switch state.phase {
        case .recording: .red
        case .paused, .transferFailed: .orange
        case .transferring: .teal
        case .transferred: .green
        }
        Image(systemName: symbol)
            .font(.system(size: size * 0.5, weight: .semibold))
            .foregroundStyle(tint)
            .frame(width: size, height: size)
            .background(tint.opacity(0.18), in: Circle())
            .accessibilityHidden(true)
    }
}
