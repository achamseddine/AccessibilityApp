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

    override fun start() {
        listener.onState(ListenState.STARTING)
        val config = SpeechConfig.fromSubscription(key, region)
        config.setProperty(PropertyId.SpeechServiceConnection_LanguageIdMode, "Continuous")
        val auto = AutoDetectSourceLanguageConfig.fromLanguages(locales)
        val stream = AudioInputStream.createPushStream(AudioStreamFormat.getWaveFormatPCM(MicCapture.SAMPLE_RATE.toLong(), 16, 1))
        val rec = SpeechRecognizer(config, auto, AudioConfig.fromStreamInput(stream))

        rec.recognizing.addEventListener { _, e -> listener.onPartial(e.result.text, language(e.result)) }
        rec.recognized.addEventListener { _, e ->
            if (e.result.reason == ResultReason.RecognizedSpeech && e.result.text.isNotBlank()) {
                listener.onFinal(e.result.text, language(e.result))
            }
        }
        rec.canceled.addEventListener { _, e -> listener.onState(ListenState.ERROR, e.errorDetails) }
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
