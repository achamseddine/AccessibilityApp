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
    /** How many signs of the sentence being spoken are already queued (signed from partial results). */
    private var signedSoFar = 0

    override fun onServiceConnected() {
        prefs = Prefs(this)
        SafeStart.begin(this, prefs)
        main.postDelayed({ SafeStart.ended(this) }, SafeStart.HEALTHY_AFTER_MS)
        translator = GlossTranslator(Lexicon.fromJson(assets.open("lexicon/is_lexicon.json").use { String(it.readBytes()) }))
        translator.spellUnknown = prefs.spellUnknown
        panel = OverlayPanel(this, prefs)
        try {
            panel.show()
        } catch (e: Exception) {
            Problems.record(this, "Could not show the interpreter window", e)
            return
        }
        instance = this
        Problems.started(this)
        avatar = if (prefs.safeMode >= 2) {
            panel.setStatus("Safe mode: captions only")
            null
        } else runCatching {
            AvatarRenderer(this, panel.textureView, character(), onSign = { clip -> panel.setGloss(clip?.label) }, onError = { e ->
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
        engine = if (prefs.speechKey.isNotEmpty() && prefs.safeMode < 3) {
            AzureSpeechEngine(this, prefs.speechKey, prefs.speechRegion, prefs.speechLocales, this)
        } else {
            AndroidSpeechEngine(this, prefs.speechLocales, this, languageChosen = prefs.meetingLanguage != "auto")
        }
        Log.i(TAG, "Listening with ${engine?.name}")
        runCatching { engine?.start() }.onFailure {
            Log.e(TAG, "Speech engine failed", it)
            onState(ListenState.ERROR, it.message)
        }
    }

    fun applySettings() = main.post {
        translator.spellUnknown = prefs.spellUnknown
        runCatching { avatar?.setCharacter(character()) }.onFailure { Problems.record(this, "Could not change the character", it) }
        panel.relayout()
    }

    /** Plays the sample lines without the microphone. */
    fun runDemo() {
        var delay = 0L
        for (line in DemoScript.lines) {
            main.postDelayed({ onFinal(line.text, line.locale) }, delay)
            delay += 6000L
        }
    }

    override fun onPartial(text: String, language: String?) {
        main.post {
            panel.setCaption(if (lastFinal.isEmpty()) text else "$lastFinal\n$text")
            // Start signing before the sentence ends. The last word may still change, so wait for it.
            val gloss = translate(text, language) ?: return@post
            val stable = gloss.tokens.size - 1
            if (stable > signedSoFar) {
                avatar?.sequencer?.enqueue(gloss.copy(tokens = gloss.tokens.subList(signedSoFar, stable)))
                signedSoFar = stable
            }
        }
    }

    override fun onFinal(text: String, language: String?) {
        main.post {
            lastFinal = text
            panel.setCaption(text)
            val gloss = translate(text, language)
            if (gloss != null && gloss.tokens.size > signedSoFar) {
                avatar?.sequencer?.enqueue(gloss.copy(tokens = gloss.tokens.subList(signedSoFar, gloss.tokens.size)))
            }
            signedSoFar = 0
        }
    }

    private fun translate(text: String, language: String?) = runCatching { translator.translate(text, language) }
        .onFailure { Problems.record(this, "Translation failed for: $text", it) }
        .getOrNull()

    override fun onState(state: ListenState, detail: String?) {
        val label = when (state) {
            ListenState.STARTING -> "Starting…"
            ListenState.LISTENING -> "● Listening" + (detail?.let { " · $it" } ?: "")
            ListenState.MIC_BUSY -> "Microphone in use by another app"
            ListenState.NO_PERMISSION -> "Allow the microphone in the SignView app"
            ListenState.ERROR -> "Speech problem: ${detail ?: "unknown"}"
            ListenState.STOPPED -> "Paused"
        }
        main.post { panel.setStatus(label) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    /** The chosen character, or the adult one in safe mode. */
    private fun character() = if (prefs.safeMode >= 1) AvatarRenderer.DEFAULT_CHARACTER else prefs.character

    override fun onDestroy() {
        instance = null
        main.removeCallbacksAndMessages(null)
        runCatching { engine?.stop() }
        // Remove the window first, then free the 3D engine it draws with (see AvatarRenderer.destroy).
        if (::panel.isInitialized) runCatching { panel.hide() }
        runCatching { avatar?.destroy() }
        avatar = null
        SafeStart.ended(this) // stopped normally: not a failed start
        super.onDestroy()
    }
}
