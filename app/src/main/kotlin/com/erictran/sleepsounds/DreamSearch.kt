package com.erictran.sleepsounds

import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Finds the dream logs in finished nights and saves them to the journal. Every clip that has been
 * listened to is remembered, so it can be stopped at any point and carry on later.
 */
class DreamSearch(
    private val dreams: File,
    private val transcribe: suspend (File) -> String,
    private val join: (List<File>, File) -> Unit = ClipJoiner::join,
) {
    /** Returns whether anything was found or filled in. [progress] gets clips done and in total. */
    suspend fun run(nights: List<Night>, progress: (Int, Int) -> Unit): Boolean {
        var changed = false
        val waiting = DreamStore.loadAll(dreams).filterNot { it.transcribed }
        val unsearched = nights.filterNot { SpeechMarks.read(it.dir).searched }
        val total = waiting.size + unsearched.sumOf { voices(it).size }
        var done = 0
        if (total > 0) progress(0, total)
        for (dream in waiting) {
            DreamStore.setHeard(dream, transcribe(dream.audio))
            changed = true
            progress(++done, total)
        }
        for (night in unsearched) {
            for (event in voices(night)) {
                listen(night, event)
                progress(++done, total)
            }
            if (save(night)) changed = true
        }
        return changed
    }

    /** Laughing and coughing too: a dream told with a laugh is saved as laughing. */
    private fun voices(night: Night) = night.events.filter { it.type in VOICES }.sortedBy { it.startedAt }

    private suspend fun listen(night: Night, event: SoundEvent) {
        val name = event.clip.name
        val marks = SpeechMarks.read(night.dir)
        if (name in marks.heard || name in marks.dreams || !event.clip.exists()) return
        val heard = try {
            transcribe(event.clip)
        } catch (e: IOException) {
            val failures = (marks.failures[name] ?: 0) + 1
            SpeechMarks.update(night.dir) { it.copy(failures = it.failures + (name to failures)) }
            if (failures < MAX_FAILURES) throw e
            Log.w(TAG, "Giving up on $name", e)
            ""
        }
        SpeechMarks.update(night.dir) { it.copy(heard = it.heard + (name to heard)) }
    }

    private fun save(night: Night): Boolean {
        val marks = SpeechMarks.read(night.dir)
        val byName = night.events.associateBy { it.clip.name }
        val clips = voices(night).filter { it.clip.name !in marks.dreams && it.clip.exists() }
            .map { DreamFinder.Clip(it.clip.name, it.startedAt, it.endedAt, marks.heard[it.clip.name].orEmpty()) }
        val logs = DreamFinder.find(clips)
        val (clear, unclear) = logs.partition { it.match == DreamFinder.Match.YES }
        val found = clear.flatMap { log ->
            val id = DreamStore.create(dreams, night.id, log.clips.map { byName.getValue(it.name) }, log.heard, join)
            log.clips.map { it.name to id }
        }
        // Only what was said in a dream log is kept as text; other sleep talk is not written down.
        SpeechMarks.update(night.dir) { now ->
            now.copy(
                searched = true,
                dreams = now.dreams + found,
                unsure = unclear.map { log -> SpeechMarks.Unsure(log.clips.map { it.name }, log.heard) },
                heard = emptyMap(),
                failures = emptyMap(),
            )
        }
        return logs.isNotEmpty()
    }

    /** The user says [events] are a dream log. [heard] is null when nobody has listened to them yet. */
    fun mark(night: Night, events: List<SoundEvent>, heard: String?) {
        val id = DreamStore.create(dreams, night.id, events, heard, join)
        val names = events.map { it.clip.name }
        SpeechMarks.update(night.dir) { marks ->
            marks.copy(dreams = marks.dreams + names.map { it to id }, unsure = marks.unsure.filterNot { u -> u.clips.any { it in names } })
        }
    }

    companion object {
        private const val TAG = "DreamSearch"
        private const val MAX_FAILURES = 3
        val VOICES = setOf(SoundType.TALKING, SoundType.LAUGHING, SoundType.COUGHING)

        /** The user says [clips] are not a dream log after all, so they count as sleep talking. */
        fun dismiss(nightDir: File, clips: List<String>) = SpeechMarks.update(nightDir) { marks ->
            marks.copy(unsure = marks.unsure.filterNot { it.clips == clips })
        }

        /** Counts the clips of a dream that was not one as sleep talking again. */
        fun unmark(nightDir: File, dreamId: String) = SpeechMarks.update(nightDir) { marks ->
            marks.copy(dreams = marks.dreams.filterValues { it != dreamId })
        }
    }
}
