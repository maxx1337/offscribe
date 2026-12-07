import AVFoundation
import XCTest
@testable import Offscribe

/// Recording folder and WAV writer of the in-app recording (E-012). The microphone itself needs a real iPhone.
final class RecordingStoreTests: XCTestCase {
    private var root: URL!
    private var store: RecordingStore!

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("recordings-\(UUID().uuidString)")
        store = RecordingStore(root: root)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func tone(seconds: Double) -> [Float] {
        (0..<Int(seconds * 16_000)).map { Float(sin(Double($0) * 2 * .pi * 440 / 16_000) * 0.5) }
    }

    func testFinishedRecordingIsReadableAudio() throws {
        let id = "20261207-211530-3fa2"
        try store.create(id: id, title: "Aufnahme 07.12.2026, 21:15", startedAt: Date(timeIntervalSince1970: 1_796_000_000))
        let writer = try WavFileWriter(url: try store.audioURL(id), sampleRate: RecordingStore.sampleRate)
        try writer.append(tone(seconds: 6.5)) // crosses the periodic header rewrite at 5 s
        try writer.finish()

        let file = try AVAudioFile(forReading: try store.audioURL(id))
        XCTAssertEqual(file.fileFormat.sampleRate, 16_000)
        XCTAssertEqual(file.fileFormat.channelCount, 1)
        XCTAssertEqual(file.length, 104_000)

        let listed = try XCTUnwrap(store.list().first)
        XCTAssertEqual(listed.id, id)
        XCTAssertEqual(listed.title, "Aufnahme 07.12.2026, 21:15")
        XCTAssertEqual(listed.source, .phone)
        XCTAssertEqual(listed.durationSeconds, 6.5, accuracy: 0.001)
        XCTAssertNil(listed.transcript)
        XCTAssertTrue(store.list(skip: id).isEmpty)
    }

    func testHeaderIsRepairedAfterTheAppEndedWhileRecording() throws {
        let id = "20261207-090000-0001"
        try store.create(id: id, title: "Abgebrochen", startedAt: Date())
        let url = try store.audioURL(id)
        do {
            // No finish(): the header still says 0 bytes, as after a crash within the first seconds.
            let writer = try WavFileWriter(url: url, sampleRate: RecordingStore.sampleRate)
            try writer.append(tone(seconds: 2))
        }
        let recording = try XCTUnwrap(store.get(id))
        XCTAssertEqual(recording.durationSeconds, 2, accuracy: 0.001)
        let samples = try readAll(url)
        XCTAssertEqual(samples.count, 32_000, accuracy: 10)
        XCTAssertGreaterThan(samples.map(abs).max() ?? 0, 0.4)
    }

    func testTranscriptIsSavedAndListedNewestFirst() throws {
        let older = "20261206-080000-aaaa", newer = "20261207-080000-bbbb"
        try store.create(id: older, title: "Alt", startedAt: Date(timeIntervalSince1970: 1_000))
        try store.create(id: newer, title: "Neu", startedAt: Date(timeIntervalSince1970: 2_000))
        let pieces = [
            TranscriptPiece(startSeconds: 0, endSeconds: 2.5, text: "Guten Morgen."),
            TranscriptPiece(startSeconds: 2.5, endSeconds: 4, text: "Mit\tTab und\nZeile."),
        ]
        try store.saveTranscript(pieces, for: older)

        XCTAssertEqual(store.list().map(\.id), [newer, older])
        XCTAssertEqual(store.get(older)?.transcript, pieces)
        XCTAssertNil(store.get(newer)?.transcript)

        try store.delete(older)
        XCTAssertEqual(store.list().map(\.id), [newer])
    }

    func testRejectsIdsOutsideTheFolder() {
        XCTAssertThrowsError(try store.dir("../x"))
        XCTAssertThrowsError(try store.create(id: "..", title: "x", startedAt: Date()))
        XCTAssertNil(store.get("../../etc"))
    }

    private func readAll(_ url: URL) throws -> [Float] {
        var all: [Float] = []
        try AudioFileReader.read(url) { all += $0 }
        return all
    }
}
