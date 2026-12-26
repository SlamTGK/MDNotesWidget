package com.mdnotes.widget

import android.content.Context
import android.graphics.Color
import android.util.SizeF
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetLayoutTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun measure(root: View, heightDp: Int) {
        val density = context.resources.displayMetrics.density
        root.measure(
            View.MeasureSpec.makeMeasureSpec((300 * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((heightDp * density).toInt(), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    @Test fun `compact content wraps and uses remaining space after resize and reapply`() {
        val views = RemoteViews(context.packageName, R.layout.widget_note)
        views.setTextViewText(R.id.widget_title, "Длинный заголовок заметки на две строки")
        views.setTextViewText(R.id.widget_meta, "Заметки")
        views.setTextViewText(R.id.widget_content, "Харизма — это психологическая притягательность. ".repeat(60))
        NoteWidgetProvider.configureContent(views, R.id.widget_content, 12f)
        val root = views.apply(context, FrameLayout(context))
        val content = root.findViewById<TextView>(R.id.widget_content)
        measure(root, 180)
        assertTrue("Text must wrap", content.layout.lineCount > 1)
        assertTrue("Several lines must fit", content.height - content.totalPaddingTop - content.totalPaddingBottom > content.lineHeight * 2)
        assertEquals(root.height, content.bottom)
        val originalHeight = content.height

        // A launcher can reuse the old view hierarchy across application updates.
        content.setSingleLine(true)
        content.maxLines = 1
        views.reapply(context, root)
        measure(root, 240)
        assertTrue("Reapply must restore wrapping", content.layout.lineCount > 1)
        assertTrue("Resizing must enlarge the content area", content.height > originalHeight)
        assertEquals(root.height, content.bottom)
    }

    @Test fun `both layouts display note tags and reset hidden elements when restyled`() {
        for (expanded in listOf(false, true)) {
            val draft = SettingsDraft(context)
            PreferencesManager.setTagFilter(draft, "filter-only")
            PreferencesManager.setWidgetTheme(draft, "light")
            PreferencesManager.setOption(draft, "widget_show_tags", "false")
            PreferencesManager.setOption(draft, "widget_show_folder", "false")
            PreferencesManager.setOption(draft, "widget_show_create", "false")
            PreferencesManager.setOption(draft, "widget_title_sp", "22")
            fun style() = NoteWidgetProvider.styledViews(draft, expanded, "Heading", "Body", "Folder", setOf("actual"), 0)
            val root = style().apply(context, FrameLayout(context))
            val meta = root.findViewById<TextView>(if (expanded) R.id.widget_scroll_meta else R.id.widget_meta)
            val title = root.findViewById<TextView>(if (expanded) R.id.widget_scroll_title else R.id.widget_title)
            val create = root.findViewById<View>(if (expanded) R.id.widget_scroll_create_btn else R.id.widget_create_btn)
            assertEquals(View.GONE, meta.visibility)
            assertEquals(View.GONE, create.visibility)
            assertEquals(0xFF202124.toInt(), title.currentTextColor)
            PreferencesManager.setOption(draft, "widget_show_tags", "true")
            PreferencesManager.setOption(draft, "widget_show_create", "true")
            style().reapply(context, root)
            assertEquals(View.VISIBLE, meta.visibility)
            assertEquals("#actual", meta.text)
            assertEquals(View.VISIBLE, create.visibility)
        }
    }

    @Test fun `both widget layouts visibly mark a pin and clear the highlight when unpinned`() {
        val draft = SettingsDraft(context)
        for (theme in listOf("dark", "light")) {
            PreferencesManager.setWidgetTheme(draft, theme)
            val foreground = if (theme == "dark") Color.WHITE else Color.BLACK
            val inverse = if (theme == "dark") Color.BLACK else Color.WHITE
            for (expanded in listOf(false, true)) {
                fun style(pinned: Boolean) = NoteWidgetProvider.styledViews(
                    draft, expanded, "Heading", "Body", "", emptySet(), 0, pinned = pinned)
                val root = style(false).apply(context, FrameLayout(context))
                val pin = root.findViewById<ImageView>(if (expanded) R.id.widget_scroll_pin_btn else R.id.widget_pin_btn)
                assertNull(pin.backgroundTintList)
                assertEquals(foreground, pin.imageTintList?.defaultColor)
                assertEquals(context.getString(R.string.pin_note), pin.contentDescription)

                style(true).reapply(context, root)
                assertEquals(foreground, pin.backgroundTintList?.defaultColor)
                assertEquals(inverse, pin.imageTintList?.defaultColor)
                assertEquals(context.getString(R.string.unpin_note), pin.contentDescription)

                style(false).reapply(context, root)
                assertNull(pin.backgroundTintList)
                assertEquals(foreground, pin.imageTintList?.defaultColor)
                assertEquals(context.getString(R.string.pin_note), pin.contentDescription)
            }
        }
    }

    @Test fun `both layouts end overflowing previews on a complete line with an ellipsis`() {
        for (expanded in listOf(false, true)) {
            val draft = SettingsDraft(context)
            PreferencesManager.setOption(draft, "widget_body_sp", "18")
            PreferencesManager.setOption(draft, "widget_line_spacing", "2")
            PreferencesManager.setOption(draft, "widget_show_divider", "false")
            val text = if (expanded) R.id.widget_scroll_content else R.id.widget_content
            val size = SizeF(300f, 181f)
            val views = NoteWidgetProvider.styledViews(draft, expanded, "A long title that can wrap",
                "Первая строка с длинным текстом. Вторая часть заметки. ".repeat(28), "Folder", setOf("tag"), 0)
            NoteWidgetProvider.fitPreview(draft, views, text, size)
            val root = views.apply(context, FrameLayout(context))
            measure(root, size.height.toInt())
            val preview = root.findViewById<TextView>(text)
            val layout = preview.layout
            val last = layout.lineCount - 1
            assertEquals(View.VISIBLE, preview.visibility)
            assertTrue(layout.lineCount >= 2)
            assertTrue(layout.getEllipsisCount(last) > 0)
            assertTrue(layout.getLineBottom(last) <= preview.height - preview.totalPaddingTop - preview.totalPaddingBottom)
        }
    }
}
