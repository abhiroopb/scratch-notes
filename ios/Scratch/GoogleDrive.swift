import BackgroundTasks
import Foundation
import Observation
import ScratchKit
import Security

/// Google Drive sync, the same as Scratch for Android: a backup plus Markdown and Google Docs copies of every note in a
/// Drive folder the person names, and Restore to bring notes back on another device.
///
/// Sign-in is OAuth for native apps with PKCE and the `drive.file` scope, so Scratch sees only files it made. It needs
/// an OAuth client of type iOS, set as `SCRATCH_GOOGLE_IOS_CLIENT_ID` in the build settings. Builds without one show
/// the Drive section with its buttons off and a pointer to the README. The refresh token lives in the Keychain, on this
/// device only, and is never in a backup.
@Observable
@MainActor
final class GoogleDrive {
    static let backgroundTaskId = "app.scratchnotes.drive-sync"
    private static let tokenURL = URL(string: "https://oauth2.googleapis.com/token")!

    let clientId: String
    /// The `com.googleusercontent.apps.…` scheme Google redirects to, or nil when this build has no client ID.
    let redirectScheme: String?
    private let defaults: UserDefaults
    private let api = URLSessionDrive()

    private(set) var signedIn = false
    private(set) var busy = false
    private(set) var lastSyncAt: Date?
    private var accessToken: (value: String, expires: Date)?

    var configured: Bool { redirectScheme != nil }

