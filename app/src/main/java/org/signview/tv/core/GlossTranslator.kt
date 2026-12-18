package org.signview.tv.core

/** One unit the character performs. */
sealed class SignToken {
    /** A sign from the library, by concept id (e.g. "MEETING"). */
    data class Sign(val id: String) : SignToken()

    /** A word spelled letter by letter, e.g. a person's or project's name. */
    data class Fingerspell(val word: String) : SignToken()
}

data class Gloss(val tokens: List<SignToken>, val isQuestion: Boolean, val language: String) {
    /** Readable form for the screen, e.g. "HELLO ALL · K-A-R-I-M". */
    fun label(): String = tokens.joinToString(" ") {
        when (it) {
            is SignToken.Sign -> it.id
            is SignToken.Fingerspell -> it.word.toList().joinToString("-")
        }
    } + if (isQuestion) "?" else ""
}

/**
 * Turns a recognised sentence (English, French or Arabic) into International Sign
 * concepts. Sign languages have their own grammar; this keeps the content words that
 * have a sign, drops function words, spells names, and marks questions (shown with
 * the face). Words without a sign are left to the captions.
 */
class GlossTranslator(private val lexicon: Lexicon) {

    fun translate(text: String, languageHint: String?): Gloss {
        val language = resolveLanguage(text, languageHint)
        val lex = lexicon.languages[language] ?: return Gloss(emptyList(), false, language)
        val words = TextNormalizer.tokens(text, language)
        val tokens = mutableListOf<SignToken>()
        var i = 0
        while (i < words.size) {
            val match = longestMatch(words, i, lex, language)
            if (match != null) {
                val (id, length) = match
                if ((tokens.lastOrNull() as? SignToken.Sign)?.id != id) tokens += SignToken.Sign(id)
                i += length
                continue
            }
            val w = words[i]
            // Numbers written as digits ("2026", "٣") are signed digit by digit.
            if (w.normalized.all { Character.isDigit(it) }) {
                for (ch in w.normalized) tokens += SignToken.Sign("NUM-" + Character.getNumericValue(ch))
                i++
                continue
            }
            if (w.normalized !in lex.stopWords && isName(w, i, language)) {
                tokens += SignToken.Fingerspell(TextNormalizer.stripAccents(w.original).uppercase())
            }
            i++
        }
        return Gloss(tokens, isQuestion(text, words, lex), language)
    }

    private fun longestMatch(
        words: List<TextNormalizer.Word>, start: Int, lex: LanguageLexicon, language: String,
    ): Pair<String, Int>? {
        for (n in minOf(lex.longestPhrase, words.size - start) downTo 1) {
            val slice = words.subList(start, start + n).map { it.normalized }
            val candidates = if (language == "ar") arabicCandidates(slice) else listOf(slice.joinToString(" "))
            for (key in candidates) lex.phrases[key]?.let { return it to n }
        }
        return null
    }

    private fun arabicCandidates(slice: List<String>): List<String> {
        val first = TextNormalizer.arabicVariants(slice.first())
        val rest = slice.drop(1).joinToString(" ")
        val whole = first.map { if (rest.isEmpty()) it else "$it $rest" }
        if (slice.size > 1) return whole
        // A single word may carry a possessive or object ending: اسمك → اسم, مشاريعنا → مشاريع.
        val stems = first.flatMap { w ->
            ARABIC_ENDINGS.filter { w.endsWith(it) && w.length - it.length >= 3 }.map { w.dropLast(it.length) }
        }
        return whole + stems
    }

    private companion object {
        val ARABIC_ENDINGS = listOf("كم", "هم", "ها", "نا", "ك", "ي", "ه")
    }

    private fun isName(w: TextNormalizer.Word, index: Int, language: String): Boolean {
        if (language == "ar" || TextNormalizer.isArabic(w.original)) return false
        val c = w.original.first()
        return index > 0 && c.isUpperCase() && w.original.length in 2..12 && w.original.all { it.isLetter() }
    }

    private fun isQuestion(text: String, words: List<TextNormalizer.Word>, lex: LanguageLexicon): Boolean {
        val t = text.trim()
        if (t.endsWith("?") || t.endsWith("؟")) return true
        if (words.isEmpty()) return false
        val first = words.first().normalized
        val firstTwo = words.take(2).joinToString(" ") { it.normalized }
        return first in lex.questionWords || firstTwo in lex.questionWords
    }

    /** "en-US" → "en"; no hint → guess from the script and the vocabulary. */
    private fun resolveLanguage(text: String, hint: String?): String {
        // The script decides first: a recognizer label can be wrong.
        if (TextNormalizer.isArabic(text)) return "ar"
        val code = hint?.substringBefore('-')?.lowercase()
        if (code != null && code != "ar" && code in lexicon.languages) return code
        val scores = lexicon.languages.filterKeys { it != "ar" }.mapValues { (lang, lex) ->
            TextNormalizer.words(text, lang).count { it in lex.stopWords || it in lex.phrases }
        }
        return scores.maxByOrNull { it.value }?.key ?: "en"
    }
}
