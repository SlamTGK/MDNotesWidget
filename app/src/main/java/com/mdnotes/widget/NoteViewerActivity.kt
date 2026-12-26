package com.mdnotes.widget

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import io.noties.markwon.Markwon
import io.noties.markwon.LinkResolver
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class NoteViewerActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_NOTE_URI = "extra_note_uri"
        const val EXTRA_WIDGET_ID = "viewer_widget_id"
    }

    private lateinit var viewPager: ViewPager2
    private lateinit var toolbar: MaterialToolbar
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var searchPanel: View
    private lateinit var searchEdit: EditText
    private lateinit var searchRecycler: RecyclerView
    private lateinit var searchProgress: View
    private lateinit var searchEmpty: TextView
    private lateinit var fabEdit: FloatingActionButton
    private lateinit var viewerEmpty: TextView
    private lateinit var viewerAction: View
    private lateinit var viewerProgress: View
    private val pages = mutableListOf<MarkdownFileScanner.NoteContent>()
    private val editor by lazy { ViewModelProvider(this)[EditorViewModel::class.java] }
    private val repository by lazy { NoteRepository(this) }
    private val settings by lazy {
        val id = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManagerId.INVALID)
        if (id == AppWidgetManagerId.INVALID) applicationContext else PreferencesManager.widgetContext(this, id)
    }
    private var isEditing = false
    private var isSearching = false
    private enum class Mode { RANDOM, NOTE, ANNIVERSARY }
    private var mode = Mode.RANDOM
    private data class Location(val mode: Mode, val uri: String?, val pages: List<String>, val scroll: Int, val query: String?)
    private val backStack = ArrayDeque<Location>()
    private var pendingScroll = 0
    private var pendingScrollUri: String? = null
    private var pendingCursor = -1
    private var lastRecorded: Uri? = null
    private var hasMore = true
    private var createDraft: (() -> Bundle)? = null
    private var pendingCreateDraft: Bundle? = null
    private var appliedFilters: Map<String, *> = emptyMap<String, Any>()
    private var loading = false
    private var searchJob: Job? = null
    private var pagesJob: Job? = null
    private var navigationPending = false
    private var loadGeneration = 0
    private val adapter = NotePagerAdapter()
    private val thumbnails = object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }
    private val markwon by lazy {
        Markwon.builder(this)
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TablePlugin.create(this))
            .usePlugin(TaskListPlugin.create(this))
            .usePlugin(object : io.noties.markwon.AbstractMarkwonPlugin() {
                override fun configureConfiguration(builder: io.noties.markwon.MarkwonConfiguration.Builder) {
                    builder.linkResolver(LinkResolver { _, link -> openLink(current()?.uri, link) })
                }
            }).build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_note_viewer)
        toolbar = findViewById(R.id.toolbar)
        viewPager = findViewById(R.id.viewpager_notes)
        bottomNav = findViewById(R.id.bottom_nav)
        searchPanel = findViewById(R.id.search_panel)
        searchEdit = findViewById(R.id.search_edit)
        searchRecycler = findViewById(R.id.search_recycler)
        searchProgress = findViewById(R.id.search_progress)
        searchEmpty = findViewById(R.id.search_empty)
        fabEdit = findViewById(R.id.fab_edit)
        appliedFilters = currentFilters()
        viewerEmpty = findViewById(R.id.viewer_empty)
        viewerAction = findViewById(R.id.viewer_empty_action)
        viewerProgress = findViewById(R.id.viewer_progress)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        toolbar.setNavigationOnClickListener { back() }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                back()
            }
        })
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_discard -> discardEdits()
                R.id.action_recover -> confirmRecovery()
                else -> leaveEditor {
                    when (item.itemId) {
                        R.id.action_favorite -> toggleFavorite()
                        R.id.action_share -> current()?.let { note ->
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, note.title)
                                putExtra(Intent.EXTRA_TEXT, note.rawContent)
                            }, getString(R.string.share_note)))
                        }
                        R.id.action_open_obsidian -> current()?.let {
                            lifecycleScope.launch {
                                val opened = withContext(Dispatchers.IO) { FileOpener.tryOpenWithObsidian(settings, it.uri) }
                                if (!opened) toast(R.string.obsidian_open_failed)
                            }
                        }
                        R.id.action_open_external -> current()?.let { FileOpener.openWithSystemChooser(this, it.uri) }
                        R.id.action_create_note -> createDialog(false)
                        R.id.action_daily_note -> createDialog(true)
                        R.id.action_trash -> showTrash()
                        R.id.action_delete -> confirmDelete()
                        R.id.action_settings -> openSettings()
                        R.id.action_anniversary -> {
                            rememberLocation()
                            showSearch(false)
                            showOnThisDay()
                        }
                        R.id.action_shuffle -> showRandom()
                    }
                }
            }
            true
        }
        viewPager.adapter = adapter
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                refreshTitle()
                recordCurrent()
                if (mode == Mode.RANDOM && position >= pages.size - 2 && hasMore) loadMore()
            }
        })
        searchRecycler.layoutManager = LinearLayoutManager(this)
        searchEdit.doAfterTextChanged { search(it?.toString().orEmpty()) }
        bottomNav.setOnItemSelectedListener { item ->
            if (navigationPending || isEditing) return@setOnItemSelectedListener false
            when (item.itemId) {
                R.id.nav_search -> {
                    showSearch(true)
                    true
                }
                R.id.nav_random -> {
                    if (isSearching) showSearch(false)
                    else if (mode != Mode.RANDOM) showRandom()
                    true
                }
                R.id.nav_history, R.id.nav_favorites -> {
                    val target = if (item.itemId == R.id.nav_history) HistoryActivity::class.java else FavoritesActivity::class.java
                    startActivity(Intent(this, target)
                        .putExtra(EXTRA_WIDGET_ID, intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManagerId.INVALID)))
                    false
                }
                else -> false
            }
        }
        fabEdit.setOnClickListener { if (isEditing) leaveEditor {} else startEditing() }
        lifecycleScope.launch { editor.status.collect { refreshTitle() } }
        lifecycleScope.launch { editor.error.collect { refreshTitle() } }
        val restored = savedInstanceState?.getBundle("location")?.let(::readLocation)
        savedInstanceState?.getParcelableArrayList<Bundle>("locations")?.map(::readLocation)?.let(backStack::addAll)
        pendingCursor = savedInstanceState?.getInt("cursor", -1) ?: -1
        pendingCreateDraft = savedInstanceState?.getBundle("create")
        if (restored != null) restoreLocation(restored, restoreEditor = savedInstanceState?.getBoolean("editing") == true)
        else {
            val initial = intent.getStringExtra(EXTRA_NOTE_URI)
            if (initial != null) loadNote(Uri.parse(initial), restoreEditor = true) else loadMore()
        }
        pendingCreateDraft?.let { createDialog(it.getBoolean("daily")) }
            ?: if (savedInstanceState == null && intent.getBooleanExtra("action_create", false)) createDialog(false) else Unit
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBundle("location", saveLocation(location()))
        outState.putParcelableArrayList("locations", ArrayList(backStack.map(::saveLocation)))
        outState.putBoolean("editing", isEditing)
        outState.putInt("cursor", pageHolder()?.edit?.selectionStart ?: pendingCursor)
        outState.putBundle("create", createDraft?.invoke())
        super.onSaveInstanceState(outState)
    }

    override fun onPause() { super.onPause(); if (isEditing) editor.flush() }

    override fun onResume() {
        super.onResume()
        val next = currentFilters()
        if (next != appliedFilters && !isEditing) {
            appliedFilters = next
            mode = Mode.RANDOM
            hasMore = true
            loadMore(reset = true)
            if (isSearching) search(searchEdit.text.toString())
        }
        refreshTitle(updateFavorite = true)
    }

    private fun currentFilters() =
        PreferencesManager.settings(applicationContext).filterKeys { it in SettingsApplyViewModel.FILTERS }

    private fun current() = pages.getOrNull(viewPager.currentItem)
    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun openSettings() = startActivity(Intent(this, MainActivity::class.java))

    private fun pageHolder(): NotePagerAdapter.Holder? =
        (viewPager.getChildAt(0) as? RecyclerView)?.findViewHolderForAdapterPosition(viewPager.currentItem) as? NotePagerAdapter.Holder

    private fun location(): Location {
        val index = viewPager.currentItem
        val nearby = pages.subList((index - 3).coerceIn(0, pages.size), (index + 4).coerceAtMost(pages.size))
        return Location(mode, current()?.uri?.toString(), nearby.map { it.uri.toString() },
            pageHolder()?.itemView?.scrollY ?: 0, searchEdit.text.toString().takeIf { isSearching })
    }

    private fun rememberLocation() {
        if (backStack.size >= 12) backStack.removeFirst()
        backStack.addLast(location())
    }

    private fun saveLocation(location: Location) = Bundle().apply {
        putString("mode", location.mode.name)
        putString("uri", location.uri)
        putStringArrayList("pages", ArrayList(location.pages))
        putInt("scroll", location.scroll)
        putString("query", location.query)
    }

    private fun readLocation(bundle: Bundle) = Location(Mode.valueOf(bundle.getString("mode", Mode.RANDOM.name)),
        bundle.getString("uri"), bundle.getStringArrayList("pages").orEmpty(), bundle.getInt("scroll"), bundle.getString("query"))

    private fun restoreLocation(location: Location, restoreEditor: Boolean = false) {
        mode = location.mode
        pendingScroll = location.scroll
        pendingScrollUri = location.uri
        if (location.pages.isNotEmpty()) {
            loadPages(mode, location.uri, restoreEditor) {
                location.pages.mapNotNull { value ->
                    ensureActive()
                    MarkdownFileScanner.readNoteContent(settings, Uri.parse(value))
                }
            }
        } else if (mode == Mode.ANNIVERSARY) showOnThisDay() else loadMore()
        if (location.query != null && !restoreEditor) {
            showSearch(true, focus = false)
            searchEdit.setText(location.query)
        }
    }

    private fun back() = leaveEditor {
        if (isSearching) showSearch(false)
        else if (backStack.isNotEmpty()) restoreLocation(backStack.removeLast())
        else if (mode == Mode.ANNIVERSARY) showRandom() else finish()
    }

    private fun confirmRecovery() {
        AlertDialog.Builder(this).setMessage(R.string.edit_interrupted)
            .setPositiveButton(R.string.edit_recover) { _, _ -> leaveEditor(recover = true) {} }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun startEditing() {
        val note = current() ?: return
        if (navigationPending) return
        cancelPageLoad()
        navigationPending = true
        viewPager.isUserInputEnabled = false
        lifecycleScope.launch {
            try {
                val writable = withContext(Dispatchers.IO) { DocumentFile.fromSingleUri(this@NoteViewerActivity, note.uri)?.canWrite() == true }
                if (!writable) { toast(R.string.read_only_note); return@launch }
                editor.open(note.uri.toString(), note.rawContent)
                isEditing = true
                viewPager.isUserInputEnabled = false
                fabEdit.setImageResource(R.drawable.ic_done)
                fabEdit.contentDescription = getString(R.string.finish_editing)
                bottomNav.visibility = View.GONE
                setEditorButtonMargin(16)
                adapter.notifyItemChanged(viewPager.currentItem)
                refreshTitle()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { toast(R.string.error_saving_note) }
            finally {
                navigationPending = false
                viewPager.isUserInputEnabled = !isEditing
                setEditorEnabled(true)
                updateViewerState()
            }
        }
    }

    private fun leaveEditor(recover: Boolean = false, action: () -> Unit) {
        if (navigationPending) return
        if (!isEditing) { action(); return }
        navigationPending = true
        setEditorEnabled(false)
        lifecycleScope.launch {
            try {
            if (editor.save(recover)) {
                val session = editor.session.value
                val pos = pages.indexOfFirst { it.uri.toString() == session?.uri }
                if (pos >= 0 && session != null) {
                    val updated = withContext(Dispatchers.IO) { MarkdownFileScanner.readNoteContent(applicationContext, Uri.parse(session.uri)) }
                    if (updated != null) pages[pos] = updated
                }
                editor.close()
                finishEditing()
                if (pos >= 0) adapter.notifyItemChanged(pos)
                refreshTitle()
                action()
            }
            } finally { navigationPending = false; setEditorEnabled(true) }
        }
    }

    private fun discardEdits() {
        if (!isEditing || navigationPending || editor.error.value is NoteRepository.InterruptedWrite) return
        AlertDialog.Builder(this).setMessage(R.string.discard_confirm)
            .setPositiveButton(R.string.discard_edits) { _, _ -> lifecycleScope.launch {
                navigationPending = true
                try {
                    val pos = viewPager.currentItem
                    val uri = current()?.uri
                    if (!editor.discard()) return@launch
                    finishEditing()
                    if (uri != null) {
                        val latest = withContext(Dispatchers.IO) { MarkdownFileScanner.readNoteContent(settings, uri) }
                        if (latest != null && pages.getOrNull(pos)?.uri == uri) pages[pos] = latest
                        if (pos in pages.indices) adapter.notifyItemChanged(pos)
                    }
                    refreshTitle()
                } finally { navigationPending = false }
            } }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun finishEditing() {
        isEditing = false
        viewPager.isUserInputEnabled = true
        bottomNav.visibility = View.VISIBLE
        fabEdit.setImageResource(R.drawable.ic_edit)
        fabEdit.contentDescription = getString(R.string.edit_note)
        setEditorButtonMargin(72)
        val ime = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        ime.hideSoftInputFromWindow(viewPager.windowToken, 0)
    }

    private fun setEditorButtonMargin(bottom: Int) {
        val params = fabEdit.layoutParams as ViewGroup.MarginLayoutParams
        params.bottomMargin = dp(bottom)
        fabEdit.layoutParams = params
    }

    private fun setEditorEnabled(enabled: Boolean) {
        pageHolder()?.edit?.isEnabled = enabled
        fabEdit.isEnabled = enabled
    }

    private fun refreshTitle(updateFavorite: Boolean = false) {
        val note = current()
        toolbar.setTitle(when {
            isEditing -> R.string.editor_title
            isSearching -> R.string.search_notes
            mode == Mode.ANNIVERSARY -> R.string.on_this_day
            else -> R.string.notes_tab
        })
        val error = editor.error.value
        val status = when {
            error is NoteRepository.InterruptedWrite -> R.string.edit_interrupted_status
            error is NoteRepository.Conflict -> R.string.edit_conflict
            error != null -> R.string.error_saving_note
            else -> when (editor.status.value) {
                EditorViewModel.Status.SAVED -> R.string.edit_saved
                EditorViewModel.Status.PENDING -> R.string.edit_pending
                EditorViewModel.Status.DRAFT -> R.string.edit_draft_saved
                EditorViewModel.Status.SAVING -> R.string.edit_saving
                EditorViewModel.Status.FAILED -> R.string.error_saving_note
            }
        }
        val editorStatus = findViewById<TextView>(R.id.editor_status)
        editorStatus.visibility = if (isEditing) View.VISIBLE else View.GONE
        if (isEditing) editorStatus.setText(status)
        toolbar.menu.findItem(R.id.action_discard)?.isVisible = isEditing && error !is NoteRepository.InterruptedWrite
        toolbar.menu.findItem(R.id.action_recover)?.isVisible = isEditing && error is NoteRepository.InterruptedWrite
        for (action in listOf(R.id.action_favorite, R.id.action_share, R.id.action_open_obsidian, R.id.action_open_external, R.id.action_delete)) {
            toolbar.menu.findItem(action)?.isVisible = note != null && !isSearching && !isEditing
        }
        for (action in listOf(R.id.action_settings, R.id.action_anniversary, R.id.action_shuffle, R.id.action_create_note,
            R.id.action_daily_note, R.id.action_trash)) {
            toolbar.menu.findItem(action)?.isVisible = !isEditing
        }
        fabEdit.visibility = if (note != null && !isSearching && !loading) View.VISIBLE else View.GONE
        if (!updateFavorite || note == null) return
        lifecycleScope.launch {
            val favorite = withContext(Dispatchers.IO) { runCatching { PreferencesManager.isFavorite(applicationContext, note.uri.toString()) }.getOrDefault(false) }
            if (current()?.uri == note.uri) toolbar.menu.findItem(R.id.action_favorite)?.apply {
                setIcon(if (favorite) R.drawable.ic_star_filled else R.drawable.ic_star)
                setTitle(if (favorite) R.string.remove_from_favorites else R.string.add_to_favorites)
            }
        }
    }

    private fun recordCurrent() {
        val note = current() ?: return
        if (lastRecorded == note.uri || isSearching) return
        lastRecorded = note.uri
        val random = mode == Mode.RANDOM
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                PreferencesManager.addToNoteHistory(applicationContext, note.uri.toString())
                if (random) PreferencesManager.addToRecentlyShown(applicationContext, note.uri.toString())
            }.onFailure { android.util.Log.w("NoteViewer", "History update failed", it) }
        }
        refreshTitle(updateFavorite = true)
    }

    private fun toggleFavorite() {
        val note = current() ?: return
        lifecycleScope.launch {
            try {
            val added = withContext(Dispatchers.IO) { PreferencesManager.toggleFavorite(applicationContext, note.uri.toString()) }
            toast(if (added) R.string.added_to_favorites else R.string.removed_from_favorites)
            refreshTitle(updateFavorite = true)
            WidgetUpdateCoordinator.noteChanged(applicationContext, note.uri.toString())
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { toast(R.string.storage_error) }
        }
    }

    private fun showSearch(show: Boolean, focus: Boolean = true) {
        isSearching = show
        searchPanel.visibility = if (show) View.VISIBLE else View.GONE
        viewPager.visibility = if (show) View.GONE else View.VISIBLE
        val menu = bottomNav.menu.findItem(if (show) R.id.nav_search else R.id.nav_random)
        menu.isChecked = true
        if (show && focus) {
            searchEdit.requestFocus()
            searchEdit.post { getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(searchEdit, 0) }
        } else if (!show) {
            searchJob?.cancel()
            if (searchEdit.text.isNotEmpty()) searchEdit.setText("")
            searchEdit.clearFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(searchEdit.windowToken, 0)
        }
        updateViewerState()
    }

    private fun search(input: String) {
        val query = input.trim()
        searchJob?.cancel()
        searchRecycler.adapter = null
        searchEmpty.setText(if (query.length < 2) R.string.search_type_more else R.string.no_results)
        searchEmpty.visibility = if (query.length < 2) View.VISIBLE else View.GONE
        searchProgress.visibility = if (query.length >= 2) View.VISIBLE else View.GONE
        if (query.length < 2) return
        val rows = mutableListOf<NoteRow>()
        val results = NoteListAdapter(rows, { row ->
            rememberLocation()
            showSearch(false)
            loadNote(row.uri)
        }, query)
        searchRecycler.adapter = results
        searchJob = lifecycleScope.launch {
            delay(300)
            try {
                NoteSearch.find(applicationContext, settings, query) { found ->
                    withContext(Dispatchers.Main) {
                        val start = rows.size
                        rows.addAll(found)
                        results.notifyItemRangeInserted(start, found.size)
                    }
                }
                searchEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                searchEmpty.setText(if (e is SecurityException) R.string.saf_permission_lost else R.string.error_opening_file)
                searchEmpty.visibility = View.VISIBLE
            } finally { if (searchRecycler.adapter === results) searchProgress.visibility = View.GONE }
        }
    }

    private fun cancelPageLoad() {
        loadGeneration++
        pagesJob?.cancel()
        loading = false
    }

    private var emptyMessage = R.string.no_matching_notes

    private fun updateViewerState() {
        viewPager.visibility = if (!isSearching && pages.isNotEmpty()) View.VISIBLE else View.GONE
        findViewById<View>(R.id.viewer_placeholder).visibility = if (!isSearching && pages.isEmpty()) View.VISIBLE else View.GONE
        viewerProgress.visibility = if (!isSearching && loading && pages.isEmpty()) View.VISIBLE else View.GONE
        val empty = !isSearching && !loading && pages.isEmpty()
        viewerEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        viewerEmpty.setText(emptyMessage)
        viewerAction.visibility = if (empty && mode != Mode.ANNIVERSARY) View.VISIBLE else View.GONE
        (viewerAction as TextView).setText(if (emptyMessage == R.string.error_opening_file) R.string.retry_action else R.string.settings)
        viewerAction.setOnClickListener { if (emptyMessage == R.string.error_opening_file) showRandom(refresh = true) else openSettings() }
        refreshTitle()
    }

    private fun loadNote(uri: Uri, restoreEditor: Boolean = false) =
        loadPages(Mode.NOTE, uri.toString(), restoreEditor) { listOf(MarkdownFileScanner.openNoteContent(settings, uri)) }

    private fun showRandom(refresh: Boolean = false) {
        showSearch(false)
        if (mode == Mode.RANDOM && viewPager.currentItem + 1 < pages.size) {
            viewPager.currentItem++
            return
        }
        val reset = mode != Mode.RANDOM || refresh
        mode = Mode.RANDOM
        hasMore = true
        loadMore(advance = true, reset = reset, refresh = refresh)
    }

    private fun loadMore(advance: Boolean = false, reset: Boolean = false, refresh: Boolean = false) {
        if ((!reset && loading) || mode != Mode.RANDOM || isEditing) return
        val folder = PreferencesManager.getFolderUri(settings)
        if (folder == null) {
            cancelPageLoad()
            pages.clear()
            adapter.notifyDataSetChanged()
            emptyMessage = R.string.no_folder_selected
            updateViewerState()
            return
        }
        val existing = if (reset) emptySet() else pages.mapTo(hashSetOf()) { it.uri.toString() }
        val current = current()?.uri?.toString()
        loadPages(Mode.RANDOM, append = !reset, advance = advance) {
            val catalog = SettingsCatalog.load(applicationContext, folder, refresh) { ensureActive() }
            val matches = catalog.random(settings, 3, existing).filter { (!advance || it.uri != current || existing.isEmpty()) }
                .filter { advance || it.uri !in existing }
            if (catalog.notes.isEmpty()) emptyMessage = R.string.no_notes_found
            matches.mapNotNull { entry ->
                ensureActive()
                try { MarkdownFileScanner.openNoteContent(settings, Uri.parse(entry.uri), entry) }
                catch (_: java.io.FileNotFoundException) { null }
            }
        }
    }

    private fun showOnThisDay() = loadPages(Mode.ANNIVERSARY) {
        val today = LocalDate.now()
        val folder = PreferencesManager.getFolderUri(settings) ?: return@loadPages emptyList()
        val source = PreferencesManager.getOption(settings, "date_source", "auto")
        SettingsCatalog.load(applicationContext, folder) { ensureActive() }.notes.mapNotNull { entry ->
            ensureActive()
            val date = entry.date(source) ?: return@mapNotNull null
            if (date.year >= today.year || date.month != today.month || date.dayOfMonth != today.dayOfMonth) return@mapNotNull null
            try { MarkdownFileScanner.openNoteContent(settings, Uri.parse(entry.uri), entry) }
            catch (_: java.io.FileNotFoundException) { null }
        }
    }

    private fun loadPages(target: Mode, selected: String? = null, restoreEditor: Boolean = false,
        append: Boolean = false, advance: Boolean = false,
        read: suspend kotlinx.coroutines.CoroutineScope.() -> List<MarkdownFileScanner.NoteContent>) {
        cancelPageLoad()
        val generation = loadGeneration
        mode = target
        if (!append) {
            pages.clear()
            adapter.notifyDataSetChanged()
        }
        loading = true
        emptyMessage = when (target) {
            Mode.NOTE -> R.string.error_opening_file
            Mode.ANNIVERSARY -> R.string.no_on_this_day
            Mode.RANDOM -> R.string.no_matching_notes
        }
        updateViewerState()
        pagesJob = lifecycleScope.launch {
            try {
                val notes = withContext(Dispatchers.IO, read)
                val previous = pages.size
                pages.addAll(notes)
                if (append) adapter.notifyItemRangeInserted(previous, notes.size)
                else adapter.notifyDataSetChanged()
                val position = if (append) {
                    if (advance && notes.isNotEmpty()) previous else viewPager.currentItem
                } else notes.indexOfFirst { it.uri.toString() == selected }.coerceAtLeast(0)
                if (pages.isNotEmpty()) viewPager.setCurrentItem(position, false)
                if (target == Mode.RANDOM) {
                    hasMore = notes.isNotEmpty()
                    if (pages.size > 24 && viewPager.currentItem > 8) {
                        val remove = minOf(pages.size - 24, viewPager.currentItem - 4)
                        val retained = viewPager.currentItem - remove
                        pages.subList(0, remove).clear()
                        adapter.notifyItemRangeRemoved(0, remove)
                        viewPager.setCurrentItem(retained, false)
                    }
                }
                recordCurrent()
                val uri = current()?.uri?.toString()
                if (restoreEditor && uri != null && (editor.session.value?.uri == uri || repository.draft(uri) != null)) {
                    startEditing()
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                emptyMessage = if (e is SecurityException) R.string.saf_permission_lost else R.string.error_opening_file
                if (pages.isNotEmpty()) toast(emptyMessage)
            } finally {
                if (generation == loadGeneration) {
                    loading = false
                    updateViewerState()
                    if (mode == Mode.RANDOM && pages.size == 1 && hasMore && !isSearching) {
                        viewPager.post { if (generation == loadGeneration && pages.size == 1) loadMore() }
                    }
                }
            }
        }
    }

    private fun confirmDelete() {
        val note = current() ?: return
        val uri = note.uri
        AlertDialog.Builder(this).setTitle(R.string.delete_note).setMessage(R.string.delete_note_confirm)
            .setPositiveButton(R.string.delete) { _, _ -> lifecycleScope.launch {
                try {
                    repository.trash(uri)
                    cancelPageLoad()
                    pages.removeAll { it.uri == uri }
                    adapter.notifyDataSetChanged()
                    toast(R.string.note_deleted)
                    if (pages.isEmpty()) showRandom() else {
                        viewPager.setCurrentItem(viewPager.currentItem.coerceAtMost(pages.lastIndex), false)
                        updateViewerState()
                        recordCurrent()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) { toast(R.string.error_deleting_file) }
            } }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showTrash() {
        lifecycleScope.launch {
            val entries = repository.trashEntries()
            if (entries.isEmpty()) { toast(R.string.trash_empty); return@launch }
            AlertDialog.Builder(this@NoteViewerActivity).setTitle(R.string.restore_note)
                .setItems(entries.map { entry ->
                    if (entry.time > 0) "${entry.path}\n${MarkdownFileScanner.dateFormat.get()!!.format(java.util.Date(entry.time))}" else entry.path
                }.toTypedArray()) { _, index -> lifecycleScope.launch {
                    val folder = PreferencesManager.getFolderUri(settings) ?: return@launch
                    try {
                        val uri = repository.restore(entries[index].id, folder)
                        rememberLocation()
                        showSearch(false)
                        loadNote(uri)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: NoteRepository.NameConflict) { toast(R.string.note_name_exists) }
                    catch (_: Exception) { toast(R.string.restore_failed) }
                } }.show()
        }
    }

    private fun createDialog(daily: Boolean) {
        val folder = PreferencesManager.getFolderUri(settings) ?: run { toast(R.string.no_folder_selected); return }
        val today = LocalDate.now().toString()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), dp(8)) }
        val name = EditText(this).apply { setHint(R.string.note_name_hint); setSingleLine(); if (daily) setText(today) }
        val body = EditText(this).apply {
            setHint(R.string.note_body_hint); minLines = 4; gravity = android.view.Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(PreferencesManager.getOption(settings, "note_template").replace("{{date}}", today))
        }
        box.addView(name); box.addView(body)
        val dialog = AlertDialog.Builder(this).setTitle(if (daily) R.string.daily_note else R.string.create_note)
            .setView(box).setPositiveButton(R.string.create_note, null).setNegativeButton(android.R.string.cancel, null).create()
        val restored = pendingCreateDraft?.takeIf { it.getBoolean("daily") == daily }
        if (restored != null) {
            pendingCreateDraft = null
            name.setText(restored.getString("name"))
            body.setText(restored.getString("body"))
        }
        createDraft = { Bundle().apply { putBoolean("daily", daily); putString("name", name.text.toString()); putString("body", body.text.toString()) } }
        dialog.setOnDismissListener { createDraft = null }
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            if (title.isBlank() || title.contains('/') || title.contains('\\') || title == "." || title == "..") {
                name.error = getString(R.string.invalid_note_name); return@setOnClickListener
            }
            val text = body.text.toString().replace("{{title}}", title)
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.isEnabled = false
            name.isEnabled = false
            body.isEnabled = false
            dialog.setCancelable(false)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            lifecycleScope.launch {
                try {
                    val uri = repository.create(folder, PreferencesManager.getOption(settings, "notes_subfolder"), title, text)
                    dialog.dismiss()
                    rememberLocation()
                    showSearch(false)
                    loadNote(uri)
                    toast(R.string.note_created)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: NoteRepository.NameConflict) { name.error = getString(R.string.note_name_exists) }
                catch (_: Exception) { toast(R.string.error_creating_note) }
                finally {
                    confirm.isEnabled = true
                    name.isEnabled = true
                    body.isEnabled = true
                    dialog.setCancelable(true)
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                }
            }
        } }
        dialog.show()
    }

    private fun openLink(from: Uri?, link: String) = leaveEditor {
        val uri = Uri.parse(link)
        if (uri.scheme == "http" || uri.scheme == "https" || uri.scheme == "mailto") {
            try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (e: Exception) { toast(R.string.error_opening_file) }
        } else lifecycleScope.launch {
            val wiki = uri.scheme == "note"
            val target = if (wiki) {
                val encoded = link.removePrefix("note:")
                Uri.encode(Uri.decode(encoded).substringBefore('#'), "/")
            } else link
            try {
                val destination = withContext(Dispatchers.IO) { MarkdownFileScanner.resolveLink(settings, from, target, true, wiki) }
                if (current()?.uri != from) return@launch
                if (destination != null) {
                    rememberLocation()
                    loadNote(destination)
                } else toast(R.string.link_not_found)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { toast(R.string.link_not_found) }
        }
    }

    private inner class NotePagerAdapter : RecyclerView.Adapter<NotePagerAdapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.tv_note_title)
            val meta: TextView = view.findViewById(R.id.tv_note_meta)
            val content: TextView = view.findViewById<TextView>(R.id.tv_note_content).apply {
                // Selectable TextViews already have a movement method, so Markwon doesn't install one.
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
            }
            val edit: EditText = view.findViewById(R.id.edit_note_content)
            val images: LinearLayout = view.findViewById(R.id.image_container)
            val imageScroll: View = view.findViewById(R.id.image_scroll)
            var boundUri: Uri? = null
            var binding = false
            var job: Job? = null
            init { edit.doAfterTextChanged {
                if (!binding && isEditing && editor.session.value?.uri == boundUri.toString()) editor.edit(it.toString())
            } }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_note_page, parent, false))
        override fun getItemCount() = pages.size
        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.job?.cancel()
            val note = pages[position]
            holder.boundUri = note.uri
            holder.title.text = note.title
            holder.meta.text = listOf(note.folderName, if (note.lastModified > 0) MarkdownFileScanner.dateFormat.get()!!.format(java.util.Date(note.lastModified)) else "")
                .filter { it.isNotBlank() }.joinToString(" • ")
            val editing = isEditing && editor.session.value?.uri == note.uri.toString()
            holder.binding = true
            holder.edit.setText(if (editing) editor.session.value?.text else "")
            holder.binding = false
            holder.edit.visibility = if (editing) View.VISIBLE else View.GONE
            holder.edit.isEnabled = !navigationPending
            holder.content.visibility = if (editing) View.GONE else View.VISIBLE
            holder.images.removeAllViews()
            holder.imageScroll.visibility = View.GONE
            if (editing) {
                holder.edit.requestFocus()
                holder.edit.setSelection(if (pendingCursor < 0) holder.edit.length() else pendingCursor.coerceIn(0, holder.edit.length()))
                pendingCursor = -1
                return
            }
            holder.job = lifecycleScope.launch {
                val rendered = withContext(Dispatchers.Default) {
                    val markdown = MarkdownFileScanner.body(note.rawContent)
                        .replace(Regex("!\\[\\[[^]]+]]"), "")
                        .replace(Regex("\\[\\[([^]|]+)(?:\\|([^]]+))?]]")) {
                            val label = it.groupValues[2].ifEmpty { it.groupValues[1] }
                            "[$label](note:${Uri.encode(it.groupValues[1])})"
                        }
                    markwon.toMarkdown(markdown)
                }
                if (holder.boundUri != note.uri) return@launch
                markwon.setParsedMarkdown(holder.content, rendered)
                if (note.uri.toString() == pendingScrollUri && pendingScroll > 0) {
                    val scroll = pendingScroll
                    pendingScroll = 0
                    holder.itemView.post { if (holder.boundUri == note.uri) holder.itemView.scrollTo(0, scroll) }
                }
                val folder = PreferencesManager.getFolderUri(settings) ?: return@launch
                for (ref in note.imageRefs.take(5)) {
                    val bitmap = withContext(Dispatchers.IO) { findImage(folder, note.uri, ref) } ?: continue
                    if (holder.boundUri != note.uri) return@launch
                    holder.images.addView(ImageView(this@NoteViewerActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(200), dp(150)).apply { marginEnd = dp(8) }
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageBitmap(bitmap)
                    })
                    holder.imageScroll.visibility = View.VISIBLE
                }
            }
        }
        override fun onViewRecycled(holder: Holder) { holder.job?.cancel(); holder.boundUri = null; holder.images.removeAllViews() }
    }

    private fun findImage(folder: Uri, note: Uri, ref: String): android.graphics.Bitmap? {
        val uri = SettingsCatalog.load(settings, folder).resolve(note, ref, markdown = false, wiki = true) ?: return null
        val modified = DocumentFile.fromSingleUri(this, uri)?.lastModified() ?: 0
        val key = "$uri:$modified"
        if (modified > 0) thumbnails.get(key)?.let { return it }
        return MarkdownFileScanner.loadBitmapDownsampled(this, uri)?.also { if (modified > 0) thumbnails.put(key, it) }
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private object AppWidgetManagerId { const val INVALID = android.appwidget.AppWidgetManager.INVALID_APPWIDGET_ID }
}
