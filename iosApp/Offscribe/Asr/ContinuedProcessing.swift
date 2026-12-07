import BackgroundTasks
import Foundation

/// Lets a running transcription continue after the user leaves the app or locks the iPhone, with the system's
/// progress display (iOS 26 `BGContinuedProcessingTask`, E-010).
///
/// The work itself always starts right away in the app. The task is only a layer on top: if the system does not
/// start it (or the identifier is not usable, e.g. after a sideloading tool changed the bundle ID), the
/// transcription still runs while the app is open. Apple's advice: developer.apple.com/forums/thread/807370.
@MainActor
final class ContinuedProcessing {
    /// Why the work may stop in the background; shown on the screen.
    enum Availability: Equatable {
        case available
        case unavailable(String)
    }

    /// `BGTask` is not `Sendable`; it is only touched on the main actor after the hand-over.
    private struct TaskBox: @unchecked Sendable { let task: BGContinuedProcessingTask }

    private var identifier: String?
    private var task: BGContinuedProcessingTask?
    private var fraction: Double?
    private var subtitle = ""
    private var title = ""
    private var onExpire: (@MainActor () -> Void)?
    private var ended = false

    /// The wildcard entry `<bundle id>.transcription.*` from Info.plist (project.yml), if it fits this build.
    nonisolated static var identifierPrefix: Result<String, AvailabilityError> {
        let permitted = Bundle.main.object(forInfoDictionaryKey: "BGTaskSchedulerPermittedIdentifiers") as? [String] ?? []
        guard let pattern = permitted.first(where: { $0.hasSuffix(".transcription.*") }) else {
            return .failure(AvailabilityError("Info.plist erlaubt keine Hintergrundaufgabe"))
        }
        let prefix = String(pattern.dropLast()) // keeps the trailing "."
        // The identifier must start with the bundle ID. Registering one the system rejects raises an Objective-C
        // exception (a crash), so check first instead of trying.
        guard let bundleId = Bundle.main.bundleIdentifier, prefix.hasPrefix(bundleId + ".") else {
            return .failure(AvailabilityError("Bundle-ID \(Bundle.main.bundleIdentifier ?? "?") passt nicht zu \(pattern)"))
        }
        return .success(prefix)
    }

    struct AvailabilityError: Error, Equatable {
        let reason: String
        init(_ reason: String) { self.reason = reason }
    }

    /// Asks the system to keep the app running and says whether the request went out.
    func begin(title: String, subtitle: String, onExpire: @escaping @MainActor () -> Void) -> Availability {
        self.title = title
        self.subtitle = subtitle
        self.onExpire = onExpire
        fraction = nil
        ended = false
        task = nil
        let prefix: String
        switch Self.identifierPrefix {
        case .success(let value): prefix = value
        case .failure(let error): return .unavailable(error.reason)
        }
        // Unique per run: a handler for the exact identifier must exist before submitting, and registering the
        // same identifier twice raises an exception. Wildcard handlers are not allowed (forums thread 799126).
        let id = prefix + UUID().uuidString
        identifier = id
        // Lives as long as the screen model that owns it, so a strong capture is fine.
        // The handler must not be main-actor isolated: written inside this @MainActor class, Swift 6 would infer
        // that, and BGTaskScheduler calls it on its own queue, which traps at runtime (_dispatch_assert_queue_fail,
        // developer.apple.com/forums/thread/774517). `@Sendable` keeps it nonisolated; the main queue is extra safety.
        let registered = BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: .main) { @Sendable task in
            guard let task = task as? BGContinuedProcessingTask else {
                task.setTaskCompleted(success: false)
                return
            }
            let box = TaskBox(task: task)
            Task { @MainActor in self.attach(box.task, id: id) }
        }
        guard registered else { return .unavailable("Hintergrundaufgabe ließ sich nicht registrieren") }

        let request = BGContinuedProcessingTaskRequest(identifier: id, title: title, subtitle: subtitle)
        request.strategy = .fail // start now or not at all; the work runs anyway while the app is open
        do {
            try BGTaskScheduler.shared.submit(request)
        } catch {
            identifier = nil
            return .unavailable("System hat die Hintergrundaufgabe abgelehnt: \(error.localizedDescription)")
        }
        return .available
    }

    /// Progress between 0 and 1 (nil when unknown) and a short status line. Never transcript text.
    func update(fraction: Double?, subtitle: String) {
        if let fraction { self.fraction = fraction }
        self.subtitle = subtitle
        guard let task, !ended else { return }
        apply(to: task)
    }

    /// Marks the work as done (or failed / cancelled).
    func end(success: Bool) {
        guard !ended else { return }
        ended = true
        onExpire = nil
        identifier = nil
        if let task {
            if success { task.progress.completedUnitCount = task.progress.totalUnitCount }
            task.setTaskCompleted(success: success)
        }
        task = nil
    }

    private func attach(_ task: BGContinuedProcessingTask, id: String) {
        guard id == identifier, !ended else {
            // The work finished before the system started the task, or a newer run took over.
            task.setTaskCompleted(success: ended)
            return
        }
        self.task = task
        task.progress.totalUnitCount = 1000
        // Called on an arbitrary queue: nonisolated (`@Sendable`) for the same reason as the launch handler.
        task.expirationHandler = { @Sendable in
            // The user stopped it in the system UI, or the system needs the resources.
            Task { @MainActor in
                guard self.identifier == id else { return }
                self.onExpire?()
            }
        }
        apply(to: task)
    }

    private func apply(to task: BGContinuedProcessingTask) {
        if let fraction { task.progress.completedUnitCount = Int64(fraction * 1000) }
        task.updateTitle(title, subtitle: subtitle)
    }
}
