import CoreBluetooth
import Foundation
import Shared

/// Turns what CoreBluetooth reports into the shared Kotlin types (`ScanObservation`, `GattReport`).
/// Pure functions, so they can be tested in the simulator without Bluetooth.
enum AdvertisementMapping {
    /// CoreBluetooth reports RSSI 127 when it has no reading.
    static let rssiUnavailable = 127

    static func observation(deviceId: String, peripheralName: String?, rssi: Int, advertisementData: [String: Any]) -> ScanObservation {
        let localName = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        // One blob that starts with the company ID (little-endian); the shared code splits it off.
        let manufacturer = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data
        let services = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? [])
            + (advertisementData[CBAdvertisementDataOverflowServiceUUIDsKey] as? [CBUUID] ?? [])
        return ScanObservation.Companion.shared.fromRawManufacturerData(
            deviceId: deviceId,
            name: localName ?? peripheralName,
            rssi: Int32(clamping: rssi),
            rawManufacturerData: manufacturer.map(KotlinByteArray.init(data:)),
            serviceUuids: services.map(\.uuidString)
        )
    }

    /// Same names as the Android probe, so both platforms produce the same report.
    static func propertyNames(_ properties: CBCharacteristicProperties) -> Set<String> {
        var names = Set<String>()
        if properties.contains(.read) { names.insert("read") }
        if properties.contains(.write) { names.insert("write") }
        if properties.contains(.writeWithoutResponse) { names.insert("writeWithoutResponse") }
        if properties.contains(.notify) { names.insert("notify") }
        if properties.contains(.indicate) { names.insert("indicate") }
        return names
    }

    /// iOS negotiates the ATT MTU itself and only exposes the payload size of a write without response,
    /// which is MTU minus 3 bytes of ATT header.
    static func attMtu(maximumWriteWithoutResponse: Int) -> Int { maximumWriteWithoutResponse + 3 }
}

extension KotlinByteArray {
    convenience init(data: Data) {
        self.init(size: Int32(data.count))
        for (index, byte) in data.enumerated() {
            set(index: Int32(index), value: Int8(bitPattern: byte))
        }
    }

    var hex: String {
        (0..<size).map { String(format: "%02x", UInt8(bitPattern: get(index: $0))) }.joined()
    }
}
