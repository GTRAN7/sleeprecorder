package com.erictran.sleepsounds

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

object AudioConfig {
    const val SAMPLE_RATE = 16_000

    /** Length of the full-night segments that version 0.1 stored instead of clips. */
    const val LEGACY_SEGMENT_MS = 10 * 60 * 1000L

    fun samplesToMs(samples: Long) = samples * 1000 / SAMPLE_RATE
}

/** A stretch where the phone delivered no audio. [atMs] is the offset into the recorded audio. */
data class Gap(val atMs: Long, val lengthMs: Long)

enum class SoundType(val label: String) {
    TALKING("Talking"),
    LAUGHING("Laughing"),
    SNORING("Snoring"),
    COUGHING("Coughing"),

    /** A piece of a full-night recording made by version 0.1. */
    RECORDING("Full recording"),

    /** A clip whose details were lost because the night's event list is damaged. */
    UNKNOWN("Unsorted clip"),
}

data class SoundEvent(
    val type: SoundType,
    /** Clock time the sound began. */
    val startedAt: Long,
    /** How long the sound went on. For snoring, the total of its [bouts]. */
    val durationMs: Long,
    val clip: File,
    /** Length of the saved audio, which for snoring is only a sample of the episode. */
    val clipMs: Long,
    /**
     * Audio saved from before the sound was detected. Playback starts just after it, with an
     * option to hear it.
     */
    val leadInMs: Long = 0,
    /** Loudest sample in the clip in dBFS, or NaN when unknown. Used to boost quiet clips on playback. */
    val peakDb: Float,
    /** Background noise level around the clip in dBFS, or NaN when unknown. Limits the playback boost. */
    val floorDb: Float,
    /** Rough number of snores in a snoring episode or coughs in a fit, 0 for other types. */
    val count: Int,
    /** The stretches of actual snoring inside a snoring episode. Empty for other types. */
    val bouts: List<Bout> = emptyList(),
    val favorite: Boolean = false,
    /** Marked by the user as not a real sound: kept, but left out of every count. */
    val rejected: Boolean = false,
    /** The dream in the journal that this clip is part of. */
    val dreamId: String? = null,
) {
    /** When the sound was going on: its bouts, or all of it. */
    val parts: List<Bout> get() = bouts.ifEmpty { listOf(Bout(startedAt, durationMs)) }

    val endedAt get() = parts.last().endedAt
}

data class Night(
    val id: String,
    val dir: File,
    val startedAt: Long,
    /** Null when recording was cut off before it could be stopped cleanly. */
    val endedAt: Long?,
    val durationMs: Long,
    val gaps: List<Gap>,
    val events: List<SoundEvent>,
    val sizeBytes: Long,
    /** Why recording ended before it was stopped, when known. */
    val stopReason: String? = null,
    /** How long the phone kept the microphone from the app, so that only silence was recorded. */
    val blockedMs: Long = 0,
    val tags: Set<String> = emptySet(),
    val note: String = "",
    /** Clips that may be a dream log; the user is asked. */
    val unsure: List<SpeechMarks.Unsure> = emptyList(),
    val checkIn: CheckIn = CheckIn(),
) {
    /** The events that count: no false alarms, and no dream logs, which are said while awake. */
    val heard: List<SoundEvent> get() = events.filterNot { it.rejected || it.dreamId != null }
}

/**
 * One folder per night under the app's private storage: `night.json`, `events.json`, one
 * `clip_NNNN.m4a` per event, `notes.json` (what the user wrote about the night),
 * `speech.json` (which clips are dream logs, see [SpeechMarks]) and `scores.csv`
 * (what the classifier heard, for tuning; compressed once the night is over). A clip being
 * written carries a `.part` suffix until it is finalised, because an unfinalised MP4 cannot be
 * played.
 */
object NightStore {
    private const val TAG = "NightStore"
    private const val META = "night.json"
    private const val EVENTS = "events.json"
    private const val EVENTS_BEFORE_RECOUNT = "events.before-recount.json"
    private const val NOTES = "notes.json"
    private const val SCORES = "scores.csv"
    private const val SCORES_GZ = "scores.csv.gz"
    private const val PART = ".part"
    private const val NEW_NIGHT_GRACE_MS = 60_000L
    private val idFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss", Locale.US)

