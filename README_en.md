<h1 align="center">MD Notes Widget</h1>

<p align="center"><strong>Your Markdown notes, right on your Android home screen.</strong></p>
<p align="center">Use a local folder or an Obsidian vault · no account or internet required</p>

<p align="center">
  <a href="https://github.com/SlamTGK/MDNotesWidget/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/SlamTGK/MDNotesWidget?label=Download%20APK&amp;color=5264bb"></a>
  <img alt="Android 12 or newer" src="https://img.shields.io/badge/Android-12%2B-34a853">
  <a href="https://github.com/SlamTGK/MDNotesWidget/actions/workflows/build.yml"><img alt="Android checks" src="https://github.com/SlamTGK/MDNotesWidget/actions/workflows/build.yml/badge.svg?branch=main"></a>
</p>
<p align="center"><a href="https://github.com/SlamTGK/MDNotesWidget/releases/latest">Download APK</a> · <a href="CHANGELOG.md#english">What's new</a> · <a href="README.md">Русский</a> · <a href="https://github.com/SlamTGK/MDNotesWidget/issues">Report an issue</a></p>

## Screenshots

<p align="center">
  <img src="docs/screenshots/reader.png" alt="Markdown reader with a heading, list and wiki link" width="285">
  <img src="docs/screenshots/widget-appearance.png" alt="Live preview of the expanded widget with appearance controls" width="285">
</p>

## Features

| | What you can do |
| --- | --- |
| **Home-screen widgets** | Use compact or expanded widgets to see random notes from your collection. Pin a note to keep it in place; a contrasting circle marks the active pin. |
| **Read and search** | Read Markdown with `[[wiki links]]`, relative links and local images. Search filenames and note contents, star favorites, and revisit recent notes. |
| **Collections** | Filter by folders, YAML tags, inline `#tags`, or favorites. Exclude folders and tags and preview matches before applying. |
| **Appearance** | Preview either widget live. Pick a preset or custom colors, background opacity, text sizes, spacing, and visible controls. |
| **Editing** | Write with autosave and local drafts, detect external edits, and use trash, daily notes, and creation templates. |

## Get started

1. [Download the APK](https://github.com/SlamTGK/MDNotesWidget/releases/latest) and install it on **Android 12 or later**.
2. Open the app and choose a folder. For Obsidian, choose the root of your vault. Wait for indexing and tap **Apply**.
3. Add **MD Notes Widget** from your launcher's widget picker. Tap the widget title or the app's settings icon to change the shared settings.

Use **Rescan files** after changing files outside the app. Periodic refresh uses one shared catalog for all widgets. Refreshing a pinned widget reloads the same note; unpin it before switching.

<details>
<summary><strong>More about filters, refresh and storage</strong></summary>

- Folder exclusions include subfolders. Dot-prefixed folders are skipped. Tags support AND/OR; `work` includes `work/project`, but not `workshop`.
- On This Day finds notes from the same date in past years, regardless of user filters. It uses YAML `created` / `date` or `YYYY-MM-DD` in the filename and skips modification time.
- Background updates use WorkManager, with approximate intervals of 15 minutes or longer. Android may defer work to save battery. Quiet hours do not prevent manual refresh.
- Widgets show previews of up to 2,000 / 4,000 characters. Tap the text to open the complete note.
- External edits preserve the local draft. **Discard unsaved edits** does not undo completed autosaves.
- Restoring from trash puts the note back in its original subfolder within the same vault, or into the selected root for older trash entries and a different vault. Restore does not overwrite existing files.
- Clearing app data or uninstalling removes its local drafts and trash. Read-only folders support viewing; editing requires write access.

</details>

## Build

Use JDK 17, Android SDK Platform 36, and Build Tools 36.0.0. Set `ANDROID_HOME` or `sdk.dir` in `local.properties`.

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

On Windows, use `.\gradlew.bat` with the same tasks. The APK is at `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions checks branches and tags. The verified public APK is uploaded separately. To opt in to the signed build and publishing job for a tag, use **Run workflow → Publish signed APK** with repository signing secrets configured. For local signed builds, set `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`, then run `assembleRelease`.

Made by [@slamtgk](https://t.me/slamtgk).
