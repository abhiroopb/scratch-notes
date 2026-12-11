import Foundation

/// Every change to the notes, as pure functions on NotesData, ported from the Android repository's rules.
public enum Ops {

    // MARK: Draft

    /// Saves the draft as typed. An empty body clears it.
    public static func saveDraft(_ d: NotesData, body: String, pinned: Bool, manualEventAtUtc: Int64? = nil,
                                 manualEventAllDay: Bool = false, now: Int64 = nowMillis()) -> NotesData {
        var d = d
        d.draft = body.isEmpty ? nil : Draft(body: body, pinned: pinned, manualEventAtUtc: manualEventAtUtc,
                                             manualEventAllDay: manualEventAllDay, updatedAt: now)
        return d
    }

    /// Adds text under what the draft already holds (a voice note, a shared snippet).
    public static func appendToDraft(_ d: NotesData, _ text: String, now: Int64 = nowMillis()) -> NotesData {
        var d = d
        let old = d.draft
        let body = (old?.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true)
            ? text : old!.body.replacingOccurrences(of: #"\s+$"#, with: "", options: .regularExpression) + "\n\n" + text
        d.draft = Draft(body: body, pinned: old?.pinned ?? false, manualEventAtUtc: old?.manualEventAtUtc,
                        manualEventAllDay: old?.manualEventAllDay ?? false, updatedAt: now)
        return d
    }

    /// Turns the draft into a new note, with its schedule if it has one. Returns nil for the note when the draft is
    /// blank.
    public static func commitDraft(_ d: NotesData, body: String, pinned: Bool, event: (atUtc: Int64, allDay: Bool)? = nil,
                                   zone: TimeZone = .current, now: Int64 = nowMillis()) -> (NotesData, Note?) {
        var d = d
        d.draft = nil
        guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return (d, nil) }
        var note = Note(body: body, pinned: pinned, createdAt: now, updatedAt: now)
        if let event {
            note.eventAtUtc = event.atUtc
            note.eventAllDay = event.allDay
            note.eventZone = zone.identifier
        }
        d.notes.append(note)
        return (d, note)
    }

    /// Fills the draft from a backup only when the current one is empty.
    public static func importDraftIfEmpty(_ d: NotesData, _ draft: Draft) -> NotesData {
        var d = d
        if d.draft?.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true, !draft.body.isEmpty { d.draft = draft }
        return d
    }

    // MARK: Notes

    static func edit(_ d: NotesData, _ id: String, _ change: (inout Note) -> Void) -> NotesData {
        var d = d
        if let i = d.notes.firstIndex(where: { $0.syncId == id }) { change(&d.notes[i]) }
        return d
    }

    static func editMany(_ d: NotesData, _ ids: Set<String>, _ change: (inout Note) -> Void) -> NotesData {
        var d = d
        for i in d.notes.indices where ids.contains(d.notes[i].syncId) { change(&d.notes[i]) }
        return d
    }

    /// A body change bumps the revision, and the title follows the text unless AI or the user set it.
    public static func updateBody(_ d: NotesData, _ id: String, _ body: String, now: Int64 = nowMillis()) -> NotesData {
        edit(d, id) { n in
            guard n.body != body else { return }
            n.body = body
            n.revision += 1
            n.updatedAt = now
            if n.titleSource == .fallback { n.title = Notes.fallbackTitle(body) }
        }
    }

    /// A blank title goes back to following the text.
    public static func setTitle(_ d: NotesData, _ id: String, _ title: String, now: Int64 = nowMillis()) -> NotesData {
        edit(d, id) { n in
            let t = title.trimmingCharacters(in: .whitespacesAndNewlines)
            if t.isEmpty {
                n.title = Notes.fallbackTitle(n.body)
                n.titleSource = .fallback
            } else {
                n.title = String(t.prefix(80))
                n.titleSource = .user
            }
            n.updatedAt = now
        }
    }

    public static func setPinned(_ d: NotesData, _ id: String, _ pinned: Bool) -> NotesData { edit(d, id) { $0.pinned = pinned } }

    public static func trash(_ d: NotesData, _ ids: Set<String>, now: Int64 = nowMillis()) -> NotesData {
        editMany(d, ids) { $0.trashedAt = now }
    }

    public static func archive(_ d: NotesData, _ ids: Set<String>, now: Int64 = nowMillis()) -> NotesData {
        editMany(d, ids) { $0.archivedAt = now }
    }

    public static func unarchive(_ d: NotesData, _ ids: Set<String>) -> NotesData { editMany(d, ids) { $0.archivedAt = nil } }

    /// Out of the trash and out of the archive, back on Home.
    public static func restore(_ d: NotesData, _ ids: Set<String>) -> NotesData {
        editMany(d, ids) {
            $0.trashedAt = nil
            $0.archivedAt = nil
        }
    }

    public static func deleteForever(_ d: NotesData, _ ids: Set<String>) -> NotesData {
        var d = d
        d.notes.removeAll { ids.contains($0.syncId) }
        return d
    }

    public static func emptyTrash(_ d: NotesData) -> NotesData {
        var d = d
        d.notes.removeAll { $0.trashedAt != nil }
        return d
    }

    public static func setEvent(_ d: NotesData, _ id: String, atUtc: Int64?, allDay: Bool, zone: TimeZone = .current,
                                now: Int64 = nowMillis()) -> NotesData {
        edit(d, id) { n in
            n.eventAtUtc = atUtc
            n.eventAllDay = atUtc == nil ? false : allDay
            n.eventZone = atUtc == nil ? nil : zone.identifier
            n.updatedAt = now
        }
    }

