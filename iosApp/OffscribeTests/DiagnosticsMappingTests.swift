import CoreBluetooth
import Shared
import XCTest
@testable import Offscribe

/// CoreBluetooth → shared Kotlin types. Synthetic advertisement only (CLAUDE.md, rule 3).
final class DiagnosticsMappingTests: XCTestCase {
    /// Manufacturer data as iOS reports it: company ID 0x005D (little-endian), then the Plaud payload
    /// with made-up serial 8810ABCDEF012345 and protocol 20 (layout: PlaudAdvertisementTest in shared/).
    private func plaudManufacturerData(protocolVersion: UInt8 = 20) -> Data {
        var data = Data(count: 24)
        data[0] = 0x5d; data[1] = 0x00
        data[2] = 2
        data[3] = 0x71; data[4] = 0x03 // project 881
        data[5] = 4
        data[10] = 8
        let serial: [UInt8] = [0x88, 0x10, 0xab, 0xcd, 0xef, 0x01, 0x23, 0x45]
        data.replaceSubrange(11..<19, with: serial)
        data[20] = protocolVersion
        return data
    }

    @MainActor
    func testPlaudAdvertisementIsRecognised() {
        let observation = AdvertisementMapping.observation(
            deviceId: "6F1C0B4E-0000-0000-0000-000000000001",
            peripheralName: nil,
            rssi: -58,
            advertisementData: [
                CBAdvertisementDataLocalNameKey: "PLAUD NOTE",
                CBAdvertisementDataManufacturerDataKey: plaudManufacturerData(),
                CBAdvertisementDataServiceUUIDsKey: [CBUUID(string: "1910")],
            ]
        )
        XCTAssertEqual(observation.name, "PLAUD NOTE")
        XCTAssertEqual(observation.rssi, -58)
        XCTAssertEqual(observation.serviceUuids, ["1910"])

        let diagnosis = PlaudDiagnostics.shared.diagnose(observation: observation)
        XCTAssertEqual(diagnosis.verdict, Verdict.supported)
        XCTAssertEqual(diagnosis.advertisement?.serial, "8810ABCDEF012345")
        XCTAssertEqual(diagnosis.advertisement?.protocolVersion, 20)

        let report = PlaudDiagnostics.shared.report(platform: "iOS test", appVersion: "0", diagnoses: [diagnosis], gatt: [:])
        XCTAssertTrue(report.contains("8810************"), report)
        XCTAssertFalse(report.lowercased().contains("abcdef012345"), report)
    }

    @MainActor
    func testProtocol30AndNameOnlyDevices() {
        let flow = AdvertisementMapping.observation(
            deviceId: "A", peripheralName: "PLAUD", rssi: -70,
            advertisementData: [CBAdvertisementDataManufacturerDataKey: plaudManufacturerData(protocolVersion: 30)]
        )
        XCTAssertEqual(PlaudDiagnostics.shared.diagnose(observation: flow).verdict, Verdict.unverifiedProtocol)

        let nameOnly = AdvertisementMapping.observation(deviceId: "B", peripheralName: "Plaud NotePin", rssi: -70, advertisementData: [:])
        XCTAssertEqual(nameOnly.manufacturerData.count, 0)
        XCTAssertEqual(PlaudDiagnostics.shared.diagnose(observation: nameOnly).verdict, Verdict.unknownFormat)

        let headphones = AdvertisementMapping.observation(
            deviceId: "C", peripheralName: "Kopfhörer", rssi: -40,
            advertisementData: [CBAdvertisementDataManufacturerDataKey: Data([0x4c, 0x00, 0x01])]
        )
        XCTAssertEqual(PlaudDiagnostics.shared.diagnose(observation: headphones).verdict, Verdict.notPlaud)
    }

    /// The row's manufacturer lines come from the shared code. Iterating `manufacturerData` in Swift aborted the app on
    /// the iPhone (keys arrive as `NSNumber`, not `KotlinInt`).
    @MainActor
    func testManufacturerLinesForAnAppleDevice() {
        let observation = AdvertisementMapping.observation(
            deviceId: "D", peripheralName: nil, rssi: -50,
            advertisementData: [CBAdvertisementDataManufacturerDataKey: Data([0x4c, 0x00, 0x10, 0x05])]
        )
        XCTAssertEqual(PlaudDiagnostics.shared.manufacturerLines(observation: observation), ["0x004c: 1005"])
    }

    func testCharacteristicPropertiesUseTheAndroidNames() {
        XCTAssertEqual(AdvertisementMapping.propertyNames([.notify]), ["notify"])
        XCTAssertEqual(AdvertisementMapping.propertyNames([.write, .writeWithoutResponse, .read]), ["write", "writeWithoutResponse", "read"])
        XCTAssertEqual(AdvertisementMapping.propertyNames([.broadcast]), [])
        XCTAssertEqual(AdvertisementMapping.attMtu(maximumWriteWithoutResponse: 182), 185)
    }

    @MainActor
    func testGattLayoutFromIosUuids() {
        let report = GattReport(
            mtu: KotlinInt(int: 185),
            services: [GattService(uuid: CBUUID(string: "1910").uuidString, characteristics: [
                GattCharacteristic(uuid: CBUUID(string: "2BB0").uuidString, properties: AdvertisementMapping.propertyNames([.notify])),
                GattCharacteristic(uuid: CBUUID(string: "2BB1").uuidString, properties: AdvertisementMapping.propertyNames([.writeWithoutResponse])),
            ])],
            error: nil
        )
        XCTAssertEqual(
            PlaudDiagnostics.shared.gattFindings(report: report),
            ["MTU 185: ausreichend.", "Notify 0x2BB0 vorhanden.", "Write 0x2BB1 vorhanden."]
        )
    }

    func testByteArrayRoundTrip() {
        let bytes = KotlinByteArray(data: Data([0x00, 0x7f, 0x80, 0xff]))
        XCTAssertEqual(bytes.size, 4)
        XCTAssertEqual(bytes.get(index: 3), -1)
        XCTAssertEqual(bytes.hex, "007f80ff")
    }
}
