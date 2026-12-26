package com.mdnotes.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.widget.RemoteViews

/**
 * Centralized helper for applying widget themes to RemoteViews.
 * Eliminates duplicated theme code across NoteWidgetProvider and NoteListWidgetProvider.
 */
object WidgetThemeHelper {
    private data class Palette(val background: Int, val title: Int, val text: Int)

    private fun palette(context: Context): Palette =
        when (PreferencesManager.getWidgetTheme(context)) {
            "light" -> Palette(0xFFF5F5F7.toInt(), 0xFF202124.toInt(), 0xFF34373D.toInt())
            "amoled" -> Palette(Color.BLACK, Color.WHITE, 0xFFE8EAED.toInt())
            "green" -> Palette(0xFF16352D.toInt(), Color.WHITE, 0xFFE0F2E9.toInt())
            "blue" -> Palette(0xFF14213D.toInt(), Color.WHITE, 0xFFE5EEFF.toInt())
            PreferencesManager.THEME_DARK -> Palette(0xFF18181B.toInt(), Color.WHITE, 0xFFE8EAED.toInt())
            PreferencesManager.THEME_TRANSPARENT -> Palette(0xB309090B.toInt(), Color.WHITE, 0xFFF8FAFC.toInt())
            PreferencesManager.THEME_CUSTOM -> Palette(PreferencesManager.getCustomWidgetBgColor(context),
                PreferencesManager.getCustomWidgetTitleColor(context), PreferencesManager.getCustomWidgetTextColor(context))
            else -> Palette(0xFF1E1B4B.toInt(), Color.WHITE, 0xFFC7D2E8.toInt())
        }

    /**
     * Apply the selected theme background to the root view.
     */
    fun applyTheme(context: Context, views: RemoteViews, rootViewId: Int) {
        val theme = PreferencesManager.getWidgetTheme(context)
        val opacity = number(context, "widget_opacity", -1)
        val radius = number(context, "widget_radius", 0)
        val original = when (theme) {
            PreferencesManager.THEME_DEFAULT -> R.drawable.widget_bg_default
            PreferencesManager.THEME_DARK -> R.drawable.widget_bg_dark
            PreferencesManager.THEME_TRANSPARENT -> R.drawable.widget_bg_transparent
            else -> null
        }
        val background = palette(context).background
        val tinted = original == null || opacity >= 0 || radius != 0
        val shape = when {
            !tinted -> original!!
            radius == 1 -> R.drawable.widget_surface_small
            radius == 2 -> R.drawable.widget_surface_large
            else -> R.drawable.widget_surface
        }
        val alpha = if (opacity < 0) Color.alpha(background) else (opacity.coerceIn(0, 100) * 255 + 50) / 100
        views.setInt(rootViewId, "setBackgroundResource", shape)
        val tint = if (tinted) ColorStateList.valueOf((background and 0x00FFFFFF) or (alpha shl 24)) else null
        views.setColorStateList(rootViewId, "setBackgroundTintList", tint)
    }

    /**
     * Apply custom text colors if the custom theme is active.
     */
    fun applyCustomTextColors(
        context: Context,
        views: RemoteViews,
        titleViewId: Int,
        contentViewId: Int,
        metaViewId: Int? = null
    ) {
        val palette = palette(context)
        views.setTextColor(titleViewId, palette.title)
        views.setTextColor(contentViewId, palette.text)
        if (metaViewId != null) views.setTextColor(metaViewId, palette.text)
    }

    fun tintAction(context: Context, views: RemoteViews, id: Int) =
        views.setColorStateList(id, "setImageTintList", ColorStateList.valueOf(actionColor(context)))

    fun stylePin(context: Context, views: RemoteViews, id: Int, pinned: Boolean) {
        val foreground = actionColor(context)
        val iconColor = if (!pinned) foreground else if (foreground == Color.BLACK) Color.WHITE else Color.BLACK
        views.setInt(id, "setBackgroundResource", if (pinned) R.drawable.widget_pin_active else R.drawable.widget_pin_idle)
        views.setColorStateList(id, "setBackgroundTintList", if (pinned) ColorStateList.valueOf(foreground) else null)
        views.setImageViewResource(id, if (pinned) R.drawable.ic_pin_filled else R.drawable.ic_pin_outline)
        views.setColorStateList(id, "setImageTintList", ColorStateList.valueOf(iconColor))
        views.setContentDescription(id, context.getString(if (pinned) R.string.unpin_note else R.string.pin_note))
    }

    fun actionColor(context: Context): Int = if (Color.luminance(palette(context).background) > 0.45f) Color.BLACK else Color.WHITE

    fun defaultOpacity(context: Context) = (Color.alpha(palette(context).background) * 100 + 127) / 255

    fun lowContrast(context: Context): Boolean {
        val palette = palette(context)
        if (number(context, "widget_opacity", defaultOpacity(context)) < 100) return false
        val bg = Color.luminance(palette.background)
        return listOf(palette.title, palette.text).any {
            val foreground = Color.luminance(it) * (Color.alpha(it) / 255f) + bg * (1 - Color.alpha(it) / 255f)
            (maxOf(bg, foreground) + 0.05f) / (minOf(bg, foreground) + 0.05f) < 4.5f
        }
    }

    fun shows(context: Context, key: String, default: Boolean = true) =
        PreferencesManager.getOption(context, key, default.toString()) == "true"

    fun number(context: Context, key: String, default: Int) =
        PreferencesManager.getOption(context, key).toIntOrNull() ?: default

    /**
     * Get the font size in SP based on the user's preference.
     */
    fun getFontSizeSp(context: Context): Float {
        val legacy = when (PreferencesManager.getFontSize(context)) {
            PreferencesManager.FONT_SIZE_SMALL -> 10f
            PreferencesManager.FONT_SIZE_LARGE -> 16f
            else -> 12f
        }
        return number(context, "widget_body_sp", legacy.toInt()).coerceIn(10, 22).toFloat()
    }
}
