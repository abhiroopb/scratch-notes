import Foundation
import XCTest
@testable import ScratchKit

/// An in-memory Drive with just enough of the real one's behaviour for sync.
final class FakeDrive: DriveApi, @unchecked Sendable {
    struct Entry {
        var file: DriveFile
        var mimeType: String
        var parentId: String?
        var content: Data
    }

    private let lock = NSLock()
    private var next = 0
    private(set) var entries: [String: Entry] = [:]

    private func locked<T>(_ f: () throws -> T) rethrows -> T {
        lock.lock()
        defer { lock.unlock() }
        return try f()
    }

    func list(token: String, parentId: String?, mimeType: String?, name: String?) async throws -> [DriveFile] {
        locked {
            entries.values
                .filter { $0.parentId == parentId && (mimeType == nil || $0.mimeType == mimeType) && (name == nil || $0.file.name == name) }
                .sorted { $0.file.id < $1.file.id }
                .map(\.file)
        }
    }

    func createFolder(token: String, name: String, parentId: String?) async throws -> DriveFile {
        put(name: name, mimeType: DriveMime.folder, parentId: parentId, content: Data(), props: [:])
    }

    func createFile(token: String, name: String, mimeType: String, content: Data, parentId: String,
                    appProperties: [String: String], contentMimeType: String) async throws -> DriveFile {
        put(name: name, mimeType: mimeType, parentId: parentId, content: content, props: appProperties)
    }

    func updateFile(token: String, fileId: String, name: String?, mimeType: String, content: Data) async throws -> DriveFile {
        try locked {
            guard var e = entries[fileId] else { throw DriveError("not found", code: 404) }
            if let name { e.file.name = name }
            e.content = content
            entries[fileId] = e
            return e.file
        }
    }

    func download(token: String, fileId: String) async throws -> Data {
        try locked {
            guard let e = entries[fileId] else { throw DriveError("not found", code: 404) }
            return e.content
        }
    }

    func delete(token: String, fileId: String) async throws {
        locked {
            // Deleting a folder deletes what is inside it.
            var gone = [fileId]
            while let id = gone.popLast() {
                entries[id] = nil
                gone += entries.values.filter { $0.parentId == id }.map(\.file.id)
            }
        }
    }

    @discardableResult
    func put(name: String, mimeType: String, parentId: String?, content: Data, props: [String: String]) -> DriveFile {
        locked {
            next += 1
            let file = DriveFile(id: String(format: "f%04d", next), name: name, appProperties: props)
            entries[file.id] = Entry(file: file, mimeType: mimeType, parentId: parentId, content: content)
            return file
        }
    }

    func byName(_ name: String) -> Entry? { locked { entries.values.first { $0.file.name == name } } }

    func children(_ parentId: String, mime: String? = nil) -> [Entry] {
        locked { entries.values.filter { $0.parentId == parentId && (mime == nil || $0.mimeType == mime) } }
    }

    func folderId(_ parentId: String, _ name: String) -> String {
        children(parentId, mime: DriveMime.folder).first { $0.file.name == name }!.file.id
    }

    func files(_ parentId: String) -> [Entry] { children(parentId).filter { $0.mimeType != DriveMime.folder } }
}

final class DriveTests: XCTestCase {
    var api = FakeDrive()
    var sync: DriveSync { DriveSync(api: api) }

    override func setUp() { api = FakeDrive() }

    private func note(_ body: String, title: String, syncId: String = UUID().uuidString.lowercased(), tags: [String] = [],
                      archived: Bool = false, trashed: Bool = false) -> Note {
        Note(syncId: syncId, body: body, title: title, trashedAt: trashed ? 5 : nil, archivedAt: archived ? 5 : nil,
             createdAt: 1, tags: tags.map { NoteTag(name: $0, source: .user) })
    }

    private func text(_ e: FakeDrive.Entry) -> String { String(decoding: e.content, as: UTF8.self) }

