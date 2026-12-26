package com.mdnotes.widget

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Code
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.Image
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.parser.Parser

object MarkdownFileScanner {
    private const val TAG = "MDFileScanner"
    private val parser = Parser.builder().build()
    val dateFormat = object : ThreadLocal<java.text.SimpleDateFormat>() {
        override fun initialValue() = java.text.SimpleDateFormat("d MMMM yyyy", java.util.Locale.getDefault())
    }

    internal data class Document(val uri: Uri, val path: String, val modified: Long, val size: Long)
    internal data class Tree(val documents: List<Document>, val folders: List<String>)

    internal fun scanFolder(context: Context, folderUri: Uri, checkCancelled: () -> Unit): Tree {
        val documents = mutableListOf<Document>()
        val folders = linkedSetOf<String>()
        val pending = java.util.ArrayDeque<Pair<String, String>>()
        val visited = mutableSetOf<String>()
        try {
            pending.add(DocumentsContract.getTreeDocumentId(folderUri) to "")
            while (pending.isNotEmpty()) {
                checkCancelled()
                val (parent, parentPath) = pending.removeFirst()
                if (!visited.add(parent)) continue
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(folderUri, parent)
                val cursor = context.contentResolver.query(children, arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_SIZE
                ), null, null, null) ?: throw java.io.IOException("Cannot enumerate folder")
                cursor.use {
                    val documentId = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val displayName = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeType = it.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modified = it.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    val size = it.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    while (it.moveToNext()) {
                        checkCancelled()
                        val id = it.getString(documentId) ?: continue
                        val name = it.getString(displayName) ?: continue
                        val path = if (parentPath.isEmpty()) name else "$parentPath/$name"
                        if (it.getString(mimeType) == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!FolderRules.excludes(path, PreferencesManager.SYSTEM_BLACKLIST)) {
                                folders.add(path); pending.add(id to path)
                            }
                        } else {
                            documents.add(Document(DocumentsContract.buildDocumentUriUsingTree(folderUri, id),
                                path, if (modified >= 0 && !it.isNull(modified)) it.getLong(modified) else 0,
                                if (size >= 0 && !it.isNull(size)) it.getLong(size) else -1))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is SecurityException || e is java.util.concurrent.CancellationException) throw e
            Log.w(TAG, "Fast SAF scan failed; using DocumentFile fallback", e)
            documents.clear()
            folders.clear()
            visited.clear()
            fun visit(directory: DocumentFile, prefix: String) {
                checkCancelled()
                if (!visited.add(directory.uri.toString())) return
                directory.listFiles().forEach { file ->
                    checkCancelled()
                    val name = file.name ?: return@forEach
                    val path = if (prefix.isBlank()) name else "$prefix/$name"
                    when {
                        file.isDirectory && !FolderRules.excludes(path, PreferencesManager.SYSTEM_BLACKLIST) -> {
                            folders.add(path); visit(file, path)
                        }
                        file.isFile -> {
                            val note = name.endsWith(".md", true)
                            documents.add(Document(file.uri, path, if (note) file.lastModified() else 0,
                                if (note) file.length() else -1))
                        }
                    }
                }
            }
            val root = DocumentFile.fromTreeUri(context, folderUri) ?: throw e
            if (!root.exists() || !root.canRead()) throw java.io.IOException("Cannot read notes folder", e)
            visit(root, "")
        }
        return Tree(documents, folders.sorted())
    }

    fun openRawContent(context: Context, fileUri: Uri): String =
        context.contentResolver.openInputStream(fileUri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw java.io.IOException("Cannot read note")

    fun readRawContent(context: Context, fileUri: Uri): String? = try {
        openRawContent(context, fileUri)
    } catch (e: Exception) { Log.w(TAG, "Cannot read $fileUri", e); null }

    fun readNoteContent(context: Context, fileUri: Uri): NoteContent? = try {
        openNoteContent(context, fileUri)
    } catch (e: Exception) { Log.w(TAG, "Cannot read metadata $fileUri", e); null }

    fun openNoteContent(context: Context, uri: Uri, entry: SettingsCatalog.Entry? = null): NoteContent {
        val file = if (entry == null) DocumentFile.fromSingleUri(context, uri) else null
        val raw = openRawContent(context, uri)
        val name = entry?.name ?: file?.name ?: throw java.io.FileNotFoundException(uri.toString())
        val folder = PreferencesManager.getFolderUri(context)
        val documentId = DocumentsContract.getDocumentId(uri)
        val path = entry?.path ?: folder?.let { relativePath(it, uri) } ?: documentId.substringAfter(':')
        return NoteContent(name.replace(Regex("(?i)\\.md$"), ""), stripMarkdown(raw), raw, name,
            uri, entry?.modified ?: file?.lastModified() ?: 0, path.substringBeforeLast('/', ""),
            extractImageReferences(raw))
    }

    fun relativePath(folder: Uri, note: Uri): String? {
        if (folder.authority != note.authority) return null
        val root = DocumentsContract.getTreeDocumentId(folder)
        val document = DocumentsContract.getDocumentId(note)
        val prefix = if (root.endsWith(':')) root else "$root/"
        return document.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
    }

    fun body(raw: String): String = raw.replace(NoteMetadata.frontmatter, "")

    fun stripMarkdown(text: String): String {
        val out = StringBuilder()
        parser.parse(body(text).replace(Regex("!\\[\\[[^]]+]]"), "")
            .replace(Regex("\\[\\[([^]|]+)(?:\\|([^]]+))?]]")) { it.groupValues[2].ifEmpty { it.groupValues[1] } })
            .accept(object : AbstractVisitor() {
                override fun visit(text: Text) { out.append(text.literal) }
                override fun visit(code: Code) { out.append(code.literal) }
                override fun visit(block: FencedCodeBlock) { out.append(block.literal).append('\n') }
                override fun visit(image: Image) { /* Widget previews omit images. */ }
                override fun visit(lineBreak: SoftLineBreak) { out.append('\n') }
                override fun visit(lineBreak: HardLineBreak) { out.append('\n') }
                override fun visit(paragraph: Paragraph) { visitChildren(paragraph); out.append("\n\n") }
                override fun visit(heading: Heading) { visitChildren(heading); out.append('\n') }
            })
        return out.toString().trim()
    }

    private fun extractImageReferences(raw: String): List<String> = buildList {
        Regex("!\\[[^]]*]\\(([^)]+)\\)").findAll(body(raw)).forEach {
            val path = it.groupValues[1].trim().substringBefore(" \"").removeSurrounding("<", ">")
            if (!path.contains("://")) add(path)
        }
        Regex("!\\[\\[([^]]+)]]").findAll(body(raw)).forEach { add(it.groupValues[1].substringBefore('|').trim()) }
    }.distinct()

    fun loadBitmapDownsampled(context: Context, uri: Uri, maxWidth: Int = 600, maxHeight: Int = 450): android.graphics.Bitmap? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        options.inSampleSize = 1
        while (options.outWidth / options.inSampleSize > maxWidth * 2 || options.outHeight / options.inSampleSize > maxHeight * 2) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    } catch (e: Exception) { null }

    fun resolveLink(context: Context, from: Uri?, reference: String, markdown: Boolean, wiki: Boolean = false): Uri? {
        val folder = PreferencesManager.getFolderUri(context) ?: return null
        return SettingsCatalog.load(context, folder).resolve(from, reference, markdown, wiki)
    }

    internal fun resolvePath(index: Map<String, String>, notePath: String?, namedPaths: Map<String, List<String>>,
        reference: String, markdown: Boolean, wiki: Boolean): Uri? {
        val ref = Uri.decode(reference.substringBefore('#')).trim()
        if (ref.isEmpty()) return null
        fun normalize(value: String): String? {
            val stack = mutableListOf<String>()
            for (part in value.split('/')) when (part) {
                "", "." -> Unit
                ".." -> if (stack.isEmpty()) return null else stack.removeAt(stack.lastIndex)
                else -> stack.add(part)
            }
            return stack.joinToString("/")
        }
        val filename = if (markdown && !ref.endsWith(".md", true)) "$ref.md" else ref
        val parent = notePath?.substringBeforeLast('/', "").orEmpty()
        val relative = normalize(if (parent.isBlank()) filename else "$parent/$filename")
        val rooted = normalize(filename)
        val candidates = when {
            filename.startsWith('/') -> listOf(rooted)
            wiki && '/' in filename -> listOf(rooted, relative)
            else -> listOf(relative, rooted)
        }
        for (path in candidates) index[path]?.let { return Uri.parse(it) }
        if ('/' in filename) return null
        return namedPaths[filename.lowercase()]?.singleOrNull()?.let { Uri.parse(index.getValue(it)) }
    }

    data class NoteContent(val title: String, val content: String, val rawContent: String = "", val fileName: String,
        val uri: Uri, val lastModified: Long, val folderName: String, val imageRefs: List<String> = emptyList())
}
