import AVFoundation
import Foundation
import Observation
import ScratchKit
import Security
import SwiftUI
import UserNotifications

/// Settings kept in UserDefaults. AI keys are never here: they live in the Keychain.
struct AppSettings: Equatable {
    var provider: AiProvider = .default
    var textModels: [AiProvider: String] = [:]
    var audioModels: [AiProvider: String] = [:]
    var compatBaseURL = ""
    /// "OFF", "AUTO", or a provider's raw value.
    var voice = "AUTO"
    var trashDays = 30
    var archiveDays = 0
    /// The Drive folder sync uses, found or made at the top of My Drive.
    var driveFolder = DriveSync.defaultFolderName
    var driveDaily = false

    func textModel(_ p: AiProvider) -> String { textModels[p] ?? p.defaultTextModel }
    func audioModel(_ p: AiProvider) -> String { audioModels[p] ?? p.defaultAudioModel }

    static func load(_ d: UserDefaults = .standard) -> AppSettings {
        var s = AppSettings()
        if let p = d.string(forKey: "provider").flatMap(AiProvider.init(rawValue:)) { s.provider = p }
        for p in AiProvider.allCases {
            if let m = d.string(forKey: "textModel.\(p.rawValue)") { s.textModels[p] = m }
            if let m = d.string(forKey: "audioModel.\(p.rawValue)") { s.audioModels[p] = m }
        }
        s.compatBaseURL = d.string(forKey: "compatBaseURL") ?? ""
        s.voice = d.string(forKey: "voice") ?? "AUTO"
        if d.object(forKey: "trashDays") != nil { s.trashDays = d.integer(forKey: "trashDays") }
        s.archiveDays = d.integer(forKey: "archiveDays")
        s.driveFolder = d.string(forKey: "driveFolder") ?? DriveSync.defaultFolderName
        s.driveDaily = d.bool(forKey: "driveDaily")
        return s
    }

    func save(_ d: UserDefaults = .standard) {
        d.set(provider.rawValue, forKey: "provider")
        for p in AiProvider.allCases {
            d.set(textModels[p], forKey: "textModel.\(p.rawValue)")
            d.set(audioModels[p], forKey: "audioModel.\(p.rawValue)")
        }
        d.set(compatBaseURL, forKey: "compatBaseURL")
        d.set(voice, forKey: "voice")
        d.set(trashDays, forKey: "trashDays")
        d.set(archiveDays, forKey: "archiveDays")
        d.set(driveFolder, forKey: "driveFolder")
        d.set(driveDaily, forKey: "driveDaily")
    }
}

/// AI keys in the Keychain, readable only on this device while it is unlocked.
enum Keys {
    static let service = "app.scratchnotes.ios.ai-key"

    static func load(_ p: AiProvider) -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: p.rawValue, kSecReturnData as String: true]
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data,
              let key = String(data: data, encoding: .utf8), !key.isEmpty
        else { return nil }
        return key
    }

    static func save(_ p: AiProvider, _ key: String) {
        delete(p)
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: p.rawValue, kSecValueData as String: Data(trimmed.utf8),
                                kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        SecItemAdd(q as CFDictionary, nil)
    }

    static func delete(_ p: AiProvider) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: p.rawValue]
        SecItemDelete(q as CFDictionary)
    }
}

/// What the detail column shows.
enum Pane: Hashable {
    case scratch, note(String), upcoming, archive, trash, tags, settings
}

@Observable
@MainActor
final class AppModel {
    private(set) var data: NotesData
    var settings: AppSettings

    func saveSettings() { if !sample { settings.save() } }
    var pane: Pane? = .scratch
    var notice: String?
    var setAsideNotice: String?
    var recording = false
    var transcribing = false

    /// Sample data (the -sampleData launch argument) is shown but never saved.
    let sample: Bool
    /// Optional Google Drive sync. Sample data never reaches Drive.
    let drive: GoogleDrive
    private let store: NotesStore
    private var saveTask: Task<Void, Never>?
    private var recorder: AVAudioRecorder?
    private var recordingURL: URL?
    private var enriching: [String: Int64] = [:]
    private let client = AiClient { request in
        let (data, response) = try await URLSession.shared.data(for: request)
        return (data, (response as? HTTPURLResponse)?.statusCode ?? 0)
    }

