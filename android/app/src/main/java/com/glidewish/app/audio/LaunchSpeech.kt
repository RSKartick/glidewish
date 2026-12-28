package com.glidewish.app.audio

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.IOException
import java.util.Locale

/** Reads the existing PCM stream on-device for early app names. Session control runs on Main. */
internal class LaunchSpeech private constructor(
    private val context: Context,
    private val onText: (String) -> Unit,
) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private var enabled = false
    private var available = true
    private var current: Session? = null
    private val restart = Runnable { openSession() }

    @Volatile private var audioSink: ParcelFileDescriptor? = null

    private data class Session(
        val recognizer: SpeechRecognizer, val input: ParcelFileDescriptor, val output: ParcelFileDescriptor,
    )

    fun offerAudio(pcm: ByteArray) {
        val sink = audioSink ?: return
        // The pipe is nonblocking. A stalled recognizer never delays Gemini's audio stream.
        try {
            Os.write(sink.fileDescriptor, pcm, 0, pcm.size)
        } catch (_: android.system.ErrnoException) {
        } catch (_: IOException) {
        }
    }

    fun listen(value: Boolean) {
        if (enabled == value || !available) return
        enabled = value
        if (value) openSession() else endSession()
    }

    private fun openSession() {
        if (Build.VERSION.SDK_INT < 33 || !enabled || !available || current != null) return
        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull() ?: return
        val reader = pipe[0]
        val writer = pipe[1]
        val created = runCatching {
            val fd = writer.fileDescriptor
            Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) or OsConstants.O_NONBLOCK)
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        }.getOrNull()
        if (created == null) {
            runCatching { reader.close() }
            runCatching { writer.close() }
            available = false
            return
        }
        val session = Session(created, reader, writer)
        current = session
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, reader)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        created.setRecognitionListener(object : RecognitionListener {
            private fun accept(results: Bundle) {
                if (current !== session || !enabled) return
                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf(String::isNotBlank)?.let(onText)
            }
            override fun onReadyForSpeech(params: Bundle?) {
                if (current === session) Log.d("GlidewishLaunch", "LOCAL_SPEECH_READY")
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle) = accept(partialResults)
            override fun onSegmentResults(segmentResults: Bundle) = accept(segmentResults)
            override fun onEndOfSegmentedSession() = finished(session, retry = true)
            override fun onResults(results: Bundle) {
                accept(results)
                finished(session, retry = true)
            }
            override fun onError(error: Int) {
                val retry = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (current === session && !retry) Log.d("GlidewishLaunch", "LOCAL_SPEECH_UNAVAILABLE")
                finished(session, retry)
            }
        })
        try {
            created.startListening(intent)
            audioSink = writer
        } catch (_: Exception) {
            finished(session, retry = false)
        }
    }

    private fun finished(session: Session, retry: Boolean) {
        if (current !== session) return
        endSession()
        if (retry && enabled) handler.postDelayed(restart, 300L) else available = false
    }

    private fun endSession() {
        handler.removeCallbacks(restart)
        val session = current ?: return
        current = null
        audioSink = null
        runCatching { session.output.close() }
        runCatching { session.recognizer.destroy() }
        // startListening parcels the descriptor asynchronously. The closed write end
        // stops audio immediately while Android finishes processing its queued start.
        handler.postDelayed({ runCatching { session.input.close() } }, 1500L)
    }

    override fun close() {
        enabled = false
        endSession()
    }

    companion object {
        fun create(context: Context, onText: (String) -> Unit): LaunchSpeech? =
            if (Build.VERSION.SDK_INT >= 33 &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false))
                LaunchSpeech(context, onText)
            else null
    }
}
