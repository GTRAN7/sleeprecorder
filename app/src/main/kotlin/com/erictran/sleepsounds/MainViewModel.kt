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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val nights = MutableStateFlow<List<Night>>(emptyList())
    val player = ClipPlayer(app)

    /** What backing up or restoring is doing or has done, for the settings screen. */
    val backupMessage = MutableStateFlow<String?>(null)
    val backupRunning = MutableStateFlow(false)

    val dreams = MutableStateFlow<List<Dream>>(emptyList())

    /** Clips listened to and in total while looking for dream logs. */
    val dreamProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val dreamProblem = MutableStateFlow<DreamProblem?>(null)

    enum class DreamProblem { NOT_SUPPORTED, LANGUAGE_MISSING, FAILED }

    private val root = NightStore.root(app)
    private val dreamRoot = DreamStore.root(app)
    private val transcriber = Transcriber(app)
    private val search = DreamSearch(dreamRoot, transcriber::transcribe)
    private val searchAgain = MutableStateFlow(0)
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
        // Never during a recording: starting one stops the search, which carries on afterwards.
        viewModelScope.launch {
            combine(RecorderState.status.map { it.recording }.distinctUntilChanged(), searchAgain) { recording, _ -> recording }
                .collectLatest { recording ->
                    try {
                        if (!recording) findDreams()
                    } finally {
                        dreamProgress.value = null
                    }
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
        dreams.value = withContext(Dispatchers.IO) { DreamStore.loadAll(dreamRoot) }
    }

    private suspend fun findDreams() {
        refresh()
        dreamProblem.value = null
        val since = AppSettings(getApplication()).dreamsSince
        val recent = nights.value.filter { it.startedAt >= since }
        if (!transcriber.available) {
            dreamProblem.value = DreamProblem.NOT_SUPPORTED
            return
        }
        try {
            val changed = withContext(Dispatchers.IO) { search.run(recent) { done, total -> dreamProgress.value = done to total } }
            if (changed) refresh()
        } catch (e: Transcriber.LanguageMissing) {
            dreamProblem.value = DreamProblem.LANGUAGE_MISSING
        } catch (e: IOException) {
            Log.e(TAG, "Could not look for dream logs", e)
            dreamProblem.value = DreamProblem.FAILED
        }
    }

    fun searchForDreams() {
        searchAgain.value++
    }

    fun downloadSpeech() = transcriber.downloadLanguage()

    /** Saves clips the user says are a dream log. Without [heard] they are listened to next. */
    fun markDream(night: Night, events: List<SoundEvent>, heard: String?) = edit(then = ::searchForDreams) { search.mark(night, events, heard) }

    fun dismissDream(night: Night, unsure: SpeechMarks.Unsure) = edit { DreamSearch.dismiss(night.dir, unsure.clips) }

    fun setDreamDetails(dream: Dream, details: DreamDetails) = edit { DreamStore.setDetails(dream, details) }

    fun setCheckIn(night: Night, checkIn: CheckIn) = edit { CheckIn.write(night.dir, checkIn) }

    fun setDreamText(dream: Dream, text: String) = edit { DreamStore.setText(dream, text) }

    /** Deletes a dream from the journal. If [wasDream] is false its clips count as sleep talking again. */
    fun deleteDream(dream: Dream, wasDream: Boolean) {
        if (player.state.value.clip == dream.audio) player.stop()
        edit {
            if (!wasDream && dream.nightId.isNotEmpty()) DreamSearch.unmark(File(root, dream.nightId), dream.id)
            DreamStore.delete(dream)
        }
    }

    /** Changes something on disk, then shows the result. */
    private fun edit(then: () -> Unit = {}, change: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    change()
                } catch (e: IOException) {
                    Log.e(TAG, "Could not save the change", e)
                }
            }
            refresh()
            then()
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
        val count = Backup.export(root, dreamRoot, RecorderState.status.value.nightId, out)
        "Backed up ${describe(count)}."
    }

    fun restore(from: Uri) = transfer("Restoring…") {
        val input = getApplication<Application>().contentResolver.openInputStream(from) ?: throw IOException("Could not open the file.")
        val count = input.use { Backup.restore(root, dreamRoot, it) }
        if (count.nights + count.dreams == 0) "Everything in this backup is already here." else "Restored ${describe(count)}."
    }

    private fun describe(count: Backup.Count) =
        countOf(count.nights, "night") + if (count.dreams > 0) " and ${countOf(count.dreams, "dream")}" else ""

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
