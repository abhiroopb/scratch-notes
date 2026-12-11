import Foundation

public enum TitleSource: String, Codable, Sendable { case ai = "AI", user = "USER", fallback = "FALLBACK" }
public enum TagSource: String, Codable, Sendable { case ai = "AI", user = "USER" }
public enum EnrichStatus: String, Codable, Sendable { case idle = "IDLE", running = "RUNNING", failed = "FAILED", done = "DONE" }

public struct NoteTag: Equatable, Hashable, Codable, Sendable {
    public var name: String
    public var source: TagSource
    public init(name: String, source: TagSource) {
        self.name = name
        self.source = source
    }
}

/// One note. syncId is its identity, the same field the Android app and the backup file use.
public struct Note: Identifiable, Equatable, Codable, Sendable {
    public var syncId: String
    public var body: String
    public var title: String
    public var titleSource: TitleSource
    public var pinned: Bool
    public var trashedAt: Int64?
    /// Archived notes leave Home, search and Upcoming but are kept.
    public var archivedAt: Int64?
    /// The confirmed schedule. For an all-day note it is local midnight in eventZone.
    public var eventAtUtc: Int64?
    public var eventZone: String?
    public var eventAllDay: Bool
    /// A date suggestion the user dismissed, so it is not offered again.
    public var dismissedEventAtUtc: Int64?
    public var createdAt: Int64
    public var updatedAt: Int64
    /// Sorted by name.
    public var tags: [NoteTag]
    /// Tags the user took off this note. AI never puts them back.
    public var suppressedTags: [String]
    /// Not in the backup file: bumped on every body change so a slow AI answer for older text is dropped.
    public var revision: Int64
    public var enrichStatus: EnrichStatus
    public var enrichError: String?

    public var id: String { syncId }
    public var isActive: Bool { trashedAt == nil && archivedAt == nil }

    public init(syncId: String = UUID().uuidString.lowercased(), body: String, title: String? = nil,
                titleSource: TitleSource = .fallback, pinned: Bool = false, trashedAt: Int64? = nil,
                archivedAt: Int64? = nil, eventAtUtc: Int64? = nil, eventZone: String? = nil, eventAllDay: Bool = false,
                dismissedEventAtUtc: Int64? = nil, createdAt: Int64 = nowMillis(), updatedAt: Int64? = nil,
                tags: [NoteTag] = [], suppressedTags: [String] = [], revision: Int64 = 0,
                enrichStatus: EnrichStatus = .idle, enrichError: String? = nil) {
        self.syncId = syncId
        self.body = body
        self.title = title ?? Notes.fallbackTitle(body)
        self.titleSource = titleSource
        self.pinned = pinned
        self.trashedAt = trashedAt
        self.archivedAt = archivedAt
        self.eventAtUtc = eventAtUtc
        self.eventZone = eventZone
        self.eventAllDay = eventAllDay
        self.dismissedEventAtUtc = dismissedEventAtUtc
        self.createdAt = createdAt
        self.updatedAt = updatedAt ?? createdAt
        self.tags = tags
        self.suppressedTags = suppressedTags
        self.revision = revision
        self.enrichStatus = enrichStatus
        self.enrichError = enrichError
    }
}

/// The one scratch draft. It stays until it is saved as a note or cleared.
public struct Draft: Equatable, Codable, Sendable {
    public var body: String
    public var pinned: Bool
    /// A schedule picked by hand. It wins over a date found in the text.
    public var manualEventAtUtc: Int64?
    public var manualEventAllDay: Bool
    public var updatedAt: Int64

    public init(body: String = "", pinned: Bool = false, manualEventAtUtc: Int64? = nil, manualEventAllDay: Bool = false,
                updatedAt: Int64 = nowMillis()) {
        self.body = body
        self.pinned = pinned
        self.manualEventAtUtc = manualEventAtUtc
        self.manualEventAllDay = manualEventAllDay
        self.updatedAt = updatedAt
    }
}

public struct TagCount: Equatable, Hashable, Sendable {
    public let name: String
    public let count: Int
}

/// Everything the app stores. Notes are kept in creation order; the screens sort them.
public struct NotesData: Equatable, Sendable {
    public var notes: [Note]
    public var draft: Draft?

    public init(notes: [Note] = [], draft: Draft? = nil) {
        self.notes = notes
        self.draft = draft
    }

    public func note(_ id: String) -> Note? { notes.first { $0.syncId == id } }

    /// Home: pinned first, then the most recently changed.
    public var active: [Note] {
        notes.filter(\.isActive).sorted { a, b in
            a.pinned != b.pinned ? a.pinned : a.updatedAt > b.updatedAt
        }
    }

