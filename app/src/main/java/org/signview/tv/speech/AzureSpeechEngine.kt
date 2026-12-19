package org.signview.tv.speech

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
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
import java.net.URI
import java.util.concurrent.Executors

/**
 * Azure AI Speech: streaming recognition that switches between English, French and
 * Arabic on its own, sentence by sentence. Audio comes from our own [MicCapture].
 * Reconnects by itself when the connection drops, and at once when the network returns.
 */
class AzureSpeechEngine(
    context: Context,
    private val key: String,
    private val region: String,
    private val locales: List<String>,
    private val listener: SpeechListener,
) : SpeechEngine {

    override val name = "Azure AI Speech"

    private companion object {
        /** Sessions are torn down one at a time, in order, away from the main thread. */
        val teardown = Executors.newSingleThreadExecutor { r -> Thread(r, "signview-azure-close").apply { isDaemon = true } }
    }

    private val main = Handler(Looper.getMainLooper())
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var recognizer: SpeechRecognizer? = null
    private var push: PushAudioInputStream? = null
    private var mic: MicCapture? = null
    private var closeables: List<AutoCloseable> = emptyList()
    @Volatile private var running = false
    private var retryDelayMs = 2000L

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Internet is back: reconnect now instead of waiting for the next retry.
            main.post { if (running && recognizer == null) reconnect(0) }
        }
        override fun onLost(network: Network) {
            main.post { if (running && !online()) listener.onState(ListenState.ERROR, "No internet — will reconnect by itself") }
        }
    }

    override fun start() {
        running = true
        runCatching {
            connectivity.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                networkCallback,
            )
        }
        connect()
    }

    private fun online(): Boolean = runCatching {
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    private fun connect() {
        if (!running) return
        if (!online()) {
            listener.onState(ListenState.ERROR, "No internet — will reconnect by itself")
            return // networkCallback.onAvailable reconnects
        }
        listener.onState(ListenState.STARTING)
        // Switching language within a session needs the "universal v2" endpoint.
        val config = SpeechConfig.fromEndpoint(URI("wss://$region.stt.speech.microsoft.com/speech/universal/v2"), key)
        config.setProperty(PropertyId.SpeechServiceConnection_LanguageIdMode, "Continuous")
        // End a sentence after a short pause so signs follow speech closely.
        config.setProperty(PropertyId.Speech_SegmentationSilenceTimeoutMs, "600")
        val auto = AutoDetectSourceLanguageConfig.fromLanguages(locales)
        val stream = AudioInputStream.createPushStream(AudioStreamFormat.getWaveFormatPCM(MicCapture.SAMPLE_RATE.toLong(), 16, 1))
        val rec = SpeechRecognizer(config, auto, AudioConfig.fromStreamInput(stream))

        rec.sessionStarted.addEventListener { _, _ ->
            retryDelayMs = 2000L
            listener.onState(ListenState.LISTENING)
        }
        rec.recognizing.addEventListener { _, e -> listener.onPartial(e.result.text, language(e.result)) }
        rec.recognized.addEventListener { _, e ->
            if (e.result.reason == ResultReason.RecognizedSpeech && e.result.text.isNotBlank()) {
                listener.onFinal(e.result.text, language(e.result))
            }
        }
        rec.canceled.addEventListener { _, e ->
            listener.onState(ListenState.ERROR, explain(e.errorDetails ?: ""))
            // Ignore the session being closed on purpose (only the current one reconnects).
            main.post { if (running && recognizer === rec) reconnect(retryDelayMs) }
        }
        rec.startContinuousRecognitionAsync()

        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val capture = MicCapture(
            onAudio = { buf, n -> synchronized(open) { if (open.get()) runCatching { stream.write(buf.copyOf(n)) } } },
            onSilenced = { silenced -> listener.onState(if (silenced) ListenState.MIC_BUSY else ListenState.LISTENING) },
        )
        capture.start()
        recognizer = rec
        push = stream
        mic = capture
        streamOpen = open
        closeables = listOf(config, auto)
    }

    /** Tears the session down and starts a new one after [delayMs] (backing off up to 30 s). */
    private fun reconnect(delayMs: Long) {
        release()
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ connect() }, delayMs)
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(30_000L)
    }

    private fun explain(details: String): String = when {
        "401" in details || "Authentication" in details -> "Azure key or region is wrong — check it in SignView settings"
        "429" in details || "too many" in details.lowercase() || "throttl" in details.lowercase() ->
            "Azure is busy (the free tier allows one connection at a time) — retrying…"
        "quota" in details.lowercase() || "exceeded" in details.lowercase() ->
            "Azure free hours used up for this month (5 hours on the free tier)"
        "403" in details -> "Azure refused the key (403) — check the key, region and that the resource is active"
        "WS_OPEN_ERROR" in details || "connection" in details.lowercase() -> "No connection to Azure — reconnecting…"
        else -> details.take(100)
    }

    private fun language(r: SpeechRecognitionResult): String? =
        runCatching { AutoDetectSourceLanguageResult.fromResult(r).language }.getOrNull()

    private var streamOpen: java.util.concurrent.atomic.AtomicBoolean? = null

    /**
     * Ends the current session. Order matters for the native speech library:
     * microphone first, then the recognizer, and only then the audio stream it reads.
     * Done on one background thread because stopping can block on a dead connection.
     */
    private fun release() {
        val capture = mic
        val rec = recognizer
        val stream = push
        val open = streamOpen
        val others = closeables
        mic = null; recognizer = null; push = null; streamOpen = null; closeables = emptyList()
        if (capture == null && rec == null && stream == null) return
        teardown.execute {
            runCatching { capture?.stop() }
            open?.let { synchronized(it) { it.set(false) } }
            if (rec != null) {
                runCatching { rec.stopContinuousRecognitionAsync().get(10, java.util.concurrent.TimeUnit.SECONDS) }
                runCatching { rec.close() }
            }
            runCatching { stream?.close() }
            others.forEach { runCatching { it.close() } }
        }
    }

    override fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        release()
        listener.onState(ListenState.STOPPED)
    }
}
