package com.erictran.sleepsounds

import android.content.Context
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** The user's choices, kept in shared preferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Hours after which recording stops by itself, 0 for never. */
    var stopAfterHours: Int
        get() = prefs.getInt("stopAfterHours", DEFAULT_STOP_AFTER_HOURS)
        set(value) = prefs.edit().putInt("stopAfterHours", value).apply()

    /** Minute of the day at which recording stops by itself, or null. */
    var stopAtMinute: Int?
        get() = prefs.getInt("stopAtMinute", -1).takeIf { it >= 0 }
        set(value) = prefs.edit().putInt("stopAtMinute", value ?: -1).apply()

    /** Minutes to wait after Start before detecting anything. 0, the default, misses nothing. */
    var detectAfterMinutes: Int
        get() = prefs.getInt("detectAfterMinutes", 0)
        set(value) = prefs.edit().putInt("detectAfterMinutes", value).apply()

    var sleepSavingHintHidden: Boolean
        get() = prefs.getBoolean("sleepSavingHintHidden", false)
        set(value) = prefs.edit().putBoolean("sleepSavingHintHidden", value).apply()

    /** Nights from before dream logs existed are not searched for them, except the last day's. */
    val dreamsSince: Long
        get() = prefs.getLong("dreamsSince", 0).takeIf { it > 0 } ?: (System.currentTimeMillis() - 24 * 3_600_000L).also {
            prefs.edit().putLong("dreamsSince", it).apply()
        }

    val detectAfterMs get() = detectAfterMinutes * 60_000L

    /** How long a recording started at [startedAt] may run, or null for no limit. */
    fun runTimeMs(startedAt: Long): Long? = runTimeMs(startedAt, stopAfterHours, stopAtMinute, ZoneId.systemDefault())

    companion object {
        const val DEFAULT_STOP_AFTER_HOURS = 12

        /** Whichever of the two limits comes first. */
        fun runTimeMs(startedAt: Long, afterHours: Int, atMinute: Int?, zone: ZoneId): Long? {
            val byLength = if (afterHours > 0) afterHours * 3_600_000L else null
            val byClock = atMinute?.let {
                val start = Instant.ofEpochMilli(startedAt).atZone(zone)
                val today = start.with(LocalTime.of(it / 60, it % 60))
                val stop = if (today.isAfter(start)) today else today.plusDays(1)
                stop.toInstant().toEpochMilli() - startedAt
            }
            return listOfNotNull(byLength, byClock).minOrNull()
        }
    }
}
