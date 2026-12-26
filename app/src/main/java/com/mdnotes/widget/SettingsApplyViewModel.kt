package com.mdnotes.widget

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SettingsApplyViewModel(app: Application) : AndroidViewModel(app) {
    enum class Destination { STAY, CLOSE, NOTES }
    sealed interface State {
        data object Idle : State
        data object Applying : State
        data class Applied(val destination: Destination) : State
        data class Failed(val permissionLost: Boolean) : State
    }

    val state = MutableStateFlow<State>(State.Idle)

    fun apply(snapshot: SettingsDraft, destination: Destination) {
        if (state.value != State.Idle) return
        state.value = State.Applying
        viewModelScope.launch {
            val app = getApplication<Application>()
            state.value = withContext(Dispatchers.IO) {
                try {
                    val before = PreferencesManager.settings(app)
                    val after = PreferencesManager.settings(snapshot)
                    val folder = requireNotNull(PreferencesManager.getFolderUri(snapshot))
                    val changed = (before.keys + after.keys).filter { before[it] != after[it] }
                    val folderChanged = "folder_uri" in changed
                    val filtersChanged = changed.any { it in FILTERS }
                    if (folderChanged || filtersChanged) SettingsCatalog.load(app, folder).selection(snapshot)
                    val appearanceChanged = changed.any { it.startsWith("widget_") || it.startsWith("custom_widget_") }
                    val scheduleChanged = changed.any { it.startsWith("interval_") }
                    WidgetUpdateCoordinator.applySettings(app, snapshot, folderChanged, filtersChanged,
                        appearanceChanged, scheduleChanged)
                    State.Applied(destination)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) {
                    android.util.Log.w("Settings", "Cannot apply settings", e)
                    State.Failed(e is SecurityException)
                }
            }
        }
    }

    companion object {
        val FILTERS = setOf("folder_uri", "folder_blacklist", "excluded_folder_paths", "tag_filter",
            "tag_logic", "excluded_tags", "favorites_only")
    }
}
