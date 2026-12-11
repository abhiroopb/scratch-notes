import Foundation
import XCTest
@testable import ScratchKit

/// The Android app's DateDetectorTest, case for case, with "now" fixed at Wed Jul 15 2026, 10:00 in Los Angeles.
final class DateDetectorTests: XCTestCase {
    let zone = TimeZone(identifier: "America/Los_Angeles")!
    let now = LocalDateTime(year: 2026, month: 7, day: 15, hour: 10)!
    let en = Locale(identifier: "en_US")

    func day(_ y: Int, _ m: Int, _ d: Int, _ h: Int = 0, _ min: Int = 0) -> LocalDateTime {
        LocalDateTime(year: y, month: m, day: d, hour: h, minute: min)!
    }

    func assertDetected(_ text: String, _ expected: LocalDateTime, allDay: Bool? = nil, file: StaticString = #filePath, line: UInt = #line) {
        guard let r = DateDetector.detect(text, zone: zone, localNow: now) else {
            return XCTFail("no date in \"\(text)\"", file: file, line: line)
        }
        XCTAssertEqual(r.utcMillis, expected.millis(in: zone), "\"\(text)\"", file: file, line: line)
        XCTAssertEqual(r.allDay, allDay ?? expected.isMidnight, "\"\(text)\"", file: file, line: line)
    }

    func testTodayIsAllDay() { assertDetected("finish this today", day(2026, 7, 15)) }
    func testTonightIsEightPM() { assertDetected("finish this tonight", day(2026, 7, 15, 20), allDay: false) }
    func testTomorrowIsAllDay() { assertDetected("finish this tomorrow", day(2026, 7, 16)) }

    func testWeekdayNames() {
        assertDetected("finish this friday", day(2026, 7, 17))
        assertDetected("finish this fri", day(2026, 7, 17))
    }

    func testNextAndThisWeekday() {
        assertDetected("next friday", day(2026, 7, 24))
        assertDetected("this friday", day(2026, 7, 17))
    }

    func testMonthDayBothOrdersAndOrdinals() {
        assertDetected("jul 14", day(2027, 7, 14))
        assertDetected("july 14th", day(2027, 7, 14))
        assertDetected("14 july", day(2027, 7, 14))
    }

    func testPastMonthDayRollsToNextYear() { assertDetected("remind me jul 1", day(2027, 7, 1)) }

    func testNumericDates() {
        for text in ["2026-07-20", "7/20", "7/20/26", "7/20/2026"] { assertDetected(text, day(2026, 7, 20)) }
    }

    func testInvalidNumericDateIsIgnored() { XCTAssertNil(DateDetector.detect("meet on 13/45", zone: zone, localNow: now)) }
    func testPastNumericDateRolls() { assertDetected("meet on 7/1", day(2027, 7, 1)) }

    func testBareTimes() {
        assertDetected("at 3pm", day(2026, 7, 15, 15), allDay: false)
        assertDetected("at 9am", day(2026, 7, 16, 9), allDay: false)
    }

    func testTwelveHourTimes() {
        assertDetected("3:30pm", day(2026, 7, 15, 15, 30), allDay: false)
        assertDetected("12am", day(2026, 7, 16), allDay: false)
        assertDetected("12pm", day(2026, 7, 15, 12), allDay: false)
    }

    func testTwentyFourHourTime() { assertDetected("at 15:30", day(2026, 7, 15, 15, 30), allDay: false) }

    func testExplicitTimeMakesADateTimed() {
        assertDetected("tomorrow at 3pm", day(2026, 7, 16, 15), allDay: false)
        XCTAssertTrue(DateDetector.detect("tomorrow", zone: zone, localNow: now)!.allDay)
    }

    func testTimeOnlyAppliesToTheAdjacentDate() { assertDetected("gym today, call bob friday at 3pm", day(2026, 7, 15)) }
    func testTimeBeforeADate() { assertDetected("3pm friday", day(2026, 7, 17, 15), allDay: false) }
    func testTimeJoinedWithOn() { assertDetected("at 3pm on friday", day(2026, 7, 17, 15), allDay: false) }
    func testPairedTimeIsNotAlsoBare() { assertDetected("at 3pm tomorrow", day(2026, 7, 16, 15), allDay: false) }

    func testTonightKeepsItsDefault() {
        assertDetected("pack tonight, fly friday", day(2026, 7, 15, 20), allDay: false)
        assertDetected("fly friday, pack tonight", day(2026, 7, 17))
    }

    func testEarliestDateInTheTextWins() {
        assertDetected("tomorrow, or friday if needed", day(2026, 7, 16))
        assertDetected("friday, not tomorrow", day(2026, 7, 17))
    }

    func testBlankAndDatelessText() {
        for text in ["   ", "buy milk", "yesterday"] { XCTAssertNil(DateDetector.detect(text, zone: zone, localNow: now)) }
    }

    func testDisplayLabels() {
        XCTAssertEqual(DateDetector.detect("tomorrow at 3pm", zone: zone, localNow: now)?.display, "Tomorrow 3 PM")
        XCTAssertEqual(DateDetector.detect("today", zone: zone, localNow: now)?.display, "Today")
        XCTAssertEqual(DateDetector.format(day(2026, 7, 17), allDay: true, now: now, locale: en), "Fri, Jul 17")
        XCTAssertEqual(DateDetector.format(day(2027, 1, 4, 9, 30), allDay: false, now: now, locale: en), "Mon, Jan 4 2027 9:30 AM")
        XCTAssertEqual(DateDetector.format(day(2026, 7, 20, 15, 5), allDay: false, now: now, locale: en), "Mon, Jul 20 3:05 PM")
    }

    func testFormatFromMillisUsesTheGivenZone() {
        let ahead = TimeZone(secondsFromGMT: 14 * 3600)!
        let realNow = Date()
        let midnight = LocalDateTime(realNow, in: ahead).date.millis(in: ahead)
        XCTAssertEqual(DateDetector.format(millis: midnight, allDay: true, zone: ahead, now: realNow), "Today")
    }

    func testDaylightSavingNightStillResolves() {
        // 2:30 AM on Mar 8 2026 does not exist in Los Angeles; it must not crash.
        let spring = LocalDateTime(year: 2026, month: 3, day: 7, hour: 9)!
        XCTAssertNotNil(DateDetector.detect("tomorrow at 2:30am", zone: zone, localNow: spring))
    }
}