    func testFirstSyncCreatesTheTreeTheBackupAndTwoCopiesPerNote() async throws {
        let n = note("buy milk", title: "Groceries", tags: ["errands"])
        let result = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        XCTAssertEqual(DriveSync.Result(uploaded: 1, deleted: 0), result)

        let root = try XCTUnwrap(api.byName("My Notes"))
        XCTAssertEqual(DriveMime.folder, root.mimeType)
        XCTAssertNil(root.parentId)
        let backup = try XCTUnwrap(api.byName(DriveSync.backupFileName))
        XCTAssertEqual(root.file.id, backup.parentId)
        XCTAssertTrue(text(backup).contains("buy milk"))

        let notesId = api.folderId(root.file.id, "Notes")
        let mdId = api.folderId(notesId, "Markdown")
        let md = try XCTUnwrap(api.files(mdId).first)
        XCTAssertEqual(n.syncId, md.file.appProperties[DriveSync.propSyncId])
        XCTAssertTrue(md.file.name.hasSuffix(".md"))
        XCTAssertEqual(DriveMime.markdown, md.mimeType)
        XCTAssertTrue(text(md).hasPrefix("# Groceries"))
        XCTAssertTrue(text(md).contains("buy milk"))
        XCTAssertTrue(text(md).contains("#errands"))

        let doc = try XCTUnwrap(api.files(notesId).first)
        XCTAssertEqual(n.syncId, doc.file.appProperties[DriveSync.propSyncId])
        XCTAssertEqual(DriveMime.doc, doc.mimeType)
        XCTAssertFalse(doc.file.name.contains("."))
        XCTAssertEqual(text(md), text(doc))
    }

    func testArchivedNotesGoToTheArchivedSection() async throws {
        let data = NotesData(notes: [note("live", title: "Live"), note("old stuff", title: "Old", archived: true)])
        let result = try await sync.sync(token: "tok", folderName: "My Notes", data: data)
        XCTAssertEqual(2, result.uploaded)
        let root = try XCTUnwrap(api.byName("My Notes")).file.id
        let archived = api.folderId(root, "Archived")
        let doc = try XCTUnwrap(api.files(archived).first)
        XCTAssertEqual(DriveMime.doc, doc.mimeType)
        XCTAssertTrue(doc.file.name.hasPrefix("Old-"))
        let md = try XCTUnwrap(api.files(api.folderId(archived, "Markdown")).first)
        XCTAssertTrue(md.file.name.hasPrefix("Old-"))
        XCTAssertTrue(text(md).contains("old stuff"))
    }

    func testArchivingMovesTheCopies() async throws {
        var n = note("text", title: "Moving")
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        n.archivedAt = 9
        let result = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        XCTAssertEqual(DriveSync.Result(uploaded: 1, deleted: 2), result)
        let root = try XCTUnwrap(api.byName("My Notes")).file.id
        let notes = api.folderId(root, "Notes")
        XCTAssertTrue(api.files(notes).isEmpty)
        XCTAssertTrue(api.files(api.folderId(notes, "Markdown")).isEmpty)
        let archived = api.folderId(root, "Archived")
        XCTAssertEqual(1, api.files(archived).count)
        XCTAssertEqual(1, api.files(api.folderId(archived, "Markdown")).count)
    }

    func testASecondSyncUpdatesInPlace() async throws {
        var n = note("v1", title: "Same")
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        n.body = "v2"
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        let root = try XCTUnwrap(api.byName("My Notes")).file.id
        let notes = api.folderId(root, "Notes")
        let md = api.files(api.folderId(notes, "Markdown"))
        XCTAssertEqual(1, md.count)
        XCTAssertTrue(text(md[0]).contains("v2"))
        XCTAssertEqual(1, api.files(notes).count)
        XCTAssertEqual(1, api.entries.values.filter { $0.file.name == DriveSync.backupFileName }.count)
        XCTAssertEqual(1, api.entries.values.filter { $0.file.name == "My Notes" }.count)
    }

