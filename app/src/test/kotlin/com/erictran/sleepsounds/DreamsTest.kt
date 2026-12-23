package com.erictran.sleepsounds

import com.erictran.sleepsounds.DreamFinder.Match
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

class DreamsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private lateinit var nights: File
    private lateinit var dreams: File
    private val start = 1_795_000_000_000L
    private val join = { clips: List<File>, into: File -> into.writeText(clips.joinToString("+") { it.readText() }) }

    @Before
    fun setUp() {
        nights = folder.newFolder("nights")
        dreams = File(folder.root, "dreams")
    }

    /** A night with one talking clip per text, starting at the given seconds and 10 s long. The clip holds its text. */
    private fun save(vararg said: Pair<Int, String>): Night {
        val dir = NightStore.create(nights, start)
        NightStore.writeMeta(dir, start, start + HOUR, 16_000L * 3600, emptyList())
        NightStore.writeEvents(dir, said.mapIndexed { i, (at, text) ->
            event(SoundType.TALKING, start + at * 1000L, 10_000, File(dir, "clip_000$i.m4a").apply { writeText(text) })
        })
        return night()
    }

    private fun night() = NightStore.loadAll(nights, null) { null }.single()

    private fun journal() = DreamStore.loadAll(dreams)

    private fun search(transcribe: suspend (File) -> String = { it.readText() }) = runBlocking {
        DreamSearch(dreams, transcribe, join).run(listOf(night())) { _, _ -> }
    }

    @Test
    fun recognisesThePhraseAndAsksWhenUnsure() {
        listOf("Dream log I was flying", "um okay dream log.", "dreamlog there was a dog", "Dream blog I fell").forEach {
            assertEquals(it, Match.YES, DreamFinder.match(it))
        }
        listOf("dream lock I was flying", "drink log so I", "I had this dream where we were all back in the house").forEach {
            assertEquals(it, Match.MAYBE, DreamFinder.match(it))
        }
        listOf("", "no stop it", "log in please", "in your dreams").forEach { assertEquals(it, Match.NO, DreamFinder.match(it)) }
    }

    @Test
    fun aDreamToldWithPausesIsOneLogAndLaterTalkingIsNot() {
        save(0 to "leave it", 100 to "dream log I was at school", 130 to "", 160 to "then it was a beach", 400 to "give me that")
        assertTrue(search())
        val dream = journal().single()
        assertEquals("I was at school\nthen it was a beach", dream.text)
        assertEquals("dream log I was at school\nthen it was a beach", dream.heard)
        assertEquals("dream log I was at school++then it was a beach", dream.audio.readText())
        assertEquals("dream logs are not sleep talking", listOf("leave it", "give me that"), night().heard.map { it.clip.readText() })
        assertEquals("nothing is taken out of the night", 5, night().events.size)
        assertFalse("other talking is not written down", "leave it" in File(night().dir, "speech.json").readText())
    }

    @Test
    fun aSecondDreamLogStartsANewDream() {
        save(0 to "dream log one", 20 to "dream log two")
        search()
        assertEquals(listOf("Two", "One"), journal().map { it.text })
    }

    @Test
    fun searchingCarriesOnWhereItStopped() {
        save(0 to "dream log one", 200 to "hello", 400 to "bye")
        assertThrows(IOException::class.java) { search { if (it.readText() == "hello") throw IOException() else it.readText() } }
        assertTrue(journal().isEmpty())
        val listened = mutableListOf<String>()
        search { it.readText().also(listened::add) }
        assertEquals(listOf("hello", "bye"), listened)
        assertEquals(1, journal().size)
        assertFalse("nothing left to do", search { error("already searched") })
    }

    @Test
    fun aClipThatKeepsFailingDoesNotBlockTheRest() {
        save(0 to "bad", 200 to "dream log one")
        val transcribe: suspend (File) -> String = { if (it.readText() == "bad") throw IOException() else it.readText() }
        repeat(2) { assertThrows(IOException::class.java) { search(transcribe) } }
        search(transcribe)
        assertEquals(1, journal().size)
    }

    @Test
    fun unsureLogsWaitForAnAnswer() {
        save(0 to "dream lock I was flying", 200 to "drink log hello")
        search()
        assertTrue(journal().isEmpty())
        assertEquals(2, night().heard.size)
        val (first, second) = night().unsure
        DreamSearch(dreams, { "" }, join).mark(night(), night().events.filter { it.clip.name in first.clips }, first.heard)
        DreamSearch.dismiss(night().dir, second.clips)
        assertTrue(night().unsure.isEmpty())
        assertEquals("dream lock I was flying", journal().single().text)
        assertEquals(1, night().heard.size)
    }

    @Test
    fun markingByHandListensLaterAndKeepsWhatWasTyped() {
        save(0 to "mumble")
        search()
        DreamSearch(dreams, { "" }, join).mark(night(), night().events, null)
        assertFalse(journal().single().transcribed)
        DreamStore.setText(journal().single(), "I typed this")
        search { "what was heard" }
        assertEquals("I typed this", journal().single().text)
        assertEquals("what was heard", journal().single().heard)
    }

    @Test
    fun dreamsOutliveTheirNight() {
        save(0 to "dream log one")
        search()
        NightStore.delete(night())
        assertEquals("dream log one", journal().single().audio.readText())
    }

    @Test
    fun removingADream() {
        save(0 to "dream log one", 200 to "dream log two")
        search()
        val (two, one) = journal()
        DreamStore.delete(one)
        assertEquals("a deleted dream is still not sleep talking", 0, night().heard.size)
        DreamSearch.unmark(night().dir, two.id)
        DreamStore.delete(two)
        assertEquals(1, night().heard.size)
        assertFalse("not found again", search())
    }

    @Test
    fun otherEditsKeepTheDreamMark() {
        save(0 to "dream log one")
        search()
        NightStore.setFavorite(night(), night().events.single(), true)
        assertEquals(journal().single().id, night().events.single().dreamId)
        assertTrue(night().events.single().favorite)
    }

    @Test
    fun backupIncludesDreams() {
        save(0 to "dream log one")
        search()
        DreamStore.setText(journal().single(), "edited")
        val zip = ByteArrayOutputStream()
        assertEquals(Backup.Count(1, 1), Backup.export(nights, dreams, null, zip))
        DreamStore.delete(journal().single())
        assertEquals(Backup.Count(0, 1), Backup.restore(nights, dreams, ByteArrayInputStream(zip.toByteArray())))
        assertEquals("edited", journal().single().text)
    }

    @Test
    fun quietSpeechIsRaisedAndLongSilenceCutShort() {
        val pcm = ShortArray(AudioConfig.SAMPLE_RATE * 40) { i ->
            val second = i / AudioConfig.SAMPLE_RATE
            val size = if (second in 30..34) 200 else 8
            (if (i / 20 % 2 == 0) size else -size).toShort()
        }
        val ready = SpeechAudio.prepare(pcm)
        assertEquals(7.0, ready.size / AudioConfig.SAMPLE_RATE.toDouble(), 0.2)
        assertTrue(ready.max() > 3000)
        assertEquals(0, SpeechAudio.prepare(ShortArray(100)).size)
    }
}
