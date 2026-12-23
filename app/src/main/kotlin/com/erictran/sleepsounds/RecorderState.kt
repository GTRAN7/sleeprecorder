package com.erictran.sleepsounds

import kotlinx.coroutines.flow.MutableStateFlow

/** What the recording service is doing, shared in-process with the UI. */
object RecorderState {
    data class Status(
        val recording: Boolean = false,
        val nightId: String? = null,
        /** [android.os.SystemClock.elapsedRealtime] at start, for a timer that survives clock changes. */
        val startedAtElapsed: Long = 0,
        val gaps: Int = 0,
        /** The microphone is unavailable or silenced right now, for example by a phone call. */
        val micBlocked: Boolean = false,
        /** [android.os.SystemClock.elapsedRealtime] from which sounds are detected. */
        val detectsFromElapsed: Long = 0,
        /** Events saved so far tonight. */
        val talking: Int = 0,
        val laughing: Int = 0,
        val snoring: Int = 0,
        val coughing: Int = 0,
        /** Why the last recording stopped on its own, if it did. */
        val error: String? = null,
    )

    val status = MutableStateFlow(Status())

    /** Input level of the latest 100 ms in dBFS, from about -90 (silence) to 0 (clipping). */
    val levelDb = MutableStateFlow(SILENCE_DB)

    const val SILENCE_DB = -90f
}
