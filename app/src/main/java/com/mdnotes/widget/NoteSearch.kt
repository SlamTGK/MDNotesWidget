package com.mdnotes.widget

import android.content.Context
import android.net.Uri
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class NoteRow(val uri: Uri, val title: String, val preview: String, val folder: String) {
    constructor(entry: SettingsCatalog.Entry, preview: String = entry.preview) : this(
        Uri.parse(entry.uri), entry.name.replace(Regex("(?i)\\.md$"), ""), preview,
        entry.path.substringBeforeLast('/', "")
    )
}

internal object NoteSearch {
    suspend fun find(context: Context, settings: Context, query: String, deliver: suspend (List<NoteRow>) -> Unit) {
        withContext(Dispatchers.IO) {
            val folder = PreferencesManager.getFolderUri(settings) ?: return@withContext
            val entries = SettingsCatalog.load(context, folder) { ensureActive() }.available(settings)
            val names = entries.filter { it.name.contains(query, ignoreCase = true) }
            if (names.isNotEmpty()) deliver(names.map { NoteRow(it) })
            val nameHits = names.mapTo(hashSetOf(), SettingsCatalog.Entry::uri)
            val batch = mutableListOf<NoteRow>()
            for (entry in entries) {
                ensureActive()
                if (entry.uri in nameHits) continue
                val snippet = try {
                    context.contentResolver.openInputStream(Uri.parse(entry.uri))?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        val buffer = CharArray(8192)
                        var tail = ""
                        var result: String? = null
                        while (true) {
                            ensureActive()
                            val count = reader.read(buffer)
                            if (count < 0) break
                            val text = tail + String(buffer, 0, count)
                            val hit = text.indexOf(query, ignoreCase = true)
                            if (hit >= 0) {
                                result = snippet(text, hit, query.length)
                                break
                            }
                            tail = text.takeLast(query.length + 45)
                        }
                        result
                    }
                } catch (_: FileNotFoundException) { null }
                if (snippet != null) batch.add(NoteRow(entry, snippet))
                if (batch.size >= 20) {
                    deliver(batch.toList())
                    batch.clear()
                }
            }
            if (batch.isNotEmpty()) deliver(batch.toList())
        }
    }

    internal fun snippet(text: String, hit: Int, length: Int): String {
        val start = (hit - 45).coerceAtLeast(0)
        val end = (hit + length + 75).coerceAtMost(text.length)
        return (if (start > 0) "…" else "") + text.substring(start, end).replace(Regex("\\s+"), " ").trim() +
            if (end < text.length) "…" else ""
    }
}
