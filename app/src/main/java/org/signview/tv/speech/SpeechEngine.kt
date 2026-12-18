package org.signview.tv.speech

enum class ListenState { STARTING, LISTENING, MIC_BUSY, NO_PERMISSION, ERROR, STOPPED }

interface SpeechListener {
    /** Words so far in the sentence being spoken (may still change). */
    fun onPartial(text: String, language: String?)

    /** A finished sentence. [language] is like "fr-FR" when the engine knows it. */
    fun onFinal(text: String, language: String?)

    fun onState(state: ListenState, detail: String? = null)
}

interface SpeechEngine {
    val name: String
    fun start()
    fun stop()
}
