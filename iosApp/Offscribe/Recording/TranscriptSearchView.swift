import Shared
import SwiftUI

/// Filters and hits of the search over all transcripts (shared `TranscriptSearch`); a tap opens the recording
/// at that piece. `result` is nil while searching.
struct TranscriptSearchResults: View {
    let query: String
    let result: SearchResult?
    @Binding var period: SearchPeriod
    @Binding var personId: Int64?
    let people: [SpeakerProfile]
    let onOpen: (SearchHit) -> Void

    private static let periods: [SearchPeriod] = [.all, .week, .month, .year]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("Zeitraum", selection: $period) {
                ForEach(Self.periods, id: \.self) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)

            if !people.isEmpty {
                Menu {
                    Button("Alle Sprecher") { personId = nil }
                    ForEach(people, id: \.id) { p in
                        Button(p.name) { personId = p.id }
                    }
                } label: {
                    Label(people.first { $0.id == personId }?.name ?? "Alle Sprecher", systemImage: "person.2")
                }
            }

            content
        }
    }

    @ViewBuilder private var content: some View {
        if TranscriptSearch.shared.terms(query: query).isEmpty {
            Text("Ein Wort mit mindestens \(TranscriptSearch.shared.MIN_QUERY_LENGTH) Zeichen eingeben.")
                .font(.callout).foregroundStyle(.secondary)
        } else if let result {
            if result.hits.isEmpty {
                Text("Keine Treffer.").font(.callout).foregroundStyle(.secondary)
            } else {
                Text(summary(result)).font(.subheadline.bold())
                ForEach(groups(result.hits), id: \.first!.recordingId) { group in
                    let first = group.first!
                    Text("\(first.title) · \(Self.start(first.startedAtMillis))")
                        .font(.subheadline)
                        .padding(.top, 4)
                    ForEach(group.indices, id: \.self) { i in
                        hitRow(group[i])
                    }
                }
            }
        } else {
            ProgressView()
        }
    }

    private func hitRow(_ hit: SearchHit) -> some View {
        let place = hit.pieceIndex < 0 ? "Titel" : TranscriptFormat.shared.timestamp(seconds: hit.startSeconds)
        return Button { onOpen(hit) } label: {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Text(place).font(.caption.monospacedDigit()).foregroundStyle(.tint)
                Text(Self.highlighted(hit)).font(.callout).foregroundStyle(.primary).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .padding(10)
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
        }
        .buttonStyle(.plain)
        .accessibilityHint("Öffnet die Aufnahme an dieser Stelle")
    }

    private func summary(_ result: SearchResult) -> String {
        let count = result.truncated ? "Die ersten \(result.hits.count) Treffer" : "\(result.hits.count) Treffer"
        let recordings = result.recordingCount == 1 ? "1 Aufnahme" : "\(result.recordingCount) Aufnahmen"
        return "\(count) in \(recordings)"
    }

    /// Consecutive hits of one recording (the core sorts by recording).
    private func groups(_ hits: [SearchHit]) -> [[SearchHit]] {
        var out: [[SearchHit]] = []
        for hit in hits {
            if let last = out.last?.last, last.recordingId == hit.recordingId {
                out[out.count - 1].append(hit)
            } else {
                out.append([hit])
            }
        }
        return out
    }

    /// The snippet with matches in bold; the core's ranges count UTF-16 units, like NSRange.
    private static func highlighted(_ hit: SearchHit) -> AttributedString {
        var text = AttributedString(hit.snippet)
        for r in hit.highlights {
            let ns = NSRange(location: Int(r.start), length: Int(r.end - r.start))
            if let range = Range(ns, in: text) {
                text[range].inlinePresentationIntent = .stronglyEmphasized
            }
        }
        return text
    }

    private static func start(_ millis: Int64) -> String {
        Date(timeIntervalSince1970: Double(millis) / 1000).formatted(date: .numeric, time: .shortened)
    }
}