    init(sample: Bool) {
        self.sample = sample
        drive = GoogleDrive(sample: sample)
        let store = NotesStore.standard()
        self.store = store
        let loadedSettings = sample ? AppSettings() : AppSettings.load()
        var initial: NotesData
        var notice: String?
        var dirty = false
        if sample {
            initial = Samples.screenshotData()
        } else {
            let (loaded, aside) = store.load()
            initial = Ops.maintenance(loaded, trashRetentionDays: loadedSettings.trashDays,
                                      archiveRetentionDays: loadedSettings.archiveDays)
            dirty = initial != loaded
            if let aside {
                notice = "The saved notes could not be read, so they were set aside as \(aside.lastPathComponent) and Scratch started empty. Restore a backup in Settings."
            }
        }
        data = initial
        settings = loadedSettings
        setAsideNotice = notice
        if dirty { persist() }
        syncReminders()
    }

    // MARK: Changes

    /// Applies a change and saves it, the draft after a short pause and everything else at once.
    func apply(_ change: (NotesData) -> NotesData, soon: Bool = false) {
        let new = change(data)
        guard new != data else { return }
        data = new
        persist(delay: soon)
    }

    private func persist(delay: Bool = false) {
        guard !sample else { return }
        saveTask?.cancel()
        let snapshot = data
        let store = store
        saveTask = Task { [weak self] in
            if delay { try? await Task.sleep(nanoseconds: 400_000_000) }
            guard !Task.isCancelled else { return }
            do { try store.save(snapshot) } catch { self?.notice = "Could not save: \(error.localizedDescription)" }
        }
    }

    func flush() {
        guard !sample else { return }
        saveTask?.cancel()
        try? store.save(data)
    }

    // MARK: Draft

    var draftBody: String { data.draft?.body ?? "" }

    func setDraft(_ body: String) {
        let d = data.draft
        apply({ Ops.saveDraft($0, body: body, pinned: d?.pinned ?? false, manualEventAtUtc: d?.manualEventAtUtc,
                              manualEventAllDay: d?.manualEventAllDay ?? false) }, soon: true)
    }

    func setDraftSchedule(_ at: Int64?, allDay: Bool) {
        let d = data.draft ?? Draft()
        apply { Ops.saveDraft($0, body: d.body, pinned: d.pinned, manualEventAtUtc: at, manualEventAllDay: allDay) }
    }

    func toggleDraftPin() {
        let d = data.draft ?? Draft()
        apply { Ops.saveDraft($0, body: d.body, pinned: !d.pinned, manualEventAtUtc: d.manualEventAtUtc,
                              manualEventAllDay: d.manualEventAllDay) }
    }

    /// The draft's schedule: one picked by hand, else a date found in its text.
    var draftSchedule: (atUtc: Int64, allDay: Bool, picked: Bool)? {
        if let at = data.draft?.manualEventAtUtc { return (at, data.draft?.manualEventAllDay ?? false, true) }
        guard let found = DateDetector.detect(draftBody) else { return nil }
        return (found.utcMillis, found.allDay, false)
    }

    /// Saves the draft as a note and clears the editor. Returns the cleared text for Undo.
    @discardableResult
    func saveDraft() -> String? {
        let body = draftBody
        let event = draftSchedule.map { (atUtc: $0.atUtc, allDay: $0.allDay) }
        var saved: Note?
        apply { d in
            let (out, note) = Ops.commitDraft(d, body: body, pinned: d.draft?.pinned ?? false, event: event)
            saved = note
            return out
        }
        guard let saved else { return nil }
        notice = "Saved \"\(saved.title)\""
        syncReminders()
        enrich(saved.syncId)
        return body
    }

    func clearDraft() -> String {
        let body = draftBody
        apply { Ops.saveDraft($0, body: "", pinned: false) }
        return body
    }

    // MARK: Notes

    func update(_ id: String, body: String) { apply({ Ops.updateBody($0, id, body) }, soon: true) }
    func setTitle(_ id: String, _ title: String) { apply { Ops.setTitle($0, id, title) } }
    func setPinned(_ id: String, _ on: Bool) { apply { Ops.setPinned($0, id, on) } }

    func newNote() {
        if !draftBody.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { saveDraft() }
        pane = .scratch
    }

    func archive(_ ids: Set<String>) {
        apply { Ops.archive($0, ids) }
        leaveIfShowing(ids)
        syncReminders()
    }

    func trash(_ ids: Set<String>) {
        apply { Ops.trash($0, ids) }
        leaveIfShowing(ids)
        syncReminders()
    }

    func restore(_ ids: Set<String>) {
        apply { Ops.restore($0, ids) }
        syncReminders()
    }

