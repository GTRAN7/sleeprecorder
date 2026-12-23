package com.erictran.sleepsounds

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.io.Closeable

/**
 * Plays silence for as long as it is open, so that the phone counts the app as playing audio.
 *
 * TCL phones have a "Sleep saving mode", on by default, that force-stops apps 35 minutes after
 * the screen turns off when the phone is unplugged and lying still. It does not care that an app
 * is recording or exempt from battery optimisation, but it leaves apps that are playing audio alone.
 */
class SilentPlayback : Closeable {
    private var track: AudioTrack? = start()
    private var lastPosition = -1

    private fun start(): AudioTrack? = try {
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(AudioConfig.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(LOOP_SAMPLES * 2)
            .build()
            .apply {
                write(ShortArray(LOOP_SAMPLES), 0, LOOP_SAMPLES)
                setLoopPoints(0, LOOP_SAMPLES, -1)
                play()
            }
    } catch (e: RuntimeException) {
        // Recording without it is still better than not recording.
        Log.w(TAG, "Could not play silence", e)
        null
    }

    /** Starts over if the phone has stopped playing it. Call now and then, seconds apart. */
    fun keepPlaying() {
        val position = runCatching { track?.playbackHeadPosition }.getOrNull()
        if (position == null || position == lastPosition) {
            Log.w(TAG, "Silence had stopped, starting it again")
            track?.release()
            track = start()
            lastPosition = -1
        } else {
            lastPosition = position
        }
    }

    override fun close() {
        track?.release()
    }

    private companion object {
        const val TAG = "SilentPlayback"
        const val LOOP_SAMPLES = AudioConfig.SAMPLE_RATE
    }
}
