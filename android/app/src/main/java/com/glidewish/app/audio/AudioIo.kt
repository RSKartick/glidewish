package com.glidewish.app.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class MicCapture(private val onChunk: (ByteArray) -> Unit) {
    @Volatile
    private var running = false

    @Volatile
    var muted = false

    private var record: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    var echoCancelled = false
        private set
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuffer, SAMPLE_RATE)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (_: Exception) {
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                aec = AcousticEchoCanceler.create(rec.audioSessionId)
                aec?.enabled = true
                echoCancelled = aec?.enabled == true
            }
        }
        record = rec
        running = true
        try {
            rec.startRecording()
        } catch (_: Exception) {
            running = false
            rec.release()
            record = null
            return false
        }
        thread = Thread({
            // 32 ms chunks at 16 kHz mono PCM16 for lower voice latency.
            val buffer = ByteArray(1024)
            while (running) {
                val read = try {
                    rec.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    -1
                }
                if (read > 0) {
                    if (!muted) onChunk(buffer.copyOf(read))
                } else if (read < 0) {
                    break
                }
            }
        }, "GlidewishMic").also { it.start() }
        return true
    }

    fun stop() {
        running = false
        record?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
        }
        try {
            thread?.join(500)
        } catch (_: InterruptedException) {
        }
        thread = null
        aec?.let {
            try {
                it.enabled = false
            } catch (_: Exception) {
            }
            it.release()
        }
        aec = null
        echoCancelled = false
        record?.release()
        record = null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}

class AudioPlayer {
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var writing = false
    @Volatile private var lastWriteNs = 0L
    @Volatile
    private var running = false
    private var track: AudioTrack? = null
    private var thread: Thread? = null

    fun start() {
        if (running) return
        val minBuffer = AudioTrack.getMinBufferSize(
            OUT_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(OUT_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val bufferBytes = maxOf(minBuffer * 2, 4096)
        val audioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (_: Exception) {
            try {
                AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (_: Exception) {
                return
            }
        }
        if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release()
            return
        }
        track = audioTrack
        running = true
        try {
            audioTrack.play()
        } catch (_: Exception) {
            running = false
            audioTrack.release()
            track = null
            return
        }
        thread = Thread({
            val scratch = ByteArray(4096)
            try {
                while (running || queue.isNotEmpty()) {
                    val chunk = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                    writing = true
                    var offset = 0
                    while (offset < chunk.size && running) {
                        val count = minOf(scratch.size, chunk.size - offset)
                        System.arraycopy(chunk, offset, scratch, 0, count)
                        try {
                            track?.write(scratch, 0, count)
                        } catch (_: Exception) {
                            break
                        }
                        offset += count
                    }
                    lastWriteNs = System.nanoTime()
                    writing = false
                }
            } catch (_: InterruptedException) {
            }
        }, "GlidewishAudio").also { it.start() }
    }

    fun enqueue(pcm: ByteArray) {
        if (running && pcm.isNotEmpty()) queue.offer(pcm)
    }

    /** True while reply audio is still queued or being written to the speaker. */
    fun hasPendingAudio(): Boolean = queue.isNotEmpty() || writing ||
        (lastWriteNs != 0L && System.nanoTime() - lastWriteNs < 160_000_000L)

    fun interrupt() {
        queue.clear()
        lastWriteNs = 0L
        try {
            track?.pause()
            track?.flush()
            track?.play()
        } catch (_: Exception) {
        }
    }

    fun stop() {
        running = false
        queue.clear()
        lastWriteNs = 0L
        try {
            track?.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.join(500)
        } catch (_: InterruptedException) {
        }
        thread = null
        track?.release()
        track = null
    }

    companion object {
        const val OUT_RATE = 24_000
    }
}
