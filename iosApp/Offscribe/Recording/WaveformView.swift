import Shared
import SwiftUI

/// Seconds the skip buttons jump.
private let skipSeconds = 10.0

/// The player of a recording: a waveform as the progress bar (speech shows as spikes, pauses between transcribed
/// pieces are dimmed, the current piece is underlaid), times, skip buttons, play/pause and speed. Tapping the
/// waveform jumps there; dragging scrubs and jumps on release. Same layout as the Android `WaveformPlayer`.
struct WaveformPlayerView: View {
    let player: RecordingPlayer
    let segments: [TranscriptSegment]
    /// Index of the highlighted transcript piece, -1 for none.
    let currentPiece: Int
    /// Marks set on the Plaud recorder, in seconds; drawn as small flags above the bars.
    var marks: [Double] = []

    @State private var dragging: Double?
    @State private var cache = WaveformLayoutCache()

    var body: some View {
        let total = max(player.duration, 0.001)
        let shown = dragging ?? min(max(player.position, 0), total)
        VStack(spacing: 6) {
            waveform(total: total, shown: shown)
                .frame(height: 64)
            HStack {
                Text(timestamp(shown))
                    .font(.caption.monospacedDigit())
                    .fontWeight(dragging != nil ? .bold : .regular)
                    .foregroundStyle(dragging != nil ? Color.accentColor : Color.secondary)
                Spacer()
                Text("−" + timestamp(max(player.duration - shown, 0)))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
            // The waveform already says position and length.
            .accessibilityHidden(true)
            controls
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 20))
    }

