import Foundation

public struct DetectedDate: Equatable, Sendable {
    public let utcMillis: Int64
    public let allDay: Bool
    public let display: String
}

/// Wall-clock date and time with no zone, the counterpart of java.time.LocalDateTime. It is kept as a Date in UTC so
/// the arithmetic never meets a daylight-saving jump, and turned into a real instant only at the end.
public struct LocalDateTime: Comparable, Hashable, Sendable {
    public let floating: Date

    static let cal: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "UTC")!
        return c
    }()

    init(floating: Date) { self.floating = floating }

    /// nil when the parts do not make a real date or time (Feb 30, 25:00).
    public init?(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0) {
        let parts = DateComponents(year: year, month: month, day: day, hour: hour, minute: minute)
        guard let d = Self.cal.date(from: parts) else { return nil }
        let back = Self.cal.dateComponents([.year, .month, .day, .hour, .minute], from: d)
        guard back.year == year, back.month == month, back.day == day, back.hour == hour, back.minute == minute
        else { return nil }
        floating = d
    }

    /// The wall-clock time of an instant in a zone.
    public init(_ instant: Date, in zone: TimeZone) {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        let p = c.dateComponents([.year, .month, .day, .hour, .minute, .second], from: instant)
        floating = Self.cal.date(from: p)!
    }

    var parts: DateComponents { Self.cal.dateComponents([.year, .month, .day, .hour, .minute, .weekday], from: floating) }
    public var year: Int { parts.year! }
    public var month: Int { parts.month! }
    public var day: Int { parts.day! }
    public var hour: Int { parts.hour! }
    public var minute: Int { parts.minute! }
    /// 1 is Sunday, 7 is Saturday, as in Calendar.
    public var weekday: Int { parts.weekday! }
    public var date: LocalDateTime { LocalDateTime(floating: Self.cal.startOfDay(for: floating)) }
    public var isMidnight: Bool { hour == 0 && minute == 0 }

    public func adding(days: Int = 0, years: Int = 0, minutes: Int = 0) -> LocalDateTime {
        var d = floating
        if years != 0 { d = Self.cal.date(byAdding: .year, value: years, to: d)! }
        if days != 0 { d = Self.cal.date(byAdding: .day, value: days, to: d)! }
        if minutes != 0 { d = d.addingTimeInterval(TimeInterval(minutes * 60)) }
        return LocalDateTime(floating: d)
    }

    public func at(hour: Int, minute: Int) -> LocalDateTime {
        LocalDateTime(floating: date.floating.addingTimeInterval(TimeInterval(hour * 3600 + minute * 60)))
    }

    /// The instant this wall-clock time names in a zone. A time skipped by a daylight-saving jump moves forward.
    public func instant(in zone: TimeZone) -> Date {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        let p = Self.cal.dateComponents([.year, .month, .day, .hour, .minute], from: floating)
        return c.date(from: p)!
    }

    public func millis(in zone: TimeZone) -> Int64 { Int64((instant(in: zone).timeIntervalSince1970 * 1000).rounded()) }

    public static func < (a: LocalDateTime, b: LocalDateTime) -> Bool { a.floating < b.floating }
}

/// On-device date detection for common phrases: today, tonight, tomorrow, weekday names, "jul 14", "14 july", 7/14,
/// 2026-07-14, with optional times ("3pm", "at 3pm", "15:30"). It returns the first date in the text that is not in the
/// past. No network and no model. A line-for-line port of the Android app's DateDetector, so both apps agree.
public enum DateDetector {

    static let monthNames = [
        "jan": 1, "feb": 2, "mar": 3, "apr": 4, "may": 5, "jun": 6,
        "jul": 7, "aug": 8, "sep": 9, "oct": 10, "nov": 11, "dec": 12,
    ]

    static func rx(_ p: String, ci: Bool = true) -> NSRegularExpression {
        try! NSRegularExpression(pattern: p, options: ci ? [.caseInsensitive] : [])
    }

