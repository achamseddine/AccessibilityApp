package org.signview.tv.core

import org.json.JSONObject

/** Words and phrases of one spoken language mapped to sign concept ids. */
class LanguageLexicon(
    val phrases: Map<String, String>,
    val stopWords: Set<String>,
    val questionWords: Set<String>,
) {
    val longestPhrase: Int = phrases.keys.maxOfOrNull { it.split(' ').size } ?: 1
}

/** The vocabulary for every supported spoken language, keyed by "en", "fr", "ar". */
class Lexicon(val languages: Map<String, LanguageLexicon>) {

    companion object {
        fun fromJson(json: String): Lexicon {
            val root = JSONObject(json)
            val langs = mutableMapOf<String, LanguageLexicon>()
            for (code in root.keys()) {
                if (code.startsWith("_")) continue
                val obj = root.getJSONObject(code)
                val phrases = mutableMapOf<String, String>()
                val p = obj.getJSONObject("phrases")
                for (k in p.keys()) {
                    val key = TextNormalizer.words(k, code).joinToString(" ")
                    if (key.isNotEmpty()) phrases[key] = p.getString(k)
                }
                langs[code] = LanguageLexicon(
                    phrases = phrases,
                    stopWords = obj.optJSONArray("stop").toWordSet(code),
                    questionWords = obj.optJSONArray("question_words").toWordSet(code),
                )
            }
            return Lexicon(langs)
        }

        private fun org.json.JSONArray?.toWordSet(code: String): Set<String> {
            if (this == null) return emptySet()
            return (0 until length())
                .map { TextNormalizer.words(getString(it), code).joinToString(" ") }
                .filter { it.isNotEmpty() }
                .toSet()
        }
    }
}
