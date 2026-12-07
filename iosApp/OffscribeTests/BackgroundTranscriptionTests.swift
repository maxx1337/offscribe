import AVFoundation
import XCTest
@testable import Offscribe

/// Background processing (E-010): the transcription can be cancelled midway, and the app is set up for
/// `BGContinuedProcessingTask`. Whether iOS really keeps it running needs a device (docs/transkription-test.md).
final class BackgroundTranscriptionTests: XCTestCase {
    @MainActor
    func testInfoPlistAllowsTranscriptionTasksForThisBundle() throws {
        // The test host is the app, so Bundle.main is Offscribe with its Info.plist.
        let prefix = try XCTUnwrap(try? ContinuedProcessing.identifierPrefix.get())
        XCTAssertEqual(prefix, Bundle.main.bundleIdentifier! + ".transcription.")
    }

    func testCancelStopsLongTranscription() async throws {
        let bundle = Bundle(for: Self.self)
        guard let dir = bundle.url(forResource: "fastconformer-de-int8", withExtension: nil, subdirectory: "Model")
            ?? bundle.url(forResource: "fastconformer-de-int8", withExtension: nil)
        else { throw XCTSkip("Modell fehlt: scripts/fetch-asr-model.sh --ios-test") }

        // The test clip 40 times with pauses: about 3 minutes, far longer than the test waits.
        let clip = try AudioFileReaderTests.read16k(dir.appendingPathComponent("de.wav"))
        var audio: [Float] = []
        for _ in 0..<40 { audio += clip + [Float](repeating: 0, count: 24_000) }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString).wav")
        defer { try? FileManager.default.removeItem(at: url) }
        let format = AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1)!
        let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(audio.count))!
        buffer.frameLength = AVAudioFrameCount(audio.count)
        audio.withUnsafeBufferPointer { buffer.floatChannelData![0].update(from: $0.baseAddress!, count: audio.count) }
        do {
            let file = try AVAudioFile(forWriting: url, settings: format.settings)
            try file.write(from: buffer)
        }

        let worker = AsrWorker(spec: .fastConformerDe, modelDir: dir)
        let firstPiece = expectation(description: "first piece")
        firstPiece.assertForOverFulfill = false
        let pieces = PieceCounter()
        let task = Task {
            try await worker.transcribe(url, stage: { _ in }, piece: { _ in
                pieces.increment()
                firstPiece.fulfill()
            })
        }
        await fulfillment(of: [firstPiece], timeout: 120)
        task.cancel()
        do {
            _ = try await task.value
            XCTFail("expected CancellationError")
        } catch is CancellationError {
            XCTAssertLessThan(pieces.value, 40, "stopped early")
        }
    }
}

private final class PieceCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0
    func increment() { lock.withLock { count += 1 } }
    var value: Int { lock.withLock { count } }
}
