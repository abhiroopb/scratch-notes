import Foundation

/// A file or folder in Google Drive as seen by this app.
public struct DriveFile: Equatable, Sendable {
    public var id: String
    public var name: String
    public var appProperties: [String: String]

    public init(id: String, name: String, appProperties: [String: String] = [:]) {
        self.id = id
        self.name = name
        self.appProperties = appProperties
    }
}

public struct DriveError: Error, Equatable, LocalizedError {
    public let message: String
    public let code: Int?
    public init(_ message: String, code: Int? = nil) {
        self.message = message
        self.code = code
    }
    public var errorDescription: String? { message }
}

/// The small slice of the Drive v3 REST API that sync needs, the same as the Android app's `DriveApi`. A protocol, so
/// `DriveSync` tests run against an in-memory Drive.
public protocol DriveApi: Sendable {
    /// Lists non-trashed children of `parentId` (or the Drive root when nil) matching the `mimeType` and `name` filters.
    func list(token: String, parentId: String?, mimeType: String?, name: String?) async throws -> [DriveFile]
    func createFolder(token: String, name: String, parentId: String?) async throws -> DriveFile
    /// Creates a file with content. When `contentMimeType` differs from `mimeType`, Drive converts the bytes, so
    /// `text/markdown` content with a Google Docs target becomes a formatted Google Doc.
    func createFile(token: String, name: String, mimeType: String, content: Data, parentId: String,
                    appProperties: [String: String], contentMimeType: String) async throws -> DriveFile
    /// Updates the content, and the name when `name` is not nil, of an existing file.
    func updateFile(token: String, fileId: String, name: String?, mimeType: String, content: Data) async throws -> DriveFile
    func download(token: String, fileId: String) async throws -> Data
    func delete(token: String, fileId: String) async throws
}

public enum DriveMime {
    public static let folder = "application/vnd.google-apps.folder"
    public static let doc = "application/vnd.google-apps.document"
    public static let markdown = "text/markdown"
}

/// Uploads notes to a Drive folder the person names, and restores them on another device. The same layout and rules
/// as the Android app's `DriveSync`, so both apps can sync to the same folder:
///
/// - `scratch-notes-backup.json`: the full backup (see `Backup`), the restore path
/// - `Notes/<title>-<syncId8>`: active notes as Google Docs, converted from Markdown by Drive
/// - `Notes/Markdown/<title>-<syncId8>.md`: the same notes as Markdown files
/// - `Archived/…` and `Archived/Markdown/…`: the same pair for archived notes
///
/// The note copies go one way, device to Drive. Copies of trashed or deleted notes are removed on the next sync, and
/// archiving moves a note's copies between the sections. Each copy carries the note's syncId in appProperties, so a
/// rename never makes a duplicate. Legacy flat `notes/` and `docs/` folders from old Android versions are removed.
public struct DriveSync: Sendable {
    public static let defaultFolderName = "Scratch Notes"
    public static let backupFileName = "scratch-notes-backup.json"
    public static let notesFolder = "Notes"
    public static let archivedFolder = "Archived"
    public static let markdownSubfolder = "Markdown"
    static let legacySubfolders: Set<String> = ["notes", "docs"]
    public static let propSyncId = "scratchSyncId"
    /// The only scope asked for: the app sees only files it made.
    public static let scope = "https://www.googleapis.com/auth/drive.file"

    public struct Result: Equatable, Sendable {
        public var uploaded: Int
        public var deleted: Int
    }

    struct Folders {
        var rootId: String
        var notesDocsId: String
        var notesMdId: String
        var archivedDocsId: String
        var archivedMdId: String
    }

    let api: DriveApi

    public init(api: DriveApi) { self.api = api }

    static func folderName(_ raw: String) -> String {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? defaultFolderName : name
    }

