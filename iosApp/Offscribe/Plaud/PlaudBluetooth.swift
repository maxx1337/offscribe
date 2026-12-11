import CoreBluetooth
import Foundation
import Shared

/// A recorder seen in the scan.
struct FoundRecorder: Identifiable, Equatable {
    let id: UUID
    let name: String?
    let serial: String
    let protocolVersion: Int
    let rssi: Int
}

/// CoreBluetooth for the Plaud screen: scan for recorders, connect, and expose the connection to the shared core as
/// a `CallbackPlaudLink` (GATT service 0x1910, notify 0x2BB0, write 0x2BB1; [PA], [OP] in docs/plaud-protokoll.md).
/// Writes go out one at a time without response, paced by `canSendWriteWithoutResponse`. All callbacks arrive on
/// the main queue (the main actor's).
///
/// Automatic transfer (E-025) uses a waiting connection (`connect(_:waitForever:)`): iOS keeps the request without a
/// time limit and wakes the app when the recorder is in range. The central manager has a restore identifier, so iOS
/// relaunches the app in the background for that request after it ended it for memory (not after a force quit, TN3115).
@MainActor
final class PlaudBluetooth: NSObject {
    var onDiscover: ((FoundRecorder) -> Void)?
    /// iOS relaunched the app for a pending Bluetooth request (state restoration); called once with the peripherals.
    var onRestore: (([UUID]) -> Void)?

    private var manager: CBCentralManager?
    private var stateWaiters: [CheckedContinuation<CBManagerState, Never>] = []
    private var peripherals: [UUID: CBPeripheral] = [:]
    private var connection: Connection?

    private static let restoreIdentifier = "de.offscribe.plaud"
    private static let service = CBUUID(string: "1910")
    private static let notifyUUID = CBUUID(string: "2BB0")
    private static let writeUUID = CBUUID(string: "2BB1")
    /// Service UUID in the recorder's advertisement (not the GATT service; docs/plaud-protokoll.md, seen on the device).
    private static let advertisedService = CBUUID(string: "504C")

    /// The Plaud screen's search (all advertisements, with duplicates for the signal strength).
    private var uiScanning = false
    /// Automatic transfer: look for the recorder by its advertised service, also in the background (iOS allows a
    /// background scan only with a service filter). Needed because the recorder changes its Bluetooth address
    /// (docs/plaud-protokoll.md): a waiting connection to the identifier iOS gave the old address may never complete
    /// (user report, 2026-12-11; the cause is unbestätigt).
    var autoScan = false {
        didSet {
            guard autoScan != oldValue else { return }
            // The manager may not exist yet (launch with a retry still waiting): create it, it scans once powered on.
            if autoScan, manager == nil { Task { _ = await self.waitUntilReady() } } else { refreshScan() }
        }
    }

    private final class Connection {
        let peripheral: CBPeripheral
        var setup: CheckedContinuation<CallbackPlaudLink, Error>?
        var link: CallbackPlaudLink?
        var write: CBCharacteristic?
        var notify: CBCharacteristic?
        /// Packets waiting for `canSendWriteWithoutResponse`, each with its completion.
        var queue: [(Data, (String?) -> Void)] = []
        /// A write with response is out; the next one waits for didWriteValueFor.
        var awaitingResponse = false
        var timeout: Task<Void, Never>?

        init(peripheral: CBPeripheral) { self.peripheral = peripheral }
    }

    func waitUntilReady() async -> CBManagerState {
        let manager = self.manager ?? {
            let created = CBCentralManager(delegate: self, queue: nil,
                                           options: [CBCentralManagerOptionRestoreIdentifierKey: Self.restoreIdentifier])
            self.manager = created
            return created
        }()
        if manager.state != .unknown && manager.state != .resetting { return manager.state }
        return await withCheckedContinuation { stateWaiters.append($0) }
    }

    func startScan() {
        uiScanning = true
        refreshScan()
    }

    func stopScan() {
        uiScanning = false
        refreshScan()
    }

    /// Starts the quiet scan anew, so that a recorder seen before is reported again (one report per scan without duplicates).
    func restartAutoScan() {
        guard autoScan, !uiScanning, let manager, manager.state == .poweredOn else { return }
        manager.stopScan()
        refreshScan()
    }

    /// The search of the Plaud screen wins; otherwise the quiet scan for automatic transfer, or none.
    private func refreshScan() {
        guard let manager, manager.state == .poweredOn else { return }
        if uiScanning {
            manager.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
        } else if autoScan {
            manager.scanForPeripherals(withServices: [Self.advertisedService], options: nil)
        } else if manager.isScanning {
            manager.stopScan()
        }
    }

