import XCTest
@testable import Offscribe

/// Ogg Opus through the shared demuxer and Apple's Opus decoder, like OggOpusDecoderTest on Android.
/// Test files: testdata/opus (synthetic tones, scripts/make-opus-testdata.py).
final class OggOpusFileReaderTests: XCTestCase {
    private func fixture(_ name: String) throws -> URL {
        let bundle = Bundle(for: Self.self)
        guard let url = bundle.url(forResource: name, withExtension: nil, subdirectory: "opus")
            ?? bundle.url(forResource: name, withExtension: nil)
        else { throw XCTSkip("Testdatei \(name) fehlt im Test-Bundle") }
        return url
    }

    private struct Decoded {
        let samples: [Float]
        let seconds: Double
        let progress: [Double]
    }

    private func read(_ name: String) throws -> Decoded {
        var samples: [Float] = []
        var progress: [Double] = []
        let seconds = try AudioFileReader.read(try fixture(name), onProgress: { progress.append($0) }) { samples += $0 }
        return Decoded(samples: samples, seconds: seconds, progress: progress)
    }

    /// Power of [frequency] in a window, relative to the window's total power (Goertzel).
    private func share(_ samples: [Float], from: Double, to: Double, frequency: Double, rate: Double = 16_000) -> Double {
        let window = samples[Int(from * rate)..<Int(to * rate)]
        let coefficient = 2 * cos(2 * Double.pi * frequency / rate)
        var s1 = 0.0, s2 = 0.0
        for x in window {
            let s = Double(x) + coefficient * s1 - s2
            s2 = s1
            s1 = s
        }
        let power = s1 * s1 + s2 * s2 - coefficient * s1 * s2
        let total = window.reduce(0.0) { $0 + Double($1) * Double($1) } * Double(window.count) / 2
        return power / total
    }

    func testDecodesOggOpusTo16kMono() throws {
        let decoded = try read("tone.opus")
        print("OggOpus: \(decoded.samples.count) samples at 16 kHz, \(decoded.seconds) s")
        // Pre-skip and end padding removed: the 2.0 s that were encoded.
        XCTAssertEqual(decoded.seconds, 2.0, accuracy: 0.001)
        XCTAssertEqual(Double(decoded.samples.count), 32_000, accuracy: 100)
        XCTAssertGreaterThan(share(decoded.samples, from: 0.2, to: 0.8, frequency: 440), 0.9)
        XCTAssertGreaterThan(share(decoded.samples, from: 1.2, to: 1.8, frequency: 1000), 0.9)
        XCTAssertLessThan(share(decoded.samples, from: 0.2, to: 0.8, frequency: 1000), 0.05)
        XCTAssertEqual(decoded.progress.last ?? 0, 1, accuracy: 0.001)
    }

    func testMissingPageIsConcealedAndKeepsTheTime() throws {
        // tone-gap.opus: the page of 0.4-0.6 s is missing, as after a pause from the app; filled with lost frames.
        let decoded = try read("tone-gap.opus")
        XCTAssertEqual(decoded.seconds, 2.0, accuracy: 0.001)
        XCTAssertEqual(Double(decoded.samples.count), 32_000, accuracy: 100)
        XCTAssertGreaterThan(share(decoded.samples, from: 0.1, to: 0.35, frequency: 440), 0.9)
        XCTAssertGreaterThan(share(decoded.samples, from: 1.2, to: 1.8, frequency: 1000), 0.9)
    }

    func testPlaudExtraStreamDecodesToTheSameAudio() throws {
        let plain = try read("tone.opus")
        let plaud = try read("tone-plaud.opus")
        XCTAssertEqual(plain.samples, plaud.samples)
    }

    func testRecognizesOggAndRejectsBrokenFiles() throws {
        XCTAssertTrue(OggOpusFileReader.isOgg(try fixture("tone.opus")))
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).opus")
        defer { try? FileManager.default.removeItem(at: url) }
        var bytes = try Data(contentsOf: try fixture("tone.opus"))
        bytes[bytes.count / 2] ^= 0xff
        try bytes.write(to: url)
        XCTAssertThrowsError(try AudioFileReader.read(url) { _ in })
    }

    func testOggWithoutOpusIsHandedToAVAudioFile() throws {
        // AVAudioFile cannot read Ogg Vorbis either, but the error must come from there, not from the Opus path.
        do {
            _ = try read("tone-vorbis.ogg")
        } catch {
            XCTAssertFalse(OggOpusFileReader.isNotOpus(error), "\(error)")
        }
    }
}
