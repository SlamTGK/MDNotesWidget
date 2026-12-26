package com.mdnotes.widget

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CatalogRepositoryTest {
    private lateinit var context: Context
    private lateinit var provider: TestTree
    private val folder = Uri.parse("content://test.notes/tree/root")
    private val note = DocumentsContract.buildDocumentUriUsingTree(folder, "note")

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        provider = TestTree(File(context.cacheDir, "note.md").apply { writeText("Initial #one") })
        provider.attachInfo(context, android.content.pm.ProviderInfo().apply {
            authority = "test.notes"
            exported = true
        })
        ShadowContentResolver.registerProviderInternal("test.notes", provider)
        PreferencesManager.setFolderUri(context, folder)
    }

    @Test fun `refresh reuses unchanged content and reloads only changed entries`() {
        val first = SettingsCatalog.load(context, folder)
        assertEquals(setOf("one"), first.notes.single().tags)
        assertEquals(1, provider.reads)
        assertSame(first, SettingsCatalog.load(context, folder))
        assertEquals(1, provider.queries)
        SettingsCatalog.load(context, folder, refresh = true)
        assertEquals(1, provider.reads)
        provider.file.writeText("---\ncreated: 2024-01-12\n---\nChanged #two")
        provider.modified++
        val updated = SettingsCatalog.load(context, folder, refresh = true)
        assertEquals(2, provider.reads)
        assertEquals(setOf("two"), updated.notes.single().tags)
        assertEquals("2024-01-12", updated.notes.single().date("auto").toString())
        assertEquals(note, updated.resolve(null, "note.md", markdown = true, wiki = false))
    }

    @Test fun `failed write leaves the draft and partial content needs explicit recovery`() = runBlocking<Unit> {
        val repository = NoteRepository(context)
        val original = provider.file.readText()
        val session = EditorSession(note.toString(), original, "Partially written")
        provider.failWrite = true
        try {
            repository.save(session)
            fail("Expected write failure")
        } catch (_: IOException) { }
        assertEquals(session, repository.draft(note.toString()))
        assertEquals("Part", provider.file.readText())
        try {
            repository.discardDraft(note.toString())
            fail("Expected to keep the recovery copy")
        } catch (_: NoteRepository.InterruptedWrite) { }
        try {
            repository.save(session)
            fail("Expected interrupted-write status")
        } catch (_: NoteRepository.InterruptedWrite) { }
        provider.failWrite = false
        repository.save(session, recover = true)
        assertEquals(session.text, provider.file.readText())
        assertNull(repository.draft(note.toString()))
    }

    @Test fun `empty text saves and external changes are not overwritten`() = runBlocking<Unit> {
        val repository = NoteRepository(context)
        val original = provider.file.readText()
        repository.save(EditorSession(note.toString(), original, ""))
        assertEquals("", provider.file.readText())
        provider.file.writeText("Edited outside")
        try {
            repository.save(EditorSession(note.toString(), "", "Local changes"), recover = true)
            fail("Expected external conflict")
        } catch (_: NoteRepository.Conflict) { }
        assertEquals("Edited outside", provider.file.readText())
    }

    private class TestTree(val file: File) : ContentProvider() {
        var modified = 10L
        var queries = 0
        var reads = 0
        var failWrite = false

        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
            sortOrder: String?): Cursor {
            queries++
            val columns = projection?.map { it }.orEmpty().toTypedArray()
            return MatrixCursor(columns).apply {
                addRow(columns.map {
                    when (it) {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID -> "note"
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME -> "note.md"
                        DocumentsContract.Document.COLUMN_MIME_TYPE -> "text/markdown"
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> modified
                        DocumentsContract.Document.COLUMN_SIZE -> file.length()
                        else -> null
                    }
                })
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (mode == "r") reads++
            if (mode != "r" && failWrite) {
                file.writeText("Part")
                throw FileNotFoundException("Provider stopped before completing the write")
            }
            return ParcelFileDescriptor.open(file,
                if (mode == "r") ParcelFileDescriptor.MODE_READ_ONLY
                else ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        }

        override fun getType(uri: Uri) = "text/markdown"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