    /// Connects to `recorder`, subscribes to notifications and returns the link for the shared core. With
    /// `waitForever` the request has no time limit (automatic transfer): it completes when the recorder comes in range,
    /// also with the app in the background; `disconnect()` withdraws it.
    func connect(_ recorder: FoundRecorder, waitForever: Bool = false) async throws -> CallbackPlaudLink {
        disconnect()
        guard let manager, manager.state == .poweredOn else { throw SpeechToTextError(message: "Bluetooth ist nicht bereit.") }
        guard let peripheral = peripherals[recorder.id] ?? manager.retrievePeripherals(withIdentifiers: [recorder.id]).first else {
            throw SpeechToTextError(message: "Rekorder nicht mehr bekannt. Bitte neu suchen.")
        }
        stopScan()
        return try await withCheckedThrowingContinuation { continuation in
            let connection = Connection(peripheral: peripheral)
            connection.setup = continuation
            self.connection = connection
            peripheral.delegate = self
            // The 30 s limit runs from the connection on (services, notifications); waiting for the recorder is unlimited.
            if !waitForever { armSetupTimeout(connection) }
            manager.connect(peripheral)
        }
    }

    func disconnect() {
        guard let connection else { return }
        self.connection = nil
        connection.timeout?.cancel()
        connection.link?.fail(message: "Verbindung getrennt")
        connection.queue.forEach { $0.1("Verbindung getrennt") }
        connection.queue = []
        connection.peripheral.delegate = nil
        if connection.peripheral.state != .disconnected { manager?.cancelPeripheralConnection(connection.peripheral) }
        if let setup = connection.setup {
            connection.setup = nil
            setup.resume(throwing: SpeechToTextError(message: "Verbindung abgebrochen"))
        }
    }

    private func armSetupTimeout(_ connection: Connection) {
        connection.timeout?.cancel()
        connection.timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(30))
            guard !Task.isCancelled else { return }
            self?.failSetup("Zeitüberschreitung beim Verbinden")
        }
    }

    private func failSetup(_ message: String) {
        guard let connection, let setup = connection.setup else { return }
        connection.setup = nil
        setup.resume(throwing: SpeechToTextError(message: message))
        disconnect()
    }

    private func finishSetup() {
        guard let connection, let setup = connection.setup, connection.write != nil else { return }
        connection.setup = nil
        connection.timeout?.cancel()
        let peripheral = connection.peripheral
        let writer = Writer(owner: self)
        let link = CallbackPlaudLink(
            maxWriteLength: Int32(peripheral.maximumWriteValueLength(for: .withoutResponse)),
            writer: writer,
            onClose: { [weak self] in Task { @MainActor in self?.disconnect() } }
        )
        connection.link = link
        setup.resume(returning: link)
    }

    fileprivate func enqueue(_ data: Data, done: @escaping (String?) -> Void) {
        guard let connection, connection.link != nil else {
            done("Verbindung getrennt")
            return
        }
        connection.queue.append((data, done))
        pump()
    }

    /// Sends queued packets while CoreBluetooth has room; `peripheralIsReady` calls it again.
    private func pump() {
        guard let connection, let write = connection.write else { return }
        let peripheral = connection.peripheral
        let withResponse = !write.properties.contains(.writeWithoutResponse)
        while let next = connection.queue.first {
            if withResponse {
                // One at a time: didWriteValueFor completes it and calls pump again.
                guard !connection.awaitingResponse else { return }
                connection.awaitingResponse = true
                peripheral.writeValue(next.0, for: write, type: .withResponse)
                return
            }
            guard peripheral.canSendWriteWithoutResponse else { return }
            connection.queue.removeFirst()
            peripheral.writeValue(next.0, for: write, type: .withoutResponse)
            next.1(nil)
        }
    }

    /// `PlaudPacketWriter` for the shared core; hops to the main actor where CoreBluetooth lives.
    private final class Writer: NSObject, PlaudPacketWriter, @unchecked Sendable {
        weak var owner: PlaudBluetooth?

        init(owner: PlaudBluetooth) { self.owner = owner }

        func write(packet: KotlinByteArray, done: @escaping (String?) -> Void) {
            let job = WriteJob(data: packet.data, done: done, owner: owner)
            if Thread.isMainThread {
                MainActor.assumeIsolated { job.run() }
            } else {
                DispatchQueue.main.async { MainActor.assumeIsolated { job.run() } }
            }
        }
    }
}

/// One packet on its way to the main actor. The Kotlin completion is only called there.
private final class WriteJob: @unchecked Sendable {
    let data: Data
    let done: (String?) -> Void
    weak var owner: PlaudBluetooth?

