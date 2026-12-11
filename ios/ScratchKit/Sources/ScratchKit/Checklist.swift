import Foundation

/// Checklist shorthand for a plain-text editor, the same rules as the Android app. Offsets are UTF-16, as UITextView
/// uses them.
///  - "- " at the start of a line becomes "☐ ".
///  - Backspace over the space of an empty "☐ " turns it back into "-".
///  - Return after a checklist item starts the next one with "☐ "; Return on an empty item ends the list.
///  - Tapping a "☐" or "☑" at the start of a line ticks or unticks it.
public enum Checklist {
    public static let open: Character = "☐"
    public static let done: Character = "☑"

    public struct Edit: Equatable, Sendable {
        public let text: String
        public let cursor: Int
    }

    static func lineStart(_ ns: NSString, _ at: Int) -> Int {
        var i = min(at, ns.length)
        while i > 0, ns.character(at: i - 1) != 0x0A { i -= 1 }
        return i
    }

    static func lineEnd(_ ns: NSString, _ at: Int) -> Int {
        var i = at
        while i < ns.length, ns.character(at: i) != 0x0A { i += 1 }
        return i
    }

    static func isMarker(_ c: unichar) -> Bool { c == 0x2610 || c == 0x2611 }

    /// The edit that replaces typing `replacement` over `range`, or nil to let the typing happen as is.
    public static func edit(_ text: String, range: NSRange, replacement: String) -> Edit? {
        let ns = text as NSString
        guard range.location != NSNotFound, NSMaxRange(range) <= ns.length else { return nil }
        let start = lineStart(ns, range.location)

        // "- " at the start of a line.
        if replacement == " ", range.length == 0, range.location == start + 1, ns.character(at: start) == 0x2D {
            let t = ns.replacingCharacters(in: NSRange(location: start, length: 1), with: "☐ ")
            return Edit(text: t, cursor: start + 2)
        }

        // Return after a checklist item.
        if replacement == "\n", range.length == 0, range.location >= start + 2 {
            let before = ns.substring(with: NSRange(location: start, length: range.location - start))
            guard let first = before.utf16.first, isMarker(first), before.utf16.dropFirst().first == 0x20 else { return nil }
            let rest = String(before.dropFirst(2))
            if rest.trimmingCharacters(in: .whitespaces).isEmpty {
                // An empty item: drop its marker and end the list.
                let t = ns.replacingCharacters(in: NSRange(location: start, length: range.location - start), with: "")
                return Edit(text: t, cursor: start)
            }
            let t = ns.replacingCharacters(in: range, with: "\n☐ ")
            return Edit(text: t, cursor: range.location + 3)
        }

        // Backspace over the space of an empty "☐ ".
        if replacement.isEmpty, range.length == 1, range.location == start + 1, ns.character(at: start) == 0x2610,
           ns.character(at: start + 1) == 0x20, lineEnd(ns, start) == start + 2 {
            let t = ns.replacingCharacters(in: NSRange(location: start, length: 2), with: "-")
            return Edit(text: t, cursor: start + 1)
        }
        return nil
    }

    /// The text with the item at `offset` ticked or unticked, when the offset is on a line's marker.
    public static func toggle(_ text: String, at offset: Int) -> String? {
        let ns = text as NSString
        guard offset >= 0, offset <= ns.length else { return nil }
        let start = lineStart(ns, offset)
        guard offset <= start + 1, start + 1 < ns.length, isMarker(ns.character(at: start)),
              ns.character(at: start + 1) == 0x20
        else { return nil }
        let flipped = ns.character(at: start) == 0x2610 ? "☑" : "☐"
        return ns.replacingCharacters(in: NSRange(location: start, length: 1), with: flipped)
    }

    /// Ranges of finished ("☑ ") lines, which the editor strikes through.
    public static func doneLines(_ text: String) -> [NSRange] {
        let ns = text as NSString
        var out: [NSRange] = []
        var i = 0
        while i < ns.length {
            let end = lineEnd(ns, i)
            if end - i >= 2, ns.character(at: i) == 0x2611, ns.character(at: i + 1) == 0x20 {
                out.append(NSRange(location: i, length: end - i))
            }
            i = end + 1
        }
        return out
    }

    /// Adds "☐ " to the start of the cursor's line, or takes a marker off it.
    public static func toggleLineMarker(_ text: String, cursor: Int) -> Edit {
        let ns = text as NSString
        let start = lineStart(ns, cursor)
        if start + 1 < ns.length, isMarker(ns.character(at: start)), ns.character(at: start + 1) == 0x20 {
            let t = ns.replacingCharacters(in: NSRange(location: start, length: 2), with: "")
            return Edit(text: t, cursor: max(start, cursor - 2))
        }
        let t = ns.replacingCharacters(in: NSRange(location: start, length: 0), with: "☐ ")
        return Edit(text: t, cursor: cursor + 2)
    }
}

