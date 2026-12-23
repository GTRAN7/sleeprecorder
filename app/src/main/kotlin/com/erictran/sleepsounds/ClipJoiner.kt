package com.erictran.sleepsounds

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Puts clips made by [ClipEncoder] after one another in one file, without encoding them again. */
object ClipJoiner {
    fun join(clips: List<File>, into: File) {
        if (clips.size == 1) {
            clips.single().copyTo(into, overwrite = true)
            return
        }
        val muxer = MediaMuxer(into.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val buffer = ByteBuffer.allocate(64 * 1024)
            val info = MediaCodec.BufferInfo()
            var track = -1
            var offsetUs = 0L
            for (clip in clips) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(clip.path)
                    extractor.selectTrack(0)
                    if (track < 0) {
                        track = muxer.addTrack(extractor.getTrackFormat(0))
                        muxer.start()
                    }
                    var lastUs = 0L
                    while (true) {
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        lastUs = extractor.sampleTime
                        info.set(0, size, offsetUs + lastUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        muxer.writeSampleData(track, buffer, info)
                        extractor.advance()
                    }
                    offsetUs += lastUs + AAC_FRAME_US
                } finally {
                    extractor.release()
                }
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    private const val AAC_FRAME_US = 1024 * 1_000_000L / AudioConfig.SAMPLE_RATE
}
