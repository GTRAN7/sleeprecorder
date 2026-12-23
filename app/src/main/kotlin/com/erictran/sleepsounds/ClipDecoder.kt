package com.erictran.sleepsounds

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads a saved clip back as 16 kHz mono sound. */
object ClipDecoder {
    private const val TIMEOUT_US = 10_000L
    private const val STALLED_AFTER = 500

    /** Hands over the clip piece by piece, so that a long one never has to fit in memory. */
    fun decode(clip: File, onPcm: (ShortArray, Int) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(clip.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw IOException("No sound in ${clip.name}")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            if (format.getInteger(MediaFormat.KEY_SAMPLE_RATE) != AudioConfig.SAMPLE_RATE ||
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) != 1
            ) throw IOException("Unexpected sound format in ${clip.name}")
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            var pcm = ShortArray(0)
            while (true) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (index < 0) {
                    if (++idle > STALLED_AFTER) throw IOException("Decoding stalled")
                    continue
                }
                idle = 0
                val count = info.size / 2
                if (count > 0) {
                    if (pcm.size < count) pcm = ShortArray(count)
                    val bytes: ByteBuffer = decoder.getOutputBuffer(index)!!
                    bytes.position(info.offset)
                    bytes.order(ByteOrder.nativeOrder()).asShortBuffer().get(pcm, 0, count)
                    onPcm(pcm, count)
                }
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }
}
