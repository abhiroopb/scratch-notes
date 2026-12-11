import Foundation
import XCTest
@testable import ScratchKit

final class NotesTests: XCTestCase {

    func testFallbackTitle() {
        XCTAssertEqual(Notes.fallbackTitle("\n  \n☐ buy milk\nmore"), "buy milk")
        XCTAssertEqual(Notes.fallbackTitle("☑   done thing"), "done thing")
        XCTAssertEqual(Notes.fallbackTitle("   "), "Untitled")
        XCTAssertEqual(Notes.fallbackTitle(String(repeating: "a", count: 80)).count, 60)
    }

    func testNormalizeTag() {
        XCTAssertEqual(Notes.normalizeTag("  #Home Projects "), "home-projects")
        XCTAssertEqual(Notes.normalizeTag("a -- b"), "a-b")
        XCTAssertEqual(Notes.normalizeTag("café!"), "café")
        XCTAssertEqual(Notes.normalizeTag("--x--"), "x")
        XCTAssertNil(Notes.normalizeTag("___"))
        XCTAssertNil(Notes.normalizeTag("#!!"))
        XCTAssertEqual(Notes.normalizeTag(String(repeating: "b", count: 40))?.count, 30)
    }

    func testHomeOrderPinnedThenRecent() {
        let d = NotesData(notes: [
            Note(syncId: "a", body: "a", createdAt: 1, updatedAt: 10),
            Note(syncId: "b", body: "b", pinned: true, createdAt: 2, updatedAt: 5),
            Note(syncId: "c", body: "c", createdAt: 3, updatedAt: 20),
            Note(syncId: "d", body: "d", archivedAt: 30, createdAt: 4),
            Note(syncId: "e", body: "e", trashedAt: 30, createdAt: 5),
        ])
        XCTAssertEqual(d.active.map(\.syncId), ["b", "c", "a"])
        XCTAssertEqual(d.archived.map(\.syncId), ["d"])
        XCTAssertEqual(d.trash.map(\.syncId), ["e"])
    }

    func testSearchMatchesBodyTitleAndTagsAndPutsArchivedLast() {
        var d = NotesData(notes: [
            Note(syncId: "a", body: "Call the plumber", createdAt: 1),
            Note(syncId: "b", body: "nothing here", archivedAt: 5, createdAt: 2, updatedAt: 99),
            Note(syncId: "c", body: "x", trashedAt: 5, createdAt: 3),
            Note(syncId: "d", body: "other", createdAt: 4),
        ])
        d = Ops.addTag(d, "d", "plumbing")
        d = Ops.updateBody(d, "b", "plumber invoice", now: 99)
        d = Ops.updateBody(d, "c", "plumber in trash")
        XCTAssertEqual(d.search("PLUMB").map(\.syncId), ["d", "a", "b"], "newest first, archived last, trash never")
    }

    func testCommitDraftMakesANoteWithItsSchedule() {
        var d = Ops.saveDraft(NotesData(), body: "dentist friday", pinned: true)
        XCTAssertNotNil(d.draft)
        let (out, note) = Ops.commitDraft(d, body: "dentist friday", pinned: true, event: (1000, true),
                                          zone: TimeZone(identifier: "America/Los_Angeles")!, now: 50)
        d = out
        XCTAssertNil(d.draft)
        XCTAssertEqual(note?.title, "dentist friday")
        XCTAssertEqual(note?.eventAtUtc, 1000)
        XCTAssertEqual(note?.eventZone, "America/Los_Angeles")
        XCTAssertTrue(note!.pinned)
        XCTAssertEqual(Ops.commitDraft(NotesData(), body: "  \n", pinned: false).1, nil)
        XCTAssertNil(Ops.saveDraft(d, body: "", pinned: false).draft)
    }

    func testAppendToDraft() {
        var d = Ops.appendToDraft(NotesData(), "first")
        XCTAssertEqual(d.draft?.body, "first")
        d = Ops.appendToDraft(Ops.saveDraft(d, body: "first  \n", pinned: true), "second")
        XCTAssertEqual(d.draft?.body, "first\n\nsecond")
        XCTAssertEqual(d.draft?.pinned, true)
    }

