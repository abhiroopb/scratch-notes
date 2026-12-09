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
- **Optional AI tidy-up.** Add your own Gemini API key in Settings to enrich notes. The key is stored encrypted on the device with the Android Keystore.
- **Optional Google Drive sync.** Back up to a Drive folder you choose, as a JSON backup plus Markdown and Google Docs copies.
- **Export and import.** Save every note to a JSON file and import it on another device.

## Install

Scratch runs on Android 8.0 (API 26) or later.

### Download the APK

Download [`scratch-notes.apk`](https://github.com/abhiroopb/scratch-notes/releases/latest/download/scratch-notes.apk) from the [latest release](https://github.com/abhiroopb/scratch-notes/releases/latest) and open it on your device. Android asks you to allow installs from your browser or file manager the first time.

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

Release builds are signed with your local debug keystore so the APK can be sideloaded. An APK you build yourself has a different signature from the published release, so Android will not install one over the other. Uninstall first, after exporting your notes.

## Google Drive sync setup

Drive sync uses Google Identity Services with the `drive.file` scope, so the app only sees files it created. To use it in your own build, create an OAuth client of type Android in a Google Cloud project, with the application ID `app.scratchnotes` (or your own) and the SHA-1 of your signing key. No client file is needed in the repo.

## Tests

- Unit and Robolectric tests: `./gradlew test`
- Instrumented UI tests: `./gradlew connectedAndroidTest`

## License

MIT. See [LICENSE](LICENSE).