    /// Sample data never reaches Drive, so `sample` keeps the section on show but signed out.
    init(sample: Bool, defaults: UserDefaults = .standard) {
        let id = (Bundle.main.object(forInfoDictionaryKey: "ScratchGoogleClientID") as? String ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        clientId = id
        redirectScheme = sample ? nil : GoogleOAuth.redirectScheme(clientId: id)
        self.defaults = defaults
        if redirectScheme != nil {
            signedIn = TokenStore.read() != nil
            let at = defaults.double(forKey: "drive.lastSyncAt")
            lastSyncAt = at > 0 ? Date(timeIntervalSince1970: at) : nil
        }
    }

    // MARK: sign-in

    /// What the sign-in page needs, kept until Google redirects back.
    struct SignIn {
        let url: URL
        let scheme: String
        fileprivate let state: String
        fileprivate let verifier: String
    }

    func beginSignIn() -> SignIn? {
        guard let scheme = redirectScheme, let verifierBytes = Self.random(48), let stateBytes = Self.random(16) else { return nil }
        let verifier = GoogleOAuth.pkceVerifier(verifierBytes)
        let state = GoogleOAuth.pkceVerifier(stateBytes)
        guard let url = GoogleOAuth.authorizeURL(clientId: clientId, challenge: GoogleOAuth.pkceChallenge(verifier), state: state) else { return nil }
        return SignIn(url: url, scheme: scheme, state: state, verifier: verifier)
    }

    /// Trades the code from Google's redirect for tokens. Throws a `DriveError` that says what to do.
    func finishSignIn(_ signIn: SignIn, redirect: URL) async throws {
        let code = try GoogleOAuth.code(fromRedirect: redirect, state: signIn.state).get()
        guard let redirectURI = GoogleOAuth.redirectURI(clientId: clientId) else { throw DriveError("This build has no Google client ID.") }
        let reply = try await tokenCall([
            ("code", code), ("client_id", clientId), ("redirect_uri", redirectURI),
            ("grant_type", "authorization_code"), ("code_verifier", signIn.verifier),
        ])
        guard let refresh = reply["refresh_token"] as? String, !refresh.isEmpty else {
            throw DriveError("Google gave no lasting sign-in. Sign out of Scratch at myaccount.google.com, then try again.")
        }
        guard TokenStore.write(refresh) else { throw DriveError("The sign-in could not be saved on this device. Try again.") }
        remember(reply)
        signedIn = true
    }

    /// Forgets the sign-in here, then (best effort) asks Google to drop it too. Files already in Drive stay.
    func signOut() async {
        let refresh = TokenStore.read()
        TokenStore.delete()
        accessToken = nil
        signedIn = false
        defaults.removeObject(forKey: "drive.lastSyncAt")
        lastSyncAt = nil
        if let refresh {
            var request = URLRequest(url: URL(string: "https://oauth2.googleapis.com/revoke")!)
            request.httpMethod = "POST"
            request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            request.httpBody = GoogleOAuth.formBody([("token", refresh)])
            _ = try? await URLSession.shared.data(for: request)
        }
    }

    /// A fresh access token from the stored sign-in.
    private func token() async throws -> String {
        if let t = accessToken, t.expires > Date().addingTimeInterval(60) { return t.value }
        guard let refresh = TokenStore.read() else {
            signedIn = false
            throw DriveError("Sign in with Google first.")
        }
        do {
            let reply = try await tokenCall([("client_id", clientId), ("refresh_token", refresh), ("grant_type", "refresh_token")])
            return remember(reply)
        } catch let e as DriveError where e.code == 400 || e.code == 401 {
            // invalid_grant: access was removed in the Google account, or the sign-in expired.
            TokenStore.delete()
            signedIn = false
            throw DriveError("Google sign-in expired. Sign in again.")
        }
    }

    @discardableResult
    private func remember(_ reply: [String: Any]) -> String {
        let value = reply["access_token"] as? String ?? ""
        let seconds = (reply["expires_in"] as? NSNumber)?.doubleValue ?? 3000
        accessToken = (value, Date().addingTimeInterval(seconds))
        return value
    }

    private func tokenCall(_ form: [(String, String)]) async throws -> [String: Any] {
        var request = URLRequest(url: Self.tokenURL, timeoutInterval: 30)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = GoogleOAuth.formBody(form)
        let (data, response): (Data, URLResponse)
        do { (data, response) = try await URLSession.shared.data(for: request) } catch {
            throw DriveError("No connection. Check you're online and try again.")
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw DriveError("Google sign-in failed (HTTP \(status)).", code: status) }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }

    // MARK: sync

    /// Uploads everything. Returns the line to show.
    func sync(folder: String, data: NotesData) async -> String {
        guard !busy else { return "Drive sync is already running" }
        busy = true
        defer { busy = false }
        do {
            let t = try await token()
            let result = try await DriveSync(api: api).sync(token: t, folderName: folder, data: data)
            lastSyncAt = Date()
            defaults.set(lastSyncAt!.timeIntervalSince1970, forKey: "drive.lastSyncAt")
            let removed = result.deleted > 0 ? ", removed \(result.deleted) old cop\(result.deleted == 1 ? "y" : "ies")" : ""
            return "Synced \(result.uploaded) note\(result.uploaded == 1 ? "" : "s") to Drive\(removed)"
        } catch {
            return "Drive sync failed: \(error.localizedDescription)"
        }
    }

    /// Downloads the folder's backup and merges it in with `merge`. Returns the line to show.
    func restore(folder: String, merge: (Data) throws -> Int) async -> String {
        guard !busy else { return "Drive sync is already running" }
        busy = true
        defer { busy = false }
        do {
            let t = try await token()
            let name = folder.trimmingCharacters(in: .whitespaces).isEmpty ? DriveSync.defaultFolderName : folder.trimmingCharacters(in: .whitespaces)
            guard let dir = try await api.list(token: t, parentId: nil, mimeType: DriveMime.folder, name: name).first else {
                throw DriveError("Folder \"\(name)\" not found in Drive")
            }
            guard let backup = try await api.list(token: t, parentId: dir.id, mimeType: nil, name: DriveSync.backupFileName).first else {
                throw DriveError("No backup found in \"\(name)\"")
            }
            let added = try merge(try await api.download(token: t, fileId: backup.id))
            return added == 0 ? "Already up to date" : "Restored \(added) note\(added == 1 ? "" : "s") from Drive"
        } catch {
            return "Drive restore failed: \(error.localizedDescription)"
        }
    }

    /// Daily sync is due when it is on, signed in, and the last sync was a day or more ago.
    func dailySyncDue(enabled: Bool) -> Bool {
        guard enabled, configured, signedIn, !busy else { return false }
        return lastSyncAt.map { Date().timeIntervalSince($0) >= 23 * 3600 } ?? true
    }

    /// Asks iOS to wake Scratch about a day from now for the daily sync. iOS decides when, or whether, it runs.
    func scheduleDaily(enabled: Bool) {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.backgroundTaskId)
        guard enabled, configured else { return }
        let request = BGAppRefreshTaskRequest(identifier: Self.backgroundTaskId)
        request.earliestBeginDate = Date(timeIntervalSinceNow: 24 * 3600)
        try? BGTaskScheduler.shared.submit(request)
    }

    private static func random(_ n: Int) -> [UInt8]? {
        var bytes = [UInt8](repeating: 0, count: n)
        return SecRandomCopyBytes(kSecRandomDefault, n, &bytes) == errSecSuccess ? bytes : nil
    }
}

