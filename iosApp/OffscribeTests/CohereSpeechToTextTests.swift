import XCTest
@testable import Offscribe

/// Cohere Transcribe 2 Nano (E-022) with sherpa-onnx on iOS: the 4-bit weights need onnxruntime's MatMulNBits,
/// which only a run on Apple's onnxruntime build can show. Needs `scripts/fetch-asr-model.sh --ios-test`.
final class CohereSpeechToTextTests: XCTestCase {
    private func folder(_ name: String) -> URL? {
        let bundle = Bundle(for: Self.self)
        return bundle.url(forResource: name, withExtension: nil, subdirectory: "Model") ?? bundle.url(forResource: name, withExtension: nil)
    }

    func testTranscribesGermanClip() throws {
        guard let spec = ModelSpec.byId("cohere-transcribe-2-nano-int4"),
              let dir = folder(spec.id), let clipDir = folder("fastconformer-de-int8")
        else { throw XCTSkip("Modell fehlt: scripts/fetch-asr-model.sh --ios-test") }
        XCTAssertEqual(ModelInstaller.check(spec, dir: dir), .ready)

        let stt = try SpeechToText(spec: spec, dir: dir)
        let audio = try MonoAudio.read(clipDir.appendingPathComponent("de.wav"), maxSeconds: SpeechToText.maxSeconds)
        let text = try stt.transcribe(audio)
        print("sherpa-onnx (iOS) Cohere: \(text)")
        XCTAssertEqual(text, "Alles hat ein Ende, nur die Wurst hat zwei.")
    }
}
