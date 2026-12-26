package com.mdnotes.widget

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDate

/** One snapshot per tree. User filters never change the files included in the index. */
data class SettingsCatalog(val folder: Uri, val folders: List<String>, val notes: List<Entry>,
    val paths: Map<String, String> = notes.associate { it.path to it.uri }) {
    data class Entry(val uri: String, val path: String, val tags: Set<String>, val modified: Long = 0,
        val size: Long = -1, val yamlDate: LocalDate? = null, val fileDate: LocalDate? = null,
        val preview: String = "") {
        val name get() = path.substringAfterLast('/')
        fun date(source: String) = when (source) {
            "yaml" -> yamlDate
            "filename" -> fileDate
            else -> yamlDate ?: fileDate
        }
    }

    data class Selection(val total: Int, val available: Int, val matches: List<Entry>) {
        val excludedByFolders: Int get() = total - available
        val uris by lazy { matches.mapTo(hashSetOf(), Entry::uri) }
    }

    val byUri by lazy { notes.associateBy(Entry::uri) }
    private val pathByUri by lazy { paths.entries.associate { it.value to it.key } }
    private val namedPaths by lazy { paths.keys.groupBy { it.substringAfterLast('/').lowercase() } }
    private val visible by lazy { notes.filterNot { FolderRules.isHidden(it.path.substringBeforeLast('/', "")) } }
    val folderCounts by lazy {
        buildMap {
            for (entry in visible) {
                var parent = entry.path.substringBeforeLast('/', "")
                while (parent.isNotEmpty()) {
                    put(parent, (get(parent) ?: 0) + 1)
                    parent = parent.substringBeforeLast('/', "")
                }
            }
        }
    }

    fun available(context: Context): List<Entry> {
        val rules = PreferencesManager.getFolderBlacklist(context)
        return visible.filterNot { FolderRules.excludes(it.path.substringBeforeLast('/', ""), rules) }
    }

    internal data class Filters(val rules: List<String>, val included: List<String>, val excluded: List<String>,
        val all: Boolean, val favorites: Set<String>?) {
        constructor(context: Context) : this(
            PreferencesManager.getFolderBlacklist(context), PreferencesManager.getTagList(context),
            PreferencesManager.getExcludedTags(context), PreferencesManager.getTagLogic(context) == PreferencesManager.TAG_LOGIC_AND,
            if (PreferencesManager.getOption(context, "favorites_only") == "true") PreferencesManager.getFavorites(context).toSet() else null
        )
    }

    private var lastSelection: Pair<Filters, Selection>? = null

    @Synchronized
    internal fun selection(filters: Filters): Selection {
        lastSelection?.takeIf { it.first == filters }?.let { return it.second }
        val available = visible.filterNot { FolderRules.excludes(it.path.substringBeforeLast('/', ""), filters.rules) }
        val matches = available.filter {
            (filters.favorites == null || it.uri in filters.favorites) &&
                NoteMetadata.matches(it.tags, filters.included, filters.excluded, filters.all)
        }
        return Selection(visible.size, available.size, matches).also { lastSelection = filters to it }
    }

    fun selection(context: Context) = selection(Filters(context))
    fun matching(context: Context): List<Entry> = selection(context).matches

    fun random(context: Context, count: Int, exclude: Set<String> = emptySet()): List<Entry> {
        val selected = selection(context)
        val matches = selected.matches
        if (matches.isEmpty() || count <= 0) return emptyList()
        val different = matches.size - exclude.count { it in selected.uris }
        val excluded = if (different == 0) emptySet() else exclude
        val wanted = minOf(count, if (different == 0) matches.size else different)
        val recent = runCatching { PreferencesManager.getRecentlyShown(context) }.getOrDefault(emptyList())
            .filter { it in selected.uris && it !in excluded }
            .take((matches.size - excluded.count { it in selected.uris } - wanted).coerceAtLeast(0)).toSet()
        val chosen = linkedMapOf<String, Entry>()
        repeat(wanted * 8) {
            val entry = matches.random()
            if (entry.uri !in excluded && entry.uri !in recent) chosen[entry.uri] = entry
            if (chosen.size == wanted) return chosen.values.toList()
        }
        val remaining = matches.filter { it.uri !in excluded && it.uri !in chosen }
        val fresh = remaining.filter { it.uri !in recent }.shuffled()
        return chosen.values + (fresh + remaining.filter { it.uri in recent }.shuffled()).take(wanted - chosen.size)
    }

    fun resolve(from: Uri?, reference: String, markdown: Boolean, wiki: Boolean): Uri? =
        MarkdownFileScanner.resolvePath(paths, pathByUri[from?.toString()], namedPaths, reference, markdown, wiki)

    companion object {
        @Volatile private var snapshots: Map<File, SettingsCatalog> = emptyMap()

        private fun file(context: Context, folder: Uri): File {
            val name = java.security.MessageDigest.getInstance("SHA-256").digest(folder.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
            return File(context.filesDir, "catalogs/$name.json")
        }

        fun load(context: Context, folder: Uri, refresh: Boolean = false, checkCancelled: () -> Unit = {}): SettingsCatalog {
            val file = file(context, folder)
            if (!refresh) snapshots[file]?.let { return it }
            return loadOrRefresh(context, folder, file, refresh, checkCancelled)
        }

        @Synchronized
        private fun loadOrRefresh(context: Context, folder: Uri, file: File, refresh: Boolean,
            checkCancelled: () -> Unit): SettingsCatalog {
            checkCancelled()
            val previous = snapshots[file] ?: runCatching { read(file, folder) }.getOrNull()
            if (!refresh && previous != null) return remember(file, previous)
            val tree = MarkdownFileScanner.scanFolder(context, folder, checkCancelled)
            val notes = tree.documents.filter { it.path.endsWith(".md", true) }.mapNotNull { doc ->
                checkCancelled()
                val uri = doc.uri.toString()
                val old = previous?.byUri?.get(uri)
                if (doc.modified > 0 && doc.size >= 0 && old?.modified == doc.modified && old.size == doc.size) {
                    return@mapNotNull if (old.path == doc.path) old else old.copy(
                        path = doc.path, fileDate = NoteMetadata.date("", doc.path.substringAfterLast('/'), "filename", 0))
                }
                try {
                    entry(uri, doc.path, MarkdownFileScanner.openRawContent(context, doc.uri), doc.modified, doc.size)
                } catch (_: FileNotFoundException) { null }
            }.sortedBy { it.path.lowercase() }
            checkCancelled()
            val paths = tree.documents.associate { it.path to it.uri.toString() }
            val refreshed = SettingsCatalog(folder, tree.folders, notes, paths)
            if (refreshed == previous) return remember(file, previous)
            return persist(file, refreshed).also {
                removeLegacyCaches(context)
            }
        }

        @Synchronized
        fun update(context: Context, uri: Uri, raw: String?, relativePath: String? = null) {
            val folder = PreferencesManager.getFolderUri(context) ?: return
            val file = file(context, folder)
            val current = snapshots[file] ?: runCatching { read(file, folder) }.getOrNull() ?: return
            val value = uri.toString()
            val previous = current.byUri[value]
            val path = relativePath ?: previous?.path ?: return
            val entries = current.notes.filterNot { it.uri == value || it.path == path }
            val paths = current.paths.toMutableMap().apply { if (raw == null) remove(path) else put(path, value) }
            val folders = current.folders.toMutableSet()
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                folders.add(parent)
                parent = parent.substringBeforeLast('/', "")
            }
            val next = current.copy(folders = folders.sorted(), paths = paths,
                notes = if (raw == null || FolderRules.isHidden(path.substringBeforeLast('/', ""))) entries
                else (entries + entry(value, path, raw)).sortedBy { it.path.lowercase() })
            remember(file, next)
            persist(file, next)
        }

        private fun entry(uri: String, path: String, raw: String, modified: Long = 0, size: Long = -1) =
            Entry(uri, path, NoteMetadata.tags(raw), modified, size, NoteMetadata.date(raw, "", "yaml", 0),
                NoteMetadata.date("", path.substringAfterLast('/'), "filename", 0),
                MarkdownFileScanner.stripMarkdown(raw.take(4096)).take(180))

        private fun remember(file: File, catalog: SettingsCatalog): SettingsCatalog {
            snapshots = snapshots.entries.lastOrNull { it.key != file }?.let { mapOf(it.key to it.value, file to catalog) }
                ?: mapOf(file to catalog)
            return catalog
        }

        private fun persist(file: File, catalog: SettingsCatalog): SettingsCatalog {
            val notes = JSONArray()
            catalog.notes.forEach {
                notes.put(JSONArray(listOf(it.uri, it.path, JSONArray(it.tags.toList()), it.modified, it.size,
                    it.yamlDate?.toString().orEmpty(), it.fileDate?.toString().orEmpty(), it.preview)))
            }
            AtomicJsonStore.write(file, JSONObject().put("folders", JSONArray(catalog.folders))
                .put("paths", JSONObject(catalog.paths)).put("notes", notes).toString())
            return remember(file, catalog)
        }

        private fun removeLegacyCaches(context: Context) {
            val root = File(context.filesDir, "indexes")
            val names = setOf("files.json", "paths.json", "folders.json", "tags.json")
            root.listFiles()?.filter { it.isDirectory }?.forEach { directory ->
                names.forEach { name -> android.util.AtomicFile(File(directory, name)).delete() }
                directory.delete()
            }
            root.delete()
        }

        private fun read(file: File, folder: Uri): SettingsCatalog? {
            val stored = AtomicJsonStore.read(file) ?: return null
            val json = JSONObject(stored)
            val paths = json.getJSONObject("paths")
            val notes = json.getJSONArray("notes")
            val folders = json.getJSONArray("folders")
            return SettingsCatalog(folder, (0 until folders.length()).map(folders::getString),
                (0 until notes.length()).map { index ->
                    val row = notes.getJSONArray(index)
                    val tags = row.getJSONArray(2)
                    Entry(row.getString(0), row.getString(1), (0 until tags.length()).map(tags::getString).toSet(),
                        row.getLong(3), row.getLong(4), row.getString(5).takeIf(String::isNotEmpty)?.let(LocalDate::parse),
                        row.getString(6).takeIf(String::isNotEmpty)?.let(LocalDate::parse), row.getString(7))
                }, paths.keys().asSequence().associateWith(paths::getString))
        }
    }
}
