# Scratch

A small, fast notes app for Android, built with Kotlin and Jetpack Compose. Open it and start typing: the editor is the home screen, and everything else (tags, reminders, archive, sync) stays out of the way until you need it. An iPhone and iPad version is in `ios/` for anyone who wants to build it.

<p>
  <img src="docs/screenshots/notes.png" alt="Notes list" width="30%">
  <img src="docs/screenshots/editor.png" alt="Writing a note with a checklist" width="30%">
  <img src="docs/screenshots/settings.png" alt="Settings with Drive sync" width="30%">
</p>

## Features

- **Notes and checklists.** Type a note, or start a line with a checkbox and tap items to tick them off.
- **Tags and search.** Tag notes and search across notes and tags.
- **Reminders.** Dates in a note are detected, and you can schedule a reminder. Reminders survive a reboot.
- **Upcoming view.** See notes with dates in one list, including all-day items.
- **Archive and trash.** Swipe to archive, select several notes at once, and set how long archived and trashed notes are kept.
- **Share to Scratch.** Share text from any app to save it as a note.
- **Optional AI tidy-up.** Bring your own API key from Anthropic (the default, Claude Haiku 5.5), OpenAI, Gemini, or any OpenAI-compatible server to get titles, tags and voice transcription. See [AI providers](#ai-providers).
- **Optional Google Drive sync.** Back up to a Drive folder you choose, as a JSON backup plus Markdown and Google Docs copies.
- **Export and import.** Save every note to a JSON file and import it on another device.

## Install

Scratch runs on Android 8.0 (API 26) or later.

### Download the APK

Download [`scratch-notes.apk`](https://github.com/abhiroopb/scratch-notes/releases/latest/download/scratch-notes.apk) from the [latest release](https://github.com/abhiroopb/scratch-notes/releases/latest) and open it on your device. Android asks you to allow installs from your browser or file manager the first time.

The release APK's signing certificate has this SHA-256 fingerprint. Obtainium shows it as the certificate hash, and `apksigner verify --print-certs scratch-notes.apk` prints it:

```
9A:3D:B3:78:60:9A:09:61:6B:B4:73:17:4C:CD:C0:27:65:38:66:D6:20:27:B5:C0:56:3B:B5:F9:BC:84:7F:7A
```

### Keep it updated with Obtainium

[Obtainium](https://github.com/ImranR98/Obtainium) installs apps straight from their GitHub releases and updates them when a new release appears.

1. Install Obtainium from its [releases page](https://github.com/ImranR98/Obtainium/releases) or [F-Droid](https://f-droid.org/packages/dev.imranr.obtainium.fdroid/).
2. In Obtainium, tap **Add App**.
3. Paste `https://github.com/abhiroopb/scratch-notes` as the source URL and tap **Add**.
4. Tap **Install**. Obtainium checks for new releases in the background and offers each update.

If Scratch is already installed from this repo's APK, Obtainium picks it up as installed and only updates it.

## Build

1. Install Android Studio, or the Android SDK command-line tools with JDK 17.
2. Clone the repo and open it in Android Studio, or build from a terminal:

   ```sh
   ./gradlew assembleRelease
   ```

   The wrapper downloads Gradle 8.14.3. The APK lands in `app/build/outputs/apk/release/`.
3. Install it on a device with `adb install app/build/outputs/apk/release/app-release.apk`, or run the `app` configuration from Android Studio.

Release builds you make are signed with your local debug keystore for convenience, and Gradle prints a warning saying so. The published release is signed with a separate release key that is not in this repo. An APK you build yourself has a different signature from the published release, so Android will not install one over the other. Uninstall first, after exporting your notes.

To sign with your own release key, set `SCRATCH_KEYSTORE` (path to a PKCS12 keystore), `SCRATCH_KEYSTORE_PASSWORD`, and optionally `SCRATCH_KEY_ALIAS` (default `scratchnotes`) before building.

## AI providers

AI is off until you add a key. In **Settings > AI**, pick a provider, paste your API key, and tap **Test**.

| Provider | Default text model | Voice transcription | Get a key |
|---|---|---|---|
| Anthropic (default) | `claude-haiku-5-5` | Not available: Claude takes no audio | [console.anthropic.com](https://console.anthropic.com/settings/keys) |
| OpenAI | `gpt-5-mini` | `gpt-4o-mini-transcribe` | [platform.openai.com](https://platform.openai.com/api-keys) |
| Gemini | `gemini-flash-lite-latest` | `gemini-flash-latest` | [aistudio.google.com](https://aistudio.google.com/apikey) |
| OpenAI-compatible | You set it | If the server has `/audio/transcriptions` | Your server (OpenRouter, Groq, a self-hosted server, ...) |

- **Your key, your device.** Each provider's key is encrypted with the Android Keystore and kept in the app's no-backup storage. It is never exported, synced to Drive, included in Android backup, or built into the APK. Switching providers keeps each key.
- **Models are editable.** Change the text or audio model per provider in Settings.
- **OpenAI-compatible servers.** Enter the base URL including the version path, for example `https://openrouter.ai/api/v1`. Android blocks plain `http://`, so a server on your own network needs an `https://` address. The key can stay empty for a server that needs none.
- **Voice notes.** Under **Voice notes**, *Automatic* uses your text provider when it can transcribe, and otherwise the first of OpenAI or Gemini that has a key. Pick a provider to pin it, or *Off* to save recordings without transcription.

## Google Drive sync setup

Drive sync uses Google Identity Services with the `drive.file` scope, so the app only sees files it created. Google ties the sign-in to an OAuth client registered for the app's package and signing key, so Drive sync in your own build needs your own client: create an OAuth client of type Android in a Google Cloud project, with the application ID `app.scratchnotes` (or your own) and the SHA-1 of your signing key. No client file is needed in the repo. If Drive sign-in is not available to you, Export and Import move notes between devices without it.

## Privacy

- **No account, no analytics.** Notes stay on the device unless you turn on one of the features below.
- **AI providers.** With a key set, every note you save is sent to the provider you picked (Anthropic, OpenAI, Google Gemini, or your OpenAI-compatible server) to suggest a title and tags, and voice recordings go to the voice provider for transcription. Each provider's own terms cover that data. For example, on a free AI Studio key Google may use content to improve its products. With no key, nothing leaves the device for AI.
- **Google Drive.** Sync uploads your notes to the Drive folder you choose. Nothing is uploaded until you tap Sync now or turn on daily sync.
- **Android backup.** The notes database is included in Android's own device backup and device-to-device transfer, which Android encrypts with your screen lock. Recordings and AI keys are excluded.

## Tests

- Unit and Robolectric tests: `./gradlew test`
- Instrumented UI tests: `./gradlew connectedAndroidTest`

## iPhone and iPad

The `ios/` folder holds a SwiftUI version of Scratch for iPhone and iPad. It is source only: there is no App Store or TestFlight build, so build it yourself with Xcode. It has the scratch editor with checklists, tags, search, pinning, archive and trash, dates found in the text, reminders, AI titles and tags, voice notes, and Google Drive sync in the same folder layout as Android. Sharing into Scratch from other apps is left out for now. Backup and restore use the same file as Android, so notes move between the two.

<p>
  <img src="docs/screenshots/ios/iphone-scratch.png" width="23%" alt="iPhone: the scratch draft with a date found in the text">
  <img src="docs/screenshots/ios/iphone-notes.png" width="23%" alt="iPhone: the notes list with tags and reminders">
  <img src="docs/screenshots/ios/iphone-note.png" width="23%" alt="iPhone: a grocery checklist with finished items struck through">
  <img src="docs/screenshots/ios/iphone-upcoming.png" width="23%" alt="iPhone: upcoming reminders">
</p>
<p>
  <img src="docs/screenshots/ios/iphone-drive.png" width="23%" alt="iPhone: Settings with backup and Google Drive">
</p>
<p>
  <img src="docs/screenshots/ios/ipad-note.png" width="60%" alt="iPad: the notes on the left and a checklist on the right">
</p>

The screenshots come from made-up sample notes.

On iOS, reminders are local notifications (iOS keeps up to 64 at a time, so the soonest win), AI keys sit in the Keychain on this device only, and voice notes record with the microphone only after you tap the mic button. The recording is deleted once it has been turned into text. Drive sync signs in with the `drive.file` scope, keeps the sign-in in the Keychain on this device only, and runs the daily sync when iOS gives Scratch background time, so it can run later than a day. The same privacy notes above apply to AI, voice and Drive.

### Build it yourself

1. On a Mac, install Xcode 26 (from the Mac App Store). The app runs on iOS 17 or later.
2. Open `ios/Scratch.xcodeproj`, pick an iPhone or iPad simulator, and press Run. The simulator needs no Apple account.
3. To try the screens with sample notes, add `-sampleData` under Product > Scheme > Edit Scheme > Run > Arguments. Sample notes are never saved.
4. For Google Drive sync, create an OAuth client of type iOS in a Google Cloud project with the Drive API turned on, using the Scratch target's bundle identifier, then set `SCRATCH_GOOGLE_IOS_CLIENT_ID` to its client ID (it ends in `.apps.googleusercontent.com`) in the Scratch target's Build Settings, or in `ios/project.yml` and run `xcodegen generate`. Builds without one show the Drive section turned off. No client secret or client file is needed.

To run it on your own iPhone or iPad, sign in with any Apple ID under Xcode > Settings > Accounts, then pick your team under the Scratch target's Signing & Capabilities and change the bundle identifier to one of your own. With a free Apple ID the app stops opening after 7 days until you build it again.

The project is generated from `ios/project.yml` by [XcodeGen](https://github.com/yonaskolb/XcodeGen). Edit that file and run `xcodegen generate` in `ios/`, rather than changing the project in Xcode. Notes, tags, date detection, the checklist rules, backup and the AI requests live in the `ios/ScratchKit` Swift package, which also builds and tests on Linux (`swift test` in `ios/ScratchKit`). GitHub Actions builds the app and runs its tests on an iPhone and an iPad simulator on every change to `ios/`.

## License

MIT. See [LICENSE](LICENSE).