    func testUpdateBodyBumpsRevisionAndKeepsUserTitle() {
        var d = NotesData(notes: [Note(syncId: "a", body: "one")])
        d = Ops.updateBody(d, "a", "two")
        XCTAssertEqual(d.note("a")?.revision, 1)
        XCTAssertEqual(d.note("a")?.title, "two")
        d = Ops.updateBody(d, "a", "two")
        XCTAssertEqual(d.note("a")?.revision, 1, "an unchanged body is not a change")
        d = Ops.setTitle(d, "a", "My title")
        d = Ops.updateBody(d, "a", "three")
        XCTAssertEqual(d.note("a")?.title, "My title")
        d = Ops.setTitle(d, "a", "  ")
        XCTAssertEqual(d.note("a")?.title, "three")
        XCTAssertEqual(d.note("a")?.titleSource, .fallback)
    }

    func testArchiveTrashRestoreDelete() {
        var d = NotesData(notes: [Note(syncId: "a", body: "a"), Note(syncId: "b", body: "b")])
        d = Ops.archive(d, ["a"], now: 5)
        XCTAssertEqual(d.archived.map(\.syncId), ["a"])
        d = Ops.trash(d, ["a", "b"], now: 6)
        XCTAssertEqual(d.trash.count, 2)
        d = Ops.restore(d, ["a"])
        XCTAssertEqual(d.active.map(\.syncId), ["a"], "restore brings an archived note back to Home")
        d = Ops.emptyTrash(d)
        XCTAssertEqual(d.notes.map(\.syncId), ["a"])
        d = Ops.deleteForever(d, ["a"])
        XCTAssertTrue(d.notes.isEmpty)
    }

    func testRemovedTagIsSuppressedUntilAddedBack() {
        var d = NotesData(notes: [Note(syncId: "a", body: "a")])
        d = Ops.addTag(d, "a", "#Garden")
        d = Ops.removeTag(d, "a", "garden")
        XCTAssertEqual(d.note("a")?.suppressedTags, ["garden"])
        d = Ops.addTag(d, "a", "garden")
        XCTAssertEqual(d.note("a")?.suppressedTags, [])
        XCTAssertEqual(d.note("a")?.tags, [NoteTag(name: "garden", source: .user)])
    }

    func testRenameTagMerges() {
        var d = NotesData(notes: [Note(syncId: "a", body: "a"), Note(syncId: "b", body: "b")])
        d = Ops.addTag(d, "a", "trip")
        d = Ops.addTag(d, "a", "travel")
        d = Ops.addTag(d, "b", "trip")
        d = Ops.renameTag(d, from: "trip", to: "Travel")
        XCTAssertEqual(d.note("a")?.tags.map(\.name), ["travel"])
        XCTAssertEqual(d.note("b")?.tags.map(\.name), ["travel"])
        XCTAssertEqual(d.tagCounts, [TagCount(name: "travel", count: 2)])
        d = Ops.deleteTag(d, "travel")
        XCTAssertTrue(d.tagCounts.isEmpty)
    }

    func testEnrichmentRules() {
        var d = NotesData(notes: [Note(syncId: "v", body: "v"), Note(syncId: "a", body: "a")])
        d = Ops.addTag(d, "v", "home")
        d = Ops.addTag(d, "a", "mine")
        d = Ops.removeTag(d, "a", "nope")
        let (out, ok) = Ops.applyEnrichment(d, "a", requestRevision: 0, title: "  AI title ",
                                            existingTags: ["home", "unknown"], newTags: ["Nope", "New Thing", "mine"])
        XCTAssertTrue(ok)
        let n = out.note("a")!
        XCTAssertEqual(n.title, "AI title")
        XCTAssertEqual(n.titleSource, .ai)
        XCTAssertEqual(n.enrichStatus, .done)
        XCTAssertEqual(n.tags, [NoteTag(name: "home", source: .ai), NoteTag(name: "mine", source: .user),
                                NoteTag(name: "new-thing", source: .ai)])

        // A second answer replaces the AI tags, keeps the user's, and respects a user title.
        var d2 = Ops.setTitle(out, "a", "Mine")
        (d2, _) = Ops.applyEnrichment(d2, "a", requestRevision: 0, title: "Other", existingTags: [], newTags: ["x"])
        XCTAssertEqual(d2.note("a")?.title, "Mine")
        XCTAssertEqual(d2.note("a")?.tags.map(\.name), ["mine", "x"])

        // An answer for older text is dropped.
        let edited = Ops.updateBody(d2, "a", "changed")
        XCTAssertFalse(Ops.applyEnrichment(edited, "a", requestRevision: 0, title: "t", existingTags: [], newTags: []).1)
    }

