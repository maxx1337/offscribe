import CoreBluetooth
import Foundation
import Observation
import Shared
import UIKit

/// State of the "Gerätediagnose" screen, like `DiagnosticsViewModel` on Android.
/// Verdicts, findings and the report come from the shared Kotlin code (`PlaudDiagnostics`).
@MainActor
@Observable
final class DiagnosticsModel {
    static let scanDuration: Duration = .seconds(30)

    private(set) var scanning = false
    var showAllDevices = false
    private(set) var devices: [String: DeviceDiagnosis] = [:]
    private(set) var gatt: [String: GattReport] = [:]
    private(set) var probing: String?
    private(set) var error: String?

    @ObservationIgnored private let central = BluetoothCentral()
    @ObservationIgnored private var scanTask: Task<Void, Never>?

    init() {
        central.onDiscover = { [weak self] observation in
            self?.devices[observation.deviceId] = PlaudDiagnostics.shared.diagnose(observation: observation)
        }
    }

    /// Plaud candidates first (best verdict first), then everything else by signal strength.
    var visible: [DeviceDiagnosis] {
        devices.values
            .filter { showAllDevices || $0.verdict != Verdict.notPlaud }
            .sorted {
                if $0.verdict.ordinal != $1.verdict.ordinal { return $0.verdict.ordinal < $1.verdict.ordinal }
                return $0.observation.rssi > $1.observation.rssi
            }
    }

    var otherDeviceCount: Int { devices.values.filter { $0.verdict == Verdict.notPlaud }.count }

    func startScan() {
        guard !scanning, probing == nil else { return }
        scanning = true
        error = nil
        scanTask = Task {
            let state = await central.waitUntilReady()
            guard state == .poweredOn else {
                error = Self.message(for: state)
                scanning = false
                return
            }
            central.startScan()
            try? await Task.sleep(for: Self.scanDuration)
            guard !Task.isCancelled else { return }
            central.stopScan()
            scanning = false
        }
    }

    func stopScan() {
        scanTask?.cancel()
        scanTask = nil
        central.stopScan()
        scanning = false
    }

    func probeServices(_ deviceId: String) {
        guard probing == nil else { return }
        stopScan()
        probing = deviceId
        Task {
            gatt[deviceId] = await central.probe(deviceId: deviceId)
            probing = nil
        }
    }

    /// Plain-text report; the serial number is cut to its model prefix by the shared code.
    func report() -> String {
        PlaudDiagnostics.shared.report(
            platform: "iOS \(UIDevice.current.systemVersion), \(Self.hardwareModel())",
            appVersion: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?",
            diagnoses: visible.filter { $0.verdict != Verdict.notPlaud },
            gatt: gatt
        )
    }

    static func message(for state: CBManagerState) -> String {
        switch state {
        case .poweredOff: "Bluetooth ist ausgeschaltet. Bitte im Kontrollzentrum einschalten."
        case .unauthorized: "Offscribe darf Bluetooth nicht nutzen. Bitte in Einstellungen › Apps › Offscribe › Bluetooth erlauben."
        case .unsupported: "Dieses Gerät unterstützt kein Bluetooth LE."
        default: "Bluetooth ist nicht bereit (Status \(state.rawValue))."
        }
    }

    /// Model identifier such as "iPhone15,4" (the marketing name is not available on the device).
    private static func hardwareModel() -> String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { buffer in
            String(decoding: buffer.prefix { $0 != 0 }, as: UTF8.self)
        }
    }
}
