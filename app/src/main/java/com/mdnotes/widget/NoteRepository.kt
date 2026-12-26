package com.mdnotes.widget

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class NoteRepository(context: Context) {
    private val app = context.applicationContext
    companion object { private val writes = Mutex() }

    class Conflict : IOException("Note changed outside the editor")
    class InterruptedWrite : IOException("A previous write did not complete")
    class NameConflict : IOException("A note with this name already exists")
    data class TrashEntry(val id: String, val name: String, val path: String, val time: Long)

    private fun draftFile(uri: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(app.filesDir, "drafts/$key.json")
    }

    private fun writeMarker(uri: String) = File(draftFile(uri).path + ".write")

    suspend fun draft(uri: String): EditorSession? = withContext(Dispatchers.IO) {
        AtomicJsonStore.read(draftFile(uri))?.let {
            val json = JSONObject(it)
            EditorSession(uri, json.getString("original"), json.getString("text"))
        }
    }

    suspend fun keepDraft(session: EditorSession) = withContext(Dispatchers.IO) {
        AtomicJsonStore.write(draftFile(session.uri), JSONObject()
            .put("original", session.original).put("text", session.text).toString())
    }

    private suspend fun deleteDraft(uri: String) = withContext(Dispatchers.IO) {
        synchronized(AtomicJsonStore) { android.util.AtomicFile(draftFile(uri)).delete() }
    }

    suspend fun finishUnchanged(session: EditorSession) = withContext(Dispatchers.IO) {
        if (AtomicJsonStore.read(writeMarker(session.uri)) != null) save(session) else deleteDraft(session.uri)
    }

    suspend fun discardDraft(uri: String) = withContext(Dispatchers.IO) {
        writes.withLock {
            val marker = writeMarker(uri)
            AtomicJsonStore.read(marker)?.let { stored ->
                val pending = JSONObject(stored)
                val current = MarkdownFileScanner.openRawContent(app, Uri.parse(uri))
                val target = pending.getString("target")
                if (current != pending.getString("original") && current != target && target.startsWith(current.removeSuffix("\uFFFD")))
                    throw InterruptedWrite()
                synchronized(AtomicJsonStore) { android.util.AtomicFile(marker).delete() }
            }
            deleteDraft(uri)
        }
    }

    suspend fun save(session: EditorSession, recover: Boolean = false): String = withContext(Dispatchers.IO) {
        writes.withLock {
            val uri = Uri.parse(session.uri)
            keepDraft(session)
            val marker = writeMarker(session.uri)
            val current = MarkdownFileScanner.openRawContent(app, uri)
            val previousWrite = AtomicJsonStore.read(marker)?.let(::JSONObject)
            if (current != session.original && current != session.text) {
                val matchesInterruptedWrite = previousWrite != null && previousWrite.optString("original") == session.original &&
                    previousWrite.optString("target").startsWith(current.removeSuffix("\uFFFD"))
                if (!matchesInterruptedWrite) throw Conflict()
                if (!recover) throw InterruptedWrite()
            }
            withContext(NonCancellable) {
                if (current != session.text) {
                    AtomicJsonStore.write(marker, JSONObject().put("original", session.original)
                        .put("target", session.text).toString())
                    writeVerified(uri, session.text)
                }
                synchronized(AtomicJsonStore) { android.util.AtomicFile(marker).delete() }
                deleteDraft(session.uri)
                updateCatalog(uri, session.text)
                WidgetUpdateCoordinator.noteChanged(app, session.uri)
                session.text
            }
        }
    }

    private fun writeVerified(uri: Uri, text: String) {
        val stream = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        if (MarkdownFileScanner.openRawContent(app, uri) != text) throw IOException("Write verification failed")
    }

    private fun updateCatalog(uri: Uri, raw: String?, path: String? = null) {
        runCatching { SettingsCatalog.update(app, uri, raw, path) }
            .onFailure { android.util.Log.w("NoteRepository", "Catalog update failed", it) }
    }

    suspend fun create(folder: Uri, relative: String, name: String, text: String): Uri = withContext(Dispatchers.IO) {
        writes.withLock {
            val filename = if (name.endsWith(".md", true)) name else "$name.md"
            val path = listOf(relative.trim('/'), filename).filter(String::isNotEmpty).joinToString("/")
            withContext(NonCancellable) { createFile(folder, path, text) }
        }
    }

    private fun createFile(folderUri: Uri, path: String, text: String): Uri {
        var destination = DocumentFile.fromTreeUri(app, folderUri) ?: throw IOException("Missing folder")
        val parts = path.split('/')
        require(parts.all { it.isNotBlank() && it != "." && it != ".." && !it.contains('\\') })
        for (part in parts.dropLast(1)) {
            destination = destination.findFile(part)?.takeIf { it.isDirectory }
                ?: destination.createDirectory(part) ?: throw IOException("Cannot open destination")
        }
        val name = parts.last()
        if (destination.findFile(name) != null) throw NameConflict()
        val file = destination.createFile("text/markdown", name) ?: throw IOException("Cannot create note")
        try {
            writeVerified(file.uri, text)
        } catch (e: Exception) {
            runCatching { file.delete() }
            throw e
        }
        if (folderUri == PreferencesManager.getFolderUri(app)) {
            val actualName = runCatching { file.name }.getOrNull() ?: name
            updateCatalog(file.uri, text, parts.dropLast(1).plus(actualName).joinToString("/"))
            runCatching { WidgetUpdateCoordinator.refreshAll(app) }
        }
        return file.uri
    }

    suspend fun trash(uri: Uri): String = withContext(Dispatchers.IO) {
        writes.withLock {
            val note = MarkdownFileScanner.openNoteContent(app, uri)
            val folder = PreferencesManager.getFolderUri(app)
            val path = folder?.let {
                runCatching { SettingsCatalog.load(app, it).byUri[uri.toString()]?.path ?: MarkdownFileScanner.relativePath(it, uri) }.getOrNull()
            }
            val id = java.util.UUID.randomUUID().toString()
            val json = JSONObject().put("uri", uri.toString()).put("name", note.fileName)
                .put("text", note.rawContent).put("time", System.currentTimeMillis())
                .put("path", path ?: note.fileName).put("folder", folder?.toString().orEmpty())
            AtomicJsonStore.write(File(app.filesDir, "trash/$id.json"), json.toString())
            withContext(NonCancellable) {
                if (DocumentFile.fromSingleUri(app, uri)?.delete() != true) {
                    File(app.filesDir, "trash/$id.json").delete()
                    throw IOException("Cannot delete note")
                }
                deleteDraft(uri.toString())
                PreferencesManager.removeNoteReferences(app, uri.toString())
                updateCatalog(uri, null)
                runCatching { WidgetUpdateCoordinator.refreshAll(app) }
                id
            }
        }
    }

    suspend fun trashEntries(): List<TrashEntry> = withContext(Dispatchers.IO) {
        File(app.filesDir, "trash").listFiles()?.filter { it.extension == "json" }
            ?.sortedByDescending { it.lastModified() }?.mapNotNull { file ->
                runCatching {
                    val json = JSONObject(AtomicJsonStore.read(file) ?: throw IOException("Missing trash entry"))
                    val name = json.getString("name")
                    TrashEntry(file.nameWithoutExtension, name, json.optString("path", name), json.optLong("time"))
                }.getOrNull()
            } ?: emptyList()
    }

    /** Restore the original path within its tree, or the selected root for legacy entries. */
    suspend fun restore(id: String, folderUri: Uri): Uri = withContext(Dispatchers.IO) {
        writes.withLock {
            val entry = File(app.filesDir, "trash/$id.json")
            val json = JSONObject(AtomicJsonStore.read(entry) ?: throw IOException("Missing trash entry"))
            val name = json.getString("name")
            val path = if (json.optString("folder") == folderUri.toString()) json.optString("path", name) else name
            withContext(NonCancellable) {
                val file = createFile(folderUri, path, json.getString("text"))
                entry.delete()
                file
            }
        }
    }
}
