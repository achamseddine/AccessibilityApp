package org.signview.tv

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import org.signview.tv.avatar.AvatarRenderer
import org.signview.tv.core.GlossTranslator
import org.signview.tv.core.Lexicon
import org.signview.tv.overlay.OverlayPanel
import org.signview.tv.speech.AndroidSpeechEngine
import org.signview.tv.speech.AzureSpeechEngine
import org.signview.tv.speech.ListenState
import org.signview.tv.speech.SpeechEngine
import org.signview.tv.speech.SpeechListener

/**
 * The interpreter itself. Running as an accessibility service lets it draw its
 * window over any app (the meeting) and keep hearing the room while a call uses
 * the microphone. Turned on in the TV's Accessibility settings.
 */
class InterpreterService : AccessibilityService(), SpeechListener {

    companion object {
        private const val TAG = "SignView"

        /** The running service, so the settings screen can update it. */
        @Volatile var instance: InterpreterService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var panel: OverlayPanel
    private lateinit var translator: GlossTranslator
    private var avatar: AvatarRenderer? = null
    private var engine: SpeechEngine? = null
    private var lastFinal = ""

    override fun onServiceConnected() {
        prefs = Prefs(this)
        translator = GlossTranslator(Lexicon.fromJson(assets.open("lexicon/is_lexicon.json").use { String(it.readBytes()) }))
        panel = OverlayPanel(this, prefs)
        try {
            panel.show()
        } catch (e: Exception) {
            Problems.record(this, "Could not show the interpreter window", e)
            return
        }
        instance = this
        avatar = runCatching {
            AvatarRenderer(this, panel.textureView, onSign = { clip -> panel.setGloss(clip?.label) }, onError = { e ->
                Problems.record(this, "3D character stopped", e)
                main.post { panel.setStatus("3D character stopped — captions only") }
            }).also { it.start() }
        }.onFailure {
            Problems.record(this, "3D character failed to load", it)
            panel.setStatus("3D character failed to load — captions only")
        }.getOrNull()
        runCatching { startListening() }.onFailure {
            Problems.record(this, "Speech failed to start", it)
            onState(ListenState.ERROR, it.message)
        }
    }

    fun startListening() {
        engine?.stop()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onState(ListenState.NO_PERMISSION)
            return
        }
        engine = if (BuildConfig.AZURE_SPEECH_KEY.isNotEmpty()) {
            AzureSpeechEngine(BuildConfig.AZURE_SPEECH_KEY, BuildConfig.AZURE_SPEECH_REGION, prefs.speechLocales, this)
        } else {
            AndroidSpeechEngine(this, prefs.speechLocales, this)
        }
        Log.i(TAG, "Listening with ${engine?.name}")
        runCatching { engine?.start() }.onFailure {
            Log.e(TAG, "Speech engine failed", it)
            onState(ListenState.ERROR, it.message)
        }
    }

    fun applySettings() = main.post { panel.relayout() }

    /** Plays the sample lines without the microphone. */
    fun runDemo() {
        var delay = 0L
        for (line in DemoScript.lines) {
            main.postDelayed({ onFinal(line.text, line.locale) }, delay)
            delay += 6000L
        }
    }

    override fun onPartial(text: String, language: String?) {
        main.post { panel.setCaption(if (lastFinal.isEmpty()) text else "$lastFinal\n$text") }
    }

    override fun onFinal(text: String, language: String?) {
        val gloss = runCatching { translator.translate(text, language) }
            .onFailure { Problems.record(this, "Translation failed for: $text", it) }
            .getOrNull() ?: return
        main.post {
            lastFinal = text
            panel.setCaption(text)
            avatar?.sequencer?.enqueue(gloss)
        }
    }

    override fun onState(state: ListenState, detail: String?) {
        val label = when (state) {
            ListenState.STARTING -> "Starting…"
            ListenState.LISTENING -> "● Listening"
            ListenState.MIC_BUSY -> "Microphone in use by another app"
            ListenState.NO_PERMISSION -> "Allow the microphone in the SignView app"
            ListenState.ERROR -> "Speech problem: ${detail ?: "unknown"}"
            ListenState.STOPPED -> "Paused"
        }
        main.post { panel.setStatus(label) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        runCatching { engine?.stop() }
        runCatching { avatar?.destroy() }
        runCatching { panel.hide() }
        super.onDestroy()
    }
}