    private var controls: some View {
        let label = PlaybackSpeed.shared.label(speed: player.speed)
        return HStack {
            Button { player.cycleSpeed() } label: {
                Text(label).font(.subheadline.monospacedDigit().weight(.semibold))
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.capsule)
            .accessibilityLabel("Geschwindigkeit \(label)")
            .accessibilityHint("Tippen zum Ändern")
            .frame(maxWidth: .infinity, alignment: .leading)

            HStack(spacing: 20) {
                Button { player.skip(by: -skipSeconds) } label: {
                    Image(systemName: "gobackward.10").font(.title2)
                }
                .accessibilityLabel("\(Int(skipSeconds)) Sekunden zurück")
                Button { player.toggle() } label: {
                    // Explicit label color: `.borderedProminent` draws white, unreadable on the light dark-mode accent.
                    Image(systemName: player.playing ? "pause.fill" : "play.fill")
                        .font(.title)
                        .foregroundStyle(.labelOnAccent)
                        .frame(width: 60, height: 60)
                        .background(Color.accentColor, in: Circle())
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(player.playing ? "Pause" : "Abspielen")
                Button { player.skip(by: skipSeconds) } label: {
                    Image(systemName: "goforward.10").font(.title2)
                }
                .accessibilityLabel("\(Int(skipSeconds)) Sekunden vor")
            }

            Color.clear.frame(maxWidth: .infinity, maxHeight: 1)
        }
    }

    private func waveform(total: Double, shown: Double) -> some View {
        GeometryReader { geo in
            let width = max(geo.size.width, 1)
            let barWidth: CGFloat = 3
            let gap: CGFloat = 2
            let count = max(1, Int((width + gap) / (barWidth + gap)))
            let layout = cache.layout(waveform: player.waveform, segments: segments, count: count, duration: total)
            let current = currentPiece >= 0 && currentPiece < segments.count ? segments[currentPiece] : nil
            Canvas { context, size in
                let step = size.width / CGFloat(count)
                let progressX = CGFloat(min(max(shown / total, 0), 1)) * size.width
                if let current {
                    let from = CGFloat(min(max(current.startSeconds / total, 0), 1)) * size.width
                    let to = CGFloat(min(max(current.endSeconds / total, 0), 1)) * size.width
                    if to > from {
                        let rect = CGRect(x: from, y: 0, width: max(to - from, barWidth), height: size.height)
                        context.fill(Path(roundedRect: rect, cornerRadius: 6), with: .color(Color.accentColor.opacity(0.14)))
                    }
                }
                for i in 0..<count {
                    let x = CGFloat(i) * step + (step - barWidth) / 2
                    let level = i < layout.heights.count ? CGFloat(layout.heights[i]) : 0
                    let h = max(3, level * size.height)
                    let speech = i < layout.speech.count ? layout.speech[i] : true
                    let played = x + barWidth / 2 <= progressX
                    let color: Color = switch (played, speech) {
                    case (true, true): .accentColor
                    case (true, false): .accentColor.opacity(0.45)
                    case (false, true): .secondary.opacity(0.6)
                    case (false, false): .secondary.opacity(0.28)
                    }
                    let rect = CGRect(x: x, y: (size.height - h) / 2, width: barWidth, height: h)
                    context.fill(Path(roundedRect: rect, cornerRadius: barWidth / 2), with: .color(color))
                }
                // Marks: a thin line with a small flag at the top.
                for mark in marks {
                    let x = CGFloat(min(max(mark / total, 0), 1)) * size.width
                    context.fill(Path(CGRect(x: x - 0.75, y: 0, width: 1.5, height: size.height)), with: .color(.warningText))
                    var flag = Path()
                    flag.move(to: CGPoint(x: x, y: 0))
                    flag.addLine(to: CGPoint(x: x + 7, y: 2.5))
                    flag.addLine(to: CGPoint(x: x, y: 5))
                    flag.closeSubpath()
                    context.fill(flag, with: .color(.warningText))
                }
                let head: CGFloat = 2
                let headRect = CGRect(x: min(max(progressX - head / 2, 0), size.width - head), y: 0, width: head, height: size.height)
                context.fill(Path(roundedRect: headRect, cornerRadius: head / 2), with: .color(.accentColor))
            }
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { value in dragging = seconds(at: value.location.x, width: width, total: total) }
                    .onEnded { value in
                        player.seek(to: seconds(at: value.location.x, width: width, total: total), play: player.playing)
                        dragging = nil
                    }
            )
        }
        .accessibilityElement()
        .accessibilityLabel("Position in der Aufnahme")
        .accessibilityValue("\(timestamp(shown)) von \(timestamp(total))")
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: player.skip(by: skipSeconds)
            case .decrement: player.skip(by: -skipSeconds)
            default: break
            }
        }
    }

    private func seconds(at x: CGFloat, width: CGFloat, total: Double) -> Double {
        Double(min(max(x / width, 0), 1)) * total
    }

    private func timestamp(_ seconds: Double) -> String {
        TranscriptFormat.shared.timestamp(seconds: seconds)
    }
}

/// Bar heights and speech mask for one width; recomputed only when the waveform, the width or the length change,
/// not on every position update.
@MainActor
final class WaveformLayoutCache {
    struct Layout {
        var heights: [Float] = []
        var speech: [Bool] = []
    }

    private var key: (ObjectIdentifier?, Int, Double, Int)?
    private var cached = Layout()

    func layout(waveform: Waveform?, segments: [TranscriptSegment], count: Int, duration: Double) -> Layout {
        // The transcript can arrive or change while the view is open (transcription finished).
        var hasher = Hasher()
        for s in segments {
            hasher.combine(s.startSeconds)
            hasher.combine(s.endSeconds)
        }
        let newKey = (waveform.map { ObjectIdentifier($0) }, count, duration, hasher.finalize())
        if let key, key == newKey { return cached }
        var layout = Layout()
        if let waveform {
            let bars = waveform.bars(count: Int32(count))
            layout.heights = (0..<Int(bars.size)).map { bars.get(index: Int32($0)) }
        }
        let mask = Waveform.companion.speechMask(count: Int32(count), durationSeconds: duration, segments: segments)
        layout.speech = (0..<Int(mask.size)).map { mask.get(index: Int32($0)) }
        key = newKey
        cached = layout
        return layout
    }
}