    func unarchive(_ ids: Set<String>) {
        apply { Ops.unarchive($0, ids) }
        syncReminders()
    }

    func deleteForever(_ ids: Set<String>) { apply { Ops.deleteForever($0, ids) } }
    func emptyTrash() { apply(Ops.emptyTrash) }

    private func leaveIfShowing(_ ids: Set<String>) {
        if case .note(let id) = pane, ids.contains(id) { pane = .scratch }
    }

    func setSchedule(_ id: String, at: Int64?, allDay: Bool) {
        apply { Ops.setEvent($0, id, atUtc: at, allDay: allDay) }
        syncReminders()
    }

    func dismissSuggestion(_ id: String, _ at: Int64) { apply { Ops.dismissEventSuggestion($0, id, suggestedUtc: at) } }
    func addTag(_ id: String, _ name: String) { apply { Ops.addTag($0, id, name) } }
    func removeTag(_ id: String, _ name: String) { apply { Ops.removeTag($0, id, name) } }
    func renameTag(_ old: String, _ new: String) { apply { Ops.renameTag($0, from: old, to: new) } }
    func deleteTag(_ name: String) { apply { Ops.deleteTag($0, name) } }

    // MARK: AI

    /// The provider, key and model for titles and tags, or the reason AI is not ready.
    func textCall() -> Result<AiCall, AiError> {
        call(settings.provider, audio: false)
    }

    /// The provider for voice notes: the one picked, else the text provider when it takes audio, else any provider
    /// with a key that takes audio.
    func voiceCall() -> Result<AiCall, AiError> {
        if settings.voice == "OFF" { return .failure(AiError("Voice notes are off in Settings")) }
        if let p = AiProvider(rawValue: settings.voice) {
            return p.supportsAudio ? call(p, audio: true) : .failure(AiError("\(p.label) can't transcribe audio"))
        }
        let candidates = [settings.provider, .openai, .gemini].filter(\.supportsAudio)
        for p in candidates where p == .openaiCompatible || Keys.load(p) != nil {
            return call(p, audio: true)
        }
        return .failure(AiError("Voice notes need an OpenAI, Gemini or OpenAI-compatible provider. Add one in Settings."))
    }

    private func call(_ p: AiProvider, audio: Bool) -> Result<AiCall, AiError> {
        let key = Keys.load(p)
        if key == nil && p != .openaiCompatible { return .failure(AiError("No API key for \(p.label). Add one in Settings.")) }
        if p == .openaiCompatible && settings.compatBaseURL.trimmingCharacters(in: .whitespaces).isEmpty {
            return .failure(AiError("Set the server's base URL in Settings"))
        }
        let model = audio ? settings.audioModel(p) : settings.textModel(p)
        if model.isEmpty { return .failure(AiError("Set \(audio ? "an audio" : "a text") model for \(p.label) in Settings")) }
        return .success(AiCall(provider: p, apiKey: key ?? "", model: model, baseURL: settings.compatBaseURL))
    }

    var aiReady: Bool { if case .success = textCall() { true } else { false } }

    /// Asks the AI for a title and tags. Runs only when AI is set up; an answer for older text is dropped.
    func enrich(_ id: String) {
        guard !sample, case .success(let call) = textCall(), let note = data.note(id),
              !note.body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, enriching[id] != note.revision
        else { return }
        enriching[id] = note.revision
        let revision = note.revision
        let body = note.body
        let vocabulary = data.vocabulary
        apply { Ops.setEnrichStatus($0, id, .running) }
        Task {
            defer { enriching[id] = nil }
            do {
                let e = try await client.enrich(call, body: body, vocabulary: vocabulary)
                let suppressed = Set(data.note(id)?.suppressedTags ?? [])
                var applied = false
                apply { d in
                    let (out, ok) = Ops.applyEnrichment(d, id, requestRevision: revision, title: e.title, existingTags: e.existingTags,
                                                        newTags: e.newTags.filter { Notes.normalizeTag($0).map { !suppressed.contains($0) } ?? false })
                    applied = ok
                    return out
                }
                if !applied { apply { Ops.setEnrichStatus($0, id, .idle) } }
            } catch {
                apply { Ops.setEnrichStatus($0, id, .failed, error: error.localizedDescription) }
            }
        }
    }

    func testAI(_ p: AiProvider) async -> String {
        switch call(p, audio: false) {
        case .failure(let e): return e.message
        case .success(let c):
            do {
                try await client.test(c)
                return "\(p.label) works"
            } catch {
                return error.localizedDescription
            }
        }
    }

