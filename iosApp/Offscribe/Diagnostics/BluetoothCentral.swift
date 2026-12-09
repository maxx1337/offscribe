import CoreBluetooth
import Foundation
import Shared

/// CoreBluetooth for the diagnostics screen: unfiltered scan and a read-only GATT probe.
///
/// The probe connects, discovers services and characteristics, and disconnects. It never reads or writes a
/// characteristic, never subscribes to notifications and never pairs, so the recorder's state cannot change
/// (CLAUDE.md, rule 2). All callbacks arrive on the main queue, which is the main actor's.
@MainActor
final class BluetoothCentral: NSObject {
    /// Called for every advertisement (duplicates included, so RSSI stays current).
    var onDiscover: (@MainActor (ScanObservation) -> Void)?

    private var manager: CBCentralManager?
    private var peripherals: [UUID: CBPeripheral] = [:]
    /// When each device was last handed to `onDiscover`. With duplicates on, busy places deliver hundreds of
    /// advertisements a second; one update per device and second keeps RSSI current without flooding the UI.
    private var lastForwarded: [UUID: ContinuousClock.Instant] = [:]
    static let updateInterval: Duration = .seconds(1)
    private var stateWaiters: [CheckedContinuation<CBManagerState, Never>] = []
    private var probe: Probe?

    /// Swift copy of the probe result: it crosses the continuation, which Kotlin objects (not `Sendable`) cannot.
    struct ProbeOutcome: Sendable {
        struct Service: Sendable {
            let uuid: String
            let characteristics: [(uuid: String, properties: Set<String>)]
        }

        var mtu: Int?
        var services: [Service] = []
        var error: String?

        static func failure(_ message: String) -> ProbeOutcome { ProbeOutcome(mtu: nil, error: message) }

        var gattReport: GattReport {
            GattReport(
                mtu: mtu.map { KotlinInt(int: Int32($0)) },
                services: services.map { service in
                    GattService(
                        uuid: service.uuid,
                        characteristics: service.characteristics.map { GattCharacteristic(uuid: $0.uuid, properties: $0.properties) }
                    )
                },
                error: error
            )
        }
    }

    private final class Probe {
        let peripheral: CBPeripheral
        let continuation: CheckedContinuation<ProbeOutcome, Never>
        var pendingCharacteristicDiscoveries = 0
        var timeout: Task<Void, Never>?

        init(peripheral: CBPeripheral, continuation: CheckedContinuation<ProbeOutcome, Never>) {
            self.peripheral = peripheral
            self.continuation = continuation
        }
    }

    /// Creates the manager on first use (this shows the Bluetooth permission prompt) and waits until
    /// iOS knows whether Bluetooth is usable.
    func waitUntilReady() async -> CBManagerState {
        let manager = self.manager ?? {
            let created = CBCentralManager(delegate: self, queue: nil)
            self.manager = created
            return created
        }()
        if manager.state != .unknown && manager.state != .resetting { return manager.state }
        return await withCheckedContinuation { stateWaiters.append($0) }
    }

    func startScan() {
        guard let manager, manager.state == .poweredOn else { return }
        manager.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    }

    func stopScan() {
        guard let manager, manager.state == .poweredOn, manager.isScanning else { return }
        manager.stopScan()
    }

    /// Read-only GATT probe of a device seen in the scan. One probe at a time.
    func probe(deviceId: String, timeout: Duration = .seconds(30)) async -> GattReport {
        guard probe == nil else { return ProbeOutcome.failure("Es läuft schon eine Prüfung.").gattReport }
        guard let manager, manager.state == .poweredOn else { return ProbeOutcome.failure("Bluetooth ist nicht bereit.").gattReport }
        guard let uuid = UUID(uuidString: deviceId),
              let peripheral = peripherals[uuid] ?? manager.retrievePeripherals(withIdentifiers: [uuid]).first
        else { return ProbeOutcome.failure("Gerät nicht mehr bekannt. Bitte neu suchen.").gattReport }

        let outcome = await withCheckedContinuation { continuation in
            let probe = Probe(peripheral: peripheral, continuation: continuation)
            self.probe = probe
            peripheral.delegate = self
            probe.timeout = Task { [weak self] in
                try? await Task.sleep(for: timeout)
                guard !Task.isCancelled else { return }
                self?.finishProbe(error: "Zeitüberschreitung nach \(timeout.components.seconds) s")
            }
            manager.connect(peripheral)
        }
        return outcome.gattReport
    }