    /// Finds the sync folder by name, creating the section tree when missing, and removes legacy folders.
    func ensureFolders(token: String, folderName raw: String) async throws -> Folders {
        let name = Self.folderName(raw)
        let found = try await api.list(token: token, parentId: nil, mimeType: DriveMime.folder, name: name).first { $0.name == name }
        let root: DriveFile
        if let found { root = found } else { root = try await api.createFolder(token: token, name: name, parentId: nil) }

        for f in try await api.list(token: token, parentId: root.id, mimeType: DriveMime.folder, name: nil)
        where Self.legacySubfolders.contains(f.name) {
            try await api.delete(token: token, fileId: f.id)
        }

        func child(_ parentId: String, _ childName: String) async throws -> DriveFile {
            if let f = try await api.list(token: token, parentId: parentId, mimeType: DriveMime.folder, name: childName)
                .first(where: { $0.name == childName }) { return f }
            return try await api.createFolder(token: token, name: childName, parentId: parentId)
        }
        let notes = try await child(root.id, Self.notesFolder)
        let archived = try await child(root.id, Self.archivedFolder)
        return Folders(
            rootId: root.id,
            notesDocsId: notes.id,
            notesMdId: try await child(notes.id, Self.markdownSubfolder).id,
            archivedDocsId: archived.id,
            archivedMdId: try await child(archived.id, Self.markdownSubfolder).id
        )
    }

    public func sync(token: String, folderName: String, data: NotesData, now: Int64 = nowMillis()) async throws -> Result {
        let folders = try await ensureFolders(token: token, folderName: folderName)

        // 1. The full backup, created or overwritten in place.
        let json = Backup.export(data, now: now)
        if let existing = try await api.list(token: token, parentId: folders.rootId, mimeType: nil, name: Self.backupFileName).first {
            _ = try await api.updateFile(token: token, fileId: existing.id, name: nil, mimeType: "application/json", content: json)
        } else {
            _ = try await api.createFile(token: token, name: Self.backupFileName, mimeType: "application/json", content: json,
                                         parentId: folders.rootId, appProperties: [:], contentMimeType: "application/json")
        }

        // 2. Markdown and Google Docs copies, by syncId, split by section.
        let all = data.notes.filter { $0.trashedAt == nil }
        let sections = [
            (all.filter { $0.archivedAt == nil }, folders.notesDocsId, folders.notesMdId),
            (all.filter { $0.archivedAt != nil }, folders.archivedDocsId, folders.archivedMdId),
        ]
        var uploaded = 0
        var deleted = 0
        for (notes, docsFolderId, mdFolderId) in sections {
            let remoteDocs = try await remoteBySyncId(token: token, folderId: docsFolderId)
            let remoteMd = try await remoteBySyncId(token: token, folderId: mdFolderId)

            for n in notes {
                let content = Data(Self.renderMarkdown(n, tags: n.tags.map(\.name).sorted()).utf8)
                let props = [Self.propSyncId: n.syncId]

                let mdName = Self.markdownFileName(n)
                if let existing = remoteMd[n.syncId] {
                    _ = try await api.updateFile(token: token, fileId: existing.id, name: existing.name == mdName ? nil : mdName,
                                                 mimeType: DriveMime.markdown, content: content)
                } else {
                    _ = try await api.createFile(token: token, name: mdName, mimeType: DriveMime.markdown, content: content,
                                                 parentId: mdFolderId, appProperties: props, contentMimeType: DriveMime.markdown)
                }

                let docName = Self.docFileName(n)
                if let existing = remoteDocs[n.syncId] {
                    // Uploading Markdown into a Google Doc converts it again.
                    _ = try await api.updateFile(token: token, fileId: existing.id, name: existing.name == docName ? nil : docName,
                                                 mimeType: DriveMime.markdown, content: content)
                } else {
                    _ = try await api.createFile(token: token, name: docName, mimeType: DriveMime.doc, content: content,
                                                 parentId: docsFolderId, appProperties: props, contentMimeType: DriveMime.markdown)
                }
                uploaded += 1
            }

            // Remove copies that no longer belong in this section: trashed, deleted, or moved to the other section.
            let ids = Set(notes.map(\.syncId))
            for remote in [remoteMd, remoteDocs] {
                for (syncId, file) in remote.sorted(by: { $0.key < $1.key }) where !ids.contains(syncId) {
                    try await api.delete(token: token, fileId: file.id)
                    deleted += 1
                }
            }
        }
        return Result(uploaded: uploaded, deleted: deleted)
    }

    func remoteBySyncId(token: String, folderId: String) async throws -> [String: DriveFile] {
        var out: [String: DriveFile] = [:]
        for f in try await api.list(token: token, parentId: folderId, mimeType: nil, name: nil) {
            if let id = f.appProperties[Self.propSyncId] { out[id] = f }
        }
        return out
    }

