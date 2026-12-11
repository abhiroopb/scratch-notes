# Scratch

**A notes app that opens straight to a blank page.**

<p>
  <img src="docs/screenshots/editor.png" alt="Writing a note with a checklist" width="30%">
  <img src="docs/screenshots/notes.png" alt="Notes list" width="30%">
  <img src="docs/screenshots/settings.png" alt="Settings with Drive sync" width="30%">
</p>

I wanted a notes app that opens instantly, keeps checklists and reminders in the same place, and backs up to a Drive I already own, without an account or a subscription.

So in Scratch the editor is the home screen. Open it and type. Tags, reminders, the archive and sync all stay out of the way until you go looking for them.

## What you get

- **Notes and checklists.** Type a note, or start a line with a checkbox and tick items off.
- **Reminders from text.** Scratch spots the dates you type, and you can turn one into a reminder. Reminders survive a reboot, and an Upcoming view lists everything with a date.
- **Tags and search.** Tag any note, and search every note and tag.
- **Archive and trash.** Swipe to archive, select several notes at once, and choose how long old notes are kept.
- **Share to Scratch.** Send text from any app and it lands as a note.
- **AI, only if you want it.** Add your own key and Scratch suggests titles and tags, and with an OpenAI or Gemini key it turns voice notes into text. With no key, it's a plain notes app and nothing goes to an AI provider.
- **Your own backup.** Sync to a Google Drive folder you pick, as a JSON backup plus Markdown and Google Docs copies, or export everything to one file.

## Who it's for

People who want a quick, private notes app on Android and like owning their backup. If you need shared notebooks, rich formatting or a web app, look elsewhere.

## Try it

