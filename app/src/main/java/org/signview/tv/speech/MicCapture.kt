package org.signview.tv.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import java.util.concurrent.Executors

/**
 * Reads the TV microphone (or a USB/Bluetooth microphone plugged into the TV) as
 * 16 kHz mono 16-bit audio. Capturing in our own process matters: Android gives an
 * accessibility service whose window is on screen real audio even while a video-call
 * app is using the microphone; other apps get silence.
 */
class MicCapture(
    private val onAudio: (ByteArray, Int) -> Unit,
    private val onSilenced: (Boolean) -> Unit,
) {
    companion object {
        const val SAMPLE_RATE = 16000
    }

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    @SuppressLint("MissingPermission") // checked by the caller
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE / 5 * 2),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rec.registerAudioRecordingCallback(callbackExecutor, object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                    val mine = configs.firstOrNull { it.clientAudioSessionId == rec.audioSessionId } ?: return
                    onSilenced(mine.isClientSilenced)
                }
            })
        }
        rec.startRecording()
        record = rec
        running = true
        thread = Thread({
            val buf = ByteArray(SAMPLE_RATE / 10 * 2) // 100 ms
            try {
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0 && running) onAudio(buf, n)
                    else if (n < 0) Thread.sleep(50)
                }
            } catch (_: Throwable) {
            } finally {
                // Only this thread touches the recorder, so it is never released in the
                // middle of a read (that crashes inside Android's audio code).
                runCatching { rec.stop() }
                runCatching { rec.release() }
            }
        }, "signview-mic").apply { start() }
    }

    /** Stops capturing; returns once no more audio will be delivered (or after [waitMs]). */
    fun stop(waitMs: Long = 1000) {
        running = false
        thread?.join(waitMs)
        thread = null
        record = null
        callbackExecutor.shutdown()
    }
}
