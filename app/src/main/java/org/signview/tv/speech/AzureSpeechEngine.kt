package org.signview.tv.speech

import com.microsoft.cognitiveservices.speech.AutoDetectSourceLanguageConfig
import com.microsoft.cognitiveservices.speech.AutoDetectSourceLanguageResult
import com.microsoft.cognitiveservices.speech.PropertyId
import com.microsoft.cognitiveservices.speech.ResultReason
import com.microsoft.cognitiveservices.speech.SpeechConfig
import com.microsoft.cognitiveservices.speech.SpeechRecognitionResult
import com.microsoft.cognitiveservices.speech.SpeechRecognizer
import com.microsoft.cognitiveservices.speech.audio.AudioConfig
import com.microsoft.cognitiveservices.speech.audio.AudioInputStream
import com.microsoft.cognitiveservices.speech.audio.AudioStreamFormat
import com.microsoft.cognitiveservices.speech.audio.PushAudioInputStream
import android.os.Handler
import android.os.Looper
import java.net.URI

/**
 * Azure AI Speech: streaming recognition that switches between English, French and
 * Arabic on its own, sentence by sentence. Audio comes from our own [MicCapture].
 */
class AzureSpeechEngine(
    private val key: String,
    private val region: String,
    private val locales: List<String>,
    private val listener: SpeechListener,
) : SpeechEngine {

    override val name = "Azure AI Speech"

    private var recognizer: SpeechRecognizer? = null
    private var push: PushAudioInputStream? = null
    private var mic: MicCapture? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false

    override fun start() {
        running = true
        listener.onState(ListenState.STARTING)
        // Switching language within a session needs the "universal v2" endpoint.
        val config = SpeechConfig.fromEndpoint(URI("wss://$region.stt.speech.microsoft.com/speech/universal/v2"), key)
        config.setProperty(PropertyId.SpeechServiceConnection_LanguageIdMode, "Continuous")
        // End a sentence after a short pause so signs follow speech closely.
        config.setProperty(PropertyId.Speech_SegmentationSilenceTimeoutMs, "600")
        val auto = AutoDetectSourceLanguageConfig.fromLanguages(locales)
        val stream = AudioInputStream.createPushStream(AudioStreamFormat.getWaveFormatPCM(MicCapture.SAMPLE_RATE.toLong(), 16, 1))
        val rec = SpeechRecognizer(config, auto, AudioConfig.fromStreamInput(stream))

        rec.recognizing.addEventListener { _, e -> listener.onPartial(e.result.text, language(e.result)) }
        rec.recognized.addEventListener { _, e ->
            if (e.result.reason == ResultReason.RecognizedSpeech && e.result.text.isNotBlank()) {
                listener.onFinal(e.result.text, language(e.result))
            }
        }
        rec.canceled.addEventListener { _, e ->
            listener.onState(ListenState.ERROR, e.errorDetails?.take(120))
            // Network drop or service hiccup: start again shortly.
            if (running) main.postDelayed({ if (running) { stop(); start() } }, 3000)
        }
        rec.startContinuousRecognitionAsync()

        val capture = MicCapture(
            onAudio = { buf, n -> stream.write(buf.copyOf(n)) },
            onSilenced = { silenced -> listener.onState(if (silenced) ListenState.MIC_BUSY else ListenState.LISTENING) },
        )
        capture.start()
        recognizer = rec
        push = stream
        mic = capture
        listener.onState(ListenState.LISTENING)
    }

    private fun language(r: SpeechRecognitionResult): String? =
        runCatching { AutoDetectSourceLanguageResult.fromResult(r).language }.getOrNull()

    override fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        mic?.stop()
        mic = null
        recognizer?.let {
            runCatching { it.stopContinuousRecognitionAsync().get() }
            it.close()
        }
        recognizer = null
        push?.close()
        push = null
        listener.onState(ListenState.STOPPED)
    }
}
