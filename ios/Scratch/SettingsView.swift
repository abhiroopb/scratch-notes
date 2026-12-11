import AuthenticationServices
import ScratchKit
import SwiftUI
import UniformTypeIdentifiers

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var keyDraft = ""
    @State private var hasKey = false
    @State private var testResult: String?
    @State private var testing = false
    @State private var exporting = false
    @State private var importing = false
    @State private var signingIn = false
    @Environment(\.webAuthenticationSession) private var webAuth

    var body: some View {
        @Bindable var model = model
        let p = model.settings.provider
        Form {
            Section {
                Picker("Provider", selection: $model.settings.provider) {
                    ForEach(AiProvider.allCases) { Text($0.label).tag($0) }
                }
                if p == .openaiCompatible {
                    TextField("Base URL, like http://192.168.1.5:11434/v1", text: $model.settings.compatBaseURL)
                        .textInputAutocapitalization(.never).keyboardType(.URL).autocorrectionDisabled()
                }
                HStack {
                    SecureField(hasKey ? "Key saved. Type to replace it." : (p == .openaiCompatible ? "API key (optional)" : "API key"),
                                text: $keyDraft)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .onSubmit(saveKey)
                    if !keyDraft.isEmpty { Button("Save", action: saveKey).bold() }
                }
                if hasKey {
                    Button("Remove the \(p.label) key", role: .destructive) {
                        Keys.delete(p)
                        refreshKey()
                    }
                }
                TextField("Model", text: Binding(get: { model.settings.textModel(p) },
                                                 set: { model.settings.textModels[p] = $0 }))
                    .textInputAutocapitalization(.never).autocorrectionDisabled()
                HStack {
                    Button(testing ? "Testing…" : "Test") {
                        testing = true
                        Task {
                            testResult = await model.testAI(p)
                            testing = false
                        }
                    }
                    .disabled(testing)
                    if let testResult { Text(testResult).font(.footnote).foregroundStyle(.secondary) }
                }
                if let url = p.keyURL { Link("Get a \(p.label) key", destination: url) }
            } header: {
                Text("AI titles and tags")
            } footer: {
                Text("Optional. Your key stays in this device's Keychain and goes only to \(p == .openaiCompatible ? "your server" : p.label). Each note's text is sent when you save it, to get a title and tags.")
            }

            Section {
                Picker("Voice notes", selection: $model.settings.voice) {
                    Text("Off").tag("OFF")
                    Text("Automatic").tag("AUTO")
                    ForEach(AiProvider.allCases.filter(\.supportsAudio)) { Text($0.label).tag($0.rawValue) }
                }
                if let vp = AiProvider(rawValue: model.settings.voice) {
                    TextField("Audio model", text: Binding(get: { model.settings.audioModel(vp) },
                                                           set: { model.settings.audioModels[vp] = $0 }))
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                }
            } header: {
                Text("Voice notes")
            } footer: {
                Text("The mic button on Scratch records a note and adds the words to it. Claude can't transcribe audio, so Automatic uses OpenAI or Gemini when one has a key. The recording is deleted after.")
            }

            Section("Keep") {
                Picker("Trash", selection: $model.settings.trashDays) {
                    Text("7 days").tag(7)
                    Text("30 days").tag(30)
                    Text("90 days").tag(90)
                    Text("Forever").tag(0)
                }
                Picker("Archive", selection: $model.settings.archiveDays) {
                    Text("Forever").tag(0)
                    Text("90 days, then trash").tag(90)
                    Text("1 year, then trash").tag(365)
                }
            }

            Section {
                Button("Back up all notes", systemImage: "square.and.arrow.up") { exporting = true }
                Button("Restore from a backup", systemImage: "square.and.arrow.down") { importing = true }
            } header: {
                Text("Backup")
            } footer: {
                Text("The same file as Scratch for Android, so notes move between the two. Restoring adds the notes that are not here yet and changes nothing else.")
            }

            driveSection

            Section {
                Text("Scratch keeps your notes on this device. Nothing leaves it unless you set up AI, turn on Google Drive sync, or save a backup.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Settings")
        .onAppear(perform: refreshKey)
        .onChange(of: model.settings) { _, _ in model.saveSettings() }
        .onChange(of: model.settings.provider) { _, _ in
            keyDraft = ""
            testResult = nil
            refreshKey()
        }
        .fileExporter(isPresented: $exporting, document: BackupDocument(data: model.backupData()),
                      contentType: .json, defaultFilename: "scratch-notes-backup") { result in
            if case .success = result { model.notice = "Backup saved" }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json]) { result in
            if case .success(let url) = result { model.restore(from: url) }
        }
    }

    @ViewBuilder private var driveSection: some View {
        @Bindable var model = model
        let drive = model.drive
        Section {
            TextField("Drive folder name", text: $model.settings.driveFolder)
                .autocorrectionDisabled()
                .disabled(!drive.configured)
            if drive.signedIn {
                Button(drive.busy ? "Working…" : "Sync now", systemImage: "arrow.triangle.2.circlepath") {
                    Task { await model.syncToDrive() }
                }
                .disabled(drive.busy)
                Button("Restore from Drive", systemImage: "icloud.and.arrow.down") {
                    Task { await model.restoreFromDrive() }
                }
                .disabled(drive.busy)
                Toggle("Sync daily", isOn: $model.settings.driveDaily)
                if let at = drive.lastSyncAt {
                    Text("Last synced \(at.formatted(.relative(presentation: .named)))")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                Button("Sign out of Google", role: .destructive) {
                    Task {
                        await drive.signOut()
                        model.notice = "Signed out. Files already in Drive stay there."
                    }
                }
                .disabled(drive.busy)
            } else {
                Button(signingIn ? "Signing in…" : "Sign in with Google", systemImage: "person.badge.key") { signIn() }
                    .disabled(!drive.configured || signingIn)
            }
        } header: {
            Text("Google Drive")
        } footer: {
            if drive.configured {
                Text("Sync uploads every note to the Drive folder you name: a backup for restoring on another device, plus Markdown and Google Docs copies you can read anywhere. Scratch sees only the files it made. Sync daily runs when you open Scratch a day after the last sync, or when iOS lets it run in the background.")
            } else {
                Text("This build has no Google client ID, so Drive sync is off. To turn it on, build Scratch with your own OAuth client of type iOS, as the README explains.")
            }
        }
    }

    private func signIn() {
        guard let request = model.drive.beginSignIn() else { return }
        signingIn = true
        Task {
            defer { signingIn = false }
            do {
                let redirect = try await webAuth.authenticate(using: request.url, callbackURLScheme: request.scheme)
                try await model.drive.finishSignIn(request, redirect: redirect)
                model.notice = "Signed in. Tap Sync now to send your notes to Drive."
            } catch let error as ASWebAuthenticationSessionError where error.code == .canceledLogin {
                // Closed the sign-in page: nothing to say.
            } catch {
                model.notice = "Google sign-in failed: \(error.localizedDescription)"
            }
        }
    }

    func saveKey() {
        Keys.save(model.settings.provider, keyDraft)
        keyDraft = ""
        refreshKey()
    }

    func refreshKey() { hasKey = Keys.load(model.settings.provider) != nil }
}

struct BackupDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.json]
    let data: Data

    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws { data = configuration.file.regularFileContents ?? Data() }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}
