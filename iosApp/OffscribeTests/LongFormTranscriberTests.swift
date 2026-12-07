import AVFoundation
import XCTest
@testable import Offscribe

/// Long recordings: bundled Silero VAD, 16 kHz conversion and FastConformer, like LongFormTranscriberTest on Android.
/// Needs `scripts/fetch-asr-model.sh --ios-test` (the CI does this); skipped otherwise.
final class LongFormTranscriberTests: XCTestCase {
    private static let sentence = "Alles hat ein Ende, nur die Wurst hat zwei."

    private func modelDir() throws -> URL {
        let bundle = Bundle(for: Self.self)
        guard let dir = bundle.url(forResource: "fastconformer-de-int8", withExtension: nil, subdirectory: "Model")
            ?? bundle.url(forResource: "fastconformer-de-int8", withExtension: nil)
        else { throw XCTSkip("Modell fehlt: scripts/fetch-asr-model.sh --ios-test") }
        return dir
    }

    /// Letters only, lower case: VAD may split the sentence at its comma, which changes punctuation.
    private func words(_ text: String) -> [String] {
        text.lowercased()
            .map { $0.isLetter || $0 == " " ? $0 : " " }
            .reduce(into: "") { $0.append($1) }
            .split(separator: " ")
            .map(String.init)
    }

    func testBundledVadModelMatchesItsHash() throws {
        XCTAssertNoThrow(try VoiceActivityDetector.bundledModelPath())
    }

    func testTranscribesRepeatedClipWithPausesPieceByPiece() throws {
        let dir = try modelDir()
        let clip = try AudioFileReaderTests.read16k(dir.appendingPathComponent("de.wav"))
        let repeats = 8
        var audio = [Float](repeating: 0, count: 16_000) // 1 s silence first
        for _ in 0..<repeats {
            audio += clip
            audio += [Float](repeating: 0, count: 24_000) // 1.5 s pause
        }

        let stt = try SpeechToText(spec: .fastConformerDe, dir: dir, numThreads: 2)
        var seen: [Double] = []
        let transcriber = try LongFormTranscriber(stt: stt) { seen.append($0.startSeconds) }
        var pos = 0
        while pos < audio.count { // odd chunk size on purpose
            let n = min(3001, audio.count - pos)
            try transcriber.accept(Array(audio[pos..<(pos + n)]))
            pos += n
        }
        let pieces = try transcriber.finish()
        print("long-form (iOS):\n\(TranscriptPieces.withTimestamps(pieces))")

        XCTAssertEqual(transcriber.seconds, Double(audio.count) / 16_000, accuracy: 0.001)
        XCTAssertEqual(seen, pieces.map(\.startSeconds))
        XCTAssertTrue((repeats...(2 * repeats)).contains(pieces.count), "pieces: \(pieces.count)")
        XCTAssertTrue(zip(pieces, pieces.dropFirst()).allSatisfy { $0.endSeconds <= $1.startSeconds })
        XCTAssertEqual(words(TranscriptPieces.plain(pieces)), Array(repeating: words(Self.sentence), count: repeats).flatMap { $0 })
    }

    func testReadsFileAndTranscribes() throws {
        let dir = try modelDir()
        let stt = try SpeechToText(spec: .fastConformerDe, dir: dir, numThreads: 2)
        let transcriber = try LongFormTranscriber(stt: stt)
        let seconds = try AudioFileReader.read(dir.appendingPathComponent("de.wav")) { try transcriber.accept($0) }
        let pieces = try transcriber.finish()
        XCTAssertEqual(transcriber.seconds, seconds, accuracy: 0.05)
        XCTAssertEqual(words(TranscriptPieces.plain(pieces)), words(Self.sentence))
    }
}

final class AudioFileReaderTests: XCTestCase {
    static func read16k(_ url: URL) throws -> [Float] {
        var all: [Float] = []
        try AudioFileReader.read(url) { all += $0 }
        return all
    }

    /// A synthetic 44.1 kHz stereo tone: length and level must survive the conversion to 16 kHz mono.
    func testConvertsStereo44kTo16kMono() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).wav")
        defer { try? FileManager.default.removeItem(at: url) }
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let frames = AVAudioFrameCount(44_100 * 3)
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
        buffer.frameLength = frames
        for i in 0..<Int(frames) {
            let v = Float(0.5 * sin(2 * Double.pi * 440 * Double(i) / 44_100))
            buffer.floatChannelData![0][i] = v
            buffer.floatChannelData![1][i] = v
        }
        do {
            let file = try AVAudioFile(forWriting: url, settings: format.settings)
            try file.write(from: buffer)
        }

        var progress: [Double] = []
        var samples: [Float] = []
        let seconds = try AudioFileReader.read(url, onProgress: { progress.append($0) }) { samples += $0 }
        XCTAssertEqual(seconds, 3, accuracy: 0.001)
        XCTAssertEqual(Double(samples.count), 48_000, accuracy: 200)
        XCTAssertEqual(progress.last ?? 0, 1, accuracy: 0.001)
        let middle = samples[8_000..<40_000]
        let rms = sqrt(middle.reduce(0) { $0 + $1 * $1 } / Float(middle.count))
        print("AudioFileReader: 44.1 kHz stereo sine (RMS 0.354 per channel) -> 16 kHz mono RMS \(rms)")
        XCTAssertTrue(rms > 0.2 && rms < 0.8, "RMS \(rms)")
    }
}
