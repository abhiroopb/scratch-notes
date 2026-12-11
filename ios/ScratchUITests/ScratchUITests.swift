import XCTest

/// Runs on made-up sample notes (-sampleData), which are never saved.
final class ScratchUITests: XCTestCase {

    /// Any element whose label starts with the text; list rows join their texts into one label.
    static func find(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", text)).firstMatch
    }

    override func setUp() {
        continueAfterFailure = false
    }

    func testScratchOpensWithTheDraftAndSaves() {
        let app = XCUIApplication()
        app.launchArguments = ["-sampleData"]
        app.launch()
        let save = app.buttons["Save"]
        XCTAssertTrue(save.waitForExistence(timeout: 20))
        XCTAssertTrue(save.isEnabled, "the sample draft has text")
        save.tap()
        XCTAssertFalse(save.isEnabled, "saving clears the draft")
    }

    func testNotesListShowsSampleNotes() {
        let app = XCUIApplication()
        app.launchArguments = ["-sampleData", "-screen", "notes"]
        app.launch()
        XCTAssertTrue(Self.find(app, "Weekend groceries").waitForExistence(timeout: 20))
        XCTAssertTrue(Self.find(app, "Book club").exists)
        XCTAssertFalse(Self.find(app, "Old packing list").exists, "archived notes stay out of the list")
    }

    func testUpcomingListsScheduledNotes() {
        let app = XCUIApplication()
        app.launchArguments = ["-sampleData", "-screen", "upcoming"]
        app.launch()
        XCTAssertTrue(Self.find(app, "Bike tune-up").waitForExistence(timeout: 20))
        XCTAssertTrue(Self.find(app, "Book club").exists)
    }
}

/// Saves README screenshots from the sample notes. It runs only when CI sets TEST_RUNNER_SHOTS_DIR and
/// TEST_RUNNER_SHOTS_PREFIX (xcodebuild passes them on without the prefix), so a normal test run skips it.
final class ScreenshotTests: XCTestCase {

    func testScreenshots() throws {
        let env = ProcessInfo.processInfo.environment
        guard let dir = env["SHOTS_DIR"], let prefix = env["SHOTS_PREFIX"], !dir.isEmpty else {
            throw XCTSkip("Screenshots are taken only when SHOTS_DIR and SHOTS_PREFIX are set.")
        }
        let screens: [(name: String, wait: String)] = prefix == "ipad"
            ? [("note", "Weekend groceries"), ("upcoming", "Bike tune-up")]
            : [("notes", "Weekend groceries"), ("scratch", "Save"), ("note", "Weekend groceries"), ("upcoming", "Bike tune-up")]
        for screen in screens {
            let app = XCUIApplication()
            app.launchArguments = ["-sampleData", "-screen", screen.name]
            app.launch()
            _ = ScratchUITests.find(app, screen.wait).waitForExistence(timeout: 20)
            Thread.sleep(forTimeInterval: 1.5)
            let png = XCUIScreen.main.screenshot().pngRepresentation
            try png.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(prefix)-\(screen.name).png"))
            app.terminate()
        }
    }
}
