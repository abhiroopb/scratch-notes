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

    /// CI builds carry no Google client ID, so Settings shows Drive sync with sign-in off and says why.
    func testDriveSyncIsOffWithoutAClientId() {
        let app = XCUIApplication()
        app.launchArguments = ["-sampleData", "-screen", "settings"]
        app.launch()
        XCTAssertTrue(Self.find(app, "Provider").waitForExistence(timeout: 20))
        let signIn = Self.scrollTo(app, "Sign in with Google")
        XCTAssertTrue(signIn.exists)
        XCTAssertFalse(signIn.isEnabled)
        XCTAssertTrue(Self.find(app, "This build has no Google client ID").exists)
    }

    /// Swipes up through a form until an element starting with the text is on screen.
    static func scrollTo(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        let target = find(app, text)
        for _ in 0..<8 where !(target.exists && target.isHittable) {
            app.swipeUp()
        }
        return target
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
            : [("notes", "Weekend groceries"), ("scratch", "Save"), ("note", "Weekend groceries"), ("upcoming", "Bike tune-up"),
               ("drive", "Provider")]
        for screen in screens {
            let app = XCUIApplication()
            app.launchArguments = ["-sampleData", "-screen", screen.name == "drive" ? "settings" : screen.name]
            app.launch()
            _ = ScratchUITests.find(app, screen.wait).waitForExistence(timeout: 20)
            if screen.name == "drive" { _ = ScratchUITests.scrollTo(app, "Sign in with Google") }
            Thread.sleep(forTimeInterval: 1.5)
            let png = XCUIScreen.main.screenshot().pngRepresentation
            try png.write(to: URL(fileURLWithPath: dir).appendingPathComponent("\(prefix)-\(screen.name).png"))
            app.terminate()
        }
    }
}