    // MARK: Voice notes

    func startRecording() async {
        guard case .success = voiceCall() else {
            if case .failure(let e) = voiceCall() { notice = e.message }
            return
        }
        guard await AVAudioApplication.requestRecordPermission() else {
            notice = "Microphone access is off. Turn it on in the Settings app to record voice notes."
            return
        }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(UUID().uuidString).m4a")
            let r = try AVAudioRecorder(url: url, settings: [
                AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 16_000, AVNumberOfChannelsKey: 1,
                AVEncoderAudioQualityKey: AVAudioQuality.medium.rawValue,
            ])
            r.record(forDuration: 10 * 60)
            recorder = r
            recordingURL = url
            recording = true
        } catch {
            notice = "Could not start recording: \(error.localizedDescription)"
        }
    }

    /// Stops recording, sends the audio for transcription and adds the text to the draft. The recording is deleted
    /// either way.
    func stopRecording() {
        recorder?.stop()
        recorder = nil
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        guard let url = recordingURL, case .success(let call) = voiceCall() else { return }
        recordingURL = nil
        transcribing = true
        Task {
            defer {
                transcribing = false
                try? FileManager.default.removeItem(at: url)
            }
            do {
                let audio = try Data(contentsOf: url)
                let text = try await client.transcribe(call, audio: audio)
                if text.isEmpty { notice = "Nothing was heard in that recording" } else { apply { Ops.appendToDraft($0, text) } }
            } catch {
                notice = error.localizedDescription
            }
        }
    }

    // MARK: Reminders

    /// Replaces the pending reminders with one per upcoming note: 9 AM on an all-day note's day, or 15 minutes
    /// before a timed one. iOS keeps at most 64, so the soonest win.
    func syncReminders() {
        guard !sample else { return }
        let center = UNUserNotificationCenter.current()
        let now = nowMillis()
        let due = data.upcoming(now: now).compactMap { n -> (Note, Int64)? in
            let at = Notes.reminderAt(n.eventAtUtc!, allDay: n.eventAllDay, zone: n.eventZone)
            return at > now ? (n, at) : nil
        }.sorted { $0.1 < $1.1 }.prefix(60)
        center.removeAllPendingNotificationRequests()
        guard !due.isEmpty else { return }
        center.requestAuthorization(options: [.alert, .sound, .badge]) { granted, _ in
            guard granted else { return }
            for (note, at) in due {
                let content = UNMutableNotificationContent()
                content.title = note.title
                content.body = DateDetector.format(millis: note.eventAtUtc!, allDay: note.eventAllDay)
                content.sound = .default
                content.userInfo = ["note": note.syncId]
                let date = Date(timeIntervalSince1970: TimeInterval(at) / 1000)
                let parts = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute, .second], from: date)
                let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
                center.add(UNNotificationRequest(identifier: "note-\(note.syncId)", content: content, trigger: trigger))
            }
        }
    }

    // MARK: Backup

    func backupData() -> Data { Backup.export(data) }

    func restore(from url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        do {
            let file = try Data(contentsOf: url)
            var added = 0
            try applyThrowing { d in
                let (out, n) = try Backup.merge(file, into: d)
                added = n
                return out
            }
            syncReminders()
            notice = added == 0 ? "Everything in that backup is already here" : "Restored \(added) note\(added == 1 ? "" : "s")"
        } catch {
            notice = error.localizedDescription
        }
    }

    // MARK: Google Drive

    func syncToDrive() async {
        flush()
        notice = await drive.sync(folder: settings.driveFolder, data: data)
    }

    func restoreFromDrive() async {
        notice = await drive.restore(folder: settings.driveFolder) { file in
            var added = 0
            try applyThrowing { d in
                let (out, n) = try Backup.merge(file, into: d)
                added = n
                return out
            }
            syncReminders()
            return added
        }
    }

    /// The daily sync, when it is on and a day has passed: on opening Scratch, or when iOS wakes it in the background.
    /// Quiet unless it fails.
    func dailyDriveSyncIfDue() async {
        guard !sample, drive.dailySyncDue(enabled: settings.driveDaily) else { return }
        flush()
        let line = await drive.sync(folder: settings.driveFolder, data: data)
        if line.hasPrefix("Drive sync failed") { notice = line }
    }

    private func applyThrowing(_ change: (NotesData) throws -> NotesData) throws {
        let new = try change(data)
        guard new != data else { return }
        data = new
        persist()
    }
}