    func testEnrichmentCapsAtSixTags() {
        var d = NotesData(notes: [Note(syncId: "a", body: "a")])
        d = Ops.addTag(d, "a", "u1")
        d = Ops.addTag(d, "a", "u2")
        let (out, _) = Ops.applyEnrichment(d, "a", requestRevision: 0, title: nil, existingTags: [],
                                           newTags: ["n1", "n2", "n3", "n4", "n5", "n6"])
        XCTAssertEqual(out.note("a")?.tags.count, 6)
        XCTAssertEqual(out.note("a")?.title, "a")
    }

    func testEventExpiryAndUpcoming() {
        let la = "America/Los_Angeles"
        let zone = TimeZone(identifier: la)!
        let now = LocalDateTime(year: 2026, month: 7, day: 15, hour: 10)!.millis(in: zone)
        let nineToday = LocalDateTime(year: 2026, month: 7, day: 15, hour: 9)!.millis(in: zone)
        let yesterday = LocalDateTime(year: 2026, month: 7, day: 14)!.millis(in: zone)
        XCTAssertFalse(Notes.eventExpired(nineToday, allDay: false, zone: la, now: now), "today stays all day")
        XCTAssertTrue(Notes.eventExpired(yesterday, allDay: true, zone: la, now: now))

        var d = NotesData(notes: [
            Note(syncId: "late", body: "x", eventAtUtc: now + 99_000_000, eventZone: la),
            Note(syncId: "old", body: "x", eventAtUtc: yesterday, eventZone: la, eventAllDay: true),
            Note(syncId: "soon", body: "x", eventAtUtc: nineToday, eventZone: la),
        ])
        XCTAssertEqual(d.upcoming(now: now).map(\.syncId), ["soon", "late"])
        d = Ops.maintenance(d, now: now)
        XCTAssertNil(d.note("old")?.eventAtUtc)
        XCTAssertNotNil(d.note("soon")?.eventAtUtc)
    }

    func testReminderTimes() {
        let la = "America/Los_Angeles"
        let zone = TimeZone(identifier: la)!
        let day = LocalDateTime(year: 2026, month: 7, day: 17)!.millis(in: zone)
        XCTAssertEqual(Notes.reminderAt(day, allDay: true, zone: la),
                       LocalDateTime(year: 2026, month: 7, day: 17, hour: 9)!.millis(in: zone))
        XCTAssertEqual(Notes.reminderAt(10_000_000, allDay: false, zone: la), 10_000_000 - 900_000)
    }

    func testMaintenanceRetention() {
        let day: Int64 = 86_400_000
        let now: Int64 = 100 * day
        var d = NotesData(notes: [
            Note(syncId: "oldTrash", body: "x", trashedAt: now - 31 * day),
            Note(syncId: "newTrash", body: "x", trashedAt: now - 2 * day),
            Note(syncId: "oldArchive", body: "x", archivedAt: now - 40 * day),
        ])
        d = Ops.maintenance(d, trashRetentionDays: 30, archiveRetentionDays: 30, now: now)
        XCTAssertNil(d.note("oldTrash"))
        XCTAssertNotNil(d.note("newTrash"))
        XCTAssertEqual(d.note("oldArchive")?.trashedAt, now)
        let kept = Ops.maintenance(d, trashRetentionDays: 0, now: now + 400 * day)
        XCTAssertEqual(kept.notes.count, 2, "0 keeps the trash forever")
    }
}

final class BackupTests: XCTestCase {

