package com.erictran.sleepsounds

/** One unbroken stretch of a sound, in clock time. */
data class Bout(val startedAt: Long, val durationMs: Long) {
    val endedAt get() = startedAt + durationMs
}

/**
 * Joins windows in which snoring was heard into bouts. The silence between two breaths belongs to
 * the snoring, a longer pause does not.
 */
class BoutTracker {
    private val finished = mutableListOf<Bout>()
    private var current: Bout? = null

    fun hear(from: Long, to: Long) {
        val open = current
        if (open != null && from - open.endedAt <= MAX_PAUSE_MS) {
            current = open.copy(durationMs = maxOf(open.endedAt, to) - open.startedAt)
        } else {
            open?.let { finished += it }
            current = Bout(from, to - from)
        }
    }

    fun bouts(): List<Bout> = finished + listOfNotNull(current)

    private companion object {
        const val MAX_PAUSE_MS = 10_000L
    }
}

/**
 * Works out the bouts of snoring episodes saved before version 0.8, which only stored when the
 * whole episode began and ended, from the night's score log.
 */
object SnoreRecount {
    /** Clock times at which a window that counts as snoring ended. */
    fun heardAt(lines: Sequence<String>, nightStartedAt: Long, gaps: List<Gap>): List<Long> =
        lines.mapNotNull { line ->
            val cells = line.split(',')
            // The heading, or a line that was cut short when the app was killed.
            if (cells.size < 5) return@mapNotNull null
            val ms = cells[0].toLongOrNull() ?: return@mapNotNull null
            val talk = cells[2].toFloatOrNull() ?: return@mapNotNull null
            val laugh = cells[3].toFloatOrNull() ?: return@mapNotNull null
            val snore = cells[4].toFloatOrNull() ?: return@mapNotNull null
            val cough = cells.getOrNull(5)?.toFloatOrNull() ?: 0f
            if (!Thresholds.kindOf(talk, laugh, snore, cough).isSnore) return@mapNotNull null
            nightStartedAt + ms + gaps.filter { it.atMs <= ms }.sumOf { it.lengthMs }
        }.toList()

    fun needed(event: SoundEvent) = event.type == SoundType.SNORING && event.bouts.isEmpty()

    fun recount(event: SoundEvent, heardAt: List<Long>): SoundEvent {
        val tracker = BoutTracker()
        val range = event.startedAt - SLACK_MS..event.startedAt + event.durationMs + SLACK_MS
        heardAt.forEach { if (it in range) tracker.hear(it - WINDOW_MS, it) }
        // Without a log to go by, keep the old length but mark the episode as looked at.
        val bouts = tracker.bouts().ifEmpty { listOf(Bout(event.startedAt, event.durationMs)) }
        return event.copy(startedAt = bouts.first().startedAt, durationMs = bouts.sumOf { it.durationMs }, bouts = bouts)
    }

    private const val SLACK_MS = 1_000L
    private val WINDOW_MS = AudioConfig.samplesToMs(YamnetClassifier.WINDOW_SAMPLES.toLong())
}
