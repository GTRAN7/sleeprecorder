package com.erictran.sleepsounds

import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Gets a quiet bedroom clip ready for the speech recogniser. */
object SpeechAudio {
    private const val FRAME = AudioConfig.SAMPLE_RATE / 20

    /** Sound this far above the background may be speech. */
    private const val ABOVE_FLOOR_DB = 5.0

    /** Kept around anything that may be speech: one second. */
    private const val KEEP_FRAMES = 20
    private const val TARGET_RMS = 3300.0
    private const val MAX_GAIN = 100.0

    class Buffer {
        private var pcm = ShortArray(AudioConfig.SAMPLE_RATE * 30)
        private var size = 0

        fun add(from: ShortArray, count: Int) {
            if (size + count > pcm.size) pcm = pcm.copyOf(maxOf(pcm.size * 2, size + count))
            System.arraycopy(from, 0, pcm, size, count)
            size += count
        }

        fun toArray(): ShortArray = pcm.copyOf(size)
    }

    /** Shortens long silences, which only cost time, and brings the speech to a normal level. */
    fun prepare(pcm: ShortArray): ShortArray {
        val frames = pcm.size / FRAME
        if (frames < KEEP_FRAMES) return ShortArray(0)
        val rms = DoubleArray(frames) { f ->
            var sum = 0.0
            for (i in f * FRAME until (f + 1) * FRAME) sum += pcm[i].toDouble() * pcm[i]
            sqrt(sum / FRAME).coerceAtLeast(0.1)
        }
        val sorted = rms.sortedArray()
        val threshold = sorted[frames / 10] * 10.0.pow(ABOVE_FLOOR_DB / 20)
        val keep = BooleanArray(frames)
        for (f in 0 until frames) {
            if (rms[f] >= threshold) for (k in maxOf(0, f - KEEP_FRAMES)..min(frames - 1, f + KEEP_FRAMES)) keep[k] = true
        }
        val out = ShortArray(keep.count { it } * FRAME)
        // The loudest twentieth of what is left sets the level, so that one thump does not.
        val kept = rms.filterIndexed { f, _ -> keep[f] }.sorted()
        if (kept.isEmpty()) return out
        val gain = (TARGET_RMS / kept[(kept.size * 95 / 100).coerceAtMost(kept.size - 1)]).coerceIn(1.0, MAX_GAIN)
        var at = 0
        for (f in 0 until frames) {
            if (!keep[f]) continue
            for (i in f * FRAME until (f + 1) * FRAME) out[at++] = (pcm[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
