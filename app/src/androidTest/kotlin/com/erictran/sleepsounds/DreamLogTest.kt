package com.erictran.sleepsounds

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Runs dream logs through the real detector and the phone's own recogniser. */
class DreamLogTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /**
     * `dreamlog.wav` is a computer voice, 35 s in, across a noisy room: "Dream log. I was in my
     * old school, and my brother was there." Then, after 22 s of silence: "Then the hallway
     * turned into a beach, and I realized I was dreaming."
     */
    @Test
    fun aSpokenDreamLogEndsUpInTheJournal() {
        val assets = instrumentation.context.assets
        assumeTrue(assets.list("").orEmpty().contains("dreamlog.wav"))
        val transcriber = Transcriber(context)
        assumeTrue(transcriber.available)
        val bytes = assets.open("dreamlog.wav").use { it.readBytes() }
        val pcm = ShortArray((bytes.size - 44) / 2)
        ByteBuffer.wrap(bytes, 44, pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)

        val base = File(context.cacheDir, "dream-test").apply { deleteRecursively() }
        val nights = File(base, "nights")
        val dreams = File(base, "dreams")
        val startedAt = System.currentTimeMillis()
        val dir = NightStore.create(nights, startedAt)
        YamnetClassifier(context).use { classifier ->
            val analyzer = SoundAnalyzer(dir, startedAt, classifier)
            val chunk = ShortArray(AudioConfig.SAMPLE_RATE / 10)
            for (start in 0..pcm.size - chunk.size step chunk.size) {
                System.arraycopy(pcm, start, chunk, 0, chunk.size)
                analyzer.process(chunk, chunk.size)
            }
            analyzer.finish()
        }
        NightStore.writeMeta(dir, startedAt, startedAt + 100_000, pcm.size.toLong(), emptyList())
        val night = NightStore.loadAll(nights, null) { null }.single()
        night.events.forEach { Log.i(TAG, "${it.type} at ${(it.startedAt - startedAt) / 1000} s for ${it.durationMs / 1000} s, lead ${it.leadInMs / 1000} s") }

        runBlocking { DreamSearch(dreams, transcriber::transcribe).run(listOf(night)) { _, _ -> } }

        val dream = DreamStore.loadAll(dreams).single()
        Log.i(TAG, "heard: ${dream.heard}")
        Log.i(TAG, "text: ${dream.text}")
        listOf("school", "brother", "hallway", "beach", "dreaming").forEach { assertTrue("$it is missing", it in dream.text.lowercase()) }
        assertTrue("the phrase itself is left out", "dream log" !in dream.text.lowercase())
        var samples = 0L
        ClipDecoder.decode(dream.audio) { _, count -> samples += count }
        assertEquals("all the audio is there", dream.audioMs.toDouble(), AudioConfig.samplesToMs(samples).toDouble(), 500.0)
        assertEquals("not sleep talking", 0, NightStore.loadAll(nights, null) { null }.single().heard.count { it.type == SoundType.TALKING })
        base.deleteRecursively()
    }

    /** Counts how often real sleep talking is taken for a dream log. Never logs what was said. */
    @Test
    fun falseAlarmsOnThisPhonesNights() {
        val wanted = InstrumentationRegistry.getArguments().getString("clips")?.toInt() ?: 0
        val part = InstrumentationRegistry.getArguments().getString("from")?.toInt() ?: 0
        assumeTrue(wanted > 0)
        val clips = NightStore.loadAll(NightStore.root(context), null) { null }.flatMap { it.events }.filter { it.type in DreamSearch.VOICES }
        val step = maxOf(1, clips.size / wanted)
        val transcriber = Transcriber(context)
        val matches = mutableListOf<DreamFinder.Match>()
        var withWords = 0
        for (i in part until clips.size step step) {
            val text = runBlocking { transcriber.transcribe(clips[i].clip) }
            if (text.isNotEmpty()) withWords++
            matches += DreamFinder.match(text)
        }
        Log.i(TAG, "real clips ${matches.size} of ${clips.size}, with words $withWords, " + DreamFinder.Match.entries.joinToString { m -> "$m ${matches.count { it == m }}" })
    }

    private companion object {
        const val TAG = "DreamLogTest"
    }
}
