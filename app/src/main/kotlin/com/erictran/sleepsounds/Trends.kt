package com.erictran.sleepsounds

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** A night shorter than this was cut off or was a nap, and would drag every average down. */
const val MIN_TREND_NIGHT_MS = 3 * 60 * 60 * 1000L

/** Clips of one kind that follow each other this closely are one conversation or fit. */
private const val SAME_OCCASION_MS = 5_000L
private const val EVENING_HOUR = 18

/** Whether the night says something about how often sounds happen. */
fun Night.countsForTrends() = durationMs >= MIN_TREND_NIGHT_MS &&
    // Nights from version 0.1 kept full audio and were never analysed.
    events.none { it.type == SoundType.RECORDING || it.type == SoundType.UNKNOWN }

/** When each separate occasion of [type] began. Older versions split one conversation into many clips. */
fun Night.occasions(type: SoundType): List<Long> {
    val starts = mutableListOf<Long>()
    var lastEnd = Long.MIN_VALUE / 2
    for (event in heard.filter { it.type == type }.sortedBy { it.startedAt }) {
        if (event.startedAt - lastEnd >= SAME_OCCASION_MS) starts += event.startedAt
        lastEnd = maxOf(lastEnd, event.endedAt)
    }
    return starts
}

/** Snoring is measured in minutes; everything else in occasions. */
fun Night.amountOf(type: SoundType): Float =
    if (type == SoundType.SNORING) heard.filter { it.type == type }.sumOf { it.durationMs } / 60_000f
    else occasions(type).size.toFloat()

/** [amountOf] split over the clock hours, 0 to 23, in which it happened. */
fun Night.amountByHour(type: SoundType, zone: ZoneId = ZoneId.systemDefault()): FloatArray {
    val hours = FloatArray(24)
    if (type != SoundType.SNORING) {
        occasions(type).forEach { hours[hourOf(it, zone)]++ }
        return hours
    }
    for (bout in heard.filter { it.type == type }.flatMap { it.parts }) {
        var from = bout.startedAt
        while (from < bout.endedAt) {
            val to = minOf(nextHour(from, zone), bout.endedAt)
            hours[hourOf(from, zone)] += (to - from) / 60_000f
            from = to
        }
    }
    return hours
}

/** Clock hours during which any of the nights was recording, in order from the evening on. */
fun hoursCovered(nights: List<Night>, zone: ZoneId = ZoneId.systemDefault()): List<Int> {
    // Count hours from 6 PM so that a night runs forwards through midnight.
    val covered = BooleanArray(24)
    for (night in nights) {
        var at = night.startedAt
        while (at <= night.endTime()) {
            covered[(hourOf(at, zone) - EVENING_HOUR + 24) % 24] = true
            at = nextHour(at, zone)
        }
    }
    if (covered.none { it }) return emptyList()
    return (covered.indexOfFirst { it }..covered.indexOfLast { it }).map { (it + EVENING_HOUR) % 24 }
}

private fun hourOf(epochMs: Long, zone: ZoneId) = Instant.ofEpochMilli(epochMs).atZone(zone).hour

private fun nextHour(epochMs: Long, zone: ZoneId) =
    Instant.ofEpochMilli(epochMs).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()

/** How nights with a tag compare with nights without it. */
data class TagComparison(val tag: String, val with: Float, val withNights: Int, val without: Float, val withoutNights: Int)

/** Only tags with at least two nights on each side, as one night proves nothing. */
fun compareTags(nights: List<Night>, type: SoundType): List<TagComparison> =
    nights.flatMap { it.tags }.distinct().sorted().mapNotNull { tag ->
        val (with, without) = nights.partition { tag in it.tags }
        if (with.size < 2 || without.size < 2) return@mapNotNull null
        fun average(group: List<Night>) = group.map { it.amountOf(type) }.average().toFloat()
        TagComparison(tag, average(with), with.size, average(without), without.size)
    }

/** The few clips most worth hearing: favourites, then the clearest one of each kind. */
fun Night.highlights(max: Int = 3): List<SoundEvent> {
    val candidates = heard.filter { it.type != SoundType.RECORDING && it.type != SoundType.UNKNOWN }
    val clearest = candidates.groupBy { it.type }.toSortedMap(compareBy { HIGHLIGHT_ORDER.indexOf(it) })
        .values.mapNotNull { sameType -> sameType.maxByOrNull { it.clarityDb() } }
    return (candidates.filter { it.favorite } + clearest).distinctBy { it.clip }.take(max).sortedBy { it.startedAt }
}

private val HIGHLIGHT_ORDER = listOf(SoundType.LAUGHING, SoundType.TALKING, SoundType.SNORING, SoundType.COUGHING)

private fun SoundEvent.clarityDb() = (peakDb - floorDb).takeIf { it.isFinite() } ?: 0f
