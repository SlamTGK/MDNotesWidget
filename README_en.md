# MD Notes Widget

Local Markdown notes and home-screen widgets for **Android 12+ · Kotlin · version 3.4.0**.

[Русский](README.md) · [Download APK](https://github.com/SlamTGK/MDNotesWidget/releases/latest)

## Features

- Compact and expanded widgets with random notes, pinning, creation and manual refresh.
- **Shared app and widget settings:** open the settings icon in the viewer or tap the widget title to see grouped settings and their current values. Changes are saved with **Apply**. After folder setup, the app opens directly to your notes.
- Markdown viewer with tables, code blocks, strikethrough, task lists and links. Local images appear in a separate preview strip.
- Wiki links `[[note]]`, `[[path/note|label]]` and relative Markdown links. Ambiguous filenames are not opened arbitrarily.
- **Autosaving editor**, local recovery drafts and external-change detection. Paging is disabled while editing. Empty notes can be saved; failed writes are reported.
- Filename matches appear first, followed by text matches with excerpts. Favorites and the last 50 opened notes remain available.
- YAML and inline tags with AND/OR, exclusions, nested tags and favorites-only filtering. `work` includes `work/project`, not `workshop`.
- Searchable folder and tag selection with checkboxes and note counts. Path exclusions cover subfolders; legacy name exclusions retain their behavior. Preview matching notes before applying.
- Dot-prefixed folders are automatically excluded at every depth and omitted from folder pickers. Counts distinguish notes remaining after folder exclusions from matches against the other filters.
- **App trash:** a local copy is saved before deletion. Restore from the viewer menu into the original subfolder when using the same vault, or into the selected root for older trash entries or a different vault. Existing files are never overwritten.
- Daily notes named `YYYY-MM-DD`, a configurable creation subfolder and templates using `{{date}}` / `{{title}}`.
- On this day: past years only, ignoring tags, favorites and user folder exclusions. Date priority: YAML `created`, then `date`, then YYYY-MM-DD in the filename. Modification time is never used; undated notes are skipped. Service folders are always excluded.
- Live preview of both widgets, presets and custom colors, background opacity, text sizes, spacing and optional elements. Widget tags come from the note.

## Setup

1. Install the APK from Releases.
2. Open the app or add a home-screen widget, then select a folder using Android’s system picker.
3. Wait for scanning, adjust your selection and tap **Apply**. Read-only folders can be viewed; editing requires write access.
4. For Obsidian, select the **vault root** and optionally enter its name. Nested vault locations are supported.

Use “Rescan files” after changing files externally. The periodic task refreshes one shared catalog for all widgets. The index rereads changed files and files without reliable metadata.

## Behavior and limits

- Background updates use **WorkManager**, at approximate intervals of 15 minutes or longer. Doze and battery restrictions can delay updates. Quiet hours apply only to automatic refresh.
- Xiaomi/HyperOS devices may require autostart and unrestricted battery access.
- Widgets show text **previews**, up to 2000/4000 characters. Open the viewer for the complete note. The expanded widget is not a scrolling editor.
- Refreshing a pinned widget reloads the same note. Unpin before switching. If the note stops matching the filters, the widget selects another.
- Autosave writes the actual file. “Discard unsaved edits” removes a draft and reloads the saved file; it does not undo completed autosaves.
- External edits preserve the local draft instead of overwriting the changed file. If the app detects an interrupted write, you can explicitly recover from the draft. SAF does not offer universal cross-app transactional writes.
- Trash and drafts live in app data. Uninstalling or clearing app data removes them. They are not a replacement for vault backups.
- Common YAML tag forms are supported: inline arrays, single values and block lists. Advanced YAML and all Obsidian extensions are not supported. Tags inside code blocks are ignored.

## Build and verify

Install **JDK 17**, Android SDK Platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` or `sdk.dir` in a local `local.properties`.

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

On Windows:

```powershell
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

The Wrapper pins Gradle 8.11.1 and verifies its distribution SHA-256. Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

For release builds, provide `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, then run `./gradlew assembleRelease`. Release builds never fall back to a debug key.

CI runs tests, Android Lint and a debug build on pushes/PRs. Tags matching `v*` publish a signed release after checks pass. Repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## Architecture

- `EditorViewModel`: URI-bound editing session and save queue.
- `NoteRepository`: writes, conflicts, drafts and trash.
- `MarkdownFileScanner`, `NoteMetadata`, `SettingsCatalog`: SAF scanning and a shared incremental index.
- `WidgetUpdateCoordinator` / `WidgetUpdateWorker`: one periodic job and independent manual widget updates.
- `AtomicJsonStore`: atomic local JSON persistence; list mutations are serialized.
- Markwon rendering and Material 3 UI.

Regression unit tests in `app/src/test/` cover metadata, filters, shared-settings migration, settings drafts and atomic storage. Device release checks should include editor/settings rotation and backgrounding, revoked SAF access, read-only providers, both widget sizes, reboot, Doze and trash restoration.

Made by [@slamtgk](https://t.me/slamtgk).