    public var archived: [Note] {
        notes.filter { $0.trashedAt == nil && $0.archivedAt != nil }.sorted { $0.archivedAt! > $1.archivedAt! }
    }

    public var trash: [Note] { notes.filter { $0.trashedAt != nil }.sorted { $0.trashedAt! > $1.trashedAt! } }

    /// Notes that are not trashed whose text, title or tags hold the query, ignoring case. Archived notes come last.
    public func search(_ query: String) -> [Note] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty { return active }
        return notes.filter { n in
            n.trashedAt == nil && (n.body.localizedCaseInsensitiveContains(q) || n.title.localizedCaseInsensitiveContains(q)
                || n.tags.contains { $0.name.localizedCaseInsensitiveContains(q) })
        }.sorted { a, b in
            if (a.archivedAt == nil) != (b.archivedAt == nil) { return a.archivedAt == nil }
            return a.pinned != b.pinned ? a.pinned : a.updatedAt > b.updatedAt
        }
    }

    public func notes(taggedWith tag: String) -> [Note] { active.filter { $0.tags.contains { $0.name == tag } } }

    /// Tags on active notes, most used first.
    public var tagCounts: [TagCount] {
        var counts: [String: Int] = [:]
        for n in notes where n.isActive {
            for t in n.tags { counts[t.name, default: 0] += 1 }
        }
        return counts.map { TagCount(name: $0.key, count: $0.value) }
            .sorted { $0.count != $1.count ? $0.count > $1.count : $0.name < $1.name }
    }

    /// Every tag on a note that is not trashed, for the AI's vocabulary, most used first.
    public var vocabulary: [String] {
        var counts: [String: Int] = [:]
        for n in notes where n.trashedAt == nil {
            for t in n.tags { counts[t.name, default: 0] += 1 }
        }
        return counts.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.map(\.key)
    }

    /// Scheduled active notes whose day has not fully passed, soonest first.
    public func upcoming(now: Int64 = nowMillis()) -> [Note] {
        notes.filter { n in
            guard n.isActive, let at = n.eventAtUtc else { return false }
            return !Notes.eventExpired(at, allDay: n.eventAllDay, zone: n.eventZone, now: now)
        }.sorted { $0.eventAtUtc! < $1.eventAtUtc! }
    }
}

public func nowMillis() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded()) }

public enum Notes {
    public static let maxTagsPerNote = 6
    static let dayMillis: Int64 = 24 * 60 * 60 * 1000

    /// The first line with words in it, without a checkbox, up to 60 characters.
    public static func fallbackTitle(_ body: String) -> String {
        for raw in body.split(separator: "\n", omittingEmptySubsequences: false) {
            var line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("☐") || line.hasPrefix("☑") { line.removeFirst() }
            line = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if !line.isEmpty { return String(line.prefix(60)) }
        }
        return "Untitled"
    }

    /// A tag as stored: lower case, no '#', words joined by '-', letters, digits, '_' and '-' only, at most 30
    /// characters. nil when nothing is left.
    public static func normalizeTag(_ raw: String) -> String? {
        var s = raw.precomposedStringWithCanonicalMapping.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("#") { s.removeFirst() }
        s = s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        s = s.replacingOccurrences(of: #"\s+"#, with: "-", options: .regularExpression)
        s = s.replacingOccurrences(of: #"[^\p{L}\p{N}_-]"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"-{2,}"#, with: "-", options: .regularExpression)
        if s.count > 30 { s = String(s.prefix(30)) }
        s = s.trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        guard !s.isEmpty, s.contains(where: { $0 != "_" }) else { return nil }
        return s
    }

    static func zone(_ id: String?) -> TimeZone { id.flatMap(TimeZone.init(identifier:)) ?? .current }

    /// True once a schedule's local day has fully passed. Timed and all-day notes both stay in Upcoming until the
    /// end of their day.
    public static func eventExpired(_ atUtc: Int64, allDay: Bool, zone zoneId: String?, now: Int64) -> Bool {
        let zone = zone(zoneId)
        let local = LocalDateTime(Date(timeIntervalSince1970: TimeInterval(atUtc) / 1000), in: zone)
        return local.date.adding(days: 1).millis(in: zone) <= now
    }

    /// When a reminder fires: 9 AM local on an all-day note's day, or 15 minutes before a timed one.
    public static func reminderAt(_ atUtc: Int64, allDay: Bool, zone zoneId: String?) -> Int64 {
        guard allDay else { return atUtc - 15 * 60 * 1000 }
        let zone = zone(zoneId)
        let local = LocalDateTime(Date(timeIntervalSince1970: TimeInterval(atUtc) / 1000), in: zone)
        return local.date.at(hour: 9, minute: 0).millis(in: zone)
    }
}
