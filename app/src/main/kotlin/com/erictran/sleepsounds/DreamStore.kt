package com.erictran.sleepsounds

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** A dream the user described out loud. */
data class Dream(
    val id: String,
    val dir: File,
    val startedAt: Long,
    /** The night it was recorded in, which may have been deleted since. */
    val nightId: String,
    /** Exactly what the recogniser heard. Never changed. */
    val heard: String,
    /** The dream as shown, which the user can edit. */
    val text: String,
    /** False while the audio still has to be turned into text. */
    val transcribed: Boolean,
    val audioMs: Long,
    val leadInMs: Long,
    val peakDb: Float,
    val floorDb: Float,
    /** What the dream was about, with the user's corrections. */
    val details: DreamDetails = DreamAnalysis.describe(text),
) {
    val morning get() = DreamFinder.isMorning(heard)

    val audio get() = File(dir, DreamStore.AUDIO)

    /** For the clip player. */
    fun asEvent() = SoundEvent(SoundType.TALKING, startedAt, audioMs - leadInMs, audio, audioMs, leadInMs, peakDb, floorDb, count = 0)
}

/**
 * The dream journal: one folder per dream with `dream.json` and its own copy of the audio, apart
 * from the nights so that deleting a night never deletes a dream.
 */
object DreamStore {
    const val AUDIO = "audio.m4a"
    private const val META = "dream.json"
    private const val TAG = "DreamStore"
    private const val NEW = ".new"
    private val lock = Any()

    fun root(context: Context) = File(context.filesDir, "dreams")

    fun loadAll(root: File): List<Dream> =
        root.listFiles { f -> f.isDirectory && !f.name.endsWith(NEW) }.orEmpty().mapNotNull { dir ->
            runCatching { load(dir) }.onFailure { Log.e(TAG, "Could not load $dir", it) }.getOrNull()
        }.sortedByDescending { it.startedAt }

    private fun load(dir: File): Dream {
        // Even a dream whose details are damaged still has its audio.
        val json = runCatching { JSONObject(File(dir, META).readText()) }.getOrElse { JSONObject() }
        val text = json.optString("text")
        return Dream(
            id = dir.name,
            dir = dir,
            startedAt = json.optLong("startedAt", NightStore.startTimeFromId(dir.name) ?: dir.lastModified()),
            nightId = json.optString("nightId"),
            heard = json.optString("heard"),
            text = text,
            transcribed = json.optBoolean("transcribed"),
            audioMs = json.optLong("audioMs"),
            leadInMs = json.optLong("leadInMs"),
            peakDb = json.optDouble("peakDb").toFloat(),
            floorDb = json.optDouble("floorDb").toFloat(),
            details = corrected(DreamAnalysis.describe(text), json.optJSONObject("details")),
        )
    }

    /** Only what the user changed is stored; the rest follows the text. */
    private fun corrected(found: DreamDetails, by: JSONObject?): DreamDetails {
        if (by == null) return found
        fun list(name: String, otherwise: List<String>) =
            by.optJSONArray(name)?.let { a -> List(a.length()) { a.optString(it) } } ?: otherwise
        return DreamDetails(
            title = by.optString("title", found.title),
            summary = by.optString("summary", found.summary),
            people = list("people", found.people),
            places = list("places", found.places),
            themes = list("themes", found.themes),
            lucid = Lucid.entries.firstOrNull { it.name == by.optString("lucid") } ?: found.lucid,
        )
    }

    fun setDetails(dream: Dream, details: DreamDetails) = edit(dream) { json ->
        val by = json.optJSONObject("details") ?: JSONObject()
        val before = dream.details
        if (details.title != before.title) by.put("title", details.title)
        if (details.summary != before.summary) by.put("summary", details.summary)
        if (details.people != before.people) by.put("people", JSONArray(details.people))
        if (details.places != before.places) by.put("places", JSONArray(details.places))
        if (details.themes != before.themes) by.put("themes", JSONArray(details.themes))
        if (details.lucid != before.lucid) by.put("lucid", details.lucid.name)
        json.put("details", by)
    }

    /**
     * Saves the dream told in [events] and returns its id. [heard] is null when nobody has
     * listened to it yet. [join] puts the clips' audio into one file. Doing the same again
     * returns the dream that is already there, with any edits.
     */
    fun create(root: File, nightId: String, events: List<SoundEvent>, heard: String?, join: (List<File>, File) -> Unit): String =
        synchronized(lock) {
            val first = events.first()
            var startedAt = first.startedAt
            while (true) {
                val existing = File(root, NightStore.idFor(startedAt))
                if (!existing.exists()) break
                val there = load(existing)
                if (there.nightId == nightId && there.startedAt == first.startedAt) return there.id
                startedAt += 1000
            }
            val dir = File(root, NightStore.idFor(startedAt))
            // Built under another name first, so that a half-written dream is never shown.
            val staging = File(root, dir.name + NEW).apply { deleteRecursively() }
            if (!staging.mkdirs()) throw IOException("Could not create $staging")
            join(events.map { it.clip }, File(staging, AUDIO))
            val json = JSONObject()
                .put("startedAt", first.startedAt)
                .put("nightId", nightId)
                .put("heard", heard.orEmpty())
                .put("text", heard?.let(DreamFinder::dreamText).orEmpty())
                .put("transcribed", heard != null)
                .put("audioMs", events.sumOf { it.clipMs })
                .put("leadInMs", first.leadInMs)
            events.map { it.peakDb }.filterNot { it.isNaN() }.maxOrNull()?.let { json.put("peakDb", it.toDouble()) }
            events.map { it.floorDb }.filterNot { it.isNaN() }.minOrNull()?.let { json.put("floorDb", it.toDouble()) }
            NightStore.writeAtomically(File(staging, META), json.toString())
            if (!staging.renameTo(dir)) throw IOException("Could not save $dir")
            dir.name
        }

    fun setText(dream: Dream, text: String) = edit(dream) { it.put("text", text) }

    /** Fills in what was heard, but leaves anything the user has written in the meantime. */
    fun setHeard(dream: Dream, heard: String) = edit(dream) {
        it.put("heard", heard).put("transcribed", true)
        if (it.optString("text").isBlank()) it.put("text", DreamFinder.dreamText(heard))
    }

    private fun edit(dream: Dream, change: (JSONObject) -> Unit) = synchronized(lock) {
        val file = File(dream.dir, META)
        if (!dream.dir.exists()) return@synchronized
        val json = runCatching { JSONObject(file.readText()) }.getOrElse {
            JSONObject().put("startedAt", dream.startedAt).put("nightId", dream.nightId)
        }
        change(json)
        NightStore.writeAtomically(file, json.toString())
    }

    fun delete(dream: Dream) = synchronized(lock) { dream.dir.deleteRecursively() }
}
