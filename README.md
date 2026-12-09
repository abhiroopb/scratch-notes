# Scratch

A small, fast notes app for Android, built with Kotlin and Jetpack Compose. Open it and start typing: the editor is the home screen, and everything else (tags, reminders, archive, sync) stays out of the way until you need it.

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
- **Optional AI tidy-up.** Add your own Gemini API key in Settings to get titles, tags and voice transcription. The key is stored encrypted on the device with the Android Keystore. See [Privacy](#privacy) for what this sends to Google.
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

## Google Drive sync setup

Drive sync uses Google Identity Services with the `drive.file` scope, so the app only sees files it created. Google ties the sign-in to an OAuth client registered for the app's package and signing key, so Drive sync in your own build needs your own client: create an OAuth client of type Android in a Google Cloud project, with the application ID `app.scratchnotes` (or your own) and the SHA-1 of your signing key. No client file is needed in the repo. If Drive sign-in is not available to you, Export and Import move notes between devices without it.

## Privacy

- **No account, no analytics.** Notes stay on the device unless you turn on one of the features below.
- **Gemini.** With a Gemini API key set, every note you save is sent to Google's Gemini API to suggest a title and tags, and voice recordings are uploaded for transcription. On a free AI Studio key, Google's terms allow it to use that content to improve its products. Leave the key empty to keep notes off Gemini.
- **Google Drive.** Sync uploads your notes to the Drive folder you choose. Nothing is uploaded until you tap Sync now or turn on daily sync.
- **Android backup.** The notes database is included in Android's own device backup and device-to-device transfer, which Android encrypts with your screen lock. Recordings and the Gemini key are excluded.

## Tests

- Unit and Robolectric tests: `./gradlew test`
- Instrumented UI tests: `./gradlew connectedAndroidTest`

## License

MIT. See [LICENSE](LICENSE).
