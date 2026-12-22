package org.signview.tv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlossTranslatorTest {

    private val lexicon = Lexicon.fromJson(File("src/main/assets/lexicon/is_lexicon.json").readText())
    private val translator = GlossTranslator(lexicon)

    private fun signs(text: String, lang: String?) = translator.translate(text, lang).tokens

    @Test
    fun english_sentence_keeps_signed_words_in_order() {
        assertEquals(
            listOf(SignToken.Sign("HELLO"), SignToken.Sign("ALL"), SignToken.Sign("WELCOME"), SignToken.Sign("WE"), SignToken.Sign("WEEK"), SignToken.Sign("MEETING")),
            signs("Hello everyone, welcome to our weekly meeting.", "en-US"),
        )
    }

    @Test
    fun good_morning_all() {
        val want = listOf(SignToken.Sign("GOOD"), SignToken.Sign("MORNING"), SignToken.Sign("ALL"))
        assertEquals(want, signs("Good morning colleagues", "en-US"))
        assertEquals(want, signs("Good morning everyone!", "en-US"))
        assertEquals(want, signs("صباح الخير للجميع", "ar-LB"))
    }

    @Test
    fun english_contraction_phrase() {
        assertEquals(listOf(SignToken.Sign("START"), SignToken.Sign("MEETING")), signs("Let's start the meeting", "en"))
    }

    @Test
    fun french_with_accents_elision_and_a_name() {
        val g = translator.translate("Bonjour à tous. Commençons la réunion avec le projet de Karim.", "fr-FR")
        assertEquals(
            listOf(
                SignToken.Sign("HELLO"), SignToken.Sign("ALL"), SignToken.Sign("START"),
                SignToken.Sign("MEETING"), SignToken.Sign("WORK"), SignToken.Fingerspell("KARIM"),
            ),
            g.tokens,
        )
        assertFalse(g.isQuestion)
    }

    @Test
    fun french_multi_word_phrase() {
        assertEquals(listOf(SignToken.Sign("PLEASE")), signs("s'il vous plaît", "fr"))
        assertEquals(listOf(SignToken.Sign("TODAY")), signs("aujourd’hui", "fr"))
    }

    @Test
    fun arabic_with_diacritics_and_prefixes() {
        val g = translator.translate("هل لديكم أي سؤال حول الاجتماع؟", "ar-SA")
        assertEquals(listOf(SignToken.Sign("YOU"), SignToken.Sign("QUESTION"), SignToken.Sign("MEETING")), g.tokens)
        assertTrue(g.isQuestion)
    }

    @Test
    fun arabic_text_wins_over_a_wrong_language_label() {
        val g = translator.translate("وشكرًا للجميع", "en-US")
        assertEquals("ar", g.language)
        assertEquals(listOf(SignToken.Sign("THANK-YOU"), SignToken.Sign("ALL")), g.tokens)
    }

    @Test
    fun digits_are_signed_one_by_one() {
        assertEquals(listOf(SignToken.Sign("MEETING"), SignToken.Sign("NUM-3")), signs("meeting at 3", "en"))
        assertEquals(listOf(SignToken.Sign("NUM-2"), SignToken.Sign("NUM-0"), SignToken.Sign("NUM-2"), SignToken.Sign("NUM-6")),
            signs("2026", "en"))
        assertEquals(listOf(SignToken.Sign("NUM-5")), signs("٥", "ar"))
    }

    @Test
    fun wider_english_vocabulary() {
        assertEquals(listOf(SignToken.Sign("WHAT"), SignToken.Sign("MONEY"), SignToken.Sign("NEXT"), SignToken.Sign("MONTH")),
            signs("What is the budget for next month?", "en"))
        assertEquals(listOf(SignToken.Sign("WE"), SignToken.Sign("NEED"), SignToken.Sign("SEND"), SignToken.Sign("DOCUMENT"), SignToken.Sign("TOMORROW")),
            signs("We need to send the report tomorrow", "en"))
        assertEquals(listOf(SignToken.Sign("SORRY"), SignToken.Sign("LATE")), signs("Sorry I'm late", "en").filter { it != SignToken.Sign("ME") })
    }

    @Test
    fun lebanese_arabic_and_word_endings() {
        assertEquals(listOf(SignToken.Sign("WHAT"), SignToken.Sign("NAME")), signs("شو اسمك؟", "ar"))
        assertEquals(listOf(SignToken.Sign("TOMORROW"), SignToken.Sign("MEETING")), signs("بكرا الاجتماع", "ar"))
    }

    @Test
    fun lebanese_verb_forms_and_endings() {
        assertEquals(listOf("WANT", "SAY", "WORK", "NEW", "MONEY"), ids("بدي احكي عن المشروع الجديد وعن الميزانية"))
        assertEquals(listOf("SEND", "DOCUMENT", "EMAIL", "AFTER", "MEETING"), ids("فيك تبعتلنا الملف بالإيميل بعد الاجتماع؟"))
        assertEquals(listOf("ALL", "WORK", "MANY", "OK", "MONTH", "FINISH", "DOCUMENT"),
            ids("الفريق اشتغل كتير منيح هالشهر وخلصنا التقرير"))
    }

    @Test
    fun arabic_negation_is_signed() {
        assertEquals(listOf("NO", "UNDERSTAND", "QUESTION"), ids("ما فهمت السؤال"))
        assertEquals(listOf("WE", "NO", "FINISH"), ids("نحن لم ننته"))
        val g = translator.translate("ما في مشكلة، منقدر نأجل للأسبوع الجاي", "ar")
        assertEquals(false, g.isQuestion)
        assertEquals("NO", (g.tokens.first() as SignToken.Sign).id)
    }

    @Test
    fun arabic_small_words_are_not_stripped_into_other_words() {
        // إليه is "to him", not ليه ("why"); الإسلام is not سلام ("hello").
        assertEquals(emptyList<String>(), ids("إليه"))
        assertEquals(emptyList<String>(), ids("الإسلام"))
    }

    private fun ids(text: String) =
        translator.translate(text, "ar").tokens.map { (it as SignToken.Sign).id }

    @Test
    fun english_word_forms_find_the_sign() {
        assertEquals(listOf(SignToken.Sign("PLAN")), signs("planning", "en"))
        assertEquals(listOf(SignToken.Sign("MONEY")), signs("budgets", "en"))
        assertEquals(listOf(SignToken.Sign("DECIDE")), signs("decided", "en"))
    }

    @Test
    fun every_english_content_word_is_signed_or_spelled() {
        val g = translator.translate("the giraffe is in the office", "en")
        assertEquals(listOf(SignToken.Fingerspell("GIRAFFE"), SignToken.Sign("OFFICE")), g.tokens)
    }

    @Test
    fun spelling_can_be_turned_off() {
        val t = GlossTranslator(lexicon).apply { spellUnknown = false }
        assertEquals(listOf(SignToken.Sign("OFFICE")), t.translate("the giraffe is in the office", "en").tokens)
    }

    @Test
    fun french_articles_are_not_numbers() {
        assertEquals(listOf(SignToken.Sign("MEETING"), SignToken.Sign("TOMORROW")), signs("une réunion demain", "fr"))
    }

    @Test
    fun arabic_conjunction_prefix_and_hamza() {
        assertEquals(listOf(SignToken.Sign("THANK-YOU"), SignToken.Sign("ALL")), signs("وشكرًا للجميع", "ar"))
        assertEquals(listOf(SignToken.Sign("START")), signs("لنبدأ", "ar"))
    }

    @Test
    fun question_detected_from_question_word_without_mark() {
        assertTrue(translator.translate("Does anyone have a question so far", "en").isQuestion)
        assertTrue(translator.translate("Est-ce que vous avez compris", "fr").isQuestion)
    }

    @Test
    fun language_guessed_when_no_hint() {
        assertEquals("ar", translator.translate("شكرا", null).language)
        assertEquals("fr", translator.translate("merci pour la réunion", null).language)
        assertEquals("en", translator.translate("thanks for the meeting", null).language)
    }

    @Test
    fun repeated_sign_not_doubled_and_label() {
        val g = translator.translate("Thanks, thank you!", "en")
        assertEquals(listOf(SignToken.Sign("THANK-YOU")), g.tokens)
        assertEquals("THANK-YOU", g.label())
    }

    @Test
    fun sequencer_spells_names_and_trims_backlog() {
        val clips = setOf("HELLO", "FS_K", "FS_A", "FS_R", "FS_I", "FS_M")
        val seq = SignSequencer({ it in clips }, maxQueue = 8, keepAfterTrim = 4)
        seq.enqueue(Gloss(listOf(SignToken.Sign("HELLO"), SignToken.Sign("UNKNOWN"), SignToken.Fingerspell("KARIM")), false, "en"))
        assertEquals(6, seq.size())
        assertEquals("HELLO", seq.next()?.clip)
        assertEquals("FS_K", seq.next()?.clip)
        repeat(3) { seq.enqueue(Gloss(listOf(SignToken.Fingerspell("KARIM")), false, "en")) }
        assertEquals(4, seq.size())
    }
}
