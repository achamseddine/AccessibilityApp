package org.signview.tv.core

import java.text.Normalizer

/** Splits speech-to-text output into comparable words for each language. */
object TextNormalizer {

    private val wordRegex = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private val marks = Regex("\\p{Mn}+")
    private val arabicDiacritics = Regex("[\\u064B-\\u0652\\u0670\\u0640]")

    data class Word(val original: String, val normalized: String)

    fun tokens(text: String, language: String): List<Word> =
        wordRegex.findAll(text.replace('’', '\'')).map { m ->
            Word(m.value, normalize(m.value, language))
        }.filter { it.normalized.isNotEmpty() }.toList()

    fun words(text: String, language: String): List<String> = tokens(text, language).map { it.normalized }

    fun normalize(word: String, language: String): String =
        if (language == "ar" || isArabic(word)) normalizeArabic(word) else stripAccents(word.lowercase())

    fun stripAccents(s: String): String =
        marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")

    fun normalizeArabic(s: String): String = arabicDiacritics.replace(s, "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
        .replace('ى', 'ي').replace('ة', 'ه').replace('ؤ', 'و').replace('ئ', 'ي')

    fun isArabic(s: String): Boolean = s.any { it in '\u0600'..'\u06FF' }

    /** Forms of an Arabic word with common attached prefixes removed (و، ال، بال، لل…). */
    fun arabicVariants(word: String): List<String> {
        val out = linkedSetOf(word)
        // هال / عال are Lebanese: هالشهر (this month), عالطاولة (on the table).
        val prefixes = listOf("وال", "بال", "فال", "كال", "هال", "عال", "لل", "ال", "و", "ف", "ب", "ل")
        for (p in prefixes) {
            if (word.length > p.length + 1 && word.startsWith(p)) {
                val rest = word.removePrefix(p)
                out += rest
                // لل / بال / وال … carry the article: keep an "ال" form too (للجميع → الجميع).
                if (p.endsWith("ال") || p == "لل") out += "ال$rest"
            }
        }
        return out.toList()
    }
}