/// The Google refresh token, as one Keychain item that stays on this device.
private enum TokenStore {
    private static let base: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "app.scratchnotes.ios.google-drive",
        kSecAttrAccount as String: "refresh-token",
    ]

    static func read() -> String? {
        var q = base
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func write(_ value: String) -> Bool {
        delete()
        var item = base
        item[kSecValueData as String] = Data(value.utf8)
        // After first unlock, so the daily sync can run in the background; this device only, so never in a backup.
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    static func delete() { SecItemDelete(base as CFDictionary) }
}

/// The Drive v3 REST calls over URLSession. Requests are built by `DriveRequests` in ScratchKit.
struct URLSessionDrive: DriveApi {
    func list(token: String, parentId: String?, mimeType: String?, name: String?) async throws -> [DriveFile] {
        let q = DriveRequests.listQuery(parentId: parentId, mimeType: mimeType, name: name)
        var files: [DriveFile] = []
        var pageToken: String?
        repeat {
            let data = try await send(URLRequest(url: DriveRequests.listURL(query: q, pageToken: pageToken)), token: token)
            let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
            files += (o["files"] as? [[String: Any]] ?? []).compactMap(DriveRequests.parseFile)
            pageToken = (o["nextPageToken"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        } while pageToken != nil
        return files
    }

    func createFolder(token: String, name: String, parentId: String?) async throws -> DriveFile {
        var meta: [String: Any] = ["name": name, "mimeType": DriveMime.folder]
        if let parentId { meta["parents"] = [parentId] }
        var request = URLRequest(url: URL(string: "\(DriveRequests.apiBase)/files?fields=id,name,appProperties")!)
        request.httpMethod = "POST"
        request.setValue("application/json; charset=UTF-8", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: meta)
        return try file(try await send(request, token: token))
    }

    func createFile(token: String, name: String, mimeType: String, content: Data, parentId: String,
                    appProperties: [String: String], contentMimeType: String) async throws -> DriveFile {
        var meta: [String: Any] = ["name": name, "mimeType": mimeType, "parents": [parentId]]
        if !appProperties.isEmpty { meta["appProperties"] = appProperties }
        let request = multipart("\(DriveRequests.uploadBase)/files?uploadType=multipart&fields=id,name,appProperties",
                                method: "POST", meta: meta, contentType: contentMimeType, content: content)
        return try file(try await send(request, token: token))
    }

    func updateFile(token: String, fileId: String, name: String?, mimeType: String, content: Data) async throws -> DriveFile {
        var meta: [String: Any] = [:]
        if let name { meta["name"] = name }
        let request = multipart("\(DriveRequests.uploadBase)/files/\(fileId)?uploadType=multipart&fields=id,name,appProperties",
                                method: "PATCH", meta: meta, contentType: mimeType, content: content)
        return try file(try await send(request, token: token))
    }

    func download(token: String, fileId: String) async throws -> Data {
        try await send(URLRequest(url: URL(string: "\(DriveRequests.apiBase)/files/\(fileId)?alt=media")!), token: token)
    }

    func delete(token: String, fileId: String) async throws {
        var request = URLRequest(url: URL(string: "\(DriveRequests.apiBase)/files/\(fileId)")!)
        request.httpMethod = "DELETE"
        do { _ = try await send(request, token: token) } catch let e as DriveError where e.code == 404 {
            // Already gone.
        }
    }

    private func multipart(_ url: String, method: String, meta: [String: Any], contentType: String, content: Data) -> URLRequest {
        let boundary = "scratch-\(UUID().uuidString)"
        var request = URLRequest(url: URL(string: url)!)
        request.httpMethod = method
        request.setValue("multipart/related; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        request.httpBody = DriveRequests.multipart(metadata: meta, contentType: contentType, content: content, boundary: boundary)
        return request
    }

    private func file(_ data: Data) throws -> DriveFile {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], let f = DriveRequests.parseFile(o) else {
            throw DriveError("Drive sent back something unexpected")
        }
        return f
    }

    private func send(_ request: URLRequest, token: String) async throws -> Data {
        var request = request
        request.timeoutInterval = 60
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let (data, response): (Data, URLResponse)
        do { (data, response) = try await URLSession.shared.data(for: request) } catch {
            throw DriveError("No connection. Check you're online and try again.")
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            throw DriveError(DriveRequests.errorMessage(data) ?? "Drive request failed (HTTP \(status))", code: status)
        }
        return data
    }
}
