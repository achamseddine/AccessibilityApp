package org.signview.tv.speech

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * The TV's built-in speech recognizer. Needs no key, but: one language at a time
 * before Android 14, it restarts after every sentence, and because it records in
 * another app it may hear silence while a video call is using the microphone.
 */
class AndroidSpeechEngine(
    private val context: Context,
    private val locales: List<String>,
    private val listener: SpeechListener,
) : SpeechEngine {

    override val name = "Android speech recognizer"

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var running = false

    override fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onState(ListenState.ERROR, "This TV has no speech recognizer. Add an Azure Speech key.")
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
            if (Build.VERSION.SDK_INT >= 34) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, ArrayList(locales))
            }
        }
        recognizer?.startListening(intent)
    }

    private fun restartSoon(delayMs: Long = 150) {
        main.postDelayed({ listen() }, delayMs)
    }

    private val callbacks = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = listener.onState(ListenState.LISTENING)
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
                    listener.onState(ListenState.NO_PERMISSION)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon()
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> restartSoon(1000)
                else -> {
                    listener.onState(ListenState.ERROR, "Speech recognizer error $error, retrying")
                    restartSoon(1500)
                }
            }
        }
    }

    private fun text(b: Bundle): String? = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun language(b: Bundle): String? =
        if (Build.VERSION.SDK_INT >= 34) b.getString(SpeechRecognizer.DETECTED_LANGUAGE) else locales.first()

    override fun stop() {
        running = false
        main.post {
            recognizer?.destroy()
            recognizer = null
        }
        listener.onState(ListenState.STOPPED)
    }
}