    func sample() -> NotesData {
        var d = NotesData(notes: [
            Note(syncId: "s1", body: "Pack for the lake\n☐ towels", pinned: true, eventAtUtc: 1_800_000_000_000,
                 eventZone: "America/Los_Angeles", eventAllDay: true, createdAt: 10, updatedAt: 20),
            Note(syncId: "s2", body: "old idea", trashedAt: 30, createdAt: 11),
        ], draft: Draft(body: "half a thought", pinned: false, manualEventAtUtc: 5, manualEventAllDay: true))
        d = Ops.addTag(d, "s1", "trips")
        d = Ops.removeTag(d, "s1", "beach")
        return d
    }

    func testRoundTrip() throws {
        let data = Backup.export(sample(), now: 99)
        let text = String(decoding: data, as: UTF8.self)
        XCTAssertTrue(text.contains("\"schemaVersion\" : 4"))
        XCTAssertFalse(text.contains("revision"), "local-only fields stay out of the file")
        let (back, added) = try Backup.merge(data, into: NotesData())
        XCTAssertEqual(added, 2)
        XCTAssertEqual(back.note("s1")?.tags, [NoteTag(name: "trips", source: .user)])
        XCTAssertEqual(back.note("s1")?.suppressedTags, ["beach"])
        XCTAssertEqual(back.note("s1")?.eventZone, "America/Los_Angeles")
        XCTAssertEqual(back.note("s1")?.eventAtUtc, 1_800_000_000_000)
        XCTAssertEqual(back.note("s2")?.trashedAt, 30)
        XCTAssertEqual(back.draft?.body, "half a thought")
        XCTAssertEqual(back.draft?.manualEventAtUtc, 5)
    }

    func testRestoringTwiceAddsNothing() throws {
        let data = Backup.export(sample())
        let (once, _) = try Backup.merge(data, into: NotesData())
        let (twice, added) = try Backup.merge(data, into: once)
        XCTAssertEqual(added, 0)
        XCTAssertEqual(twice.notes.count, 2)
    }

    func testDraftOnlyFillsAnEmptyDraft() throws {
        let data = Backup.export(sample())
        let mine = Ops.saveDraft(NotesData(), body: "mine", pinned: false)
        XCTAssertEqual(try Backup.merge(data, into: mine).0.draft?.body, "mine")
    }

    /// A backup as the Android app writes it: nulls, a blank syncId, a blank title and a blank note.
    func testReadsAnAndroidBackup() throws {
        let json = """
        {"schemaVersion": 3, "exportedAt": 1, "notes": [
          {"syncId": "", "body": "Buy bulbs", "title": "", "titleSource": "FALLBACK", "pinned": false,
           "trashedAt": null, "archivedAt": null, "eventAtUtc": null, "eventZone": null, "eventAllDay": false,
           "createdAt": 5, "updatedAt": 6, "tags": [{"name": "Garden", "source": "AI"}]},
          {"syncId": "x", "body": "   "}
        ]}
        """
        let (d, added) = try Backup.merge(Data(json.utf8), into: NotesData())
        XCTAssertEqual(added, 1)
        let n = d.notes[0]
        XCTAssertFalse(n.syncId.isEmpty)
        XCTAssertEqual(n.title, "Buy bulbs")
        XCTAssertNil(n.trashedAt)
        XCTAssertEqual(n.tags, [NoteTag(name: "garden", source: .ai)])
        XCTAssertEqual(n.createdAt, 5)
    }

    func testRejectsOtherFiles() {
        XCTAssertThrowsError(try Backup.merge(Data("not json".utf8), into: NotesData()))
        XCTAssertThrowsError(try Backup.merge(Data(#"{"schemaVersion": 9, "notes": []}"#.utf8), into: NotesData()))
        XCTAssertThrowsError(try Backup.merge(Data(#"{"format": "ticked-backup"}"#.utf8), into: NotesData()))
    }

    func testStoreRoundTripAndSetsAsideABadFile() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("scratchkit-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = NotesStore(url: dir.appendingPathComponent("notes.json"))
        XCTAssertEqual(store.load().0, NotesData())
        var d = sample()
        d = Ops.updateBody(d, "s1", "edited")
        try store.save(d)
        XCTAssertEqual(store.load().0, d)
        try Data("{broken".utf8).write(to: store.url)
        let (empty, aside) = store.load()
        XCTAssertEqual(empty, NotesData())
        XCTAssertNotNil(aside)
        XCTAssertTrue(FileManager.default.fileExists(atPath: aside!.path))
    }
}
