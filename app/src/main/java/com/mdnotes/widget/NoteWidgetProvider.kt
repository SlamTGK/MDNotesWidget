package com.mdnotes.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.RemoteViews

open class NoteWidgetProvider : AppWidgetProvider() {
    companion object {
        const val ACTION_REFRESH = "com.mdnotes.widget.ACTION_REFRESH"
        const val ACTION_PIN_NOTE = "com.mdnotes.widget.ACTION_PIN_NOTE"
        const val EXTRA_WIDGET_ID = "extra_widget_id"

        fun scheduleWork(context: Context) = WidgetUpdateCoordinator.schedule(context)
        fun updateWidget(context: Context, manager: AppWidgetManager, widgetId: Int) = WidgetUpdateCoordinator.refresh(context, widgetId, true)

        private fun activityIntent(context: Context, id: Int, action: String, target: Class<*>): Intent =
            Intent(context, target).setData(Uri.parse("mdnotes://widget/$id/$action"))
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(NoteViewerActivity.EXTRA_WIDGET_ID, id)

        private fun settings(context: Context, id: Int) = PendingIntent.getActivity(context, id,
            activityIntent(context, id, "settings", MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun broadcast(context: Context, id: Int, action: String): PendingIntent = PendingIntent.getBroadcast(context, id,
            Intent(context, NoteWidgetProvider::class.java).setAction(action).putExtra(EXTRA_WIDGET_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        fun showError(context: Context, id: Int, message: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_empty)
            WidgetThemeHelper.applyTheme(context, views, R.id.widget_empty_root)
            WidgetThemeHelper.applyCustomTextColors(context, views, R.id.widget_empty_text, R.id.widget_empty_hint)
            WidgetThemeHelper.tintAction(context, views, R.id.widget_empty_refresh)
            views.setOnClickPendingIntent(R.id.widget_empty_root, settings(context, id))
            views.setOnClickPendingIntent(R.id.widget_empty_refresh, broadcast(context, id, ACTION_REFRESH))
            // The empty layout has a shared title; make access failures distinguishable from no matches.
            views.setTextViewText(R.id.widget_empty_text, context.getString(message))
            views.setTextViewText(R.id.widget_empty_hint, context.getString(when (message) {
                R.string.saf_permission_lost -> R.string.widget_access_hint
                R.string.no_matching_notes -> R.string.settings_no_matches_help
                R.string.no_notes_found -> R.string.no_notes_hint
                else -> R.string.widget_retry_hint
            }))
            AppWidgetManager.getInstance(context).updateAppWidget(id, views)
        }

        internal fun configureContent(views: RemoteViews, text: Int, fontSize: Float) {
            views.setTextViewTextSize(text, android.util.TypedValue.COMPLEX_UNIT_SP, fontSize)
            // Reset restrictions on re-applied RemoteViews as well as newly inflated views.
            views.setBoolean(text, "setSingleLine", false)
            views.setInt(text, "setMaxLines", Int.MAX_VALUE)
        }

        fun render(context: Context, id: Int, retain: Boolean, validate: Boolean = false, retryScan: Boolean = false,
            canPublish: () -> Boolean = { true }) {
            val manager = AppWidgetManager.getInstance(context)
            if (id !in WidgetUpdateCoordinator.ids(context)) return
            val folder = PreferencesManager.getFolderUri(context)
            if (folder == null) {
                val views = RemoteViews(context.packageName, R.layout.widget_unconfigured)
                views.setOnClickPendingIntent(R.id.widget_unconfigured_root, settings(context, id))
                if (canPublish()) manager.updateAppWidget(id, views)
                return
            }
            val pinned = PreferencesManager.isNotePinned(context, id)
            val previous = PreferencesManager.getCurrentNoteUri(context, id)
            var catalog: SettingsCatalog? = null
            fun catalog() = catalog ?: SettingsCatalog.load(context, folder).also { catalog = it }
            fun read(uri: String, entry: SettingsCatalog.Entry? = null) = try {
                MarkdownFileScanner.openNoteContent(context, Uri.parse(uri), entry)
            } catch (_: java.io.FileNotFoundException) { null }
            val eligible = !validate || previous != null && previous in catalog().selection(context).uris
            var note = if ((pinned || retain) && previous != null && eligible) read(previous) else null
            if (note == null) {
                val tried = catalog().random(context, 3, setOfNotNull(previous))
                note = tried.firstNotNullOfOrNull { read(it.uri, it) }
                if (note == null && retryScan) {
                    catalog = SettingsCatalog.load(context, folder, refresh = true)
                    note = catalog().random(context, 3, setOfNotNull(previous)).firstNotNullOfOrNull { read(it.uri, it) }
                }
            }
            if (!canPublish()) return
            val content = note ?: run {
                PreferencesManager.clearWidgetNote(context, id)
                PreferencesManager.clearWidgetPinned(context, id)
                showError(context, id, if (catalog().notes.isEmpty()) R.string.no_notes_found else R.string.no_matching_notes)
                return
            }
            val uri = content.uri.toString()
            val keepPin = pinned && previous == uri
            val expanded = manager.getAppWidgetInfo(id)?.provider?.className == NoteListWidgetProvider::class.java.name
            val width = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
            val views = styledViews(context, expanded, content.title, content.content.take(if (expanded) 4000 else 2000),
                content.folderName, NoteMetadata.tags(content.rawContent), content.lastModified, width)
            val title = if (expanded) R.id.widget_scroll_title else R.id.widget_title
            val text = if (expanded) R.id.widget_scroll_content else R.id.widget_content
            val refresh = if (expanded) R.id.widget_scroll_random_btn else R.id.widget_refresh_btn
            val pin = if (expanded) R.id.widget_scroll_pin_btn else R.id.widget_pin_btn
            val create = if (expanded) R.id.widget_scroll_create_btn else R.id.widget_create_btn
            views.setOnClickPendingIntent(refresh, broadcast(context, id, ACTION_REFRESH))
            views.setImageViewResource(pin, if (keepPin) R.drawable.ic_pin_filled else R.drawable.ic_pin_outline)
            views.setContentDescription(pin, context.getString(if (keepPin) R.string.unpin_note else R.string.pin_note))
            views.setContentDescription(title, "${content.title} · ${context.getString(R.string.settings)}")
            val open = PendingIntent.getActivity(context, id,
                activityIntent(context, id, "open", OpenNoteActivity::class.java).putExtra(NoteViewerActivity.EXTRA_NOTE_URI, uri),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(text, open)
            views.setOnClickPendingIntent(title, settings(context, id))
            if (expanded) views.setOnClickPendingIntent(R.id.widget_scroll_open_btn, open)
            views.setOnClickPendingIntent(create, PendingIntent.getActivity(context, id,
                activityIntent(context, id, "create", NoteViewerActivity::class.java).putExtra("action_create", true),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            if (!canPublish()) return
            manager.updateAppWidget(id, views)
            PreferencesManager.setCurrentNoteUri(context, id, uri)
            if (pinned != keepPin) PreferencesManager.setNotePinned(context, id, keepPin)
            if (uri != previous) runCatching { PreferencesManager.addToRecentlyShown(context, uri) }
        }

        internal fun styledViews(context: Context, expanded: Boolean, heading: String, body: String,
            folder: String, tags: Set<String>, modified: Long, width: Int = 250): RemoteViews {
            val views = RemoteViews(context.packageName, if (expanded) R.layout.widget_list else R.layout.widget_note)
            val root = if (expanded) R.id.widget_scroll_root else R.id.widget_root
            val title = if (expanded) R.id.widget_scroll_title else R.id.widget_title
            val text = if (expanded) R.id.widget_scroll_content else R.id.widget_content
            val meta = if (expanded) R.id.widget_scroll_meta else R.id.widget_meta
            val refresh = if (expanded) R.id.widget_scroll_random_btn else R.id.widget_refresh_btn
            val pin = if (expanded) R.id.widget_scroll_pin_btn else R.id.widget_pin_btn
            val create = if (expanded) R.id.widget_scroll_create_btn else R.id.widget_create_btn
            val divider = if (expanded) R.id.scroll_divider else R.id.widget_divider
            WidgetThemeHelper.applyTheme(context, views, root)
            WidgetThemeHelper.applyCustomTextColors(context, views, title, text, meta)
            views.setTextViewText(title, heading)
            views.setTextViewText(text, body)
            val details = buildList {
                if (WidgetThemeHelper.shows(context, "widget_show_folder") && folder.isNotBlank()) add(folder)
                if (WidgetThemeHelper.shows(context, "widget_show_tags") && tags.isNotEmpty()) add(tags.sorted().joinToString(" ") { "#$it" })
                if (WidgetThemeHelper.shows(context, "widget_show_date", false) && modified > 0)
                    add(MarkdownFileScanner.dateFormat.get()!!.format(java.util.Date(modified)))
            }
            views.setTextViewText(meta, details.joinToString(" · "))
            visibility(views, meta, details.isNotEmpty())
            visibility(views, divider, WidgetThemeHelper.shows(context, "widget_show_divider"))
            visibility(views, pin, WidgetThemeHelper.shows(context, "widget_show_pin"))
            visibility(views, create, WidgetThemeHelper.shows(context, "widget_show_create"))
            val fontSize = WidgetThemeHelper.getFontSizeSp(context)
            configureContent(views, text, fontSize)
            val spacing = WidgetThemeHelper.number(context, "widget_line_spacing", 0)
            val lineSpacing = when (spacing) {
                1 -> 1.08f
                2 -> 1.48f
                else -> if (expanded) 1.35f else 1.30f
            }
            val pixels = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                fontSize, context.resources.displayMetrics)
            val metrics = android.graphics.Paint().apply { textSize = pixels }.fontMetricsInt
            views.setInt(text, "setLineHeight", ((metrics.descent - metrics.ascent) * lineSpacing).toInt())
            views.setTextViewTextSize(title, android.util.TypedValue.COMPLEX_UNIT_SP,
                WidgetThemeHelper.number(context, "widget_title_sp", 13).coerceIn(12, 24).toFloat())
            views.setTextViewTextSize(meta, android.util.TypedValue.COMPLEX_UNIT_SP,
                WidgetThemeHelper.number(context, "widget_meta_sp", 10).coerceIn(10, 16).toFloat())
            val customPadding = WidgetThemeHelper.number(context, "widget_padding_dp", 0)
            fun px(dp: Int) = (context.resources.displayMetrics.density * dp).toInt()
            val side = px(if (customPadding > 0) customPadding else 14)
            views.setViewPadding(text, side, px(if (customPadding > 0) customPadding else 8), side, side)
            val actions = listOf(refresh, pin, create) + if (expanded) listOf(R.id.widget_scroll_open_btn) else emptyList()
            val actionSize = when {
                width in 1..155 -> 28f
                width in 156..229 -> 34f
                else -> 44f
            }
            for (action in actions) {
                WidgetThemeHelper.tintAction(context, views, action)
                views.setViewLayoutWidth(action, actionSize, android.util.TypedValue.COMPLEX_UNIT_DIP)
                views.setViewLayoutHeight(action, actionSize, android.util.TypedValue.COMPLEX_UNIT_DIP)
                val inset = ((actionSize - 20f) / 2f * context.resources.displayMetrics.density).toInt()
                views.setViewPadding(action, inset, inset, inset, inset)
            }
            if (expanded) visibility(views, R.id.widget_scroll_open_btn, width == 0 || width >= 220)
            views.setInt(divider, "setBackgroundColor", WidgetThemeHelper.actionColor(context) and 0x00FFFFFF or 0x33000000)
            return views
        }

        private fun visibility(views: RemoteViews, id: Int, visible: Boolean) =
            views.setViewVisibility(id, if (visible) android.view.View.VISIBLE else android.view.View.GONE)
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetUpdateCoordinator.schedule(context)
        appWidgetIds.forEach { WidgetUpdateCoordinator.refresh(context, it, true) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        WidgetUpdateCoordinator.refresh(context, id, true)
    }

    override fun onEnabled(context: Context) { WidgetUpdateCoordinator.schedule(context) }
    override fun onDeleted(context: Context, appWidgetIds: IntArray) { appWidgetIds.forEach { WidgetUpdateCoordinator.remove(context, it) } }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            WidgetUpdateCoordinator.schedule(context)
        }
        if (intent.action != ACTION_REFRESH && intent.action != ACTION_PIN_NOTE) return
        val id = intent.getIntExtra(EXTRA_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id !in WidgetUpdateCoordinator.ids(context)) return
        val pin = intent.action == ACTION_PIN_NOTE
        val pending = goAsync()
        WidgetUpdateCoordinator.refreshFromClick(context, id, pin) { pending.finish() }
    }
}