    private func finishProbe(error: String? = nil) {
        guard let probe else { return }
        self.probe = nil
        probe.timeout?.cancel()
        let peripheral = probe.peripheral
        let outcome: ProbeOutcome
        if let error {
            outcome = .failure(error)
        } else {
            outcome = ProbeOutcome(
                mtu: AdvertisementMapping.attMtu(maximumWriteWithoutResponse: peripheral.maximumWriteValueLength(for: .withoutResponse)),
                services: (peripheral.services ?? []).map { service in
                    ProbeOutcome.Service(
                        uuid: service.uuid.uuidString,
                        characteristics: (service.characteristics ?? []).map {
                            (uuid: $0.uuid.uuidString, properties: AdvertisementMapping.propertyNames($0.properties))
                        }
                    )
                }
            )
        }
        peripheral.delegate = nil
        if peripheral.state != .disconnected { manager?.cancelPeripheralConnection(peripheral) }
        probe.continuation.resume(returning: outcome)
    }

    private func isProbing(_ peripheral: CBPeripheral) -> Bool {
        probe?.peripheral.identifier == peripheral.identifier
    }
}

extension BluetoothCentral: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        let state = central.state
        if state != .poweredOn { finishProbe(error: "Bluetooth ist nicht mehr verfügbar.") }
        guard state != .unknown && state != .resetting else { return }
        let waiters = stateWaiters
        stateWaiters = []
        waiters.forEach { $0.resume(returning: state) }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard RSSI.intValue != AdvertisementMapping.rssiUnavailable else { return }
        let id = peripheral.identifier
        peripherals[id] = peripheral
        let now = ContinuousClock.now
        if let last = lastForwarded[id], now - last < Self.updateInterval { return }
        lastForwarded[id] = now
        let observation = AdvertisementMapping.observation(
            deviceId: peripheral.identifier.uuidString,
            peripheralName: peripheral.name,
            rssi: RSSI.intValue,
            advertisementData: advertisementData
        )
        onDiscover?(observation)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard isProbing(peripheral) else { return }
        peripheral.discoverServices(nil)
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: (any Error)?) {
        guard isProbing(peripheral) else { return }
        finishProbe(error: "Verbindung fehlgeschlagen: \(error?.localizedDescription ?? "unbekannter Fehler")")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: (any Error)?) {
        guard isProbing(peripheral) else { return }
        finishProbe(error: "Gerät hat die Verbindung getrennt\(error.map { ": \($0.localizedDescription)" } ?? "")")
    }
}

extension BluetoothCentral: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: (any Error)?) {
        guard let probe, isProbing(peripheral) else { return }
        if let error {
            finishProbe(error: "Dienstsuche fehlgeschlagen: \(error.localizedDescription)")
            return
        }
        let services = peripheral.services ?? []
        if services.isEmpty {
            finishProbe()
            return
        }
        probe.pendingCharacteristicDiscoveries = services.count
        services.forEach { peripheral.discoverCharacteristics(nil, for: $0) }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: (any Error)?) {
        guard let probe, isProbing(peripheral) else { return }
        // A failing service still counts as done; its characteristics stay empty in the report.
        probe.pendingCharacteristicDiscoveries -= 1
        if probe.pendingCharacteristicDiscoveries <= 0 { finishProbe() }
    }
}
