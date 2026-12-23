package com.erictran.sleepsounds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendsTest {
    @Test
    fun shortAndUnanalysedNightsAreLeftOut() {
        assertFalse(night(0, 35 * MINUTE).countsForTrends())
        assertTrue(night(0, 8 * HOUR).countsForTrends())
        assertFalse(night(0, 8 * HOUR, listOf(event(SoundType.RECORDING, 0, 1))).countsForTrends())
    }

    @Test
    fun clipsOfOneConversationCountOnce() {
        val events = listOf(
            event(SoundType.TALKING, 0, 10_000),
            event(SoundType.TALKING, 12_000, 10_000),
            event(SoundType.TALKING, 60_000, 10_000),
            event(SoundType.TALKING, 90_000, 10_000).copy(rejected = true),
        )
        assertEquals(2f, night(0, 8 * HOUR, events).amountOf(SoundType.TALKING))
    }

    @Test
    fun snoringIsSplitOverTheHoursItHappenedIn() {
        val from = at("2026-12-01T01:50:00")
        val snoring = event(SoundType.SNORING, from, 30 * MINUTE, bouts = listOf(Bout(from, 20 * MINUTE), Bout(from + 90 * MINUTE, 10 * MINUTE)))
        val hours = night(at("2026-12-01T00:00:00"), 8 * HOUR, listOf(snoring)).amountByHour(SoundType.SNORING, UTC)
        assertEquals(10f, hours[1], 0.01f)
        assertEquals(10f, hours[2], 0.01f)
        assertEquals(10f, hours[3], 0.01f)
        assertEquals(30f, hours.sum(), 0.01f)
    }

    @Test
    fun hoursRunThroughMidnightAndCoverVeryLongNights() {
        assertEquals(listOf(23, 0, 1, 2), hoursCovered(listOf(night(at("2026-12-01T23:30:00"), 3 * HOUR)), UTC))
        val long = hoursCovered(listOf(night(at("2026-12-01T04:20:00"), 21 * HOUR)), UTC)
        assertTrue("noon is on the chart", 12 in long)
    }

    @Test
    fun tagsNeedTwoNightsOnEachSide() {
        fun talking(n: Int, vararg tags: String) =
            night(0, 8 * HOUR, List(n) { event(SoundType.TALKING, it * HOUR, 1_000) }, tags.toSet())
        val nights = listOf(talking(4, "Alcohol"), talking(6, "Alcohol", "Stressed"), talking(1), talking(2))
        assertEquals(listOf(TagComparison("Alcohol", 5f, 2, 1.5f, 2)), compareTags(nights, SoundType.TALKING))
    }

    @Test
    fun highlightsPreferFavouritesAndSkipFalseAlarms() {
        val favourite = event(SoundType.TALKING, 1_000, 1_000).copy(favorite = true, peakDb = -50f)
        val clear = event(SoundType.TALKING, 2_000, 1_000)
        val fake = event(SoundType.LAUGHING, 3_000, 1_000).copy(rejected = true)
        assertEquals(listOf(favourite, clear), night(0, HOUR, listOf(clear, favourite, fake)).highlights())
    }

    @Test
    fun stopsAtWhicheverLimitComesFirst() {
        val start = at("2026-12-01T23:00:00")
        assertNull(AppSettings.runTimeMs(start, 0, null, UTC))
        assertEquals(12 * HOUR, AppSettings.runTimeMs(start, 12, null, UTC))
        assertEquals("next morning", 10 * HOUR, AppSettings.runTimeMs(start, 12, 9 * 60, UTC))
        assertEquals("same day", 2 * HOUR, AppSettings.runTimeMs(at("2026-12-01T07:00:00"), 0, 9 * 60, UTC))
    }
}