public extension Notes {
    /// The body as a one-line preview for the list: non-blank lines joined with " · ", without the line the title
    /// came from, up to 120 characters.
    static func preview(_ note: Note) -> String {
        let lines = note.body.split(separator: "\n", omittingEmptySubsequences: false)
            .map { $0.trimmingCharacters(in: .whitespaces) }
        let skipFirst = lines.first == note.title
        return lines.enumerated().filter { !$0.element.isEmpty && !(skipFirst && $0.offset == 0) }
            .map(\.element).joined(separator: " · ").prefix(120).description
    }

    /// "just now", "41m ago", "3h ago", "2d ago", then a short date.
    static func relativeTime(_ millis: Int64, now: Int64 = nowMillis(), zone: TimeZone = .current,
                             locale: Locale = .current) -> String {
        let minutes = max(0, now - millis) / 60_000
        if minutes < 1 { return "just now" }
        if minutes < 60 { return "\(minutes)m ago" }
        if minutes < 24 * 60 { return "\(minutes / 60)h ago" }
        if minutes < 7 * 24 * 60 { return "\(minutes / (24 * 60))d ago" }
        let d = LocalDateTime(Date(timeIntervalSince1970: TimeInterval(millis) / 1000), in: zone)
        let n = LocalDateTime(Date(timeIntervalSince1970: TimeInterval(now) / 1000), in: zone)
        let f = DateFormatter()
        f.locale = locale
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "MMM"
        let month = f.string(from: d.floating)
        return d.year == n.year ? "\(month) \(d.day)" : "\(month) \(d.day), \(d.year)"
    }
}

/// Made-up notes for the README screenshots and for trying the app. They are never saved.
public enum Samples {
    public static func screenshotData(now: Int64 = nowMillis(), zone: TimeZone = .current) -> NotesData {
        let h: Int64 = 3_600_000
        let today = LocalDateTime(Date(timeIntervalSince1970: TimeInterval(now) / 1000), in: zone).date
        let tomorrowEvening = today.adding(days: 1).at(hour: 19, minute: 30).millis(in: zone)
        let saturday: LocalDateTime = {
            var d = today.adding(days: 1)
            while d.weekday != 7 { d = d.adding(days: 1) }
            return d
        }()
        var notes = [
            Note(syncId: "sample-groceries", body: "Weekend groceries\n☐ Sourdough\n☐ Lemons\n☑ Olive oil\n☐ Coffee beans\n☑ Basil",
                 pinned: true, createdAt: now - 30 * h, updatedAt: now - 1 * h),
            Note(syncId: "sample-book", body: "Book club: The Left Hand of Darkness\nFinish chapters 9 to 12 before the meeting. Bring the question about the Shifgrethor scene.",
                 eventAtUtc: tomorrowEvening, eventZone: zone.identifier, createdAt: now - 40 * h, updatedAt: now - 5 * h),
            Note(syncId: "sample-bike", body: "Bike tune-up\nDrop off at the shop on Saturday morning. Ask about new brake pads.",
                 eventAtUtc: saturday.millis(in: zone), eventZone: zone.identifier, eventAllDay: true,
                 createdAt: now - 50 * h, updatedAt: now - 20 * h),
            Note(syncId: "sample-trips", body: "Trip ideas\n☐ Point Reyes lighthouse\n☐ Mendocino coast drive\n☐ Hot springs near Calistoga",
                 createdAt: now - 80 * h, updatedAt: now - 26 * h),
            Note(syncId: "sample-pancakes", body: "Pancakes\n1 cup flour, 1 cup milk, 1 egg, 2 tbsp melted butter, 1 tsp baking powder, pinch of salt. Rest the batter 10 minutes.",
                 createdAt: now - 90 * h, updatedAt: now - 50 * h),
            Note(syncId: "sample-podcast", body: "Podcast to try\nThe one about the history of typefaces that came up at lunch.",
                 createdAt: now - 100 * h, updatedAt: now - 74 * h),
            Note(syncId: "sample-archived", body: "Old packing list\n☑ Tent\n☑ Stove", archivedAt: now - 200 * h,
                 createdAt: now - 400 * h, updatedAt: now - 300 * h),
        ]
        let tags = ["sample-groceries": "errands", "sample-book": "books", "sample-bike": "errands",
                    "sample-trips": "travel", "sample-pancakes": "recipes"]
        for i in notes.indices {
            if let t = tags[notes[i].syncId] { notes[i].tags = [NoteTag(name: t, source: .ai)] }
            notes[i].titleSource = .ai
        }
        return NotesData(notes: notes, draft: Draft(body: "Call the vet tomorrow at 3pm about Miso's checkup\n☐ Ask about the vaccine schedule\n☐ ", updatedAt: now))
    }
}
