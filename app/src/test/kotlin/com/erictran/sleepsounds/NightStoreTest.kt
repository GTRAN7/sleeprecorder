package com.erictran.sleepsounds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NightStoreTest {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var root: File
    private lateinit var dreams: File
    private val start = 1_795_000_000_000L

    @Before
    fun setUp() {
        root = folder.newFolder("nights")
        dreams = folder.newFolder("dreams")
    }

    private fun load(explain: (Long) -> String? = { null }) = NightStore.loadAll(root, null, explain)

    private fun save(startedAt: Long = start, vararg types: SoundType = arrayOf(SoundType.TALKING, SoundType.SNORING)): File {
        val dir = NightStore.create(root, startedAt)
        NightStore.writeMeta(dir, startedAt, startedAt + HOUR, 16_000L * 3600, listOf(Gap(5, 6)), blockedMs = 7)
        NightStore.writeEvents(dir, types.mapIndexed { i, type ->
            val clip = File(dir, "clip_000$i.m4a").apply { writeText("audio $i") }
            val from = startedAt + (i + 1) * MINUTE
            event(type, from, 9_000, clip, if (type == SoundType.SNORING) listOf(Bout(from, 4_000), Bout(from + 20_000, 5_000)) else emptyList())
        })
        return dir
    }

    @Test
    fun whatIsSavedComesBack() {
        save()
        val night = load().single()
        assertEquals(HOUR, night.durationMs)
        assertEquals(listOf(Gap(5, 6)), night.gaps)
        assertEquals(7L, night.blockedMs)
        val snoring = night.events.last()
        assertEquals(2, snoring.bouts.size)
        assertEquals(snoring.startedAt + 25_000, snoring.endedAt)
        assertEquals(-20f, snoring.peakDb)
    }

    @Test
    fun oneDamagedEventOrNightDoesNotHideTheOthers() {
        save()
        val broken = save(start + 24 * HOUR)
        File(broken, "events.json").writeText("""[{"type":"TALKING"},{"type":"TALKING","startedAt":1,"durationMs":2,"clipMs":2,"file":"clip_0000.m4a"}]""")
        File(broken, "night.json").writeText("""{"startedAt":$start,"gaps":[3]}""")
        val nights = load()
        assertEquals(2, nights.size)
        assertEquals(listOf(1, 2), nights.map { it.events.size }.sorted())
    }

    @Test
    fun clipsSurviveAnUnreadableEventList() {
        val dir = save()
        File(dir, "events.json").writeText("")
        assertEquals(listOf(SoundType.UNKNOWN, SoundType.UNKNOWN), load().single().events.map { it.type })
    }

    @Test
    fun aNightThatIsJustStartingIsNotCleanedUp() {
        val fresh = NightStore.create(root, start)
        assertTrue(load().isEmpty())
        assertTrue(fresh.exists())
        fresh.setLastModified(System.currentTimeMillis() - HOUR)
        load()
        assertFalse(fresh.exists())
    }

    @Test
    fun remembersWhyANightWasCutOff() {
        val dir = NightStore.create(root, start)
        NightStore.writeMeta(dir, start, null, 0, emptyList())
        assertEquals("because", load { "because" }.single().stopReason)
        val again = load { null }.single()
        assertEquals("because", again.stopReason)
        assertNull(again.endedAt)
    }

    @Test
    fun oldForceStopReasonsAreReworded() {
        val old = "at 1:22 AM, it was force-stopped ([FORCE STOP] stop com.erictran.sleepsounds due to from pid 1568 (system))."
        assertEquals("at 1:22 AM, the phone closed the app, most likely because of its Sleep saving mode.", ExitReasons.readable(old))
        assertEquals("anything else", ExitReasons.readable("anything else"))
    }

    @Test
    fun editsBuildOnEachOtherEvenFromAnOldCopy() {
        save()
        val old = load().single()
        NightStore.setFavorite(old, old.events[0], true)
        NightStore.setRejected(old, old.events[1], true)
        NightStore.writeNotes(old, setOf("Alcohol"), "two beers")
        val now = load().single()
        assertTrue(now.events[0].favorite)
        assertEquals(1, now.heard.size)
        assertEquals("two beers", now.note)
        NightStore.deleteEvent(old, old.events[1])
        val left = load().single()
        assertTrue("still a favourite", left.events.single().favorite)
        assertFalse(old.events[1].clip.exists())
    }

    @Test
    fun maintenanceRecountsOnceAndCompressesTheLog() {
        val dir = save(start, SoundType.SNORING)
        val clip = File(dir, "clip_0000.m4a")
        NightStore.writeEvents(dir, listOf(event(SoundType.SNORING, start + 9_000, 100_000, clip)))
        NightStore.scoreLog(dir).writeText("ms,level_db,talk,laugh,snore\n10000,-60,0,0,0.5\n100000,-60,0,0,0.5\n")
        assertTrue(NightStore.maintain(load()))
        assertEquals(1_950L, load().single().events.single().durationMs)
        assertFalse(NightStore.scoreLog(dir).exists())
        assertTrue(File(dir, "scores.csv.gz").exists())
        assertTrue(File(dir, "events.before-recount.json").exists())
        assertFalse("nothing left to do", NightStore.maintain(load()))
    }

    @Test
    fun backupRestoresOnlyWhatIsMissing() {
        save()
        save(start + 24 * HOUR)
        val zip = ByteArrayOutputStream()
        assertEquals(Backup.Count(2, 0), Backup.export(root, dreams, null, zip))
        NightStore.delete(load().first())
        assertEquals(Backup.Count(1, 0), Backup.restore(root, dreams, ByteArrayInputStream(zip.toByteArray())))
        assertEquals(listOf(2, 2), load().map { it.events.size })
        assertEquals(Backup.Count(0, 0), Backup.restore(root, dreams, ByteArrayInputStream(zip.toByteArray())))
    }

    @Test
    fun restoreRejectsOtherFilesAndPathsOutsideTheFolder() {
        val zip = ByteArrayOutputStream()
        ZipOutputStream(zip).use {
            for (name in listOf("../evil.txt", "2026-01-01_000000/../../evil.txt", "2026-01-01_000000/..", "notes.txt", "dreams/../evil.txt", "dreams/2026-01-01_000000/../x")) {
                it.putNextEntry(ZipEntry(name))
                it.write(1)
                it.closeEntry()
            }
        }
        assertThrows(IOException::class.java) { Backup.restore(root, dreams, ByteArrayInputStream(zip.toByteArray())) }
        assertEquals(listOf("dreams", "nights"), folder.root.list()!!.sorted())
        assertThrows(IOException::class.java) { Backup.restore(root, dreams, ByteArrayInputStream("not a zip".toByteArray())) }
    }
}
