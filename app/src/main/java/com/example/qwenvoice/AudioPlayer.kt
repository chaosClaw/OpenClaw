package com.example.qwenvoice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.LinkedBlockingQueue

/**
 * Streams PCM16 audio to the speaker in real time.
 *
 * Thread model:
 *  - One long-lived background thread blocks on an internal queue.
 *  - Callers enqueue() PCM bytes from any thread.
 *  - flush() discards pending bytes (e.g. when user interrupts the assistant).
 *  - release() terminates the thread via a null sentinel.
 */
class AudioPlayer(private val sampleRate: Int = 24000) {

    private var audioTrack: AudioTrack? = null
    private val queue = LinkedBlockingQueue<ByteArray?>()

    @Volatile
    private var running = false

    /** Initialize AudioTrack and start the background playback thread. Call once. */
    fun prepare() {
        if (running) return // already running

        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuffer * 8)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack?.play()
        running = true

        Thread({
            while (running) {
                val data = queue.take() ?: break // null = shutdown signal
                audioTrack?.write(data, 0, data.size)
            }
        }, "AudioPlayerThread").apply {
            isDaemon = true
            start()
        }
    }

    /** Enqueue a PCM16 audio chunk for playback. */
    fun enqueue(data: ByteArray) {
        if (running) queue.offer(data)
    }

    /**
     * Discard all pending audio (e.g. user interrupted the assistant).
     * The underlying AudioTrack is flushed so there is no tail-end artifact.
     */
    fun flush() {
        queue.clear()
        audioTrack?.pause()
        audioTrack?.flush()
        audioTrack?.play()
    }

    /** Stop playback and release resources. The instance should not be used after this. */
    fun release() {
        running = false
        queue.clear()
        queue.offer(null) // unblock the background thread
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
    }
}
