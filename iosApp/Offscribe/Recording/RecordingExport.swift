import Shared
import SwiftUI
import UIKit

/// What the user can share from one recording (E-018).
enum ExportKind: String, CaseIterable, Identifiable {
    case text, pdf, srt, vtt, audio

    var id: String { rawValue }

    var label: String {
        switch self {
        case .text: "Text (.txt)"
        case .pdf: "PDF"
        case .srt: "Untertitel (.srt)"
        case .vtt: "Untertitel (.vtt)"
        case .audio: "Audio"
        }
    }

    var needsTranscript: Bool { self != .audio }
}

/// Export through the system share sheet, only on the user's explicit tap (E-018). The file goes to
/// `tmp/export/<UUID>/` and is removed when the recording list opens next time. Offscribe opens no connection;
/// voice prints, the speaker database and the Plaud original are never exported.
@MainActor
enum RecordingExport {
    nonisolated static var dir: URL { FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true) }

    /// Removes files of earlier shares.
    nonisolated static func clear() {
        try? FileManager.default.removeItem(at: dir)
    }

    /// Writes the file for `kind`; throws with a reason for the user.
    static func prepare(_ recording: StoredRecording, review: SpeakerReview?, audioURL: URL?, kind: ExportKind) throws -> URL {
        let folder = dir.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let export = TranscriptExport.shared
        switch kind {
        case .audio:
            guard let audioURL, FileManager.default.fileExists(atPath: audioURL.path) else {
                throw SpeechToTextError(message: "Für diese Aufnahme gibt es noch kein abspielbares Audio")
            }
            let ext = audioURL.pathExtension.isEmpty ? "wav" : audioURL.pathExtension
            let target = folder.appendingPathComponent(export.fileName(title: recording.title, fileExtension: ext))
            try FileManager.default.copyItem(at: audioURL, to: target)
            return target
        case .pdf:
            let doc = try document(recording, review: review)
            let target = folder.appendingPathComponent(export.fileName(title: recording.title, fileExtension: "pdf"))
            try pdf(doc).write(to: target)
            return target
        case .text, .srt, .vtt:
            let format: ExportFormat = kind == .srt ? .srt : (kind == .vtt ? .vtt : .text)
            let doc = try document(recording, review: review)
            let target = folder.appendingPathComponent(export.fileName(title: recording.title, fileExtension: format.fileExtension))
            try export.render(doc: doc, format: format).write(to: target, atomically: true, encoding: .utf8)
            return target
        }
    }

    private static func document(_ recording: StoredRecording, review: SpeakerReview?) throws -> ExportDocument {
        guard let transcript = recording.transcript else { throw SpeechToTextError(message: "Noch kein Transkript") }
        let segments = transcript.map { TranscriptSegment(startSeconds: $0.startSeconds, endSeconds: $0.endSeconds, text: $0.text) }
        let date = recording.startedAt.formatted(date: .numeric, time: .shortened)
        return ExportDocument.Companion.shared.of(title: recording.title, dateText: date, segments: segments, review: review)
    }

    /// A4 pages with 2 cm margins, laid out by UIKit's print formatter (paginates long text).
    private static func pdf(_ doc: ExportDocument) -> Data {
        let text = NSMutableAttributedString()
        text.append(NSAttributedString(string: doc.title + "\n", attributes: [.font: UIFont.boldSystemFont(ofSize: 18)]))
        if !doc.dateText.isEmpty {
            text.append(NSAttributedString(string: doc.dateText + "\n\n",
                                           attributes: [.font: UIFont.systemFont(ofSize: 10), .foregroundColor: UIColor.darkGray]))
        }
        let paragraph = NSMutableParagraphStyle()
        paragraph.paragraphSpacing = 6
        for line in TranscriptExport.shared.lines(doc: doc) {
            let prefix = "[\(line.timestamp)] " + (line.speaker.map { "\($0): " } ?? "")
            text.append(NSAttributedString(string: prefix + line.text + "\n",
                                           attributes: [.font: UIFont.systemFont(ofSize: 11), .paragraphStyle: paragraph]))
        }
        let page = CGRect(x: 0, y: 0, width: 595, height: 842)
        let renderer = UIPrintPageRenderer()
        renderer.addPrintFormatter(UISimpleTextPrintFormatter(attributedText: text), startingAtPageAt: 0)
        renderer.setValue(page, forKey: "paperRect")
        renderer.setValue(page.insetBy(dx: 56, dy: 56), forKey: "printableRect")
        let data = NSMutableData()
        UIGraphicsBeginPDFContextToData(data, page, nil)
        renderer.prepare(forDrawingPages: NSRange(location: 0, length: renderer.numberOfPages))
        for index in 0..<max(renderer.numberOfPages, 1) {
            UIGraphicsBeginPDFPage()
            if index < renderer.numberOfPages { renderer.drawPage(at: index, in: UIGraphicsGetPDFContextBounds()) }
        }
        UIGraphicsEndPDFContext()
        return data as Data
    }
}

/// A prepared file waiting for the share sheet.
struct SharedFile: Identifiable {
    let url: URL
    var id: URL { url }
}

/// The system share sheet for one file.
struct ShareSheet: UIViewControllerRepresentable {
    let url: URL

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
