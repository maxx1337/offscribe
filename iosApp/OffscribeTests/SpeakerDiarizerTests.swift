import XCTest
import Shared
@testable import Offscribe

/// Speaker diarization with pyannote and CAM++ inside the app (E-013), like SpeakerDiarizerTest on Android.
/// Needs `scripts/fetch-speaker-model.sh --ios` and `scripts/fetch-asr-model.sh --ios-test` (the CI does both).
/// Only one real voice is available as test audio: the checks are about plumbing and stability, not accuracy.
final class SpeakerDiarizerTests: XCTestCase {
    private func clip() throws -> [Float] {
        let bundle = Bundle(for: Self.self)
        guard let dir = bundle.url(forResource: "fastconformer-de-int8", withExtension: nil, subdirectory: "Model")
            ?? bundle.url(forResource: "fastconformer-de-int8", withExtension: nil)
        else { throw XCTSkip("Testclip fehlt: scripts/fetch-asr-model.sh --ios-test") }
        return try AudioFileReaderTests.read16k(dir.appendingPathComponent("de.wav"))
    }

    private func diarizer() throws -> SpeakerDiarizer {
        let paths: SpeakerModels.Paths
        do { paths = try SpeakerModels.locate() } catch { throw XCTSkip("Sprechermodell fehlt: \(error.localizedDescription)") }
        return try SpeakerDiarizer(paths: paths, numThreads: 2)
    }

    private func repeated(_ clip: [Float], _ repeats: Int) -> [Float] {
        var audio = [Float](repeating: 0, count: 8_000)
        for _ in 0..<repeats {
            audio += clip
            audio += [Float](repeating: 0, count: 24_000)
        }
        return audio
    }

    func testEmbeddingsAreStableForTheSameVoice() throws {
        let d = try diarizer()
        let clip = try clip()
        var rng = SystemRandomNumberGenerator()
        let noisy = clip.map { $0 + Float.random(in: -0.001...0.001, using: &rng) }
        let a = d.embed(clip)
        XCTAssertEqual(a.count, d.dimension)
        let same = VoicePrintKt.cosineSimilarity(a: SpeakerDiarizer.kotlin(a), b: SpeakerDiarizer.kotlin(d.embed(noisy)))
        print("speakers (iOS): same=\(same) dim=\(d.dimension)")
        XCTAssertGreaterThan(same, 0.9)
    }

    func testChunksOfOneVoiceAreJoined() throws {
        let d = try diarizer()
        let audio = repeated(try clip(), 6) // ~27 s
        var chunks: [Double] = []
        let long = LongFormDiarizer(diarizer: d, chunkSeconds: 10) { chunks.append($0) }
        var pos = 0
        while pos < audio.count {
            let n = min(7919, audio.count - pos)
            long.accept(Array(audio[pos..<(pos + n)]))
            pos += n
        }
        let result = try long.finish()
        let speakers = result.speakers
        print("speakers (iOS, 10-s chunks): \(speakers.map { "\($0.key)=\($0.speechSeconds)" })")
        XCTAssertEqual(chunks, [0, 10, 20])
        XCTAssertFalse(speakers.isEmpty)
        let main = speakers.indices.max { speakers[$0].speechSeconds < speakers[$1].speechSeconds }!
        let mainChunks = Set(result.turns.filter { Int($0.speaker) == main }.map { Int($0.startSeconds / 10) })
        XCTAssertGreaterThanOrEqual(mainChunks.count, 2, "main speaker in chunks \(mainChunks)")

        let summary = try SpeakerStore.recognize(
            result, pieces: [TranscriptPiece(startSeconds: 0.5, endSeconds: 3.5, text: "Alles hat ein Ende")],
            dimension: d.dimension, diarizeMillis: long.millis
        )
        XCTAssertEqual(summary.labels.count, speakers.count)
        XCTAssertEqual(summary.pieceSpeakers.count, 1)
    }
}
