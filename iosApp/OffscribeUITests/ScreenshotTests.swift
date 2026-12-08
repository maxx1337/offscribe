import XCTest

/// Pictures of the main screens for the PR (no real data: a fresh simulator without recordings). The CI exports
/// them from the result bundle as the artifact `offscribe-ios-screenshots`.
final class ScreenshotTests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    @MainActor
    func testMainScreens() {
        let app = XCUIApplication()
        app.launch()

        XCTAssertTrue(app.tabBars.buttons["Aufnahmen"].waitForExistence(timeout: 30))
        snap(app, "aufnahmen-leer")

        app.tabBars.buttons["Sprecher"].tap()
        snap(app, "sprecher")

        app.tabBars.buttons["Einstellungen"].tap()
        snap(app, "einstellungen")

        // The row's label also contains its subtitle.
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Sprachmodell")).firstMatch.tap()
        snap(app, "sprachmodell")
    }

    @MainActor
    func testDarkAndLargeText() {
        let app = XCUIApplication()
        // Dark appearance and the largest accessibility text size, for checking contrast and layout.
        app.launchArguments += ["-UIUserInterfaceStyle", "Dark",
                                "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"]
        app.launch()
        XCTAssertTrue(app.tabBars.buttons["Aufnahmen"].waitForExistence(timeout: 30))
        snap(app, "aufnahmen-leer-dunkel-grosse-schrift")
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
