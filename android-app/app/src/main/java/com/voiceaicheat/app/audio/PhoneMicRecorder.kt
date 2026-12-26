package com.voiceaicheat.app.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Simple 16 kHz mono 16-bit PCM recorder for in-app "Dictate subprompt".
 */
class PhoneMicRecorder {
    private val sampleRate = 16000
    private val recording = AtomicBoolean(false)
    private var recorder: AudioRecord? = null
    private var worker: Thread? = null
    private val samples = ArrayList<Short>(16000 * 8)

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (recording.get()) return false
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }

        synchronized(samples) { samples.clear() }
        recorder = rec
        recording.set(true)
        rec.startRecording()

        worker = thread(start = true, name = "PhoneMicRec") {
            val buf = ShortArray(1024)
            while (recording.get()) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) {
                    synchronized(samples) {
                        for (i in 0 until n) samples.add(buf[i])
                    }
                }
            }
        }
        return true
    }

    fun stopAndBuildWav(): ByteArray? {
        if (!recording.getAndSet(false)) return null
        try {
            worker?.join(500)
        } catch (_: InterruptedException) {
        }
        worker = null
        try {
            recorder?.stop()
        } catch (_: Exception) {
        }
        recorder?.release()
        recorder = null

        val arr = synchronized(samples) { ShortArray(samples.size) { samples[it] } }
        if (arr.isEmpty()) return null
        return ImaAdpcmDecoder.pcmToWav(arr, sampleRate)
    }

    fun isRecording(): Boolean = recording.get()
}
