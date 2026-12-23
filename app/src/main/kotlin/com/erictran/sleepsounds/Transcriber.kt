package com.erictran.sleepsounds

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/**
 * Turns clips into text with Android's on-device recogniser. It asks for the on-device one
 * explicitly, so nothing falls back to a recogniser that sends audio away.
 */
class Transcriber(private val context: Context) {
    class LanguageMissing : Exception()

    val available: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /** What is said in [clip], or an empty text when there are no words in it. */
    suspend fun transcribe(clip: File): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) throw IOException("Needs Android 13")
        val pcm = withContext(Dispatchers.Default) {
            val recording = SpeechAudio.Buffer()
            try {
                ClipDecoder.decode(clip, recording::add)
            } catch (e: Exception) {
                // Trying again will not help a damaged clip.
                Log.w(TAG, "Could not read ${clip.name}", e)
                return@withContext ShortArray(0)
            }
            SpeechAudio.prepare(recording.toArray())
        }
        return if (pcm.isEmpty()) "" else recognise(pcm)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun recognise(pcm: ShortArray): String = coroutineScope {
        val (source, sink) = ParcelFileDescriptor.createPipe()
        val parts = mutableListOf<String>()
        val finished = CompletableDeferred<Unit>()
        val recognizer = withContext(Dispatchers.Main) { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }
        val feeding = launch(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(sink).use { out ->
                    val bytes = ByteArray(CHUNK_SAMPLES * 2)
                    for (start in pcm.indices step CHUNK_SAMPLES) {
                        val count = minOf(CHUNK_SAMPLES, pcm.size - start)
                        for (i in 0 until count) {
                            val value = pcm[start + i].toInt()
                            bytes[i * 2] = value.toByte()
                            bytes[i * 2 + 1] = (value shr 8).toByte()
                        }
                        out.write(bytes, 0, count * 2)
                        // Fed any faster, the recogniser leaves out words.
                        delay(CHUNK_SAMPLES * 1000L / AudioConfig.SAMPLE_RATE / SPEED)
                    }
                }
            } catch (e: IOException) {
                Log.i(TAG, "The recogniser stopped listening early", e)
            }
        }
        try {
            withContext(Dispatchers.Main) {
                recognizer.setRecognitionListener(Listener(parts, finished))
                recognizer.startListening(
                    intent()
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioConfig.SAMPLE_RATE)
                        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                        .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY),
                )
            }
            val limitMs = AudioConfig.samplesToMs(pcm.size.toLong()) + EXTRA_TIME_MS
            withTimeoutOrNull(limitMs) { finished.await() } ?: throw IOException("The recogniser did not answer")
            parts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        } finally {
            feeding.cancel()
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { recognizer.destroy() }
            source.close()
        }
    }

    private class Listener(val parts: MutableList<String>, val finished: CompletableDeferred<Unit>) : RecognitionListener {
        private fun add(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { parts += it }
        }

        override fun onSegmentResults(segmentResults: Bundle) = add(segmentResults)

        override fun onEndOfSegmentedSession() {
            finished.complete(Unit)
        }

        override fun onResults(results: Bundle?) {
            add(results)
            finished.complete(Unit)
        }

        override fun onError(error: Int) {
            when (error) {
                // No words in it.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> finished.complete(Unit)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                    finished.completeExceptionally(LanguageMissing())
                else -> finished.completeExceptionally(IOException("Speech recognition failed ($error)"))
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    /** Has Android fetch its speech model. The model comes to the phone; no audio leaves it. */
    fun downloadLanguage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer.triggerModelDownload(intent())
    }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")

    private companion object {
        const val TAG = "Transcriber"
        const val CHUNK_SAMPLES = AudioConfig.SAMPLE_RATE / 10
        const val SPEED = 3
        const val EXTRA_TIME_MS = 30_000L
    }
}
