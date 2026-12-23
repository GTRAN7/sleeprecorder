package com.erictran.sleepsounds

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.math.log10

/**
 * Records the microphone for the whole night. Runs as a foreground service holding a partial
 * wake lock, so it keeps going with the screen locked.
 */
class RecordingService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var running = false

    /** The phone is feeding this app silence, because a call or another app has the microphone. */
    @Volatile
    private var silenced = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_STOP -> running = false
        }
        if (worker == null) stopSelf()
        // Not sticky: Android does not let a restarted background service reopen the microphone.
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (worker != null) return
        val startedAt = System.currentTimeMillis()
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(startedAt), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: RuntimeException) {
            Log.e(TAG, "Not allowed to start recording", e)
            RecorderState.status.value = RecorderState.Status(error = "Android did not allow recording to start.")
            return
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SleepSounds:recording")
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_LIMIT_MS)
            }

        running = true
        worker = Thread({ record(startedAt) }, "recorder").apply { start() }
    }

    private fun record(startedAt: Long) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val settings = AppSettings(this)
        val dir = NightStore.create(NightStore.root(this), startedAt)
        val gaps = mutableListOf<Gap>()
        var samples = 0L
        var error: String? = null
        var autoStopped = false
        var blockedMs = 0L
        var audio: AudioRecord? = null
        val silence = SilentPlayback()
        var classifier: YamnetClassifier? = null
        var analyzer: SoundAnalyzer? = null

        try {
            NightStore.writeMeta(dir, startedAt, null, 0, gaps)
            val startedAtElapsed = SystemClock.elapsedRealtime()
            RecorderState.status.value =
                RecorderState.Status(
                    recording = true,
                    nightId = dir.name,
                    startedAtElapsed = startedAtElapsed,
                    detectsFromElapsed = startedAtElapsed + settings.detectAfterMs,
                )
            val stopAtElapsed = startedAtElapsed + (settings.runTimeMs(startedAt) ?: Long.MAX_VALUE / 2)

            val model = YamnetClassifier(this).also { classifier = it }
            val listener = SoundAnalyzer(dir, startedAt, model, settings.detectAfterMs, ::countEvent).also { analyzer = it }

            val buffer = ShortArray(AudioConfig.SAMPLE_RATE / 10)
            var samplesAtLastSave = 0L
            // How far wall time is ahead of recorded audio. It creeps slowly as the two clocks
            // drift, so follow it and treat only a sudden jump as lost audio.
            var lagMs = 0.0
            var zeroMs = 0L

            while (running) {
                if (SystemClock.elapsedRealtime() >= stopAtElapsed) {
                    autoStopped = true
                    break
                }
                val input = audio ?: openMicrophone().also { audio = it }
                val read = input?.read(buffer, 0, buffer.size) ?: 0
                if (read <= 0) {
                    Log.w(TAG, "Microphone unavailable (read=$read), retrying")
                    input?.release()
                    audio = null
                    setMicBlocked(true)
                    SystemClock.sleep(MIC_RETRY_MS)
                    continue
                }

                listener.process(buffer, read)
                val firstRead = samples == 0L
                samples += read
                RecorderState.levelDb.value = levelDb(buffer, read)

                // A working microphone always has some noise; nothing but zeros means it is muted.
                val readMs = AudioConfig.samplesToMs(read.toLong())
                zeroMs = if ((0 until read).all { buffer[it] == 0.toShort() }) zeroMs + readMs else 0
                val blocked = silenced || zeroMs >= MUTED_AFTER_MS
                if (blocked) blockedMs += readMs
                setMicBlocked(blocked)

                val audioMs = AudioConfig.samplesToMs(samples)
                val lagNow = (SystemClock.elapsedRealtime() - startedAtElapsed - audioMs).toDouble()
                if (firstRead) {
                    // The microphone takes a moment to open; that is not lost audio.
                    lagMs = lagNow
                } else if (lagNow - lagMs > GAP_THRESHOLD_MS) {
                    gaps += Gap(audioMs, (lagNow - lagMs).toLong())
                    lagMs = lagNow
                    listener.lostMs = gaps.sumOf { it.lengthMs }
                    Log.w(TAG, "Gap of ${gaps.last().lengthMs} ms at $audioMs ms")
                    RecorderState.status.value = RecorderState.status.value.copy(gaps = gaps.size)
                } else {
                    lagMs += (lagNow - lagMs) * LAG_SMOOTHING
                }

                // Save progress now and then, so a night that gets killed still knows how long it ran.
                if (samples - samplesAtLastSave >= SAVE_EVERY_SAMPLES) {
                    samplesAtLastSave = samples
                    try {
                        NightStore.writeMeta(dir, startedAt, null, samples, gaps, blockedMs = blockedMs)
                    } catch (e: IOException) {
                        Log.e(TAG, "Could not save progress", e)
                    }
                    listener.checkpoint()
                    silence.keepPlaying()
                    wakeLock?.acquire(WAKE_LOCK_LIMIT_MS)
                    if (dir.usableSpace < MIN_FREE_BYTES) {
                        error = "Stopped because the phone is almost out of storage."
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Recording failed", e)
            error = "Recording stopped unexpectedly: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            audio?.release()
            silence.close()
            runCatching { analyzer?.finish() }.onFailure { Log.e(TAG, "Could not finish the last clips", it) }
            runCatching {
                NightStore.writeMeta(dir, startedAt, System.currentTimeMillis(), samples, gaps, error, blockedMs)
            }.onFailure { Log.e(TAG, "Could not finalise the night", it) }
            runCatching { classifier?.close() }
            RecorderState.levelDb.value = RecorderState.SILENCE_DB
            RecorderState.status.value = RecorderState.Status(error = error)
            if (error != null) {
                notifyResult("Recording stopped early", error)
            } else if (autoStopped) {
                notifyResult("Your night is ready", eventCounts(analyzer?.events.orEmpty()))
            }
            mainHandler.post(::shutDown)
        }
    }

    private fun setMicBlocked(blocked: Boolean) {
        val status = RecorderState.status.value
        if (status.micBlocked != blocked) RecorderState.status.value = status.copy(micBlocked = blocked)
    }

    private fun countEvent(event: SoundEvent) {
        val status = RecorderState.status.value
        RecorderState.status.value = when (event.type) {
            SoundType.TALKING -> status.copy(talking = status.talking + 1)
            SoundType.LAUGHING -> status.copy(laughing = status.laughing + 1)
            SoundType.SNORING -> status.copy(snoring = status.snoring + 1)
            SoundType.COUGHING -> status.copy(coughing = status.coughing + 1)
            SoundType.RECORDING, SoundType.UNKNOWN -> status
        }
    }

    // The service only starts after the UI has been granted the microphone permission.
    @SuppressLint("MissingPermission")
    private fun openMicrophone(): AudioRecord? {
        val minBytes = AudioRecord.getMinBufferSize(
            AudioConfig.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        // Two seconds of headroom so a slow segment switch does not drop samples.
        val bufferBytes = maxOf(minBytes, AudioConfig.SAMPLE_RATE * 2 * 2)
        // Unprocessed input keeps quiet sounds that the default source's noise suppression removes.
        val unprocessed = getSystemService(AudioManager::class.java)
            .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val record = try {
            AudioRecord(source, AudioConfig.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open the microphone", e)
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        silenced = false
        record.registerAudioRecordingCallback(Executor { it.run() }, object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId }?.let { silenced = it.isClientSilenced }
            }
        })
        record.startRecording()
        return record
    }

    private fun levelDb(pcm: ShortArray, count: Int): Float {
        var sumSquares = 0.0
        for (i in 0 until count) sumSquares += pcm[i].toDouble() * pcm[i]
        val meanSquare = sumSquares / count / (32768.0 * 32768.0)
        if (meanSquare <= 0.0) return RecorderState.SILENCE_DB
        return (10 * log10(meanSquare)).toFloat().coerceAtLeast(RecorderState.SILENCE_DB)
    }

    private fun shutDown() {
        worker = null
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        running = false
        worker?.join(STOP_TIMEOUT_MS)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun buildNotification(startedAt: Long): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Recording sleep sounds")
            .setContentText("Audio stays on this phone.")
            .setWhen(startedAt)
            .setUsesChronometer(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    /** Shown silently: it is read in the morning and must not wake anyone. */
    private fun notifyResult(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(RESULT_CHANNEL_ID, "Finished nights", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            RESULT_NOTIFICATION_ID,
            NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_moon)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(open)
                .build(),
        )
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val ACTION_START = "com.erictran.sleepsounds.START"
        private const val ACTION_STOP = "com.erictran.sleepsounds.STOP"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val RESULT_CHANNEL_ID = "results"
        private const val RESULT_NOTIFICATION_ID = 2
        private const val MUTED_AFTER_MS = 5_000L
        private const val WAKE_LOCK_LIMIT_MS = 18 * 60 * 60 * 1000L
        private const val MIN_FREE_BYTES = 50L * 1024 * 1024
        private const val MIC_RETRY_MS = 1000L
        private const val SAVE_EVERY_SAMPLES = AudioConfig.SAMPLE_RATE * 60L
        private const val STOP_TIMEOUT_MS = 5000L
        private const val GAP_THRESHOLD_MS = 2000
        private const val LAG_SMOOTHING = 0.01

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, RecordingService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_STOP))
        }
    }
}
