package com.erictran.sleepsounds

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val nights = MutableStateFlow<List<Night>>(emptyList())
    val player = ClipPlayer(app)

    /** What backing up or restoring is doing or has done, for the settings screen. */
    val backupMessage = MutableStateFlow<String?>(null)
    val backupRunning = MutableStateFlow(false)

    private val root = NightStore.root(app)
    private val loading = Mutex()

    init {
        // Reload when recording starts or stops, which is when the set of finished nights changes.
        viewModelScope.launch {
            RecorderState.status.map { it.nightId }.distinctUntilChanged().collect {
                refresh()
                val changed = withContext(Dispatchers.IO) { NightStore.maintain(nights.value) }
                if (changed) refresh()
            }
        }
        // Only while something plays: this process also lives through the night.
        viewModelScope.launch {
            player.state.map { it.playing }.distinctUntilChanged().collectLatest { playing ->
                while (playing) {
                    delay(200)
                    player.publish()
                }
            }
        }
    }

    private suspend fun refresh() = loading.withLock {
        val activeId = RecorderState.status.value.nightId
        nights.value = withContext(Dispatchers.IO) {
            NightStore.loadAll(root, activeId) { startedAt -> ExitReasons.explain(getApplication(), startedAt) }
        }
    }

    /** Changes something on disk, then shows the result. */
    private fun edit(change: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    change()
                } catch (e: IOException) {
                    Log.e(TAG, "Could not save the change", e)
                }
            }
            refresh()
        }
    }

    fun delete(night: Night) {
        player.stop()
        edit { NightStore.delete(night) }
    }

    fun delete(night: Night, event: SoundEvent) {
        if (player.state.value.clip == event.clip) player.stop()
        edit { NightStore.deleteEvent(night, event) }
    }

    fun setFavorite(night: Night, event: SoundEvent, favorite: Boolean) = edit { NightStore.setFavorite(night, event, favorite) }

    fun setRejected(night: Night, event: SoundEvent, rejected: Boolean) = edit { NightStore.setRejected(night, event, rejected) }

    fun setNotes(night: Night, tags: Set<String>, note: String) = edit { NightStore.writeNotes(night, tags, note) }

    fun backUp(to: Uri) = transfer("Backing up…") {
        val out = getApplication<Application>().contentResolver.openOutputStream(to, "wt") ?: throw IOException("Could not open the file.")
        val count = Backup.export(root, RecorderState.status.value.nightId, out)
        "Backed up ${countOf(count, "night")}."
    }

    fun restore(from: Uri) = transfer("Restoring…") {
        val input = getApplication<Application>().contentResolver.openInputStream(from) ?: throw IOException("Could not open the file.")
        val count = input.use { Backup.restore(root, it) }
        if (count == 0) "Every night in this backup is already here." else "Restored ${countOf(count, "night")}."
    }

    private fun transfer(progress: String, action: () -> String) {
        if (backupRunning.value) return
        backupRunning.value = true
        backupMessage.value = progress
        viewModelScope.launch {
            backupMessage.value = withContext(Dispatchers.IO) {
                try {
                    action()
                } catch (e: Exception) {
                    Log.e(TAG, "Backup or restore failed", e)
                    "That did not work: ${e.message ?: e.javaClass.simpleName}"
                }
            }
            backupRunning.value = false
            refresh()
        }
    }

    override fun onCleared() {
        player.close()
    }

    private companion object {
        const val TAG = "MainViewModel"
    }
}
