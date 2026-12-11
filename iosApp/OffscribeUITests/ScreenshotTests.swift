import XCTest

/// Pictures of the main screens for the PR (no real data: a fresh simulator without recordings). The CI exports
/// them from the result bundle as the artifact `offscribe-ios-screenshots`.
final class ScreenshotTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    @MainActor
    func testMainScreens() {
        let app = Self.unlockedApp()
        app.launch()

        XCTAssertTrue(app.tabBars.buttons["Aufnahmen"].waitForExistence(timeout: 30))
        assertNotLocked(app)
        snap(app, "aufnahmen-leer")

        app.tabBars.buttons["Sprecher"].tap()
        snap(app, "sprecher")

        app.tabBars.buttons["Einstellungen"].tap()
        snap(app, "einstellungen")

        // The row's label also contains its subtitle.
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Sprachmodell")).firstMatch.tap()
        snap(app, "sprachmodell")
    }

    /// Opens the device diagnosis and starts a scan (user report 2026-12-09: the app closed there). The simulator has
    /// no Bluetooth, so the scan ends with a message; the app must still be running and showing the screen.
    @MainActor
    func testDeviceDiagnosisStaysOpen() {
        let app = Self.unlockedApp()
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Einstellungen"].waitForExistence(timeout: 30))
        assertNotLocked(app)
        app.tabBars.buttons["Einstellungen"].tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Gerätediagnose")).firstMatch.tap()

        let start = app.buttons["Suche starten"]
        XCTAssertTrue(start.waitForExistence(timeout: 10))
        snap(app, "geraetediagnose")
        start.tap()
        // Answer the Bluetooth permission prompt if the simulator shows one.
        let alert = app.alerts.firstMatch
        if alert.waitForExistence(timeout: 3) {
            alert.buttons.element(boundBy: alert.buttons.count - 1).tap()
        }
        Thread.sleep(forTimeInterval: 3)
        XCTAssertEqual(app.state, .runningForeground, "App closed after starting the scan")
        app.switches.firstMatch.tap()
        Thread.sleep(forTimeInterval: 1)
        XCTAssertEqual(app.state, .runningForeground, "App closed after showing all devices")
        XCTAssertTrue(app.buttons["Bericht kopieren"].exists)
        snap(app, "geraetediagnose-nach-suche")
    }

    /// Dark mode at the normal text size: the main button must stay readable (dark text on the light accent).
    @MainActor
    func testDark() {
        // The launch argument `-UIUserInterfaceStyle` is ignored by the simulator. Switch the device appearance
        // while the app runs, as a user would in Control Center.
        defer { XCUIDevice.shared.appearance = .light }
        let app = Self.unlockedApp()
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Aufnahmen"].waitForExistence(timeout: 30))
        XCUIDevice.shared.appearance = .dark
        sleep(2)
        assertNotLocked(app)
        snap(app, "aufnahmen-leer-dunkel")
    }

    @MainActor
    func testDarkAndLargeText() {
        defer { XCUIDevice.shared.appearance = .light }
        let app = Self.unlockedApp()
        // Dark appearance and the largest accessibility text size, for checking contrast and layout.
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Aufnahmen"].waitForExistence(timeout: 30))
        XCUIDevice.shared.appearance = .dark
        sleep(2)
        assertNotLocked(app)
        snap(app, "aufnahmen-leer-dunkel-grosse-schrift")
    }

    /// The app with its lock switched off for this launch only: a launch argument `-appLockEnabled <false/>` lands in
    /// the argument domain of `UserDefaults` and wins over the stored value, without a test switch in the app.
    /// `<false/>` (XML property list) is a real Bool; a plain `NO` would arrive as a string, which `AppLockModel`
    /// reads as "not set" and so as "on".
    @MainActor
    private static func unlockedApp() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-appLockEnabled", "<false/>"]
        return app
    }

    /// Fails if the lock screen of `LockGate` is showing, so pictures of it never pass for the real screens.
    @MainActor
    private func assertNotLocked(_ app: XCUIApplication) {
        XCTAssertFalse(app.buttons["Entsperren"].exists, "App lock is showing; the launch argument did not switch it off")
    }

    @MainActor
    private func snap(_ app: XCUIApplication, _ name: String) {
        // Let animations end before the picture.
        Thread.sleep(forTimeInterval: 1)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