    /// Downloads the backup from the folder and merges it in, the same as restoring a backup file. Returns the merged
    /// data and how many notes were added.
    public func restore(token: String, folderName raw: String, into data: NotesData, now: Int64 = nowMillis()) async throws -> (NotesData, Int) {
        let name = Self.folderName(raw)
        guard let folder = try await api.list(token: token, parentId: nil, mimeType: DriveMime.folder, name: name).first else {
            throw DriveError("Folder \"\(name)\" not found in Drive")
        }
        guard let backup = try await api.list(token: token, parentId: folder.id, mimeType: nil, name: Self.backupFileName).first else {
            throw DriveError("No backup found in \"\(name)\"")
        }
        let json = try await api.download(token: token, fileId: backup.id)
        return try Backup.merge(json, into: data, now: now)
    }

    /// `<clean title>-<first 8 of syncId>`, kept across renames through appProperties.
    public static func baseFileName(_ note: Note) -> String {
        let bad = Set(#"\/:*?"<>|#[]"#)
        var cleaned = String(note.title.map { bad.contains($0) ? " " : $0 })
        cleaned = cleaned.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
        // The same steps as Android (replace, collapse, trim, then cut to 60), so both name a note's files alike.
        let safe = String(cleaned.prefix(60))
        return "\(safe.isEmpty ? "note" : safe)-\(note.syncId.prefix(8))"
    }

    public static func markdownFileName(_ note: Note) -> String { "\(baseFileName(note)).md" }

    /// Google Docs have no file extension.
    public static func docFileName(_ note: Note) -> String { baseFileName(note) }

    /// A note as Markdown: the title as a heading, the schedule line if any, the body with checklist glyphs as task
    /// list items, and the tags as a closing hashtag line.
    public static func renderMarkdown(_ note: Note, tags: [String]) -> String {
        var lines: [String] = []
        let title = note.title.trimmingCharacters(in: .whitespaces)
        lines.append("# \(title.isEmpty ? "Untitled" : note.title)")
        if let at = note.eventAtUtc {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.timeZone = note.eventZone.flatMap(TimeZone.init(identifier:)) ?? TimeZone(identifier: "UTC")
            f.dateFormat = note.eventAllDay ? "EEE, MMM d yyyy" : "EEE, MMM d yyyy h:mm a"
            lines.append("")
            lines.append("*Scheduled: \(f.string(from: Date(timeIntervalSince1970: Double(at) / 1000)))*")
        }
        lines.append("")
        lines.append(bodyToMarkdown(trimEnd(note.body)))
        if !tags.isEmpty {
            lines.append("")
            lines.append(tags.map { "#\($0)" }.joined(separator: " "))
        }
        return lines.joined(separator: "\n") + "\n"
    }

    /// The editor's checklist glyphs as Markdown task list items.
    public static func bodyToMarkdown(_ body: String) -> String {
        body.components(separatedBy: "\n").map { line in
            if line.hasPrefix("☐ ") { return "- [ ] " + line.dropFirst(2) }
            if line.hasPrefix("☑ ") { return "- [x] " + line.dropFirst(2) }
            return line
        }.joined(separator: "\n")
    }

    static func trimEnd(_ s: String) -> String {
        var out = Substring(s)
        while let last = out.last, last.isWhitespace { out.removeLast() }
        return String(out)
    }
}

/// Google sign-in for Drive on iPhone and iPad: OAuth 2 for native apps (RFC 8252) with PKCE, using an OAuth client of
/// type iOS, which has no secret. The pieces with no UI or network in them live here so they test on Linux.
public enum GoogleOAuth {
    /// `com.googleusercontent.apps.<id>`, the redirect scheme Google gives every iOS client, from the client ID.
    public static func redirectScheme(clientId: String) -> String? {
        let suffix = ".apps.googleusercontent.com"
        guard clientId.hasSuffix(suffix) else { return nil }
        let id = clientId.dropLast(suffix.count)
        guard !id.isEmpty, id.allSatisfy({ ($0.isLetter || $0.isNumber || $0 == "-") && $0.isASCII }) else { return nil }
        return "com.googleusercontent.apps.\(id)"
    }

    public static func redirectURI(clientId: String) -> String? {
        redirectScheme(clientId: clientId).map { "\($0):/oauth2redirect" }
    }

