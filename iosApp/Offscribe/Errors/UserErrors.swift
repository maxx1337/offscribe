import Foundation
import Shared

/// Understandable texts instead of exception messages; core errors come from the shared `UserMessages`.
enum UserErrors {
    static func describe(_ error: Error) -> String {
        let ns = error as NSError
        if let kotlin = ns.userInfo["KotlinException"] as? KotlinThrowable,
           let text = UserMessages.shared.forCoreException(e: kotlin) {
            return text
        }
        if isStorageFull(error) { return UserMessages.shared.STORAGE_FULL }
        // Our own errors are already worded for the user.
        if let own = error as? SpeechToTextError { return own.message }
        if error is CancellationError { return "Abgebrochen." }
        return UserMessages.shared.unexpected(technical: ns.localizedDescription)
    }

    static func isStorageFull(_ error: Error) -> Bool {
        var current: NSError? = error as NSError
        while let ns = current {
            if ns.domain == NSCocoaErrorDomain && ns.code == NSFileWriteOutOfSpaceError { return true }
            if ns.domain == NSPOSIXErrorDomain && ns.code == Int(ENOSPC) { return true }
            current = ns.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return false
    }

    /// Free bytes for the recordings (what iOS would free up for an important write).
    static func freeBytes() -> Int64 {
        let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let home = URL(fileURLWithPath: NSHomeDirectory())
        for candidate in [url, home] {
            if let values = try? candidate.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]),
               let bytes = values.volumeAvailableCapacityForImportantUsage {
                return bytes
            }
        }
        return Int64.max
    }
}
