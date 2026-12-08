import AVFoundation
import XCTest
@testable import Offscribe

/// Importing audio files (E-021): any format AVFoundation or the Ogg reader knows becomes a 16 kHz mono WAV
/// recording with source "import". Test files are synthetic (generated here, or testdata/opus).
@MainActor
final class AudioImporterTests: XCTestCase {
    private var root: URL!
    private var store: RecordingStore!
    private var scratch: URL!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("recordings-\(UUID().uuidString)")
        scratch = FileManager.default.temporaryDirectory.appendingPathComponent("import-src-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: scratch, withIntermediateDirectories: true)
        store = RecordingStore(root: root)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
        try? FileManager.default.removeItem(at: scratch)
    }

    /// 44.1 kHz stereo 16-bit WAV with a 440 Hz tone: what a voice memo app or a PC might hand over.
    private func stereoWav(_ name: String, seconds: Double) throws -> URL {
        let url = scratch.appendingPathComponent(name)
        let format = try XCTUnwrap(AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 44_100, channels: 2, interleaved: false))
        let settings: [String: Any] = [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2,
                                       AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false]
        let file = try AVAudioFile(forWriting: url, settings: settings, commonFormat: .pcmFormatFloat32, interleaved: false)
        let frames = AVAudioFrameCount(seconds * 44_100)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames))
        buffer.frameLength = frames
        for channel in 0..<2 {
            let data = buffer.floatChannelData![channel]
            for i in 0..<Int(frames) { data[i] = Float(sin(Double(i) * 2 * .pi * 440 / 44_100) * 0.5) }
        }
        try file.write(from: buffer)
        return url
    }

    private func run(_ urls: [URL]) async throws -> (AudioImporter, ImportSummary, [String]) {
        let importer = AudioImporter(store: store)
        var imported: [String] = []
        importer.onImported = { imported.append($0) }
        let finished = expectation(description: "import finished")
        var summary = ImportSummary()
        importer.onFinished = {
            summary = $0
            finished.fulfill()
        }
        XCTAssertEqual(importer.importFiles(urls), urls.count)
        XCTAssertTrue(importer.isRunning)
        await fulfillment(of: [finished], timeout: 60)
        XCTAssertFalse(importer.isRunning)
        return (importer, summary, imported)
    }

    func testWavBecomesA16kHzMonoRecording() async throws {
        let source = try stereoWav("Stadtrat_2026-12-08.wav", seconds: 3)
        let (_, summary, ids) = try await run([source])
        XCTAssertEqual(summary.imported, 1)
        XCTAssertTrue(summary.errors.isEmpty, "\(summary.errors)")
        XCTAssertEqual(summary.lastTitle, "Stadtrat 2026-12-08")

        let recording = try XCTUnwrap(store.get(try XCTUnwrap(ids.first)))
        XCTAssertEqual(recording.source, .imported)
        XCTAssertEqual(recording.title, "Stadtrat 2026-12-08")
        XCTAssertEqual(recording.durationSeconds, 3, accuracy: 0.05)
        XCTAssertNil(recording.transcript)
        let file = try AVAudioFile(forReading: try store.audioURL(recording.id))
        XCTAssertEqual(file.fileFormat.sampleRate, 16_000)
        XCTAssertEqual(file.fileFormat.channelCount, 1)
        // The source is left alone; nothing of the import stays in the temporary folder.
        XCTAssertTrue(FileManager.default.fileExists(atPath: source.path))
        let leftovers = (try? FileManager.default.contentsOfDirectory(atPath: AudioImporter.tempRoot.path)) ?? []
        XCTAssertTrue(leftovers.isEmpty, "\(leftovers)")
    }

    func testOggOpusAndBrokenFilesInOneRun() async throws {
        let bundle = Bundle(for: Self.self)
        guard let ogg = bundle.url(forResource: "tone.opus", withExtension: nil, subdirectory: "opus")
            ?? bundle.url(forResource: "tone.opus", withExtension: nil)
        else { throw XCTSkip("Testdatei tone.opus fehlt im Test-Bundle") }
        let broken = scratch.appendingPathComponent("kaputt.mp3")
        try Data("keine Audiodatei".utf8).write(to: broken)

        let (_, summary, ids) = try await run([broken, ogg])
        XCTAssertEqual(summary.imported, 1)
        XCTAssertEqual(summary.errors.count, 1)
        XCTAssertTrue(summary.errors[0].hasPrefix("kaputt.mp3: "), summary.errors[0])
        XCTAssertEqual(store.list().map(\.id), ids)
        XCTAssertEqual(store.list().first?.title, "tone")
        XCTAssertGreaterThan(store.list().first?.durationSeconds ?? 0, 0.5)
    }

    func testInboxCopiesAreRemovedAfterReading() async throws {
        let source = try stereoWav("Notiz.wav", seconds: 1)
        let importer = AudioImporter(store: store)
        let finished = expectation(description: "import finished")
        importer.onFinished = { _ in finished.fulfill() }
        importer.importFiles([source], removeAfterwards: true)
        await fulfillment(of: [finished], timeout: 60)
        XCTAssertFalse(FileManager.default.fileExists(atPath: source.path))
        XCTAssertEqual(store.list().count, 1)
    }
}