    /** Held while an existing night's files are rewritten. */
    private val editLock = Any()

    fun root(context: Context) = File(context.filesDir, "nights")

    fun create(root: File, startedAt: Long): File = File(root, idFor(startedAt)).apply { mkdirs() }

    fun idFor(startedAt: Long): String = Instant.ofEpochMilli(startedAt).atZone(ZoneId.systemDefault()).format(idFormat)

    fun startTimeFromId(id: String): Long? = runCatching {
        LocalDateTime.parse(id, idFormat).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()

    fun partFile(dir: File, index: Int) = File(dir, String.format(Locale.US, "clip_%04d.m4a", index) + PART)

    fun scoreLog(dir: File) = File(dir, SCORES)

    /** Renames a finished `.part` file to its final name and returns it. */
    fun finalise(part: File): File =
        File(part.parentFile, part.name.removeSuffix(PART)).also {
            if (!part.renameTo(it)) throw IOException("Could not rename $part")
        }

    fun writeMeta(
        dir: File,
        startedAt: Long,
        endedAt: Long?,
        samples: Long,
        gaps: List<Gap>,
        stopReason: String? = null,
        blockedMs: Long = 0,
    ) {
        val json = JSONObject()
            .put("startedAt", startedAt)
            .put("samples", samples)
            .put("gaps", JSONArray(gaps.map { JSONObject().put("atMs", it.atMs).put("lengthMs", it.lengthMs) }))
        if (endedAt != null) json.put("endedAt", endedAt)
        if (stopReason != null) json.put("stopReason", stopReason)
        if (blockedMs > 0) json.put("blockedMs", blockedMs)
        writeAtomically(File(dir, META), json.toString())
    }

    fun writeEvents(dir: File, events: List<SoundEvent>) {
        val json = JSONArray(
            events.map { event ->
                JSONObject()
                    .put("type", event.type.name)
                    .put("startedAt", event.startedAt)
                    .put("durationMs", event.durationMs)
                    .put("file", event.clip.name)
                    .put("clipMs", event.clipMs)
                    .put("count", event.count)
                    .put("leadInMs", event.leadInMs)
                    .apply {
                        if (event.peakDb.isFinite()) put("peakDb", event.peakDb.toDouble())
                        if (event.floorDb.isFinite()) put("floorDb", event.floorDb.toDouble())
                        if (event.favorite) put("favorite", true)
                        if (event.rejected) put("rejected", true)
                        if (event.bouts.isNotEmpty()) {
                            // Pairs of start, counted from the start of the event, and length.
                            put("bouts", JSONArray(event.bouts.map { JSONArray(listOf(it.startedAt - event.startedAt, it.durationMs)) }))
                        }
                    }
            },
        )
        writeAtomically(File(dir, EVENTS), json.toString())
    }

    /** The old contents survive if the phone dies or runs out of space halfway. */
    fun writeAtomically(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) throw IOException("Could not replace $target")
    }

    /**
     * Loads every stored night, newest first. [activeId] is the night being recorded right now,
     * which is skipped. Leftovers from a recording that was killed are tidied up on the way.
     * [explainExit] says why the app's process ended after a given time, if that is known.
     */
    fun loadAll(root: File, activeId: String?, explainExit: (Long) -> String?): List<Night> =
        root.listFiles { f -> f.isDirectory && f.name != activeId }
            .orEmpty()
            .mapNotNull { dir ->
                // One damaged night must not take the others down with it.
                runCatching { load(dir, explainExit) }.onFailure { Log.e(TAG, "Could not load $dir", it) }.getOrNull()
            }
            .sortedByDescending { it.startedAt }

