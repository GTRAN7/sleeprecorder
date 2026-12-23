package com.erictran.sleepsounds

import org.json.JSONObject
import java.io.File

/**
 * What was found when a night's clips were searched for dream logs, in `speech.json` next to
 * them. Kept apart from the list of events, which the recorder owns.
 */
data class SpeechMarks(
    /** The whole night has been searched. */
    val searched: Boolean = false,
    /** Clip name to the dream it became part of. Stays when that dream is deleted. */
    val dreams: Map<String, String> = emptyMap(),
    /** Clips that may be a dream log; the user is asked. */
    val unsure: List<Unsure> = emptyList(),
    /** What was heard so far, until the night has been searched. */
    val heard: Map<String, String> = emptyMap(),
    val failures: Map<String, Int> = emptyMap(),
) {
    data class Unsure(val clips: List<String>, val heard: String)

    companion object {
        private const val FILE = "speech.json"
        private val lock = Any()

        fun read(dir: File): SpeechMarks {
            val json = runCatching { JSONObject(File(dir, FILE).readText()) }.getOrNull() ?: return SpeechMarks()
            val unsure = json.optJSONArray("unsure")
            return SpeechMarks(
                searched = json.optBoolean("searched"),
                dreams = json.optJSONObject("dreams").map { o, key -> o.optString(key) },
                unsure = if (unsure == null) emptyList() else List(unsure.length()) { unsure.optJSONObject(it) }.mapNotNull { u ->
                    val clips = u?.optJSONArray("clips") ?: return@mapNotNull null
                    Unsure(List(clips.length()) { clips.optString(it) }, u.optString("heard"))
                },
                heard = json.optJSONObject("heard").map { o, key -> o.optString(key) },
                failures = json.optJSONObject("failures").map { o, key -> o.optInt(key) },
            )
        }

        fun update(dir: File, change: (SpeechMarks) -> SpeechMarks) = synchronized(lock) {
            if (!dir.exists()) return@synchronized
            val marks = change(read(dir))
            val json = JSONObject()
                .put("searched", marks.searched)
                .put("dreams", JSONObject(marks.dreams))
                .put("unsure", org.json.JSONArray(marks.unsure.map {
                    JSONObject().put("clips", org.json.JSONArray(it.clips)).put("heard", it.heard)
                }))
                .put("heard", JSONObject(marks.heard))
                .put("failures", JSONObject(marks.failures))
            NightStore.writeAtomically(File(dir, FILE), json.toString())
        }

        private fun <T> JSONObject?.map(value: (JSONObject, String) -> T): Map<String, T> =
            this?.keys()?.asSequence()?.associateWith { value(this, it) }.orEmpty()
    }
}