    public static func dismissEventSuggestion(_ d: NotesData, _ id: String, suggestedUtc: Int64) -> NotesData {
        edit(d, id) { $0.dismissedEventAtUtc = suggestedUtc }
    }

    public static func setEnrichStatus(_ d: NotesData, _ id: String, _ status: EnrichStatus, error: String? = nil) -> NotesData {
        edit(d, id) {
            $0.enrichStatus = status
            $0.enrichError = error
        }
    }

    /// Housekeeping at launch: old archived notes move to the trash (0 keeps them), old trash is deleted (0 keeps it),
    /// and schedules whose day has passed are cleared.
    public static func maintenance(_ d: NotesData, trashRetentionDays: Int = 30, archiveRetentionDays: Int = 0,
                                   now: Int64 = nowMillis()) -> NotesData {
        var d = d
        if archiveRetentionDays > 0 {
            let cutoff = now - Int64(archiveRetentionDays) * Notes.dayMillis
            for i in d.notes.indices where d.notes[i].trashedAt == nil && (d.notes[i].archivedAt ?? .max) < cutoff {
                d.notes[i].trashedAt = now
            }
        }
        if trashRetentionDays > 0 {
            let cutoff = now - Int64(trashRetentionDays) * Notes.dayMillis
            d.notes.removeAll { ($0.trashedAt ?? .max) < cutoff }
        }
        for i in d.notes.indices where d.notes[i].isActive {
            if let at = d.notes[i].eventAtUtc,
               Notes.eventExpired(at, allDay: d.notes[i].eventAllDay, zone: d.notes[i].eventZone, now: now) {
                d.notes[i].eventAtUtc = nil
                d.notes[i].eventZone = nil
                d.notes[i].eventAllDay = false
            }
        }
        return d
    }

    // MARK: Tags

    /// Adds a tag the user picked. It stops being suppressed on this note.
    public static func addTag(_ d: NotesData, _ id: String, _ raw: String, source: TagSource = .user) -> NotesData {
        guard let name = Notes.normalizeTag(raw) else { return d }
        return edit(d, id) { n in
            if let i = n.tags.firstIndex(where: { $0.name == name }) {
                if source == .user { n.tags[i].source = .user }
            } else {
                n.tags.append(NoteTag(name: name, source: source))
                n.tags.sort { $0.name < $1.name }
            }
            n.suppressedTags.removeAll { $0 == name }
        }
    }

    /// Takes a tag off a note and remembers it so AI never adds it back.
    public static func removeTag(_ d: NotesData, _ id: String, _ name: String) -> NotesData {
        edit(d, id) { n in
            n.tags.removeAll { $0.name == name }
            if !n.suppressedTags.contains(name) { n.suppressedTags.append(name) }
        }
    }

    /// Renames a tag on every note, merging into an existing tag of the new name.
    public static func renameTag(_ d: NotesData, from old: String, to raw: String) -> NotesData {
        guard let name = Notes.normalizeTag(raw), name != old else { return d }
        var d = d
        for i in d.notes.indices {
            guard let t = d.notes[i].tags.firstIndex(where: { $0.name == old }) else { continue }
            let source = d.notes[i].tags[t].source
            d.notes[i].tags.remove(at: t)
            if !d.notes[i].tags.contains(where: { $0.name == name }) {
                d.notes[i].tags.append(NoteTag(name: name, source: source))
                d.notes[i].tags.sort { $0.name < $1.name }
            }
        }
        return d
    }

    /// Removes a tag from every note.
    public static func deleteTag(_ d: NotesData, _ name: String) -> NotesData {
        var d = d
        for i in d.notes.indices { d.notes[i].tags.removeAll { $0.name == name } }
        return d
    }

    /// Applies an AI answer, but only when the note has not changed since it was asked, and only over what the user
    /// has not set: a user title stays, user tags stay, suppressed tags never come back, and at most six tags in all.
    /// Returns false when the answer was dropped.
    public static func applyEnrichment(_ d: NotesData, _ id: String, requestRevision: Int64, title: String?,
                                       existingTags: [String], newTags: [String]) -> (NotesData, Bool) {
        guard let note = d.note(id), note.trashedAt == nil, note.revision == requestRevision else { return (d, false) }
        let known = Set(d.vocabulary)
        let out = edit(d, id) { n in
            if let t = title?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty, n.titleSource != .user {
                n.title = String(t.prefix(80))
                n.titleSource = .ai
            }
            n.enrichStatus = .done
            n.enrichError = nil
            let suppressed = Set(n.suppressedTags)
            n.tags.removeAll { $0.source == .ai }
            let userTags = Set(n.tags.map(\.name))
            var slots = Notes.maxTagsPerNote - userTags.count
            var added = Set<String>()
            let candidates = existingTags.filter { known.contains($0) } + newTags.compactMap(Notes.normalizeTag)
            for name in candidates {
                if slots <= 0 { break }
                if suppressed.contains(name) || userTags.contains(name) || added.contains(name) { continue }
                n.tags.append(NoteTag(name: name, source: .ai))
                added.insert(name)
                slots -= 1
            }
            n.tags.sort { $0.name < $1.name }
        }
        return (out, true)
    }
}