Get [`scratch-notes.apk`](https://github.com/abhiroopb/scratch-notes/releases/latest/download/scratch-notes.apk) from the [latest release](https://github.com/abhiroopb/scratch-notes/releases/latest) and open it on your phone (Android 8.0 or later). Android asks once to allow installs from your browser or file manager.

To get updates on their own, add `https://github.com/abhiroopb/scratch-notes` to [Obtainium](https://github.com/ImranR98/Obtainium). If Scratch is already installed from this repo's APK, Obtainium picks it up and only updates it.

## Privacy

- **On the device.** Scratch has no account and no analytics. Notes stay on the device unless you turn on one of the options below.
- **AI.** With a key set, each note you save goes to the provider you picked to suggest a title and tags, and voice recordings go to the voice provider. That provider's own terms cover the data. On a free AI Studio key, for example, Google may use content to improve its products. With no key, nothing leaves the device for AI.
- **Google Drive.** Nothing uploads until you tap Sync now or turn on daily sync.
- **Android backup.** The notes database is included in Android's own encrypted device backup and transfer. Recordings and AI keys are not.

## AI providers

AI is off until you add a key. In **Settings > AI**, pick a provider, paste your key and tap **Test**.

| Provider | Default text model | Voice transcription | Get a key |
|---|---|---|---|
| Anthropic (default) | `claude-haiku-5-5` | Not available: Claude takes no audio | [console.anthropic.com](https://console.anthropic.com/settings/keys) |
| OpenAI | `gpt-5-mini` | `gpt-4o-mini-transcribe` | [platform.openai.com](https://platform.openai.com/api-keys) |
| Gemini | `gemini-flash-lite-latest` | `gemini-flash-latest` | [aistudio.google.com](https://aistudio.google.com/apikey) |
| OpenAI-compatible | You set it | If the server has `/audio/transcriptions` | Your server (OpenRouter, Groq, a self-hosted server, ...) |

- **Your key stays on the device.** Each key is encrypted with the Android Keystore in no-backup storage. It's never exported, synced, backed up or built into the APK.
- **Models are editable** per provider in Settings.
- **OpenAI-compatible servers.** Enter the base URL with the version path, for example `https://openrouter.ai/api/v1`. Android blocks plain `http://`, so a server on your own network needs an `https://` address.
- **Voice notes.** *Automatic* uses your text provider when it can transcribe, and otherwise the first of OpenAI or Gemini that has a key. Pick a provider to pin it, or *Off* to keep recordings without text.

## Under the hood

Kotlin and Jetpack Compose.

### Signing certificate

The release APK's SHA-256 fingerprint. Obtainium shows it as the certificate hash, and `apksigner verify --print-certs scratch-notes.apk` prints it:

```
9A:3D:B3:78:60:9A:09:61:6B:B4:73:17:4C:CD:C0:27:65:38:66:D6:20:27:B5:C0:56:3B:B5:F9:BC:84:7F:7A
```

### Build it

1. Install Android Studio, or the Android SDK command-line tools with JDK 17.
2. Clone the repo and open it in Android Studio, or build from a terminal:

   ```sh
   ./gradlew assembleRelease
   ```

   The wrapper downloads Gradle 8.14.3. The APK lands in `app/build/outputs/apk/release/`.
3. Install it with `adb install app/build/outputs/apk/release/app-release.apk`, or run the `app` configuration from Android Studio.

Builds you make are signed with your local debug keystore, and Gradle warns you about it. The published release uses a separate key that isn't in this repo, so Android won't install your build over the published one, or the other way round. Export your notes and uninstall first. To sign with your own key, set `SCRATCH_KEYSTORE` (a PKCS12 keystore), `SCRATCH_KEYSTORE_PASSWORD` and optionally `SCRATCH_KEY_ALIAS` (default `scratchnotes`).

Tests: `./gradlew test` for unit and Robolectric tests, `./gradlew connectedAndroidTest` for UI tests on a device.

### Google Drive sync in your own build

Drive sync uses Google Identity Services with the `drive.file` scope, so the app only sees files it created. Google ties the sign-in to an OAuth client registered for the app's package and signing key, so your own build needs your own client: an OAuth client of type Android in a Google Cloud project, with the application ID `app.scratchnotes` (or yours) and your signing key's SHA-1. No client file goes in the repo. Without Drive, Export and Import still move notes between devices.

### iPhone and iPad

The `ios/` folder holds a SwiftUI version with the editor, checklists, tags, search, pinning, archive and trash, dates found in the text, reminders, AI titles and tags, voice notes, and Google Drive sync in the same folder layout as Android. Sharing into Scratch from other apps isn't there yet. Backups use the same file as Android, so notes move between the two. It's source only: there's no App Store or TestFlight build, so build it with Xcode.

<p>
  <img src="docs/screenshots/ios/iphone-scratch.png" width="23%" alt="iPhone: the scratch draft with a date found in the text">
  <img src="docs/screenshots/ios/iphone-notes.png" width="23%" alt="iPhone: the notes list with tags and reminders">
  <img src="docs/screenshots/ios/iphone-note.png" width="23%" alt="iPhone: a grocery checklist with finished items struck through">
  <img src="docs/screenshots/ios/iphone-upcoming.png" width="23%" alt="iPhone: upcoming reminders">
</p>
<p>
  <img src="docs/screenshots/ios/ipad-note.png" width="60%" alt="iPad: the notes on the left and a checklist on the right">
  <img src="docs/screenshots/ios/iphone-drive.png" width="23%" alt="iPhone: Settings with backup and Google Drive">
</p>

How iOS differs:

- **Reminders** are local notifications. iOS keeps up to 64 at a time, so the soonest win.
- **Keys and the Drive sign-in** stay in this device's Keychain.
- **Voice notes** record only after you tap the mic, and the recording is deleted once it's text.
- **Daily Drive sync** runs when iOS gives Scratch background time, so it can run later than a day.

To build it:

1. On a Mac, install Xcode 26. The app runs on iOS 17 or later.
2. Open `ios/Scratch.xcodeproj`, pick an iPhone or iPad simulator, and press Run. The simulator needs no Apple account.
3. To see the screens with sample notes, add `-sampleData` under Product > Scheme > Edit Scheme > Run > Arguments. Sample notes are never saved.
4. For Google Drive sync, create an OAuth client of type iOS in a Google Cloud project with the Drive API on, using the Scratch target's bundle identifier, then set `SCRATCH_GOOGLE_IOS_CLIENT_ID` (it ends in `.apps.googleusercontent.com`) in the Scratch target's Build Settings, or in `ios/project.yml` and run `xcodegen generate`. Without it, the Drive section is off. No client secret is needed.

To run it on your own iPhone or iPad, sign in with any Apple ID under Xcode > Settings > Accounts, pick your team under the Scratch target's Signing & Capabilities, and change the bundle identifier to your own. With a free Apple ID the app stops opening after 7 days until you build it again.

The project is generated from `ios/project.yml` by [XcodeGen](https://github.com/yonaskolb/XcodeGen), so edit that file and run `xcodegen generate` in `ios/` rather than changing the project in Xcode. Notes, tags, date detection, checklists, backup and the AI requests live in the `ios/ScratchKit` Swift package, which also builds and tests on Linux (`swift test`). GitHub Actions builds the app and runs its tests on an iPhone and an iPad simulator on every change to `ios/`.

All screenshots come from made-up sample notes.

## License

MIT. See [LICENSE](LICENSE).