    func testARenamedNoteKeepsOneFileWithTheNewName() async throws {
        var n = note("body", title: "Old title")
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        n.title = "New title"
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [n]))
        let root = try XCTUnwrap(api.byName("My Notes")).file.id
        let notes = api.folderId(root, "Notes")
        let md = api.files(api.folderId(notes, "Markdown"))
        XCTAssertEqual(1, md.count)
        XCTAssertTrue(md[0].file.name.hasPrefix("New title-"))
        let docs = api.files(notes)
        XCTAssertEqual(1, docs.count)
        XCTAssertTrue(docs[0].file.name.hasPrefix("New title-"))
    }

    func testLegacyFlatFoldersAreRemoved() async throws {
        let root = api.put(name: "My Notes", mimeType: DriveMime.folder, parentId: nil, content: Data(), props: [:])
        let legacyNotes = api.put(name: "notes", mimeType: DriveMime.folder, parentId: root.id, content: Data(), props: [:])
        let legacyDocs = api.put(name: "docs", mimeType: DriveMime.folder, parentId: root.id, content: Data(), props: [:])
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [note("x", title: "X")]))
        XCTAssertNil(api.entries[legacyNotes.id])
        XCTAssertNil(api.entries[legacyDocs.id])
        XCTAssertEqual(1, api.files(api.folderId(api.folderId(root.id, "Notes"), "Markdown")).count)
    }

    func testATrashedNoteLosesItsCopiesButStaysInTheBackup() async throws {
        var gone = note("going away", title: "Gone")
        let kept = note("staying", title: "Kept")
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [gone, kept]))
        gone.trashedAt = 10
        let result = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [gone, kept]))
        XCTAssertEqual(DriveSync.Result(uploaded: 1, deleted: 2), result)
        let backup = try XCTUnwrap(api.byName(DriveSync.backupFileName))
        XCTAssertTrue(text(backup).contains("going away"))
        let root = try XCTUnwrap(api.byName("My Notes")).file.id
        XCTAssertEqual(1, api.files(api.folderId(root, "Notes")).count)
    }

    func testRestoreMergesAndARepeatAddsNothing() async throws {
        _ = try await sync.sync(token: "tok", folderName: "My Notes", data: NotesData(notes: [note("roaming note", title: "Roam")]))
        let (first, added) = try await sync.restore(token: "tok", folderName: "My Notes", into: NotesData())
        XCTAssertEqual(1, added)
        XCTAssertEqual("roaming note", first.notes.single?.body)
        let (_, again) = try await sync.restore(token: "tok", folderName: "My Notes", into: first)
        XCTAssertEqual(0, again)
    }

    func testRestoreSaysWhatIsMissing() async throws {
        do {
            _ = try await sync.restore(token: "tok", folderName: "Nope", into: NotesData())
            XCTFail("expected an error")
        } catch let e as DriveError {
            XCTAssertTrue(e.message.contains("Nope"))
        }
        api.put(name: "Empty", mimeType: DriveMime.folder, parentId: nil, content: Data(), props: [:])
        do {
            _ = try await sync.restore(token: "tok", folderName: "Empty", into: NotesData())
            XCTFail("expected an error")
        } catch let e as DriveError {
            XCTAssertTrue(e.message.contains("No backup"))
        }
    }

    func testABlankFolderNameUsesTheDefault() async throws {
        _ = try await sync.sync(token: "tok", folderName: "  ", data: NotesData())
        XCTAssertNotNil(api.byName(DriveSync.defaultFolderName))
    }

    func testFileNamesAreCleanAndUniquePerNote() {
        let n = Note(syncId: "abcdef1234567890", body: "b", title: #"Bad/name: <with*weird> "chars"?#[]"#)
        XCTAssertEqual("Bad name with weird chars-abcdef12.md", DriveSync.markdownFileName(n))
        XCTAssertEqual("Bad name with weird chars-abcdef12", DriveSync.docFileName(n))
        XCTAssertEqual("note-abcdef12.md", DriveSync.markdownFileName(Note(syncId: "abcdef1234567890", body: "b", title: "  ")))
        let long = DriveSync.markdownFileName(Note(syncId: "abcdef1234567890", body: "b", title: String(repeating: "x", count: 200)))
        XCTAssertLessThanOrEqual(long.count, 60 + 1 + 8 + 3)
    }

    func testMarkdownHasHeadingScheduleAndTags() {
        // 2026-01-01 07:30 UTC is 1:00 PM in Kolkata.
        let n = Note(body: "agenda", title: "Meeting", eventAtUtc: 1_767_252_600_000, eventZone: "Asia/Kolkata")
        let text = DriveSync.renderMarkdown(n, tags: ["work"])
        XCTAssertTrue(text.hasPrefix("# Meeting\n"))
        XCTAssertTrue(text.contains("*Scheduled: Thu, Jan 1 2026 1:00 PM*"))
        XCTAssertTrue(text.hasSuffix("#work\n"))
    }

    func testMarkdownTurnsChecklistGlyphsIntoTaskItems() {
        let text = DriveSync.renderMarkdown(Note(body: "☐ buy milk\n☑ call mom\nplain line", title: "Todo"), tags: [])
        XCTAssertTrue(text.contains("- [ ] buy milk"))
        XCTAssertTrue(text.contains("- [x] call mom"))
        XCTAssertTrue(text.contains("plain line"))
        XCTAssertFalse(text.contains("☐"))
        XCTAssertFalse(text.contains("☑"))
    }

    // MARK: requests and sign-in

    func testListQueryEscapesQuotes() {
        XCTAssertEqual(
            #"trashed = false and 'root' in parents and mimeType = 'application/vnd.google-apps.folder' and name = 'Abhi\'s notes'"#,
            DriveRequests.listQuery(parentId: nil, mimeType: DriveMime.folder, name: "Abhi's notes")
        )
        let url = DriveRequests.listURL(query: "name = 'a+b'", pageToken: "p=1").absoluteString
        XCTAssertTrue(url.contains("a%2Bb"))
        XCTAssertTrue(url.contains("pageToken=p%3D1") || url.contains("pageToken=p=1"))
    }

    func testMultipartHasMetadataThenContent() {
        let body = String(decoding: DriveRequests.multipart(metadata: ["name": "x.md"], contentType: "text/markdown",
                                                            content: Data("# hi".utf8), boundary: "B"), as: UTF8.self)
        XCTAssertEqual("--B\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{\"name\":\"x.md\"}\r\n--B\r\nContent-Type: text/markdown\r\n\r\n# hi\r\n--B--\r\n", body)
    }

    func testParsesFilesAndErrors() {
        let f = DriveRequests.parseFile(["id": "1", "name": "n", "appProperties": ["scratchSyncId": "abc"]])
        XCTAssertEqual(DriveFile(id: "1", name: "n", appProperties: ["scratchSyncId": "abc"]), f)
        XCTAssertNil(DriveRequests.parseFile(["name": "no id"]))
        XCTAssertEqual("Quota", DriveRequests.errorMessage(Data(#"{"error": {"message": "Quota"}}"#.utf8)))
        XCTAssertNil(DriveRequests.errorMessage(Data("nope".utf8)))
    }

    func testRedirectComesFromTheClientId() {
        XCTAssertEqual("com.googleusercontent.apps.123-abc", GoogleOAuth.redirectScheme(clientId: "123-abc.apps.googleusercontent.com"))
        XCTAssertEqual("com.googleusercontent.apps.123-abc:/oauth2redirect", GoogleOAuth.redirectURI(clientId: "123-abc.apps.googleusercontent.com"))
        XCTAssertNil(GoogleOAuth.redirectScheme(clientId: ""))
        XCTAssertNil(GoogleOAuth.redirectScheme(clientId: "$(SCRATCH_GOOGLE_CLIENT_ID)"))
        XCTAssertNil(GoogleOAuth.redirectScheme(clientId: "a b.apps.googleusercontent.com"))
    }

    func testAuthorizeUrlAsksOnlyForDriveFileWithPkce() throws {
        let url = try XCTUnwrap(GoogleOAuth.authorizeURL(clientId: "1-a.apps.googleusercontent.com", challenge: "ch", state: "st"))
        let items = Dictionary(uniqueKeysWithValues: (URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        XCTAssertEqual("https://www.googleapis.com/auth/drive.file", items["scope"])
        XCTAssertEqual("S256", items["code_challenge_method"])
        XCTAssertEqual("ch", items["code_challenge"])
        XCTAssertEqual("st", items["state"])
        XCTAssertEqual("com.googleusercontent.apps.1-a:/oauth2redirect", items["redirect_uri"])
    }

    func testRedirectCodeChecksState() {
        let ok = URL(string: "com.googleusercontent.apps.1-a:/oauth2redirect?state=st&code=4/xyz")!
        XCTAssertEqual(.success("4/xyz"), GoogleOAuth.code(fromRedirect: ok, state: "st"))
        if case .success = GoogleOAuth.code(fromRedirect: ok, state: "other") { XCTFail("state must match") }
        let denied = URL(string: "com.googleusercontent.apps.1-a:/oauth2redirect?error=access_denied&state=st")!
        XCTAssertEqual(.failure(DriveError("Drive access was not allowed.")), GoogleOAuth.code(fromRedirect: denied, state: "st"))
    }

    func testPkceMatchesTheRfcExample() {
        let verifier = GoogleOAuth.pkceVerifier([
            116, 24, 223, 180, 151, 153, 224, 37, 79, 250, 96, 125, 216, 173, 187, 186, 22, 212, 37, 77, 105, 214,
            191, 240, 91, 88, 5, 88, 83, 132, 141, 121,
        ])
        XCTAssertEqual("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk", verifier)
        XCTAssertEqual("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", GoogleOAuth.pkceChallenge(verifier))
    }

    func testFormBodyEscapesEverythingReserved() {
        XCTAssertEqual("code=4%2Fxy%20z&a=b%2Bc", String(decoding: GoogleOAuth.formBody([("code", "4/xy z"), ("a", "b+c")]), as: UTF8.self))
    }
}

private extension Array {
    var single: Element? { count == 1 ? first : nil }
}
