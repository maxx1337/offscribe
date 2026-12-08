import Foundation
import Shared

/// iOS side of the shared `Problems`: recognizes errors by type, then by message.
enum ProblemText {
    static func of(_ error: Error) -> String {
        Problems.shared.describe(problem: problem(error), message: error.localizedDescription)
    }

    private static func problem(_ error: Error) -> Problem? {
        let ns = error as NSError
        if ns.domain == NSCocoaErrorDomain, ns.code == NSFileWriteOutOfSpaceError { return .storageFull }
        if ns.domain == NSPOSIXErrorDomain, ns.code == Int(ENOSPC) { return .storageFull }
        if let underlying = ns.userInfo[NSUnderlyingErrorKey] as? Error { return problem(underlying) }
        return Problems.shared.classify(message: ns.localizedDescription)
    }

    /// Free bytes for files the user asked to keep (what iOS can free up counts too).
    static func freeBytes(at url: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]) -> Int64 {
        var probe = url
        while !FileManager.default.fileExists(atPath: probe.path), probe.pathComponents.count > 1 {
            probe.deleteLastPathComponent()
        }
        let values = try? probe.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage ?? Int64.max
    }
}
