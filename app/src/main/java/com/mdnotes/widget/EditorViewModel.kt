package com.mdnotes.widget

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val repository = NoteRepository(app)
    private val mutableSession = MutableStateFlow<EditorSession?>(null)
    val session = mutableSession.asStateFlow()
    val error = MutableStateFlow<Throwable?>(null)
    enum class Status { SAVED, PENDING, DRAFT, SAVING, FAILED }
    val status = MutableStateFlow(Status.SAVED)
    private val operations = Mutex()
    private var autosave: Job? = null
    private var draftWrite: Job? = null

    suspend fun open(uri: String, raw: String) = operations.withLock {
        if (mutableSession.value?.uri != uri) {
            val restored = repository.draft(uri) ?: EditorSession(uri, raw, raw)
            mutableSession.value = restored
            error.value = null
            status.value = if (restored.dirty) Status.DRAFT else Status.SAVED
        }
    }

    fun edit(text: String) {
        val current = mutableSession.value ?: return
        if (current.text == text) return
        mutableSession.value = current.copy(text = text)
        if (status.value != Status.SAVING) status.value = Status.PENDING
        if (draftWrite?.isActive != true) draftWrite = viewModelScope.launch {
            while (true) {
                delay(220)
                val persisted = operations.withLock {
                    val snapshot = mutableSession.value ?: return@withLock null
                    if (snapshot.uri != current.uri) return@withLock null
                    try {
                        if (snapshot.dirty) {
                            repository.keepDraft(snapshot)
                            if (mutableSession.value == snapshot && status.value != Status.FAILED) status.value = Status.DRAFT
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error.value = e; status.value = Status.FAILED }
                    snapshot
                }
                if (persisted == null || mutableSession.value == persisted) break
            }
        }
        autosave?.cancel()
        autosave = viewModelScope.launch {
            delay(700)
            save(current.uri, recover = false)
        }
    }

    suspend fun save(recover: Boolean = false): Boolean {
        val uri = mutableSession.value?.uri ?: return true
        return save(uri, recover)
    }

    private suspend fun save(uri: String, recover: Boolean): Boolean =
        viewModelScope.async { saveSession(uri, recover) }.await()

    private suspend fun saveSession(uri: String, recover: Boolean): Boolean = operations.withLock {
        val snapshot = mutableSession.value ?: return@withLock true
        if (snapshot.uri != uri) return@withLock true
        try {
            if (snapshot.dirty || recover) {
                status.value = Status.SAVING
                repository.save(snapshot, recover)
            }
            else repository.finishUnchanged(snapshot)
            val latest = mutableSession.value
            if (latest?.uri == snapshot.uri) {
                val updated = latest.copy(original = snapshot.text)
                mutableSession.value = updated
                if (updated.dirty) repository.keepDraft(updated)
                status.value = if (updated.dirty) Status.DRAFT else Status.SAVED
            }
            error.value = null
            true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val latest = mutableSession.value
            if (latest?.uri == uri && latest.dirty) {
                try { repository.keepDraft(latest) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (draftError: Exception) { e.addSuppressed(draftError) }
            }
            error.value = e
            status.value = Status.FAILED
            false
        }
    }

    fun flush() { viewModelScope.launch { save() } }

    suspend fun close() = operations.withLock {
        autosave?.cancel()
        draftWrite?.cancel()
        mutableSession.value = null
    }

    suspend fun discard(): Boolean = operations.withLock {
        autosave?.cancel()
        draftWrite?.cancel()
        try {
            mutableSession.value?.let { repository.discardDraft(it.uri) }
            mutableSession.value = null
            error.value = null
            true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error.value = e; status.value = Status.FAILED; false }
    }
}
