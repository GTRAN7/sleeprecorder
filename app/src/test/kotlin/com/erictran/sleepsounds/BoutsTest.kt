package com.erictran.sleepsounds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoutsTest {
    @Test
    fun breathsJoinButLongPausesDoNotCount() {
        val tracker = BoutTracker()
        tracker.hear(0, 1_000)
        tracker.hear(4_000, 5_000)
        tracker.hear(65_000, 66_000)
        assertEquals(listOf(Bout(0, 5_000), Bout(65_000, 1_000)), tracker.bouts())
    }

    @Test
    fun recountsAnOldEpisodeFromTheScoreLog() {
        val start = 1_000_000L
        val log = sequenceOf(
            "ms,level_db,talk,laugh,snore",
            "10000,-60,0.00,0.00,0.50",
            "13000,-60,0.00,0.00,0.12",
            "14000,-60,0.90,0.00,0.12", // speech, not a faint snore
            "100000,-60,0.00,0.00,0.40",
            "100500,-6", // cut short when the app was killed
        )
        val heard = SnoreRecount.heardAt(log, start, gaps = listOf(Gap(50_000, 7_000)))
        assertEquals("sounds after a gap are later on the clock", listOf(start + 10_000, start + 13_000, start + 107_000), heard)

        val fixed = SnoreRecount.recount(event(SoundType.SNORING, start + 9_000, 98_500), heard)
        assertEquals(2, fixed.bouts.size)
        assertEquals(3_975L + 975L, fixed.durationMs)
        assertTrue(!SnoreRecount.needed(fixed))
    }

    @Test
    fun keepsTheOldLengthWhenThereIsNoLog() {
        val old = event(SoundType.SNORING, 5_000, 60_000)
        val fixed = SnoreRecount.recount(old, emptyList())
        assertEquals(60_000L, fixed.durationMs)
        assertTrue("not looked at again", !SnoreRecount.needed(fixed))
    }
}
