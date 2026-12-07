import XCTest
import Shared
@testable import Offscribe

/// Speakers stored with a recording and named by the user (E-015): the Swift side of the shared `SpeakerReview`.
/// Synthetic data only; no voice print is written (the database file of the app is not touched).
final class SpeakerReviewTests: XCTestCase {
    private var root: URL!
    private var store: RecordingStore!

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("recordings-\(UUID().uuidString)")
        store = RecordingStore(root: root)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
    }

    func testSpeakersAreListedNamedAndRemoved() throws {
        let id = "20261207-211530-3fa3"
        try store.create(id: id, title: "Aufnahme Test", startedAt: Date(timeIntervalSince1970: 1_796_000_000))
        let pieces = [
            TranscriptPiece(startSeconds: 0.5, endSeconds: 2, text: "Hallo."),
            TranscriptPiece(startSeconds: 4, endSeconds: 6, text: "Moin."),
        ]
        try store.saveTranscript(pieces, for: id)
        let modelId = DiarizationSettings.shared.EMBEDDING_MODEL_ID
        let text = "offscribe-sprecher 1\nmodell=\(modelId)\ns\tS1\t12.0\t\t\ns\tS2\t8.0\t\t\n" +
            "t\t0.0\t3.0\t0\nt\t3.5\t7.0\t1\n"
        try SpeakerStore.saveRecordingText(text, in: try store.dir(id))

        let listed = try XCTUnwrap(store.get(id))
        XCTAssertEqual(listed.speakersText, text)
        let data = try RecordingSpeakersCodec.shared.decode(text: try XCTUnwrap(listed.speakersText))
        let db = SpeakerDatabase(embeddingModelId: modelId, dimension: DiarizationSettings.shared.EMBEDDING_DIMENSION)
        let review = try SpeakerReview(data: data, db: db)
        XCTAssertEqual(review.labels, ["S1", "S2"])
        XCTAssertEqual(review.rows().map(\.status), ["unbekannt", "unbekannt"])

        // The file has no embeddings: only the name is used, nothing is learned (confirm is not even asked).
        let result = try SpeakerAssignment.shared.assignNew(data: data, index: 1, name: "Testperson", consent: nil, db: db, nowMillis: 1)
        XCTAssertNil(result.confirm)
        XCTAssertNil(result.note)
        XCTAssertNil(db.speaker(id: result.personId)?.voicePrint)
        let segments = pieces.map { TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
        XCTAssertEqual(try SpeakerReview(data: result.data, db: db).format(segments: segments), "[0:00] S1: Hallo.\n[0:04] Testperson: Moin.")

        let consent = try Consent(givenAtMillis: 2, note: "Testfall")
        XCTAssertEqual(PersonTexts.shared.consent(p: try db.giveConsent(id: result.personId, consent: consent, nowMillis: 2), formatDate: { _ in "heute" }),
                       "Einwilligung vom heute: Testfall")

        try SpeakerStore.saveRecordingText(RecordingSpeakersCodec.shared.encode(data: result.data), in: try store.dir(id))
        XCTAssertEqual(try RecordingSpeakersCodec.shared.decode(text: try XCTUnwrap(store.get(id)?.speakersText)), result.data)
        try SpeakerStore.saveRecordingText(nil, in: try store.dir(id))
        XCTAssertNil(store.get(id)?.speakersText)
    }
}
