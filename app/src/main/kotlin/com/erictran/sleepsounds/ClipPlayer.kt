package com.erictran.sleepsounds

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException

/**
 * Plays one clip at a time. Other apps' audio pauses meanwhile, and playback pauses when the
 * headphones are pulled out. Main thread only.
 */
class ClipPlayer(private val context: Context) {
    data class State(val clip: File? = null, val playing: Boolean = false, val positionMs: Long = 0)

    val state = MutableStateFlow(State())

    private var player: MediaPlayer? = null
    private var enhancer: LoudnessEnhancer? = null
    private var clip: File? = null

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }
        .build()
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pause()
    }

    init {
        ContextCompat.registerReceiver(
            context, unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /**
     * Starts [event]'s clip where the sound was detected, or pauses and resumes it if it is the
     * one already loaded. [fromStart] plays the audio saved from before the detection too.
     */
    fun toggle(event: SoundEvent, fromStart: Boolean = false) {
        val current = player
        if (current != null && clip == event.clip && !fromStart) {
            if (current.isPlaying) pause() else play(current)
            return
        }
        stop()
        val next = MediaPlayer()
        try {
            next.setAudioAttributes(attributes)
            next.setDataSource(event.clip.path)
            next.prepare()
        } catch (e: IOException) {
            Log.w(TAG, "Could not play ${event.clip}", e)
            next.release()
            return
        }
        boost(next, event)
        if (!fromStart) next.seekTo(event.leadInMs.coerceIn(0, next.duration.toLong()).toInt())
        next.setOnCompletionListener { stop() }
        next.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "Playback failed ($what, $extra)")
            stop()
            true
        }
        player = next
        clip = event.clip
        play(next)
    }

    private fun play(target: MediaPlayer) {
        // Refused during a phone call, for example.
        if (audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) target.start()
        publish()
    }

    fun pause() {
        player?.takeIf { it.isPlaying }?.pause()
        audioManager.abandonAudioFocusRequest(focus)
        publish()
    }

    /**
     * Sounds from across a bedroom are recorded very quietly. Raise the clip towards full
     * volume without touching the saved file, but stop before the room's background noise
     * turns into loud hiss.
     */
    private fun boost(target: MediaPlayer, event: SoundEvent) {
        if (event.peakDb.isNaN()) return
        val noiseLimitDb = if (event.floorDb.isNaN()) UNKNOWN_FLOOR_BOOST_DB else MAX_FLOOR_DB - event.floorDb
        val gainDb = minOf(TARGET_PEAK_DB - event.peakDb, noiseLimitDb).coerceIn(0f, MAX_BOOST_DB)
        if (gainDb < 1f) return
        enhancer = runCatching {
            LoudnessEnhancer(target.audioSessionId).apply {
                setTargetGain((gainDb * 100).toInt())
                enabled = true
            }
        }.onFailure { Log.w(TAG, "No loudness boost on this phone", it) }.getOrNull()
    }

    fun stop() {
        enhancer?.release()
        enhancer = null
        player?.release()
        player = null
        clip = null
        audioManager.abandonAudioFocusRequest(focus)
        state.value = State()
    }

    /** Stops for good. */
    fun close() {
        stop()
        context.unregisterReceiver(unplugged)
    }

    /** Refreshes [state] with the current playback position. */
    fun publish() {
        val current = player ?: return
        state.value = State(clip, current.isPlaying, current.currentPosition.toLong())
    }

    private companion object {
        const val TAG = "ClipPlayer"
        const val TARGET_PEAK_DB = -3f
        const val MAX_BOOST_DB = 30f

        /** Background noise is never raised above this level. */
        const val MAX_FLOOR_DB = -45f

        /** Boost for clips saved before the noise level was recorded. */
        const val UNKNOWN_FLOOR_BOOST_DB = 15f
    }
}
