import XCTest
@testable import Offscribe

/// Loads the real model with sherpa-onnx and transcribes the short German test clip.
/// Needs `scripts/fetch-asr-model.sh --ios-test` (the CI does this); skipped otherwise.
final class SpeechToTextTests: XCTestCase {
    func testTranscribesGermanClip() throws {
        let bundle = Bundle(for: Self.self)
        guard let dir = bundle.url(forResource: "fastconformer-de-int8", withExtension: nil, subdirectory: "Model")
            ?? bundle.url(forResource: "fastconformer-de-int8", withExtension: nil)
        else { throw XCTSkip("Modell fehlt: scripts/fetch-asr-model.sh --ios-test") }
        let spec = ModelSpec.fastConformerDe
        XCTAssertEqual(ModelInstaller.check(spec, dir: dir), .ready)

        let stt = try SpeechToText(spec: spec, dir: dir)
        let audio = try MonoAudio.read(dir.appendingPathComponent("de.wav"), maxSeconds: SpeechToText.maxSeconds)
        XCTAssertEqual(audio.sampleRate, 22050)
        let text = try stt.transcribe(audio)
        print("sherpa-onnx (iOS): \(text)")
        XCTAssertEqual(text, "Alles hat ein Ende, nur die Wurst hat zwei.")

        // Word times (sherpa-onnx 1.13.4, Python, same clip: 0.16, 0.4, … 2.32 s).
        let timed = try stt.transcribeTimed(audio)
        XCTAssertEqual(timed.wordStarts.count, 9)
        XCTAssertEqual(timed.wordStarts.first ?? 0, 0.16, accuracy: 0.1)
        XCTAssertEqual(timed.wordStarts.last ?? 0, 2.32, accuracy: 0.1)
        XCTAssertEqual(timed.wordStarts, timed.wordStarts.sorted())
    }
}