    public static func authorizeURL(clientId: String, challenge: String, state: String) -> URL? {
        guard let redirect = redirectURI(clientId: clientId) else { return nil }
        var c = URLComponents(string: "https://accounts.google.com/o/oauth2/v2/auth")!
        c.queryItems = [
            URLQueryItem(name: "client_id", value: clientId),
            URLQueryItem(name: "redirect_uri", value: redirect),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "scope", value: DriveSync.scope),
            URLQueryItem(name: "code_challenge", value: challenge),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "state", value: state),
        ]
        return c.url
    }

    /// The code from Google's redirect, or what went wrong. Checks `state`, so a stray redirect is refused.
    public static func code(fromRedirect url: URL, state: String) -> Swift.Result<String, DriveError> {
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func value(_ name: String) -> String? { items.first { $0.name == name }?.value }
        if let error = value("error") {
            return .failure(DriveError(error == "access_denied" ? "Drive access was not allowed." : "Google sign-in failed (\(error))."))
        }
        guard value("state") == state else { return .failure(DriveError("Google sign-in did not match. Try again.")) }
        guard let code = value("code"), !code.isEmpty else { return .failure(DriveError("Google gave no sign-in code. Try again.")) }
        return .success(code)
    }

    public static func pkceVerifier(_ random: [UInt8]) -> String { base64URL(random) }

    public static func pkceChallenge(_ verifier: String) -> String { base64URL(SHA256.hash(Array(verifier.utf8))) }

    /// `application/x-www-form-urlencoded`, with every byte outside the unreserved set escaped.
    public static func formBody(_ form: [(String, String)]) -> Data {
        var allowed = CharacterSet()
        allowed.insert(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        let body = form.map { k, v in
            "\(k.addingPercentEncoding(withAllowedCharacters: allowed) ?? k)=\(v.addingPercentEncoding(withAllowedCharacters: allowed) ?? v)"
        }.joined(separator: "&")
        return Data(body.utf8)
    }

    static func base64URL(_ bytes: [UInt8]) -> String {
        Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// Builds the Drive v3 requests, so the query escaping and the multipart body test on Linux.
public enum DriveRequests {
    public static let apiBase = "https://www.googleapis.com/drive/v3"
    public static let uploadBase = "https://www.googleapis.com/upload/drive/v3"

    /// The `q` for a list call: non-trashed children of `parentId` (the root when nil), with optional filters.
    public static func listQuery(parentId: String?, mimeType: String?, name: String?) -> String {
        var parts = ["trashed = false", "'\(escape(parentId ?? "root"))' in parents"]
        if let mimeType { parts.append("mimeType = '\(escape(mimeType))'") }
        if let name { parts.append("name = '\(escape(name))'") }
        return parts.joined(separator: " and ")
    }

    public static func listURL(query: String, pageToken: String?) -> URL {
        var c = URLComponents(string: "\(apiBase)/files")!
        c.queryItems = [
            URLQueryItem(name: "q", value: query),
            URLQueryItem(name: "fields", value: "nextPageToken,files(id,name,appProperties)"),
            URLQueryItem(name: "pageSize", value: "1000"),
            URLQueryItem(name: "spaces", value: "drive"),
        ] + (pageToken.map { [URLQueryItem(name: "pageToken", value: $0)] } ?? [])
        // URLComponents leaves "+" and "=" alone in values; Google reads "+" as a space.
        c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return c.url!
    }

    /// A `multipart/related` body: the JSON metadata, then the content.
    public static func multipart(metadata: [String: Any], contentType: String, content: Data, boundary: String) -> Data {
        var out = Data()
        let meta = (try? JSONSerialization.data(withJSONObject: metadata, options: [.sortedKeys])) ?? Data("{}".utf8)
        out.append(Data("--\(boundary)\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".utf8))
        out.append(meta)
        out.append(Data("\r\n--\(boundary)\r\nContent-Type: \(contentType)\r\n\r\n".utf8))
        out.append(content)
        out.append(Data("\r\n--\(boundary)--\r\n".utf8))
        return out
    }

    public static func parseFile(_ o: [String: Any]) -> DriveFile? {
        guard let id = o["id"] as? String else { return nil }
        var props: [String: String] = [:]
        for (k, v) in o["appProperties"] as? [String: Any] ?? [:] { props[k] = v as? String ?? "\(v)" }
        return DriveFile(id: id, name: o["name"] as? String ?? "", appProperties: props)
    }

    /// The message Google put in an error body, if any.
    public static func errorMessage(_ body: Data) -> String? {
        let o = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
        let m = (o?["error"] as? [String: Any])?["message"] as? String
        return (m?.isEmpty ?? true) ? nil : m
    }

    /// Escapes quotes and backslashes inside a Drive query string literal.
    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "'", with: "\\'")
    }
}