    private fun load(dir: File, explainExit: (Long) -> String?): Night? {
        dir.listFiles { f -> f.name.endsWith(PART) }?.forEach { it.delete() }
        var meta = readObject(File(dir, META))
        if (meta == null) {
            // Only an empty leftover is removed; saved clips are kept even if their details are
            // unreadable. A brand-new folder is a recording that is just starting.
            if (dir.listFiles { f -> f.name.endsWith(".m4a") }.isNullOrEmpty()) {
                if (System.currentTimeMillis() - dir.lastModified() > NEW_NIGHT_GRACE_MS) dir.deleteRecursively()
                return null
            }
            meta = JSONObject()
        }
        val startedAt = meta.optLong("startedAt", startTimeFromId(dir.name) ?: dir.lastModified())
        val endedAt = meta.optLong("endedAt").takeIf { it > 0 }
        if (endedAt == null && !meta.has("stopReason")) {
            // Ask Android why the recording process ended, and keep the answer: it only
            // remembers the last few exits.
            explainExit(startedAt)?.let {
                meta.put("stopReason", it)
                runCatching { writeAtomically(File(dir, META), meta.toString()) }
            }
        }
        val durationMs = AudioConfig.samplesToMs(meta.optLong("samples"))
        val notes = readObject(File(dir, NOTES))
        val marks = SpeechMarks.read(dir)
        val events = if (File(dir, EVENTS).exists()) readEvents(dir) else legacyEvents(dir, startedAt, durationMs)
        return Night(
            id = dir.name,
            dir = dir,
            startedAt = startedAt,
            endedAt = endedAt,
            durationMs = durationMs,
            gaps = readGaps(meta),
            events = events.map { it.copy(dreamId = marks.dreams[it.clip.name]) },
            sizeBytes = dir.listFiles().orEmpty().sumOf { it.length() },
            stopReason = meta.optString("stopReason").ifEmpty { null }?.let(ExitReasons::readable),
            blockedMs = meta.optLong("blockedMs"),
            tags = notes?.optJSONArray("tags")?.let { tags -> List(tags.length()) { tags.optString(it) }.toSet() }.orEmpty(),
            note = notes?.optString("note").orEmpty(),
            // A clip may have been deleted since.
            unsure = marks.unsure.filter { u -> u.clips.all { File(dir, it).exists() } },
            checkIn = CheckIn.read(dir),
        )
    }

    private fun readObject(file: File): JSONObject? = runCatching { JSONObject(file.readText()) }.getOrNull()

    private fun readGaps(meta: JSONObject): List<Gap> {
        val json = meta.optJSONArray("gaps") ?: return emptyList()
        return List(json.length()) { json.optJSONObject(it) }
            .mapNotNull { it?.let { gap -> Gap(gap.optLong("atMs"), gap.optLong("lengthMs")) } }
    }

    private fun readEvents(dir: File): List<SoundEvent> {
        val json = runCatching { JSONArray(File(dir, EVENTS).readText()) }.getOrNull() ?: return unsortedClips(dir)
        return List(json.length()) { json.optJSONObject(it) }.mapNotNull { e ->
            runCatching { e?.let { readEvent(dir, it) } }
                .onFailure { Log.w(TAG, "Skipped a damaged event in $dir", it) }.getOrNull()
        }
    }

    private fun readEvent(dir: File, e: JSONObject): SoundEvent? {
        val clip = File(dir, e.getString("file"))
        val type = SoundType.entries.firstOrNull { it.name == e.getString("type") }
        if (type == null || !clip.exists()) return null
        val startedAt = e.getLong("startedAt")
        val bouts = e.optJSONArray("bouts")
        return SoundEvent(
            type = type,
            startedAt = startedAt,
            durationMs = e.getLong("durationMs"),
            clip = clip,
            clipMs = e.getLong("clipMs"),
            leadInMs = e.optLong("leadInMs"),
            peakDb = e.optDouble("peakDb").toFloat(),
            floorDb = e.optDouble("floorDb").toFloat(),
            count = e.optInt("count"),
            bouts = if (bouts == null) emptyList() else List(bouts.length()) {
                val bout = bouts.getJSONArray(it)
                Bout(startedAt + bout.getLong(0), bout.getLong(1))
            },
            favorite = e.optBoolean("favorite"),
            rejected = e.optBoolean("rejected"),
        )
    }

    /** The clips of a night whose event list cannot be read, so that they can still be played. */
    private fun unsortedClips(dir: File): List<SoundEvent> =
        dir.listFiles { f -> f.name.startsWith("clip_") && f.name.endsWith(".m4a") }.orEmpty().sortedBy { it.name }.map {
            SoundEvent(SoundType.UNKNOWN, it.lastModified(), 0, it, 0, peakDb = Float.NaN, floorDb = Float.NaN, count = 0)
        }

