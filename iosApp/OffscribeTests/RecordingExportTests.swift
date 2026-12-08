import PDFKit
import XCTest
@testable import Offscribe

/// Export files for the share sheet (E-018); the share sheet itself needs a real iPhone.
final class RecordingExportTests: XCTestCase {
    private let recording = StoredRecording(
        id: "20261208-101500-ab12",
        title: "Teamrunde 8/12",
        source: .phone,
        startedAt: Date(timeIntervalSince1970: 1_796_000_000),
        durationSeconds: 10,
        transcript: [
            TranscriptPiece(startSeconds: 1.5, endSeconds: 4, text: "Hallo zusammen."),
            TranscriptPiece(startSeconds: 5, endSeconds: 8, text: "Kurz <und> knapp."),
        ]
    )

    override func tearDown() {
        RecordingExport.clear(keep: 0)
    }

    @MainActor func testTextAndSubtitles() async throws {
        let text = try await RecordingExport.prepare(recording, review: nil, audioURL: nil, kind: .text)
        XCTAssertEqual(text.lastPathComponent, "Teamrunde 8_12.txt")
        let content = try String(contentsOf: text, encoding: .utf8)
        XCTAssertTrue(content.hasPrefix("Teamrunde 8/12\n"))
        XCTAssertTrue(content.contains("[0:01] Hallo zusammen.\n"))

        let vttURL = try await RecordingExport.prepare(recording, review: nil, audioURL: nil, kind: .vtt)
        let vtt = try String(contentsOf: vttURL, encoding: .utf8)
        XCTAssertTrue(vtt.contains("00:00:05.000 --> 00:00:08.000\nKurz &lt;und&gt; knapp."))
        let srtURL = try await RecordingExport.prepare(recording, review: nil, audioURL: nil, kind: .srt)
        let srt = try String(contentsOf: srtURL, encoding: .utf8)
        XCTAssertTrue(srt.hasPrefix("1\n00:00:01,500 --> 00:00:04,000\nHallo zusammen."))
    }

    @MainActor func testPdfHasTheText() async throws {
        let url = try await RecordingExport.prepare(recording, review: nil, audioURL: nil, kind: .pdf)
        let pdf = try XCTUnwrap(PDFDocument(url: url))
        XCTAssertGreaterThanOrEqual(pdf.pageCount, 1)
        XCTAssertTrue(pdf.string?.contains("Hallo zusammen.") == true)
    }

    @MainActor func testAudioIsCopiedAndMissingAudioIsRefused() async throws {
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("export-test-\(UUID().uuidString).wav")
        try Data([1, 2, 3]).write(to: source)
        defer { try? FileManager.default.removeItem(at: source) }
        let copy = try await RecordingExport.prepare(recording, review: nil, audioURL: source, kind: .audio)
        XCTAssertEqual(copy.pathExtension, "wav")
        XCTAssertEqual(try Data(contentsOf: copy), Data([1, 2, 3]))
        do {
            _ = try await RecordingExport.prepare(recording, review: nil, audioURL: nil, kind: .audio)
            XCTFail("Missing audio must be refused")
        } catch {}
    }
}