    static let timeRegex = rx(#"\b(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|\b(\d{1,2}):(\d{2})\b"#)
    static let relativeRegex = rx(#"\b(today|tonight|tomorrow)\b"#)
    static let weekdayRegex = rx(
        #"\b(?:(next|this)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)\b"#
    )
    static let monthDayRegex = rx(
        #"\b(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\s+(\d{1,2})(?:st|nd|rd|th)?\b|\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\b"#
    )
    static let numericDateRegex = rx(#"\b(\d{4})-(\d{2})-(\d{2})\b|\b(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?\b"#, ci: false)
    /// Text allowed between a date phrase and its time: spaces or commas, plus an optional at, on or @.
    static let connectorRegex = rx(#"^[\s,]*(?:at|on|@)?[\s,]*$"#)

    public static func detect(_ text: String, zone: TimeZone = .current, now: Date = Date()) -> DetectedDate? {
        detect(text, zone: zone, localNow: LocalDateTime(now, in: zone))
    }

    public static func detect(_ text: String, zone: TimeZone, localNow now: LocalDateTime) -> DetectedDate? {
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return nil }
        let floor = now.adding(minutes: -1)
        let sorted = candidates(text, now: now).sorted { ($0.position, $0.order) < ($1.position, $1.order) }
        guard let c = sorted.first(where: { !($0.local < floor) || ($0.allDay && $0.local.date == now.date) })
        else { return nil }
        return DetectedDate(
            utcMillis: c.local.millis(in: zone), allDay: c.allDay,
            display: format(c.local, allDay: c.allDay, now: now)
        )
    }

    /// The label a note shows for its date: "Today", "Tomorrow 3 PM", "Fri, Jul 17", "Mon, Jan 4 2027 9:30 AM".
    public static func format(millis: Int64, allDay: Bool, zone: TimeZone = .current, now: Date = Date(),
                              locale: Locale = .current) -> String {
        let instant = Date(timeIntervalSince1970: TimeInterval(millis) / 1000)
        return format(LocalDateTime(instant, in: zone), allDay: allDay, now: LocalDateTime(now, in: zone), locale: locale)
    }

    static func format(_ local: LocalDateTime, allDay: Bool, now: LocalDateTime, locale: Locale = .current) -> String {
        let today = now.date
        let day = local.date
        let dayPart: String
        if day == today {
            dayPart = "Today"
        } else if day == today.adding(days: 1) {
            dayPart = "Tomorrow"
        } else {
            let f = DateFormatter()
            f.locale = locale
            f.timeZone = LocalDateTime.cal.timeZone
            f.dateFormat = "EEE"
            let dow = f.string(from: local.floating)
            f.dateFormat = "MMM"
            let month = f.string(from: local.floating)
            dayPart = local.year == today.year ? "\(dow), \(month) \(local.day)" : "\(dow), \(month) \(local.day) \(local.year)"
        }
        if allDay { return dayPart }
        let h = local.hour % 12 == 0 ? 12 : local.hour % 12
        let ampm = local.hour < 12 ? "AM" : "PM"
        let m = local.minute == 0 ? "" : String(format: ":%02d", local.minute)
        return "\(dayPart) \(h)\(m) \(ampm)"
    }

    struct Candidate {
        let position: Int
        let order: Int
        let local: LocalDateTime
        let allDay: Bool
    }

    struct TimeMatch {
        let range: NSRange
        let hour: Int
        let minute: Int
    }

    static func candidates(_ text: String, now: LocalDateTime) -> [Candidate] {
        let ns = text as NSString
        let whole = NSRange(location: 0, length: ns.length)
        func group(_ m: NSTextCheckingResult, _ i: Int) -> String {
            let r = m.range(at: i)
            return r.location == NSNotFound ? "" : ns.substring(with: r)
        }
        let today = now.date
        let times: [TimeMatch] = timeRegex.matches(in: text, range: whole).compactMap { m in
            parseTime(group(m, 1), group(m, 2), group(m, 3), group(m, 4), group(m, 5)).map {
                TimeMatch(range: m.range, hour: $0.0, minute: $0.1)
            }
        }
        var paired: [NSRange] = []
        var out: [Candidate] = []
        var order = 0

        // A time belongs only to a date phrase right next to it ("friday at 3pm", "3pm tomorrow"), so a note that
        // names several dates never spreads one time across all of them.
        func pairedTime(_ dateRange: NSRange) -> TimeMatch? {
            guard let t = times.first(where: { isAdjacent(ns, t: $0.range, d: dateRange) }) else { return nil }
            paired.append(t.range)
            return t
        }
        func add(_ range: NSRange, _ day: LocalDateTime, fallback: (Int, Int)? = nil) {
            let time = pairedTime(range).map { ($0.hour, $0.minute) } ?? fallback
            let local = time.map { day.at(hour: $0.0, minute: $0.1) } ?? day
            out.append(Candidate(position: range.location, order: order, local: local, allDay: time == nil))
            order += 1
        }

        for m in relativeRegex.matches(in: text, range: whole) {
            let word = group(m, 1).lowercased()
            add(m.range, word == "tomorrow" ? today.adding(days: 1) : today, fallback: word == "tonight" ? (20, 0) : nil)
        }

        for m in numericDateRegex.matches(in: text, range: whole) {
            var day: LocalDateTime?
            if !group(m, 1).isEmpty {
                day = LocalDateTime(year: Int(group(m, 1))!, month: Int(group(m, 2))!, day: Int(group(m, 3))!)
            } else {
                let mm = Int(group(m, 4))!, dd = Int(group(m, 5))!
                guard (1...12).contains(mm), (1...31).contains(dd) else { continue }
                let yy = Int(group(m, 6)).map { $0 < 100 ? 2000 + $0 : $0 }
                if var d = LocalDateTime(year: yy ?? today.year, month: mm, day: dd) {
                    if yy == nil && d < today { d = d.adding(years: 1) }
                    day = d
                }
            }
            if let day { add(m.range, day) }
        }

        for m in monthDayRegex.matches(in: text, range: whole) {
            let monthWord = group(m, 1).isEmpty ? group(m, 4) : group(m, 1)
            let dayWord = group(m, 2).isEmpty ? group(m, 3) : group(m, 2)
            guard let month = monthNames[String(monthWord.prefix(3)).lowercased()], let dd = Int(dayWord),
                  var d = LocalDateTime(year: today.year, month: month, day: dd)
            else { continue }
            if d < today { d = d.adding(years: 1) }
            add(m.range, d)
        }

        for m in weekdayRegex.matches(in: text, range: whole) {
            guard let target = weekday(group(m, 2)) else { continue }
            var d = today
            repeat { d = d.adding(days: 1) } while d.weekday != target
            if group(m, 1).lowercased() == "next" { d = d.adding(days: 7) }
            add(m.range, d)
        }

        // A time on its own ("at 3pm") means today, or tomorrow once it has passed, unless it already belongs to a
        // date phrase.
        for t in times where !paired.contains(where: { NSEqualRanges($0, t.range) }) {
            let todayAt = today.at(hour: t.hour, minute: t.minute)
            let local = now < todayAt ? todayAt : today.adding(days: 1).at(hour: t.hour, minute: t.minute)
            out.append(Candidate(position: t.range.location, order: order, local: local, allDay: false))
            order += 1
        }
        return out
    }

    static func isAdjacent(_ ns: NSString, t: NSRange, d: NSRange) -> Bool {
        let between: String
        if t.location >= NSMaxRange(d) {
            between = ns.substring(with: NSRange(location: NSMaxRange(d), length: t.location - NSMaxRange(d)))
        } else if NSMaxRange(t) <= d.location {
            between = ns.substring(with: NSRange(location: NSMaxRange(t), length: d.location - NSMaxRange(t)))
        } else {
            return false
        }
        return connectorRegex.firstMatch(in: between, range: NSRange(location: 0, length: (between as NSString).length)) != nil
    }

    static func parseTime(_ h12: String, _ m12: String, _ ampm: String, _ h24: String, _ m24: String) -> (Int, Int)? {
        if !h12.isEmpty {
            guard var h = Int(h12), (1...12).contains(h) else { return nil }
            let min = Int(m12) ?? 0
            guard (0...59).contains(min) else { return nil }
            let pm = ampm.lowercased() == "pm"
            if pm && h != 12 { h += 12 }
            if !pm && h == 12 { h = 0 }
            return (h, min)
        }
        guard let h = Int(h24), let min = Int(m24), (0...23).contains(h), (0...59).contains(min) else { return nil }
        return (h, min)
    }

    /// Calendar weekday numbers: 1 is Sunday.
    static func weekday(_ s: String) -> Int? {
        switch s.prefix(3).lowercased() {
        case "sun": 1
        case "mon": 2
        case "tue": 3
        case "wed": 4
        case "thu": 5
        case "fri": 6
        case "sat": 7
        default: nil
        }
    }
}
