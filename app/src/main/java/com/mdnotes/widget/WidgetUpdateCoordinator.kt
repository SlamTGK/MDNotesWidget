package com.mdnotes.widget

import android.content.Context
import android.content.ComponentName
import android.appwidget.AppWidgetManager
import androidx.work.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

object WidgetUpdateCoordinator {
    private const val PERIODIC_WORK = "widgets-periodic"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clicks = ConcurrentHashMap.newKeySet<Int>()
    private val locks = ConcurrentHashMap<Int, Any>()

    internal fun <T> withWidgetLock(id: Int, action: () -> T): T =
        synchronized(locks.getOrPut(id) { Any() }, action)

    internal fun runClick(id: Int, finished: () -> Unit, action: () -> Unit) {
        // One in-flight click per widget. Never queue a burst of random-note changes.
        if (!clicks.add(id)) { finished(); return }
        scope.launch {
            try {
                action()
            } catch (e: Exception) {
                android.util.Log.w("WidgetUpdate", "Cannot refresh widget $id", e)
            } finally {
                clicks.remove(id)
                finished()
            }
        }
    }

    fun refreshFromClick(context: Context, id: Int, pin: Boolean, finished: () -> Unit) {
        val app = context.applicationContext
        runClick(id, finished) {
            withWidgetLock(id) {
                if (id in ids(app)) {
                    val configured = PreferencesManager.widgetContext(app, id)
                    if (pin && PreferencesManager.getCurrentNoteUri(configured, id) != null) {
                        PreferencesManager.setNotePinned(configured, id, !PreferencesManager.isNotePinned(configured, id))
                    }
                    try {
                        NoteWidgetProvider.render(configured, id, retain = pin, retryScan = !pin)
                    } catch (e: Exception) {
                        NoteWidgetProvider.showError(configured, id, errorMessage(e))
                    }
                }
            }
        }
    }

    fun ids(context: Context): List<Int> {
        val manager = AppWidgetManager.getInstance(context)
        return listOf(NoteWidgetProvider::class.java, NoteListWidgetProvider::class.java).flatMap {
            manager.getAppWidgetIds(ComponentName(context, it)).toList()
        }
    }

    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        val widgets = ids(context)
        for (id in widgets) {
            work.cancelUniqueWork("widget-update-$id")
            work.cancelUniqueWork("widget-periodic-$id")
        }
        val minutes = PreferencesManager.getIntervalMinutes(context)
        if (minutes < 15 || widgets.isEmpty()) work.cancelUniqueWork(PERIODIC_WORK) else {
            val request = PeriodicWorkRequestBuilder<WidgetUpdateWorker>(minutes.toLong(), TimeUnit.MINUTES)
                .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
                .setInputData(workDataOf("sharedPeriodic" to true)).build()
            work.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
        // Remove the pre-WorkManager alarm when upgrading an existing installation.
        val old = android.app.PendingIntent.getBroadcast(context, 0,
            android.content.Intent(context, NoteWidgetProvider::class.java).setAction("com.mdnotes.widget.ACTION_PERIODIC_UPDATE"),
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_IMMUTABLE)
        if (old != null) (context.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).cancel(old)
    }

    fun refresh(context: Context, id: Int, retain: Boolean = false, validate: Boolean = false) {
        if (id !in ids(context)) return
        WorkManager.getInstance(context).enqueueUniqueWork("widget-refresh-$id", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WidgetUpdateWorker>()
                .setInputData(workDataOf("id" to id, "retain" to retain, "validate" to validate)).build())
    }

    fun refreshAll(context: Context, validate: Boolean = false) {
        ids(context).forEach { refresh(context, it, retain = true, validate = validate) }
    }

    fun noteChanged(context: Context, uri: String, includeEmpty: Boolean = true) {
        runCatching {
            for (id in ids(context)) {
                val current = PreferencesManager.getCurrentNoteUri(context, id)
                if (current == uri || includeEmpty && current == null) refresh(context, id, retain = true, validate = true)
            }
        }.onFailure { android.util.Log.w("WidgetUpdate", "Could not schedule note refresh", it) }
    }

