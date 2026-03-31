package com.example.qwenvoice

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class AudioRecorder {

    companion object {
        const val SAMPLE_RATE = 16000
        // 100ms worth of PCM16 mono bytes
        val CHUNK_BYTES = SAMPLE_RATE * 2 * 100 / 1000
    }

    private var audioRecord: AudioRecord? = null

    @Volatile
    private var recording = false

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startRecording(): Flow<ByteArray> = flow {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuffer * 4, CHUNK_BYTES * 4)

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        audioRecord?.startRecording()
        recording = true

        val buffer = ByteArray(CHUNK_BYTES)
        try {
            while (recording) {
                val read = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                if (read > 0) {
                    emit(buffer.copyOf(read))
                }
            }
        } finally {
            audioRecord?.stop()
            audioRecord?.release()
            audioRecord = null
        }
    }

    fun stopRecording() {
        recording = false
    }
}
