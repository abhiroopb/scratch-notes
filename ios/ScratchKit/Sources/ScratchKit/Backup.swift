import Foundation

public struct BackupError: Error, Equatable, LocalizedError {
    public let message: String
    public var errorDescription: String? { message }
}

/// The backup file, the same JSON as the Android app writes (schemaVersion 4), so a backup moves between the two.
/// It holds every note, trash included, and the draft. AI keys are never in it.
public enum Backup {
    public static let schemaVersion = 4

    public static func export(_ d: NotesData, now: Int64 = nowMillis()) -> Data {
        var root: [String: Any] = ["schemaVersion": schemaVersion, "exportedAt": now]
        if let draft = d.draft {
            root["draft"] = [
                "body": draft.body, "pinned": draft.pinned,
                "manualEventAtUtc": draft.manualEventAtUtc.map { $0 as Any } ?? NSNull(),
                "manualEventAllDay": draft.manualEventAllDay,
            ] as [String: Any]
        }
        root["notes"] = d.notes.sorted { $0.createdAt < $1.createdAt }.map { n -> [String: Any] in
            [
                "syncId": n.syncId, "body": n.body, "title": n.title, "titleSource": n.titleSource.rawValue,
                "pinned": n.pinned, "trashedAt": opt(n.trashedAt), "archivedAt": opt(n.archivedAt),
                "eventAtUtc": opt(n.eventAtUtc), "eventZone": n.eventZone.map { $0 as Any } ?? NSNull(),
                "eventAllDay": n.eventAllDay, "dismissedEventAtUtc": opt(n.dismissedEventAtUtc),
                "createdAt": n.createdAt, "updatedAt": n.updatedAt,
                "tags": n.tags.map { ["name": $0.name, "source": $0.source.rawValue] },
                "suppressedTags": n.suppressedTags,
            ]
        }
        return try! JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])
    }

    static func opt(_ v: Int64?) -> Any { v.map { $0 as Any } ?? NSNull() }

    /// Reads a backup and merges it in. Notes already on this device (same syncId) are skipped, so restoring twice
    /// adds nothing. The draft is taken only when the current draft is empty. A file that is not a backup changes
    /// nothing and throws. Returns the merged data and how many notes were added.
    public static func merge(_ data: Data, into d: NotesData, now: Int64 = nowMillis()) throws -> (NotesData, Int) {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            throw BackupError(message: "This file is not a Scratch backup.")
        }
        let version = int(root["schemaVersion"]) ?? -1
        guard (1...schemaVersion).contains(Int(version)) else {
            throw BackupError(message: "Unsupported backup version: \(version)")
        }
        var out = d
        var seen = Set(d.notes.map(\.syncId))
        var added = 0
        for case let o as [String: Any] in (root["notes"] as? [Any]) ?? [] {
            let body = str(o["body"]) ?? ""
            if body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { continue }
            let syncId = str(o["syncId"]).flatMap { $0.isEmpty ? nil : $0 } ?? UUID().uuidString.lowercased()
            guard seen.insert(syncId).inserted else { continue }
            var tags: [NoteTag] = []
            for case let t as [String: Any] in (o["tags"] as? [Any]) ?? [] {
                guard let name = str(t["name"]).flatMap(Notes.normalizeTag), !tags.contains(where: { $0.name == name })
                else { continue }
                tags.append(NoteTag(name: name, source: TagSource(rawValue: str(t["source"]) ?? "") ?? .user))
            }
            let title = str(o["title"]).flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 }
            out.notes.append(Note(
                syncId: syncId, body: body, title: title ?? Notes.fallbackTitle(body),
                titleSource: TitleSource(rawValue: str(o["titleSource"]) ?? "") ?? .fallback,
                pinned: bool(o["pinned"]) ?? false, trashedAt: int(o["trashedAt"]), archivedAt: int(o["archivedAt"]),
                eventAtUtc: int(o["eventAtUtc"]), eventZone: str(o["eventZone"]),
                eventAllDay: bool(o["eventAllDay"]) ?? false, dismissedEventAtUtc: int(o["dismissedEventAtUtc"]),
                createdAt: int(o["createdAt"]) ?? now, updatedAt: int(o["updatedAt"]) ?? now,
                tags: tags.sorted { $0.name < $1.name },
                suppressedTags: ((o["suppressedTags"] as? [Any]) ?? []).compactMap { str($0) }
            ))
            added += 1
        }
        if let draft = root["draft"] as? [String: Any] {
            out = Ops.importDraftIfEmpty(out, Draft(
                body: str(draft["body"]) ?? "", pinned: bool(draft["pinned"]) ?? false,
                manualEventAtUtc: int(draft["manualEventAtUtc"]), manualEventAllDay: bool(draft["manualEventAllDay"]) ?? false,
                updatedAt: now
            ))
        }
        return (out, added)
    }

    // Lenient readers, as on Android: a field of the wrong type reads as missing.

    static func str(_ v: Any?) -> String? { v as? String }

    static func int(_ v: Any?) -> Int64? {
        switch v {
        case let i as Int: return Int64(i)
        case let i as Int64: return i
        case let d as Double: return d.isFinite && abs(d) < 9.2e18 ? Int64(d) : nil
        default: return nil
        }
    }

    static func bool(_ v: Any?) -> Bool? { v as? Bool }
}

/// Keeps the notes in one JSON file, written atomically. The file is the backup format plus the fields a backup
/// leaves out (AI status), so nothing is lost between launches.
public final class NotesStore: @unchecked Sendable {
    public let url: URL

    public init(url: URL) { self.url = url }

    public static func standard() -> NotesStore {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return NotesStore(url: dir.appendingPathComponent("notes.json"))
    }

    struct File: Codable {
        var version = 1
        var notes: [Note]
        var draft: Draft?
    }

    /// The saved notes. A file that cannot be read is set aside as notes.unreadable-<ms>.json, never overwritten,
    /// and the app starts empty; setAside then names it.
    public func load() -> (NotesData, setAside: URL?) {
        guard let data = try? Data(contentsOf: url) else { return (NotesData(), nil) }
        if let file = try? JSONDecoder().decode(File.self, from: data) {
            return (NotesData(notes: file.notes, draft: file.draft), nil)
        }
        let aside = url.deletingLastPathComponent().appendingPathComponent("notes.unreadable-\(nowMillis()).json")
        try? FileManager.default.moveItem(at: url, to: aside)
        return (NotesData(), aside)
    }

    public func save(_ d: NotesData) throws {
        let enc = JSONEncoder()
        enc.outputFormatting = [.sortedKeys]
        var data = try enc.encode(File(notes: d.notes, draft: d.draft))
        data.append(0x0A)
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: [.atomic])
        #endif
    }
}
