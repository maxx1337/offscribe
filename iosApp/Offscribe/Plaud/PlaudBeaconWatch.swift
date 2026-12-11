import CoreLocation
import Foundation
import Shared

/// Wakes Offscribe through the recorder's iBeacon (E-027): Core Location region monitoring for the ten beacon UUIDs of
/// one serial (`PlaudBeacon`, docs/plaud-protokoll.md). iOS keeps the regions across launches and starts the app in the
/// background when one is entered; Apple names region monitoring as the one location service that relaunches a
/// force-quit app (unconfirmed on iOS 26 and at the user's iPhone, E-027). Needs location "Immer". No position is read or stored: only entering a region is used.
/// Callbacks arrive on the main queue (the manager is created on the main thread).
@MainActor
final class PlaudBeaconWatch: NSObject {
    /// A beacon of the watched recorder is in range (region entered, or "inside" when the screen turns on).
    var onNear: (() -> Void)?
    /// The location permission changed, or monitoring failed (the text says why).
    var onChange: ((String?) -> Void)?

    private let manager = CLLocationManager()
    private static let prefix = "de.offscribe.plaud.beacon."

    override init() {
        super.init()
        manager.delegate = self
    }

    var available: Bool { CLLocationManager.isMonitoringAvailable(for: CLBeaconRegion.self) }
    var authorization: CLAuthorizationStatus { manager.authorizationStatus }

    /// Asks for "Immer" where iOS still allows a prompt: the first prompt (iOS offers only "Beim Verwenden" and
    /// "Einmal" there), then once the upgrade prompt "Immer erlauben". False if iOS shows no prompt any more: then only
    /// the Settings app can change it (`UIApplication.openSettingsURLString`).
    @discardableResult
    func requestAlways() -> Bool {
        switch manager.authorizationStatus {
        case .notDetermined:
            upgradeAfterFirstPrompt = true
            manager.requestAlwaysAuthorization()
            return true
        case .authorizedWhenInUse where !Self.askedUpgrade:
            Self.askedUpgrade = true
            manager.requestAlwaysAuthorization()
            return true
        default:
            return false
        }
    }

    /// The first prompt was ours: if it ends with "Beim Verwenden", ask for "Immer" right away (the one upgrade prompt
    /// iOS allows), instead of waiting until iOS offers it by itself some day.
    private var upgradeAfterFirstPrompt = false

    /// iOS shows the upgrade prompt only once per installation.
    private static var askedUpgrade: Bool {
        get { UserDefaults.standard.bool(forKey: "plaud.beacon.askedAlwaysUpgrade") }
        set { UserDefaults.standard.set(newValue, forKey: "plaud.beacon.askedAlwaysUpgrade") }
    }

    /// Watches the beacons of `serial`; keeps already running regions of the same serial (iOS restored them).
    /// False if the serial gives no beacon UUIDs (shorter than 15 characters or not ASCII).
    @discardableResult
    func watch(serial: String) -> Bool {
        let wanted = PlaudBeacon.shared.uuids(serial: serial).compactMap { UUID(uuidString: $0) }
        guard !wanted.isEmpty else {
            stop()
            return false
        }
        guard Set(wanted) != Set(ownRegions.map(\.uuid)) else { return true }
        stop()
        for (index, uuid) in wanted.enumerated() {
            let region = CLBeaconRegion(uuid: uuid, identifier: Self.prefix + String(index))
            region.notifyOnEntry = true
            region.notifyOnExit = false
            region.notifyEntryStateOnDisplay = true
            manager.startMonitoring(for: region)
        }
        return true
    }

    func stop() {
        for region in ownRegions { manager.stopMonitoring(for: region) }
    }

    private var ownRegions: [CLBeaconRegion] {
        manager.monitoredRegions.compactMap { $0 as? CLBeaconRegion }.filter { $0.identifier.hasPrefix(Self.prefix) }
    }
}

extension PlaudBeaconWatch: @preconcurrency CLLocationManagerDelegate {
    func locationManager(_ manager: CLLocationManager, didEnterRegion region: CLRegion) {
        guard region.identifier.hasPrefix(Self.prefix) else { return }
        onNear?()
    }

    func locationManager(_ manager: CLLocationManager, didDetermineState state: CLRegionState, for region: CLRegion) {
        guard state == .inside, region.identifier.hasPrefix(Self.prefix) else { return }
        onNear?()
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if upgradeAfterFirstPrompt, manager.authorizationStatus != .notDetermined {
            upgradeAfterFirstPrompt = false
            if manager.authorizationStatus == .authorizedWhenInUse { requestAlways() }
        }
        onChange?(nil)
    }

    func locationManager(_ manager: CLLocationManager, monitoringDidFailFor region: CLRegion?, withError error: any Error) {
        guard region?.identifier.hasPrefix(Self.prefix) ?? true else { return }
        // Dropped, so that the next `watch` registers it again instead of counting it as running.
        if let region { manager.stopMonitoring(for: region) }
        onChange?("Das Erkennen des Rekorders ließ sich nicht starten: \(error.localizedDescription)")
    }
}
