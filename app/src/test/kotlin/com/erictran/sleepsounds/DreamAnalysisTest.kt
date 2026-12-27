package com.erictran.sleepsounds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DreamAnalysisTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun describesADreamInItsOwnWords() {
        val text = "Um, so I had this weird dream where I was in my old school and my brother was there. We were eating lunch. " +
            "Then the hallway turned into a beach, and I realized I was dreaming. It was nice."
        val d = DreamAnalysis.describe(text)
        assertEquals("I was in my old school…", d.title)
        assertEquals(listOf("Brother"), d.people)
        assertEquals(listOf("School", "Hallway", "Beach"), d.places)
        assertEquals(listOf("School or tests", "Things changing"), d.themes)
        assertEquals(Lucid.YES, d.lucid)
        assertTrue(d.summary.endsWith("Then the hallway turned into a beach, and I realized I was dreaming."))
        d.summary.split(". ").forEach { assertTrue("only the dreamer's words", it.trimEnd('.') in text) }
    }

    @Test
    fun tellsLucidDreamsFromOthers() {
        listOf("I knew I was dreaming", "and then I realized this is a dream so I flew", "I became lucid", "I realized that it was just a dream and kept going")
            .forEach { assertEquals(it, Lucid.YES, DreamAnalysis.describe(it).lucid) }
        listOf("I didn't know I was dreaming", "it wasn't lucid", "I never realized it was a dream").forEach { assertEquals(it, Lucid.NO, DreamAnalysis.describe(it).lucid) }
        listOf("I woke up and realized it was a dream", "there was a dog", "").forEach { assertEquals(it, Lucid.UNKNOWN, DreamAnalysis.describe(it).lucid) }
    }

    @Test
    fun namesAndPlaces() {
        val d = DreamAnalysis.describe("I was in Paris with Anna. Marcus said we had to go home. It did not work. My best friend had a dog.")
        assertEquals(listOf("Anna", "Marcus", "Best friend"), d.people)
        assertEquals(listOf("Paris", "Home"), d.places)
        assertEquals(listOf("Animals"), d.themes)
    }

    @Test
    fun nothingSaidMeansNothingListed() {
        assertEquals(DreamDetails("", "", emptyList(), emptyList(), emptyList(), Lucid.UNKNOWN), DreamAnalysis.describe(""))
        assertEquals(DreamDetails("Something about colors", "", emptyList(), emptyList(), emptyList(), Lucid.UNKNOWN), DreamAnalysis.describe("Something about colors."))
    }

    @Test
    fun repeatsNeedTwoDreams() {
        assertEquals(
            listOf(DreamAnalysis.Repeat("Water", 3), DreamAnalysis.Repeat("Falling", 2)),
            DreamAnalysis.repeats(listOf(listOf("Water", "Water", "Falling"), listOf("Water"), listOf("Falling", "Water"), listOf("Teeth"))),
        )
    }

    @Test
    fun morningDreamLogs() {
        assertTrue(DreamFinder.isMorning("Morning dream log. I was flying"))
        assertFalse(DreamFinder.isMorning("Dream log. It was morning"))
        assertEquals(DreamFinder.Match.YES, DreamFinder.match("Morning dream log I was flying"))
        assertEquals("I was flying", DreamFinder.dreamText("Morning dream log. I was flying"))
    }

    @Test
    fun correctionsStayAndTheRestFollowsTheText() {
        val clip = folder.newFile("clip.m4a")
        val root = File(folder.root, "dreams")
        DreamStore.create(root, "n", listOf(event(SoundType.TALKING, 1_795_000_000_000L, 1000, clip)), "dream log I was at the beach") { a, b -> a[0].copyTo(b) }
        fun dream() = DreamStore.loadAll(root).single()
        DreamStore.setDetails(dream(), dream().details.copy(title = "Seaside", people = listOf("Sam")))
        DreamStore.setText(dream(), "I was in a forest with my mother")
        val d = dream().details
        assertEquals("Seaside", d.title)
        assertEquals(listOf("Sam"), d.people)
        assertEquals(listOf("Forest"), d.places)
        assertEquals("dream log I was at the beach", dream().heard)
    }

    @Test
    fun checkInsAreAskedOnceAndCounted() {
        val dir = folder.newFolder("night")
        val asked = night(0, 8 * HOUR)
        assertTrue(CheckIn.isDue(asked, 9 * HOUR))
        assertFalse("too long ago", CheckIn.isDue(asked, 40 * HOUR))
        assertFalse("a short test", CheckIn.isDue(night(0, MINUTE), 2 * MINUTE))
        CheckIn.write(dir, CheckIn(dreamed = true, lucid = false, done = true))
        assertEquals(CheckIn(dreamed = true, lucid = false, done = true), CheckIn.read(dir))
        assertFalse(CheckIn.isDue(asked.copy(checkIn = CheckIn.read(dir)), 9 * HOUR))

        val nights = listOf(
            asked.copy(id = "a", checkIn = CheckIn(dreamed = true, lucid = true)), asked.copy(id = "b", checkIn = CheckIn(dreamed = false)),
            asked.copy(id = "c"), asked.copy(id = "d", checkIn = CheckIn(done = true)),
        )
        val told = Dream("x", dir, 0, "c", "", "I knew I was dreaming", true, 0, 0, 0f, 0f)
        assertEquals(DreamTrend(answered = 3, dreamed = 2, lucid = 2), dreamTrend(nights, listOf(told)))
    }
}
