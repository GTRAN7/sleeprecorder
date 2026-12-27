package com.erictran.sleepsounds

import org.json.JSONObject
import java.io.File

/** The morning questions about a night. Null means not answered. */
data class CheckIn(
    val dreamed: Boolean? = null,
    val lucid: Boolean? = null,
    /** Asked only when the app played sounds that night. */
    val heardSound: Boolean? = null,
    val wokeMe: Boolean? = null,
    /** No more questions about this night. */
    val done: Boolean = false,
) {
    companion object {
        private const val FILE = "checkin.json"

        /** Shorter recordings are tests or naps. */
        const val MIN_NIGHT_MS = 60 * 60 * 1000L
        private const val ASK_WITHIN_MS = 18 * 60 * 60 * 1000L

        fun read(dir: File): CheckIn {
            val json = runCatching { JSONObject(File(dir, FILE).readText()) }.getOrNull() ?: return CheckIn()
            fun answer(name: String) = if (json.has(name)) json.optBoolean(name) else null
            return CheckIn(answer("dreamed"), answer("lucid"), answer("heardSound"), answer("wokeMe"), json.optBoolean("done"))
        }

        fun write(dir: File, checkIn: CheckIn) {
            if (!dir.exists()) return
            val json = JSONObject().put("done", checkIn.done)
            // JSONObject leaves out nulls.
            checkIn.dreamed?.let { json.put("dreamed", it) }
            checkIn.lucid?.let { json.put("lucid", it) }
            checkIn.heardSound?.let { json.put("heardSound", it) }
            checkIn.wokeMe?.let { json.put("wokeMe", it) }
            NightStore.writeAtomically(File(dir, FILE), json.toString())
        }

        /** Whether to ask about [night] now. */
        fun isDue(night: Night, now: Long) =
            !night.checkIn.done && night.durationMs >= MIN_NIGHT_MS && now - night.endTime() in 0..ASK_WITHIN_MS
    }
}

/** Of the nights with an answer, how many had a dream and how many a lucid one. */
data class DreamTrend(val answered: Int, val dreamed: Int, val lucid: Int)

fun dreamTrend(nights: List<Night>, dreams: List<Dream>): DreamTrend {
    val byNight = dreams.groupBy { it.nightId }
    // A dream log is an answer too.
    val dreamed = nights.associateWith { it.checkIn.dreamed ?: if (it.id in byNight) true else null }.filterValues { it != null }
    return DreamTrend(
        answered = dreamed.size,
        dreamed = dreamed.count { it.value == true },
        lucid = dreamed.count { (night, had) ->
            had == true && (night.checkIn.lucid ?: byNight[night.id].orEmpty().any { it.details.lucid == Lucid.YES })
        },
    )
}
