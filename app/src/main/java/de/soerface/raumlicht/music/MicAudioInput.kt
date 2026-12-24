package de.soerface.raumlicht.music

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import android.os.Process
import androidx.core.content.ContextCompat

/**
 * The phone's microphone: 16-bit mono at 48 kHz (or 44.1), as unprocessed as the phone offers
 * (UNPROCESSED, else VOICE_RECOGNITION: no automatic gain or noise suppression to flatten the
 * beats), small buffers. Capture times come from [AudioRecord.getTimestamp] (monotonic clock),
 * else from when blocks arrive. Needs RECORD_AUDIO.
 */
class MicAudioInput(private val context: Context) : AudioInput {
    private var record: AudioRecord? = null
    override var sampleRate: Int = 48000
        private set
    private var frames = 0L
    private val ts = AudioTimestamp()
    private var offset = Double.NaN
    private var lastStamp = 0L

    @SuppressLint("MissingPermission")
    override fun open(): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val am = context.getSystemService(AudioManager::class.java)
        val unprocessed = am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        for (rate in intArrayOf(48000, 44100)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = try {
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 25 * 2))
            } catch (e: Exception) {
                null
            } ?: continue
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                r.release()
                continue
            }
            try {
                r.startRecording()
            } catch (e: Exception) {
                r.release()
                continue
            }
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                r.release()
                continue
            }
            record = r
            sampleRate = rate
            frames = 0
            offset = Double.NaN
            return true
        }
        return false
    }

    override fun read(buf: ShortArray): Int {
        val r = record ?: return -1
        val n = r.read(buf, 0, buf.size)
        if (n <= 0) return n
        frames += n
        val now = System.nanoTime()
        // capture time of the stream: the device's timestamp once a second, else the arrival time
        if (Build.VERSION.SDK_INT >= 24 && now - lastStamp > 1_000_000_000L &&
            r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
        ) {
            lastStamp = now
            val o = ts.nanoTime / 1e9 - ts.framePosition / sampleRate.toDouble()
            offset = if (offset.isNaN() || kotlin.math.abs(o - offset) > 0.05) o else offset + (o - offset) * 0.2
        } else if (lastStamp == 0L) {
            // no timestamps: arrival time is an upper bound; keep the earliest, slowly relaxed
            val o = now / 1e9 - frames / sampleRate.toDouble()
            offset = if (offset.isNaN() || o < offset) o else offset + 0.0001
        }
        return n
    }

    override fun clockOffset(): Double = offset

    override fun close() {
        record?.let {
            try { it.stop() } catch (e: Exception) {}
            it.release()
        }
        record = null
    }
}
