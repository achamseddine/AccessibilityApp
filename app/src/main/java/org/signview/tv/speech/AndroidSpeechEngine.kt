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

    /** Locale tried now: the chosen one, then more general ones if the device lacks it. */
    private val candidates: List<String> = run {
        val first = locales.first()
        if (first.startsWith("ar")) listOf(first, "ar-SA", "ar-EG", "ar").distinct() else listOf(first)
    }
    private var candidate = 0
    private val locale get() = candidates[candidate]

    /**
     * Android 13+: one long "segmented" session returns each sentence without
     * stopping the microphone, so no words are lost between sentences and there is
     * no start sound. Turned off if this device's recognizer does not support it.
     */
    private var segmented = Build.VERSION.SDK_INT >= 33
    private var sessionStart = 0L
    private var gotSegment = false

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
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Google's recognizer can also listen for the other meeting languages.
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", locales.drop(1).toTypedArray())
            if (segmented && Build.VERSION.SDK_INT >= 33) {
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 15 * 60 * 1000L)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, ArrayList(locales))
            }
        }
        sessionStart = System.currentTimeMillis()
        gotSegment = false
        muteStartSound()
        recognizer?.startListening(intent)
    }

    private val restart = Runnable { listen() }

    /** Starts listening again; a newer request replaces a pending one. */
    private fun restartSoon(delayMs: Long = 50) {
        main.removeCallbacks(restart)
        main.postDelayed(restart, delayMs)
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
            listener.onState(ListenState.LISTENING, locale)
        }

        // Android 13+ segmented session: one call per sentence, the microphone stays on.
        override fun onSegmentResults(segmentResults: Bundle) {
            gotSegment = true
            text(segmentResults)?.takeIf { it.isNotBlank() }?.let { listener.onFinal(it, language(segmentResults)) }
        }

        override fun onEndOfSegmentedSession() = restartSoon()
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
            // A recognizer without segmented sessions fails at once: use plain sessions.
            if (segmented && !gotSegment && System.currentTimeMillis() - sessionStart < 1500 &&
                error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS && error != SpeechRecognizer.ERROR_NO_MATCH) {
                segmented = false
                restartSoon(300)
                return
            }
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    running = false
                    unmuteStartSound()
                    listener.onState(ListenState.NO_PERMISSION)
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restartSoon()
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> restartSoon(500)
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (candidate < candidates.size - 1) {
                        candidate++
                        restartSoon(300)
                    } else {
                        listener.onState(ListenState.ERROR, "${candidates.first()} speech is not available on this device")
                        restartSoon(5000)
                    }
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
        Build.VERSION.SDK_INT >= 34 -> b.getString(SpeechRecognizer.DETECTED_LANGUAGE) ?: locale
        languageChosen -> locale
        else -> null // let the translator tell English from French by the words
    }

    override fun stop() {
        running = false
        main.removeCallbacks(restart)
        main.post {
            recognizer?.destroy()
            recognizer = null
            unmuteStartSound()
        }
        listener.onState(ListenState.STOPPED)
    }
}