    fun applySettings(context: Context, draft: SettingsDraft, folderChanged: Boolean, filtersChanged: Boolean,
        appearanceChanged: Boolean, scheduleChanged: Boolean) {
        val widgets = ids(context).sorted()
        // Serialize the short commit with renders so an older click cannot restore an
        // excluded note after the user applies new filters.
        fun commit(index: Int) {
            if (index < widgets.size) withWidgetLock(widgets[index]) { commit(index + 1) }
            else {
                draft.applySettings()
                if (folderChanged) widgets.forEach {
                    PreferencesManager.clearWidgetPinned(context, it)
                    PreferencesManager.clearWidgetNote(context, it)
                }
            }
        }
        commit(0)
        runCatching {
            if (folderChanged || filtersChanged || appearanceChanged) refreshAll(context, validate = filtersChanged)
            if (folderChanged || scheduleChanged) schedule(context)
        }.onFailure { android.util.Log.w("WidgetUpdate", "Settings were saved but widget work could not be scheduled", it) }
    }

    fun remove(context: Context, id: Int) {
        WorkManager.getInstance(context).apply {
            cancelUniqueWork("widget-periodic-$id")
            cancelUniqueWork("widget-update-$id")
            cancelUniqueWork("widget-refresh-$id")
        }
        withWidgetLock(id) { PreferencesManager.deleteWidgetSettings(context, id) }
        if (ids(context).none { it != id }) WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK)
    }

    internal fun errorMessage(error: Exception) =
        if (error is SecurityException) R.string.saf_permission_lost else R.string.widget_load_failed
}

class WidgetUpdateWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val app = applicationContext
        val periodic = inputData.getBoolean("sharedPeriodic", false)
        if (inputData.getBoolean("periodic", false)) return Result.success()
        if (periodic && PreferencesManager.isInQuietHours(app)) return Result.success()
        val ids = WidgetUpdateCoordinator.ids(app)
        val targets = if (periodic) ids else ids.filter { it == inputData.getInt("id", AppWidgetManager.INVALID_APPWIDGET_ID) }
        if (targets.isEmpty()) return Result.success()
        return try {
            val folder = PreferencesManager.getFolderUri(app)
            if (periodic && folder != null) {
                SettingsCatalog.load(app, folder, refresh = true) {
                    if (isStopped) throw java.util.concurrent.CancellationException()
                }
            }
            var failure: Exception? = null
            for (id in targets) WidgetUpdateCoordinator.withWidgetLock(id) {
                if (isStopped || id !in WidgetUpdateCoordinator.ids(app)) return@withWidgetLock
                val configured = PreferencesManager.widgetContext(app, id)
                try {
                    NoteWidgetProvider.render(configured, id,
                        retain = inputData.getBoolean("retain", false),
                        validate = periodic || inputData.getBoolean("validate", false)) { !isStopped }
                } catch (e: Exception) {
                    failure = e
                    if (!isStopped) NoteWidgetProvider.showError(configured, id, WidgetUpdateCoordinator.errorMessage(e))
                }
            }
            failure?.let(::failureResult) ?: Result.success()
        } catch (_: java.util.concurrent.CancellationException) {
            Result.success()
        } catch (e: Exception) {
            for (id in targets) WidgetUpdateCoordinator.withWidgetLock(id) {
                if (!isStopped && id in WidgetUpdateCoordinator.ids(app))
                    NoteWidgetProvider.showError(PreferencesManager.widgetContext(app, id), id, WidgetUpdateCoordinator.errorMessage(e))
            }
            failureResult(e)
        }
    }

    private fun failureResult(error: Exception): Result {
        android.util.Log.w("WidgetUpdate", "Cannot update widget", error)
        return if (error is SecurityException || runAttemptCount >= 2) Result.failure() else Result.retry()
    }
}
