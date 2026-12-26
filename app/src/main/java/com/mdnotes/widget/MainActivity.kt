package com.mdnotes.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.slider.Slider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

class MainActivity : AppCompatActivity() {
    internal lateinit var draft: SettingsDraft
    private lateinit var sections: LinearLayout
    private lateinit var status: TextView
    private lateinit var applyButton: MaterialButton
    private lateinit var folderLabel: TextView
    private lateinit var count: TextView
    private lateinit var overviewCount: TextView
    private lateinit var destinationField: TextInputEditText
    private lateinit var toolbar: MaterialToolbar
    private lateinit var overview: LinearLayout
    private lateinit var excludedFolders: ChipGroup
    private lateinit var includeTags: ChipGroup
    private lateinit var excludeTags: ChipGroup
    private var catalog: SettingsCatalog? = null
    private var catalogJob: Job? = null
    private var selectionJob: Job? = null
    private var selection: SettingsCatalog.Selection? = null
    private var activeSection = 0
    private val pages = linkedMapOf<Int, Pair<View, TextView>>()
    private val applyModel by lazy { ViewModelProvider(this)[SettingsApplyViewModel::class.java] }
    private var applying = false
    private val configurationId get() = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: SecurityException) {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    toast(R.string.read_only_folder)
                }
                if (uri != PreferencesManager.getFolderUri(draft)) {
                    PreferencesManager.setFolderUri(draft, uri)
                    PreferencesManager.setOption(draft, "excluded_folder_paths", "[]")
                    PreferencesManager.setOption(draft, "notes_subfolder", "")
                    destinationField.setText("")
                }
                folderLabel.text = folderName(uri)
                renderFolders()
                changed()
                loadCatalog(refresh = true)
            } catch (_: SecurityException) { toast(R.string.saf_permission_lost) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_MAIN && PreferencesManager.getFolderUri(this) != null) {
            openNotes()
            finish()
            return
        }
        setResult(RESULT_CANCELED)
        draft = SettingsDraft(applicationContext, savedInstanceState?.getString("settings_draft"))
        setContentView(R.layout.activity_main)
        sections = findViewById(R.id.settings_sections)
        toolbar = findViewById(R.id.settings_toolbar)
        status = findViewById(R.id.settings_status)
        applyButton = findViewById(R.id.settings_apply)
        applyButton.setOnClickListener { applySettings() }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        toolbar.setNavigationOnClickListener { back() }
        overview = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also(sections::addView)
        val folderCard = card(overview)
        label(folderCard, getString(R.string.folder_settings), 18f)
        folderLabel = label(folderCard, folderName(PreferencesManager.getFolderUri(draft)))
        overviewCount = label(folderCard, "")
        button(folderCard, R.string.select_folder) { folderPicker.launch(PreferencesManager.getFolderUri(draft)) }
        button(folderCard, R.string.refresh_file_list) { loadCatalog(refresh = true) }
        label(overview, getString(R.string.settings_shared_help))
        label(overview, getString(R.string.notes_tab), 18f)
        buildFilters()
        buildOpening()
        buildCreation()
        buildAnniversary()
        label(overview, getString(R.string.widget_settings_title), 18f)
        buildAppearance()
        buildSchedule()
        if (configurationId == AppWidgetManager.INVALID_APPWIDGET_ID)
            button(overview, R.string.open_notes) { leave(SettingsApplyViewModel.Destination.NOTES) }
        label(overview, getString(R.string.author_credit_version, BuildConfig.VERSION_NAME), 12f)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        showSection(savedInstanceState?.getInt("settings_section") ?: 0, scroll = false)
        lifecycleScope.launch { applyModel.state.collect(::showApplyState) }
        changed()
        loadCatalog()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::draft.isInitialized) outState.putString("settings_draft", draft.serialize())
        outState.putInt("settings_section", activeSection)
        super.onSaveInstanceState(outState)
    }

    private fun openNotes() = startActivity(Intent(this, NoteViewerActivity::class.java))

    private fun back() {
        if (applying) return
        if (activeSection != 0) showSection(0) else leave(SettingsApplyViewModel.Destination.CLOSE)
    }

    private fun leave(destination: SettingsApplyViewModel.Destination) {
        if (applying) return
        if (!draft.dirty) { navigate(destination); return }
        MaterialAlertDialogBuilder(this).setTitle(R.string.settings_unsaved)
            .setMessage(R.string.settings_unsaved_help)
            .setPositiveButton(R.string.settings_apply) { _, _ -> applySettings(destination) }
            .setNegativeButton(R.string.settings_discard) { _, _ -> navigate(destination) }
            .setNeutralButton(android.R.string.cancel, null).show()
    }

    private fun buildFilters() {
        val box = section(R.string.settings_selection)
        count = label(box, getString(R.string.scanning_files), 16f)
        button(box, R.string.settings_show_matches) { showMatches() }
        label(box, getString(R.string.settings_folders_help))
        excludedFolders = ChipGroup(this).also(box::addView)
        renderFolders()
        button(box, R.string.settings_choose_folders) { chooseFolders() }

        label(box, getString(R.string.settings_include_tags), 16f)
        includeTags = ChipGroup(this).also(box::addView)
        button(box, R.string.settings_choose_tags) { chooseTags(false) }
        label(box, getString(R.string.settings_exclude_tags), 16f)
        excludeTags = ChipGroup(this).also(box::addView)
        button(box, R.string.settings_choose_tags) { chooseTags(true) }
        renderTags()
        label(box, getString(R.string.settings_tags_help), 12f)
        choices(box, R.string.tag_logic_label, listOf("or", "and"),
            listOf(getString(R.string.settings_any_tag), getString(R.string.settings_all_tags)), PreferencesManager.getTagLogic(draft)) {
            PreferencesManager.setTagLogic(draft, it); changed(filters = true)
        }
        toggle(box, R.string.favorites_only, PreferencesManager.getOption(draft, "favorites_only") == "true") {
            PreferencesManager.setOption(draft, "favorites_only", it.toString()); changed(filters = true)
        }
    }

    private fun buildAppearance() {
        val box = section(R.string.settings_appearance)
        var expanded = false
        val preview = FrameLayout(this).apply { setBackgroundColor(Color.DKGRAY) }
        val warning = TextView(this)
        fun renderPreview() {
            preview.removeAllViews()
            val views = NoteWidgetProvider.styledViews(draft, expanded, getString(R.string.preview_title),
                getString(R.string.settings_preview_body), getString(R.string.folder_settings), setOf("markdown", "ideas"),
                System.currentTimeMillis())
            preview.addView(views.apply(applicationContext, preview),
                FrameLayout.LayoutParams(-1, dp(if (expanded) 250 else 160)))
            warning.visibility = if (WidgetThemeHelper.lowContrast(draft)) View.VISIBLE else View.GONE
            warning.setText(R.string.widget_low_contrast)
        }
        fun appearanceChanged() { changed(); renderPreview() }
        choices(box, R.string.settings_preview, listOf("compact", "expanded"),
            listOf(getString(R.string.widget_compact), getString(R.string.widget_expanded)), "compact") {
            expanded = it == "expanded"; renderPreview()
        }
        box.addView(preview)
        box.addView(warning)
        val custom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        choices(box, R.string.theme_settings, listOf("default", "dark", "light", "amoled", "blue", "green", "transparent", "custom"),
            listOf(R.string.theme_default, R.string.theme_dark, R.string.widget_theme_light, R.string.widget_theme_amoled,
                R.string.widget_theme_blue, R.string.widget_theme_green, R.string.theme_transparent, R.string.theme_custom).map(::getString),
            PreferencesManager.getWidgetTheme(draft)) {
            PreferencesManager.setWidgetTheme(draft, it)
            custom.visibility = if (it == "custom") View.VISIBLE else View.GONE
            appearanceChanged()
        }
        box.addView(custom)
        custom.visibility = if (PreferencesManager.getWidgetTheme(draft) == "custom") View.VISIBLE else View.GONE
        listOf("custom_widget_bg_color" to R.string.custom_bg_color, "custom_widget_title_color" to R.string.custom_title_color,
            "custom_widget_text_color" to R.string.custom_text_color).forEach { (key, title) ->
            button(custom, title) {
                val color = when (key) {
                    "custom_widget_bg_color" -> PreferencesManager.getCustomWidgetBgColor(draft)
                    "custom_widget_title_color" -> PreferencesManager.getCustomWidgetTitleColor(draft)
                    else -> PreferencesManager.getCustomWidgetTextColor(draft)
                }
                chooseColor(color) { draft.preferences.edit().putInt(key, it).apply(); appearanceChanged() }
            }
        }
        slider(box, R.string.widget_opacity, "widget_opacity", 0, 100, WidgetThemeHelper.defaultOpacity(draft),
            R.string.widget_percent, ::appearanceChanged)
        slider(box, R.string.font_settings, "widget_body_sp", 10, 22, WidgetThemeHelper.getFontSizeSp(draft).toInt(),
            R.string.widget_sp, ::appearanceChanged)
        slider(box, R.string.widget_title_size, "widget_title_sp", 12, 24, 13, R.string.widget_sp, ::appearanceChanged)
        slider(box, R.string.widget_meta_size, "widget_meta_sp", 10, 16, 10, R.string.widget_sp, ::appearanceChanged)
        choices(box, R.string.widget_line_spacing, listOf("0", "1", "2"),
            listOf(R.string.widget_as_default, R.string.widget_spacing_compact, R.string.widget_spacing_large).map(::getString),
            PreferencesManager.getOption(draft, "widget_line_spacing", "0")) {
            PreferencesManager.setOption(draft, "widget_line_spacing", it); appearanceChanged()
        }
        choices(box, R.string.widget_padding, listOf("0", "8", "14", "18"),
            listOf(R.string.widget_as_default, R.string.widget_spacing_compact, R.string.widget_spacing_normal,
                R.string.widget_spacing_large).map(::getString), PreferencesManager.getOption(draft, "widget_padding_dp", "0")) {
            PreferencesManager.setOption(draft, "widget_padding_dp", it); appearanceChanged()
        }
        choices(box, R.string.widget_corners, listOf("0", "1", "2"),
            listOf(R.string.widget_as_default, R.string.widget_spacing_compact, R.string.widget_spacing_large).map(::getString),
            PreferencesManager.getOption(draft, "widget_radius", "0")) {
            PreferencesManager.setOption(draft, "widget_radius", it); appearanceChanged()
        }
        listOf("widget_show_folder" to R.string.widget_show_folder, "widget_show_tags" to R.string.widget_show_tags,
            "widget_show_date" to R.string.widget_show_date, "widget_show_divider" to R.string.widget_show_divider,
            "widget_show_pin" to R.string.widget_show_pin, "widget_show_create" to R.string.widget_show_create
        ).forEach { (key, title) ->
            toggle(box, title, WidgetThemeHelper.shows(draft, key, key != "widget_show_date")) {
                PreferencesManager.setOption(draft, key, it.toString()); appearanceChanged()
            }
        }
        renderPreview()
    }

    private fun buildSchedule() {
        val box = section(R.string.settings_schedule)
        val current = PreferencesManager.getIntervalMinutes(draft)
        val intervals = (listOf(-1, 15, 30, 60, 120, 360, 720, 1440) + current).distinct().sorted()
        choices(box, R.string.interval_settings, intervals.map(Int::toString), intervals.map(::intervalLabel),
            current.toString()) { PreferencesManager.setIntervalMinutes(draft, it.toInt()); changed() }
        label(box, getString(R.string.settings_schedule_help), 12f)
        val times = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        toggle(box, R.string.quiet_hours_enabled, PreferencesManager.isQuietHoursEnabled(draft)) {
            PreferencesManager.setQuietHoursEnabled(draft, it); times.visibility = if (it) View.VISIBLE else View.GONE; changed()
        }
        box.addView(times)
        times.visibility = if (PreferencesManager.isQuietHoursEnabled(draft)) View.VISIBLE else View.GONE
        listOf(true, false).forEach { start ->
            fun time() = if (start) PreferencesManager.getQuietHoursStart(draft) else PreferencesManager.getQuietHoursEnd(draft)
            val title = if (start) R.string.quiet_hours_from else R.string.quiet_hours_to
            val button = button(times, title) {}
            fun refresh() { val (h, m) = time(); button.text = "${getString(title)} %02d:%02d".format(h, m) }
            refresh()
            button.setOnClickListener {
                val (h, m) = time()
                val picker = MaterialTimePicker.Builder().setHour(h).setMinute(m).setTimeFormat(com.google.android.material.timepicker.TimeFormat.CLOCK_24H).build()
                picker.addOnPositiveButtonClickListener {
                    if (start) PreferencesManager.setQuietHoursStart(draft, picker.hour, picker.minute)
                    else PreferencesManager.setQuietHoursEnd(draft, picker.hour, picker.minute)
                    refresh(); changed()
                }
                picker.show(supportFragmentManager, "quiet_time")
            }
        }
    }

    private fun buildOpening() {
        val box = section(R.string.open_with_settings)
        val obsidian = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        choices(box, R.string.open_with_settings, listOf("viewer", "obsidian", "system"),
            listOf(R.string.built_in_viewer, R.string.obsidian, R.string.system_chooser).map(::getString), PreferencesManager.getOpenWith(draft)) {
            PreferencesManager.setOpenWith(draft, it); obsidian.visibility = if (it == "obsidian") View.VISIBLE else View.GONE; changed()
        }
        box.addView(obsidian)
        obsidian.visibility = if (PreferencesManager.getOpenWith(draft) == "obsidian") View.VISIBLE else View.GONE
        field(obsidian, R.string.settings_vault, "obsidian_vault", R.string.settings_vault_help)
    }

    private fun buildCreation() {
        val box = section(R.string.settings_creation)
        destinationField = field(box, R.string.settings_destination, "notes_subfolder", R.string.settings_destination_help)
        button(box, R.string.settings_choose_destination) {
            val data = readyCatalog() ?: return@button
            select(getString(R.string.settings_destination), listOf("" to getString(R.string.settings_root)) + data.folders.filterNot(FolderRules::isHidden).map { it to it },
                setOf(PreferencesManager.getOption(draft, "notes_subfolder")), multiple = false) {
                destinationField.setText(it.firstOrNull().orEmpty())
            }
        }
        field(box, R.string.settings_template, "note_template", R.string.settings_template_help, multiline = true)
        button(box, R.string.settings_template_preview) {
            val text = PreferencesManager.getOption(draft, "note_template")
                .replace("{{date}}", java.time.LocalDate.now().toString()).replace("{{title}}", getString(R.string.preview_title))
            MaterialAlertDialogBuilder(this).setTitle(R.string.settings_template_preview)
                .setMessage(text.ifBlank { getString(R.string.settings_empty_template) }).setPositiveButton(android.R.string.ok, null).show()
        }
    }

    private fun buildAnniversary() {
        val box = section(R.string.on_this_day)
        label(box, getString(R.string.settings_anniversary_help))
        choices(box, R.string.date_source, listOf("auto", "yaml", "filename"), resources.getStringArray(R.array.settings_creation_dates).toList(),
            PreferencesManager.getOption(draft, "date_source", "auto")) {
            PreferencesManager.setOption(draft, "date_source", it); changed()
        }
    }

    private fun loadCatalog(refresh: Boolean = false) {
        if (applying) return
        val folder = PreferencesManager.getFolderUri(draft) ?: return
        catalogJob?.cancel()
        selectionJob?.cancel()
        if (catalog?.folder != folder) catalog = null
        selection = null
        showCatalogMessage(R.string.scanning_files)
        catalogJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    SettingsCatalog.load(applicationContext, folder, refresh) { ensureActive() }
                }
                if (folder == PreferencesManager.getFolderUri(draft)) {
                    catalog = result
                    changed(filters = true)
                    if (refresh && folder == PreferencesManager.getFolderUri(applicationContext))
                        WidgetUpdateCoordinator.refreshAll(applicationContext, validate = true)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SecurityException) { showCatalogMessage(R.string.saf_permission_lost) }
            catch (_: Exception) { showCatalogMessage(R.string.settings_scan_failed) }
        }
    }

    private fun showCatalogMessage(message: Int) {
        count.setText(message)
        overviewCount.setText(message)
    }

    private fun readyCatalog(): SettingsCatalog? {
        val data = catalog
        if (data == null) toast(if (PreferencesManager.getFolderUri(draft) == null) R.string.no_folder_selected else R.string.settings_catalog_wait)
        return data
    }

    private fun selectedFolders(): List<String> {
        val paths = JSONArray(PreferencesManager.getOption(draft, "excluded_folder_paths", "[]"))
        return (0 until paths.length()).map { paths.getString(it) }.filterNot(FolderRules::isHidden)
    }

    private fun renderFolders() {
        excludedFolders.removeAllViews()
        selectedFolders().forEach { path -> chip(excludedFolders, path) {
            PreferencesManager.setOption(draft, "excluded_folder_paths", JSONArray(selectedFolders().filterNot { it == path }).toString())
            renderFolders(); changed(filters = true)
        } }
        val legacy = PreferencesManager.getFolderBlacklistRaw(draft).split(';').filter { it.isNotBlank() && !FolderRules.isHidden(it) }
        legacy.forEach { name -> chip(excludedFolders, getString(R.string.settings_legacy_folder, name)) {
            PreferencesManager.setFolderBlacklist(draft, legacy.filterNot { it == name }); renderFolders(); changed(filters = true)
        } }
    }

    private fun chooseFolders() {
        val data = readyCatalog() ?: return
        val paths = (data.folders + selectedFolders()).filterNot(FolderRules::isHidden).distinct().sorted()
        select(getString(R.string.settings_choose_folders), paths.map { path ->
            val descendants = data.folderCounts[path] ?: 0
            path to "$path ($descendants)"
        }, selectedFolders().toSet()) {
            // Child selections are redundant when their parent is excluded.
            val compact = it.filter { path -> it.none { parent -> path != parent && path.startsWith("$parent/") } }
            PreferencesManager.setOption(draft, "excluded_folder_paths", JSONArray(compact).toString())
            renderFolders(); changed(filters = true)
        }
    }

    private fun chooseTags(exclude: Boolean) {
        val data = readyCatalog() ?: return
        val selected = if (exclude) PreferencesManager.getExcludedTags(draft) else PreferencesManager.getTagList(draft)
        val counts = data.available(draft).flatMap { it.tags }.groupingBy { it }.eachCount()
        val tags = (counts.keys + selected).sorted()
        select(getString(if (exclude) R.string.settings_exclude_tags else R.string.settings_include_tags),
            tags.map { it to "#$it (${counts[it] ?: 0})" }, selected.toSet()) {
            if (exclude) PreferencesManager.setOption(draft, "excluded_tags", it.joinToString(","))
            else PreferencesManager.setTagList(draft, it.toList())
            renderTags(); changed(filters = true)
        }
    }

    private fun renderTags() {
        includeTags.removeAllViews(); excludeTags.removeAllViews()
        PreferencesManager.getTagList(draft).forEach { tag -> chip(includeTags, "#$tag") {
            PreferencesManager.setTagList(draft, PreferencesManager.getTagList(draft).filterNot { it == tag })
            renderTags(); changed(filters = true)
        } }
        PreferencesManager.getExcludedTags(draft).forEach { tag -> chip(excludeTags, "#$tag") {
            PreferencesManager.setOption(draft, "excluded_tags", PreferencesManager.getExcludedTags(draft).filterNot { it == tag }.joinToString(","))
            renderTags(); changed(filters = true)
        } }
    }

    private fun showMatches() {
        readyCatalog() ?: return
        val selection = selection ?: run { toast(R.string.settings_catalog_wait); return }
        val matches = selection.matches
        val list = ListView(this)
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, matches.map { it.path })
        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.settings_match_count, matches.size, selection.available))
            .setView(list).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun changed(filters: Boolean = false) {
        status.setText(if (draft.dirty) R.string.settings_unsaved else R.string.settings_saved)
        applyButton.isEnabled = !applying && PreferencesManager.getFolderUri(draft) != null &&
            (draft.dirty || intent.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
        if (::count.isInitialized && PreferencesManager.getFolderUri(draft) == null) showCatalogMessage(R.string.no_folder_selected)
        updateSummaries()
        val data = catalog ?: return
        if (!filters) return
        selection = null
        selectionJob?.cancel()
        val snapshot = SettingsDraft(applicationContext, draft.serialize())
        selectionJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.Default) { data.selection(snapshot) }
                selection = result
                val matches = result.matches.size
                val lines = mutableListOf(getString(R.string.settings_match_count, matches, result.available),
                    getString(R.string.settings_folder_count, result.excludedByFolders, result.total))
                val included = PreferencesManager.getTagList(draft)
                val excluded = PreferencesManager.getExcludedTags(draft)
                if (included.any { tag -> excluded.any { tag.equals(it, true) || tag.startsWith("$it/", true) } })
                    lines.add(getString(R.string.settings_conflicting_tags))
                if (matches == 0) lines.add(getString(R.string.settings_no_matches_help))
                count.text = lines.joinToString("\n")
                overviewCount.text = getString(R.string.settings_match_count, matches, result.total)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { showCatalogMessage(R.string.storage_error) }
        }
    }

    private fun applySettings(destinationAfter: SettingsApplyViewModel.Destination = SettingsApplyViewModel.Destination.STAY) {
        if (applying) return
        if (PreferencesManager.getFolderUri(draft) == null) { toast(R.string.no_folder_selected); return }
        val destination = PreferencesManager.getOption(draft, "notes_subfolder").trim()
        if (destination.startsWith('/') || destination.contains('\\') || destination.split('/').any { it == "." || it == ".." }) {
            toast(R.string.settings_bad_destination); return
        }
        PreferencesManager.setOption(draft, "notes_subfolder", destination)
        val snapshot = SettingsDraft(applicationContext, draft.serialize())
        val next = when {
            intent.action == AppWidgetManager.ACTION_APPWIDGET_CONFIGURE -> SettingsApplyViewModel.Destination.CLOSE
            intent.action == Intent.ACTION_MAIN -> SettingsApplyViewModel.Destination.NOTES
            else -> destinationAfter
        }
        applyModel.apply(snapshot, next)
        showApplyState(applyModel.state.value)
    }

    private fun showApplyState(state: SettingsApplyViewModel.State) {
        applying = state == SettingsApplyViewModel.State.Applying
        setEditingEnabled(sections, !applying)
        when (state) {
            SettingsApplyViewModel.State.Applying -> {
                applyButton.isEnabled = false
                status.setText(R.string.settings_applying)
            }
            is SettingsApplyViewModel.State.Applied -> {
                applyModel.state.value = SettingsApplyViewModel.State.Idle
                draft = SettingsDraft(applicationContext)
                if (configurationId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, configurationId))
                    WidgetUpdateCoordinator.refresh(applicationContext, configurationId, retain = true)
                }
                toast(R.string.settings_applied)
                changed()
                navigate(state.destination)
            }
            is SettingsApplyViewModel.State.Failed -> {
                applyModel.state.value = SettingsApplyViewModel.State.Idle
                changed()
                toast(if (state.permissionLost) R.string.saf_permission_lost else R.string.settings_apply_failed)
            }
            SettingsApplyViewModel.State.Idle -> Unit
        }
    }

    private fun navigate(destination: SettingsApplyViewModel.Destination) {
        if (destination == SettingsApplyViewModel.Destination.NOTES) openNotes()
        if (destination != SettingsApplyViewModel.Destination.STAY) finish()
    }

    /** Search and selection are independent, so filtering never loses checked rows. */
    private fun select(title: String, items: List<Pair<String, String>>, initial: Set<String>, multiple: Boolean = true, done: (Set<String>) -> Unit) {
        val selected = initial.toMutableSet()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), 0, dp(16), 0) }
        val search = TextInputEditText(this).apply { hint = getString(R.string.settings_search); inputType = InputType.TYPE_CLASS_TEXT }
        box.addView(search)
        val summary = label(box, "")
        val list = ListView(this).apply { choiceMode = if (multiple) ListView.CHOICE_MODE_MULTIPLE else ListView.CHOICE_MODE_SINGLE }
        box.addView(list, LinearLayout.LayoutParams(-1, dp((resources.configuration.screenHeightDp / 3).coerceIn(110, 400))))
        var visible = items
        fun refresh() {
            val query = search.text.toString().trim()
            visible = items.filter { it.second.contains(query, ignoreCase = true) }
            list.adapter = ArrayAdapter(this, if (multiple) android.R.layout.simple_list_item_multiple_choice else android.R.layout.simple_list_item_single_choice, visible.map { it.second })
            list.clearChoices()
            visible.forEachIndexed { index, pair -> list.setItemChecked(index, pair.first in selected) }
            summary.text = if (visible.isEmpty()) getString(R.string.no_results) else getString(R.string.settings_selected_count, selected.size)
        }
        list.setOnItemClickListener { _, _, position, _ ->
            val key = visible[position].first
            if (!multiple) selected.clear()
            if (!selected.add(key)) selected.remove(key)
            list.setItemChecked(position, key in selected)
            summary.text = getString(R.string.settings_selected_count, selected.size)
        }
        search.doAfterTextChanged { refresh() }
        refresh()
        val dialog = MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setPositiveButton(R.string.settings_select) { _, _ -> done(selected.toSet()) }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.settings_clear, null).create()
        dialog.setOnShowListener { dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { selected.clear(); refresh() } }
        dialog.show()
    }

    private fun chooseColor(initial: Int, done: (Int) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val preview = View(this)
        box.addView(preview, LinearLayout.LayoutParams(-1, dp(48)))
        val edit = TextInputEditText(this).apply { setText("#%08X".format(initial)); hint = "#AARRGGBB" }
        box.addView(edit)
        val grid = GridLayout(this).apply { columnCount = if (resources.configuration.screenWidthDp < 360) 4 else 5 }
        box.addView(grid)
        listOf("#FF0D1117", "#FF1E1B4B", "#FF1E3A5F", "#FF1B4332", "#FF3B1F2B", "#FFFFFFFF", "#FFF8FAFC", "#FFB0BEC5", "#FF6366F1", "#FF10B981", "#FFF59E0B", "#FFEF4444", "#FFEC4899", "#FF06B6D4", "#00000000").forEach { hex ->
            val swatch = View(this).apply {
                setBackgroundColor(Color.parseColor(hex)); contentDescription = hex
                setOnClickListener { edit.setText(hex) }
            }
            grid.addView(swatch, GridLayout.LayoutParams().apply { width = dp(48); height = dp(48); setMargins(dp(2), dp(2), dp(2), dp(2)) })
        }
        preview.setBackgroundColor(initial)
        edit.doAfterTextChanged { runCatching { Color.parseColor(it.toString()) }.onSuccess { preview.setBackgroundColor(it) } }
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.pick_color).setView(box)
            .setPositiveButton(R.string.settings_select, null).setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener { dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            runCatching { Color.parseColor(edit.text.toString()) }.onSuccess { done(it); dialog.dismiss() }
                .onFailure { edit.error = getString(R.string.settings_bad_color) }
        } }
        dialog.show()
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val card = MaterialCardView(this).apply { radius = dp(16).toFloat(); cardElevation = 0f }
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(16)) }
        card.addView(outer)
        return outer
    }

    private fun section(title: Int): LinearLayout {
        val row = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(title)
            isAllCaps = false
            strokeWidth = 0
            minHeight = dp(60)
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            setOnClickListener { showSection(title) }
        }
        overview.addView(row, LinearLayout.LayoutParams(-1, -2))
        val body = card(sections)
        pages[title] = (body.parent as View) to row
        return body
    }

    private fun showSection(title: Int, scroll: Boolean = true) {
        activeSection = title.takeIf(pages::containsKey) ?: 0
        toolbar.setTitle(if (activeSection == 0) R.string.settings else activeSection)
        overview.visibility = if (activeSection == 0) View.VISIBLE else View.GONE
        pages.forEach { (key, views) -> views.first.visibility = if (activeSection == key) View.VISIBLE else View.GONE }
        if (scroll) findViewById<ScrollView>(R.id.settings_scroll).scrollTo(0, 0)
    }

    private fun updateSummaries() {
        val themeValues = listOf("default", "dark", "light", "amoled", "blue", "green", "transparent", "custom")
        val themeNames = listOf(R.string.theme_default, R.string.theme_dark, R.string.widget_theme_light,
            R.string.widget_theme_amoled, R.string.widget_theme_blue, R.string.widget_theme_green,
            R.string.theme_transparent, R.string.theme_custom)
        val theme = themeNames[themeValues.indexOf(PreferencesManager.getWidgetTheme(draft)).coerceAtLeast(0)]
        val openWith = when (PreferencesManager.getOpenWith(draft)) {
            PreferencesManager.OPEN_WITH_OBSIDIAN -> R.string.obsidian
            PreferencesManager.OPEN_WITH_SYSTEM -> R.string.system_chooser
            else -> R.string.built_in_viewer
        }
        val interval = intervalLabel(PreferencesManager.getIntervalMinutes(draft))
        val quiet = if (PreferencesManager.isQuietHoursEnabled(draft)) {
            val (startH, startM) = PreferencesManager.getQuietHoursStart(draft)
            val (endH, endM) = PreferencesManager.getQuietHoursEnd(draft)
            " · %02d:%02d–%02d:%02d".format(startH, startM, endH, endM)
        } else ""
        val summaries = mapOf(
            R.string.settings_selection to getString(R.string.settings_filter_summary,
                PreferencesManager.getTagList(draft).size + PreferencesManager.getExcludedTags(draft).size, selectedFolders().size),
            R.string.open_with_settings to getString(openWith),
            R.string.settings_creation to PreferencesManager.getOption(draft, "notes_subfolder").ifBlank { getString(R.string.settings_root) },
            R.string.on_this_day to resources.getStringArray(R.array.settings_creation_dates)[
                listOf("auto", "yaml", "filename").indexOf(PreferencesManager.getOption(draft, "date_source")).coerceAtLeast(0)],
            R.string.settings_appearance to "${getString(theme)} · ${getString(R.string.widget_sp, WidgetThemeHelper.getFontSizeSp(draft).toInt())}",
            R.string.settings_schedule to interval + quiet
        )
        pages.forEach { (key, page) -> page.second.text = "${getString(key)}  ›\n${summaries[key].orEmpty()}" }
    }

    private fun intervalLabel(minutes: Int) = when {
        minutes < 15 -> getString(R.string.interval_off)
        minutes == 60 -> getString(R.string.settings_every_hour)
        minutes == 1440 -> getString(R.string.settings_every_day)
        minutes % 60 == 0 -> resources.getQuantityString(R.plurals.settings_every_hours, minutes / 60, minutes / 60)
        else -> getString(R.string.minutes_format, minutes)
    }

    private fun slider(parent: LinearLayout, title: Int, key: String, min: Int, max: Int, default: Int,
        format: Int, changed: () -> Unit) {
        val value = WidgetThemeHelper.number(draft, key, default).coerceIn(min, max)
        val caption = label(parent, "${getString(title)} · ${getString(format, value)}")
        parent.addView(Slider(this).apply {
            valueFrom = min.toFloat()
            valueTo = max.toFloat()
            stepSize = 1f
            this.value = value.toFloat()
            contentDescription = getString(title)
            addOnChangeListener { _, current, fromUser ->
                if (fromUser) {
                    PreferencesManager.setOption(draft, key, current.toInt().toString())
                    caption.text = "${getString(title)} · ${getString(format, current.toInt())}"
                    changed()
                }
            }
        })
    }

    private fun label(parent: LinearLayout, text: String, size: Float = 14f): TextView = TextView(this).apply {
        this.text = text; textSize = size; setPadding(0, dp(6), 0, dp(6)); parent.addView(this)
    }
    private fun button(parent: LinearLayout, title: Int, action: () -> Unit): MaterialButton = MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setText(title); minHeight = dp(48); setOnClickListener { action() }; parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }
    private fun chip(parent: ChipGroup, title: String, remove: () -> Unit) {
        parent.addView(Chip(this).apply { text = title; isCloseIconVisible = true; setOnCloseIconClickListener { remove() } })
    }
    private fun toggle(parent: LinearLayout, title: Int, checked: Boolean, changed: (Boolean) -> Unit) {
        parent.addView(MaterialSwitch(this).apply { setText(title); minHeight = dp(48); isChecked = checked; setOnCheckedChangeListener { _, value -> changed(value) } })
    }
    private fun choices(parent: LinearLayout, title: Int, values: List<String>, labels: List<String>, value: String, changed: (String) -> Unit) {
        val button = button(parent, title) {}
        var selected = values.indexOf(value).coerceAtLeast(0)
        fun refresh() { button.text = getString(title) + "\n" + labels[selected] }
        refresh()
        button.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(title).setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                selected = index; changed(values[index]); refresh(); dialog.dismiss()
            }.setNegativeButton(android.R.string.cancel, null).show()
        }
    }
    private fun field(parent: LinearLayout, title: Int, key: String, help: Int, multiline: Boolean = false): TextInputEditText {
        val layout = TextInputLayout(this).apply { hint = getString(title); helperText = getString(help); setPadding(0, dp(8), 0, dp(8)) }
        val edit = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
            minLines = if (multiline) 4 else 1
            setText(PreferencesManager.getOption(draft, key))
            doAfterTextChanged { PreferencesManager.setOption(draft, key, it.toString()); changed() }
        }
        layout.addView(edit); parent.addView(layout)
        return edit
    }
    private fun setEditingEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) for (i in 0 until view.childCount) setEditingEnabled(view.getChildAt(i), enabled)
    }
    private fun folderName(uri: Uri?) = uri?.lastPathSegment?.replace("primary:", "/") ?: getString(R.string.no_folder_selected)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
