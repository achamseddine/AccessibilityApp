package org.signview.tv.speech

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * The device's built-in speech recognizer. Needs no key, but: one language at a time
 * before Android 14, it restarts after every sentence (with a start sound, which we
 * mute), and it may hear silence while a video call is using the microphone.
 */
class AndroidSpeechEngine(
    private val context: Context,
    private val locales: List<String>,
    private val listener: SpeechListener,
    /** True when the user picked the meeting language (so the recognizer's label is right). */
    private val languageChosen: Boolean,
) : SpeechEngine {

    override val name = "Android speech recognizer"

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var recognizer: SpeechRecognizer? = null
    private var running = false

    override fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onState(ListenState.ERROR, "No speech recognizer on this device. Add an Azure Speech key.")
            return
        }
        running = true
        main.post {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply { setRecognitionListener(callbacks) }
            listen()
        }
    }

    private fun listen() {
        if (!running) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locales.first())
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locales.first())
            // Shorter pauses end a sentence sooner (some recognizers ignore these).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
            if (Build.VERSION.SDK_INT >= 34) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, ArrayList(locales))
            }
        }
        muteStartSound()
        recognizer?.startListening(intent)
    }

    private fun restartSoon(delayMs: Long = 50) {
        main.postDelayed({ listen() }, delayMs)
    }

    // The recognizer plays a short sound each time it starts listening. A video call
    // plays on the call stream, so muting these streams for a moment does not cut it.
    private val beepStreams = intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)
    private val mutedByUs = mutableSetOf<Int>()
    private val unmute = Runnable { unmuteStartSound() }

    private fun muteStartSound() {
        main.removeCallbacks(unmute)
        for (s in beepStreams) {
            if (s in mutedByUs) continue
            runCatching {
                if (!audio.isStreamMute(s)) {
                    audio.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0)
                    mutedByUs += s
                }
            }
        }
        main.postDelayed(unmute, 1500) // in case the recognizer never gets ready
    }

    private fun unmuteStartSound() {
        main.removeCallbacks(unmute)
        for (s in mutedByUs) runCatching { audio.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0) }
        mutedByUs.clear()
    }

    private val callbacks = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            main.removeCallbacks(unmute)
            main.postDelayed(unmute, 400) // after the start sound has played
            listener.onState(ListenState.LISTENING)
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle) {
            text(partialResults)?.let { listener.onPartial(it, language(partialResults)) }
        }

        override fun onResults(results: Bundle) {
            text(results)?.takeIf { it.isNotBlank() }?.let { listener.onFinal(it, language(results)) }
            restartSoon()
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    running = false
                    unmuteStartSound()
                    listener.onState(ListenState.NO_PERMISSION)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon()
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> restartSoon(500)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    listener.onState(ListenState.ERROR, "Language ${locales.first()} not available here; try another Arabic dialect")
                    restartSoon(3000)
                }
                else -> {
                    listener.onState(ListenState.ERROR, "Speech recognizer error $error, retrying")
                    restartSoon(1500)
                }
            }
        }
    }

    private fun text(b: Bundle): String? = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun language(b: Bundle): String? = when {
        Build.VERSION.SDK_INT >= 34 -> b.getString(SpeechRecognizer.DETECTED_LANGUAGE) ?: locales.first()
        languageChosen -> locales.first()
        else -> null // let the translator tell English from French by the words
    }

    override fun stop() {
        running = false
        main.post {
            recognizer?.destroy()
            recognizer = null
            unmuteStartSound()
        }
        listener.onState(ListenState.STOPPED)
    }
}