    init(data: Data, done: @escaping (String?) -> Void, owner: PlaudBluetooth?) {
        self.data = data
        self.done = done
        self.owner = owner
    }

    @MainActor func run() {
        if let owner { owner.enqueue(data, done: done) } else { done("Verbindung getrennt") }
    }
}

extension PlaudBluetooth: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        let state = central.state
        if state != .poweredOn {
            failSetup("Bluetooth ist nicht mehr verfügbar.")
            disconnect()
        }
        guard state != .unknown && state != .resetting else { return }
        refreshScan()
        let waiters = stateWaiters
        stateWaiters = []
        waiters.forEach { $0.resume(returning: state) }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral, advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard RSSI.intValue != AdvertisementMapping.rssiUnavailable,
              let data = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data,
              let ad = PlaudAdvertisement.Companion.shared.parse(manufacturerData: KotlinByteArray(data: data))
        else { return }
        peripherals[peripheral.identifier] = peripheral
        let name = advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? peripheral.name
        onDiscover?(FoundRecorder(id: peripheral.identifier, name: name, serial: ad.serial, protocolVersion: Int(ad.protocolVersion), rssi: RSSI.intValue))
    }

    func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        let restored = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []
        for peripheral in restored { peripherals[peripheral.identifier] = peripheral }
        let ids = restored.map(\.identifier)
        // After the state update: the model connects again, which needs a powered-on manager.
        Task { @MainActor [weak self] in
            guard let self else { return }
            _ = await self.waitUntilReady()
            self.onRestore?(ids)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard let connection, connection.peripheral.identifier == peripheral.identifier else { return }
        if connection.timeout == nil { armSetupTimeout(connection) }
        peripheral.discoverServices([Self.service])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: (any Error)?) {
        guard connection?.peripheral.identifier == peripheral.identifier else { return }
        failSetup("Verbindung fehlgeschlagen: \(error?.localizedDescription ?? "unbekannter Fehler")")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: (any Error)?) {
        guard connection?.peripheral.identifier == peripheral.identifier else { return }
        failSetup("Rekorder hat die Verbindung getrennt")
        disconnect()
    }
}

extension PlaudBluetooth: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: (any Error)?) {
        guard connection?.peripheral.identifier == peripheral.identifier else { return }
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == Self.service }) else {
            failSetup("Kein Plaud-Dienst (0x1910) gefunden")
            return
        }
        peripheral.discoverCharacteristics([Self.notifyUUID, Self.writeUUID], for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: (any Error)?) {
        guard let connection, connection.peripheral.identifier == peripheral.identifier else { return }
        let characteristics = service.characteristics ?? []
        guard error == nil,
              let notify = characteristics.first(where: { $0.uuid == Self.notifyUUID }),
              let write = characteristics.first(where: { $0.uuid == Self.writeUUID })
        else {
            failSetup("Plaud-Merkmale 0x2BB0/0x2BB1 fehlen")
            return
        }
        connection.notify = notify
        peripheral.setNotifyValue(true, for: notify)
        connection.write = write
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: (any Error)?) {
        guard connection?.peripheral.identifier == peripheral.identifier, characteristic.uuid == Self.notifyUUID else { return }
        if let error {
            failSetup("Benachrichtigungen abgelehnt: \(error.localizedDescription)")
        } else if characteristic.isNotifying {
            let minimum = 104 // PlaudLink.MIN_WRITE_LENGTH: the protocol needs 104 bytes per write ([OP])
            if peripheral.maximumWriteValueLength(for: .withoutResponse) < minimum {
                failSetup("Bluetooth-Pakete zu klein (\(peripheral.maximumWriteValueLength(for: .withoutResponse)) Byte)")
            } else {
                finishSetup()
            }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: (any Error)?) {
        guard let connection, connection.peripheral.identifier == peripheral.identifier,
              characteristic.uuid == Self.notifyUUID, error == nil, let value = characteristic.value
        else { return }
        connection.link?.deliver(packet: KotlinByteArray(data: value))
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: (any Error)?) {
        guard let connection, connection.peripheral.identifier == peripheral.identifier,
              connection.awaitingResponse, !connection.queue.isEmpty else { return }
        connection.awaitingResponse = false
        let (_, done) = connection.queue.removeFirst()
        done(error.map { "Schreiben fehlgeschlagen: \($0.localizedDescription)" })
        pump()
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        guard connection?.peripheral.identifier == peripheral.identifier else { return }
        pump()
    }
}

/// The Kotlin link hands packets over through a coroutine channel and may be used from any thread
/// (Kotlin/Native shares objects between threads); Swift cannot see that.
extension CallbackPlaudLink: @unchecked @retroactive Sendable {}
