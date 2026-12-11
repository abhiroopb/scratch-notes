import Foundation
import XCTest
@testable import ScratchKit

final class ChecklistTests: XCTestCase {
    func len(_ s: String) -> Int { (s as NSString).length }

    func testDashSpaceAtLineStartBecomesABox() {
        XCTAssertEqual(Checklist.edit("a\n-", range: NSRange(location: 3, length: 0), replacement: " "),
                       Checklist.Edit(text: "a\n☐ ", cursor: 4))
        XCTAssertNil(Checklist.edit("a -", range: NSRange(location: 3, length: 0), replacement: " "), "only at a line start")
    }

    func testReturnContinuesOrEndsTheList() {
        let t = "☐ milk"
        XCTAssertEqual(Checklist.edit(t, range: NSRange(location: len(t), length: 0), replacement: "\n"),
                       Checklist.Edit(text: "☐ milk\n☐ ", cursor: len(t) + 3))
        let done = "☑ eggs"
        XCTAssertEqual(Checklist.edit(done, range: NSRange(location: len(done), length: 0), replacement: "\n")?.text,
                       "☑ eggs\n☐ ")
        let empty = "☐ milk\n☐ "
        XCTAssertEqual(Checklist.edit(empty, range: NSRange(location: len(empty), length: 0), replacement: "\n"),
                       Checklist.Edit(text: "☐ milk\n", cursor: len("☐ milk\n")))
        XCTAssertNil(Checklist.edit("plain", range: NSRange(location: 5, length: 0), replacement: "\n"))
    }

    func testBackspaceOnAnEmptyBoxGivesTheDashBack() {
        let t = "a\n☐ "
        XCTAssertEqual(Checklist.edit(t, range: NSRange(location: 3, length: 1), replacement: ""),
                       Checklist.Edit(text: "a\n-", cursor: 3))
        XCTAssertNil(Checklist.edit("☐ x", range: NSRange(location: 1, length: 1), replacement: ""), "an item with text stays")
    }

    func testToggle() {
        let t = "list\n☐ milk\n☑ eggs"
        XCTAssertEqual(Checklist.toggle(t, at: 5), "list\n☑ milk\n☑ eggs")
        XCTAssertEqual(Checklist.toggle(t, at: 12), "list\n☐ milk\n☐ eggs")
        XCTAssertNil(Checklist.toggle(t, at: 8), "tapping the words does nothing")
        XCTAssertNil(Checklist.toggle(t, at: 1))
    }

    func testDoneLinesAndMarkerButton() {
        let t = "☑ a\n☐ b\n☑ cc"
        XCTAssertEqual(Checklist.doneLines(t), [NSRange(location: 0, length: 3), NSRange(location: 8, length: 4)])
        XCTAssertEqual(Checklist.toggleLineMarker("milk", cursor: 2), Checklist.Edit(text: "☐ milk", cursor: 4))
        XCTAssertEqual(Checklist.toggleLineMarker("☐ milk", cursor: 4), Checklist.Edit(text: "milk", cursor: 2))
    }

    func testPreviewAndRelativeTime() {
        let n = Note(body: "Weekend groceries\n☐ Sourdough\n\n☑ Basil")
        XCTAssertEqual(Notes.preview(n), "☐ Sourdough · ☑ Basil")
        let now: Int64 = 1_800_000_000_000
        XCTAssertEqual(Notes.relativeTime(now - 30_000, now: now), "just now")
        XCTAssertEqual(Notes.relativeTime(now - 41 * 60_000, now: now), "41m ago")
        XCTAssertEqual(Notes.relativeTime(now - 3 * 3_600_000, now: now), "3h ago")
        XCTAssertEqual(Notes.relativeTime(now - 2 * 86_400_000, now: now), "2d ago")
        XCTAssertEqual(Notes.relativeTime(now + 99_000, now: now), "just now")
    }

    func testSamplesAreMadeUpAndScheduled() {
        let zone = TimeZone(identifier: "America/Los_Angeles")!
        let now = LocalDateTime(year: 2026, month: 7, day: 15, hour: 10)!.millis(in: zone)
        let d = Samples.screenshotData(now: now, zone: zone)
        XCTAssertEqual(d.active.first?.syncId, "sample-groceries", "the pinned note comes first")
        XCTAssertEqual(d.upcoming(now: now).map(\.syncId), ["sample-book", "sample-bike"])
        XCTAssertEqual(d.archived.count, 1)
        XCTAssertEqual(d.tagCounts.first, TagCount(name: "errands", count: 2))
        XCTAssertNotNil(DateDetector.detect(d.draft!.body, zone: zone, localNow: LocalDateTime(year: 2026, month: 7, day: 15, hour: 10)!))
    }
}