    /** Version 0.1 kept the whole night as 10-minute `seg_NNN.m4a` files; show each as one clip. */
    private fun legacyEvents(dir: File, startedAt: Long, durationMs: Long): List<SoundEvent> {
        val segments = dir.listFiles { f -> f.name.startsWith("seg_") && f.name.endsWith(".m4a") }
            .orEmpty().sortedBy { it.name }
        return segments.mapIndexed { i, file ->
            val offset = i * AudioConfig.LEGACY_SEGMENT_MS
            val length = if (i == segments.lastIndex && durationMs > offset) durationMs - offset
            else AudioConfig.LEGACY_SEGMENT_MS
            SoundEvent(SoundType.RECORDING, startedAt + offset, length, file, length, peakDb = Float.NaN, floorDb = Float.NaN, count = 0)
        }
    }

    /**
     * Brings nights from older versions up to date and compresses the score logs of finished
     * nights. Returns whether anything shown to the user changed.
     */
    fun maintain(nights: List<Night>): Boolean {
        var changed = false
        for (night in nights) {
            runCatching {
                if (night.events.any(SnoreRecount::needed)) {
                    recountSnoring(night)
                    changed = true
                }
                compressScores(night.dir)
            }.onFailure { Log.w(TAG, "Could not tidy ${night.dir}", it) }
        }
        return changed
    }

    private fun recountSnoring(night: Night) = synchronized(editLock) {
        val heardAt = openScores(night.dir)?.use { SnoreRecount.heardAt(it.lineSequence(), night.startedAt, night.gaps) }.orEmpty()
        val original = File(night.dir, EVENTS_BEFORE_RECOUNT)
        if (!original.exists()) File(night.dir, EVENTS).copyTo(original)
        writeEvents(night.dir, readEvents(night.dir).map { if (SnoreRecount.needed(it)) SnoreRecount.recount(it, heardAt) else it })
    }

    private fun openScores(dir: File) = when {
        scoreLog(dir).exists() -> scoreLog(dir).bufferedReader()
        File(dir, SCORES_GZ).exists() -> GZIPInputStream(File(dir, SCORES_GZ).inputStream()).bufferedReader()
        else -> null
    }

    private fun compressScores(dir: File) {
        val plain = scoreLog(dir)
        if (!plain.exists()) return
        val tmp = File(dir, "$SCORES_GZ.tmp")
        GZIPOutputStream(tmp.outputStream()).use { out -> plain.inputStream().use { it.copyTo(out) } }
        if (tmp.renameTo(File(dir, SCORES_GZ))) plain.delete()
    }

    fun delete(night: Night) {
        night.dir.deleteRecursively()
    }

    fun deleteEvent(night: Night, event: SoundEvent) {
        editEvents(night) { events -> events.filterNot { it.clip.name == event.clip.name } }
        event.clip.delete()
    }

    fun setFavorite(night: Night, event: SoundEvent, favorite: Boolean) =
        editEvent(night, event) { it.copy(favorite = favorite) }

    fun setRejected(night: Night, event: SoundEvent, rejected: Boolean) =
        editEvent(night, event) { it.copy(rejected = rejected) }

    private fun editEvent(night: Night, event: SoundEvent, change: (SoundEvent) -> SoundEvent) =
        editEvents(night) { events -> events.map { if (it.clip.name == event.clip.name) change(it) else it } }

    /** Starts from what is on disk, because the caller's copy of the night may be out of date. */
    private fun editEvents(night: Night, change: (List<SoundEvent>) -> List<SoundEvent>) = synchronized(editLock) {
        val current = if (File(night.dir, EVENTS).exists()) readEvents(night.dir) else night.events
        writeEvents(night.dir, change(current))
    }

    fun writeNotes(night: Night, tags: Set<String>, note: String) = synchronized(editLock) {
        writeAtomically(File(night.dir, NOTES), JSONObject().put("tags", JSONArray(tags.toList())).put("note", note).toString())
    }
}
