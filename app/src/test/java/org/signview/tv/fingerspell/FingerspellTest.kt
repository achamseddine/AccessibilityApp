package org.signview.tv.fingerspell

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class FingerspellTest {

    private fun prototypes() = JSONObject(File("src/main/assets/fingerspell/prototypes.json").readText())

    @Test
    fun features_match_the_python_tool() {
        val check = JSONObject(javaClass.getResourceAsStream("/fingerspell_check.json")!!.bufferedReader().readText())
        val hands = check.getJSONArray("landmarks")
        val expected = check.getJSONArray("features")
        for (h in 0 until hands.length()) {
            val pts = hands.getJSONArray(h)
            val p = FloatArray(63) { pts.getJSONArray(it / 3).getDouble(it % 3).toFloat() }
            val f = FingerspellClassifier.features(p)
            val e = expected.getJSONArray(h)
            for (i in f.indices) assertEquals("hand $h feature $i", e.getDouble(i), f[i].toDouble(), 1e-3)
        }
    }

    @Test
    fun each_letter_shape_reads_as_itself() {
        val c = FingerspellClassifier(prototypes())
        val centers = prototypes().getJSONArray("center")
        c.letters.forEachIndexed { i, letter ->
            val row = centers.getJSONArray(i)
            assertEquals(letter, c.classifyFeatures(FloatArray(row.length()) { row.getDouble(it).toFloat() }).letter)
        }
    }

    @Test
    fun a_taught_shape_wins_over_the_built_in_one() {
        val c = FingerspellClassifier(prototypes())
        val b = prototypes().getJSONArray("center").getJSONArray(1)
        val shape = FloatArray(b.length()) { b.getDouble(it).toFloat() + 0.05f }
        c.teach('W', shape)
        assertEquals('W', c.classifyFeatures(shape).letter)
        val copy = FingerspellClassifier(prototypes()).apply { loadTaught(c.taughtJson()) }
        assertEquals('W', copy.classifyFeatures(shape).letter)
    }

    @Test
    fun nonsense_is_not_a_letter() {
        val c = FingerspellClassifier(prototypes())
        assertNull(c.classifyFeatures(FloatArray(FingerspellClassifier.FEATURES) { 40f }).letter)
    }

    @Test
    fun reader_types_held_letters_doubles_and_spaces() {
        val out = StringBuilder()
        val r = FingerspellReader(onLetter = { out.append(it) }, onSpace = { out.append(' ') })
        var t = 0L
        fun hold(c: Char?, ms: Long, hand: Boolean = true) { val end = t + ms; while (t < end) { r.add(FingerspellReader.Frame(t, hand, c)); t += 66 } }
        hold('H', 900); hold('I', 900)          // HI
        hold(null, 1500, hand = false)            // space
        hold('L', 900); hold('L', 1700)           // keep holding: LL
        hold('O', 300)                            // too short
        hold(null, 1500, hand = false)
        assertEquals("HI LL ", out.toString())
    }

    @Test
    fun reader_reads_a_drawn_j() {
        val out = StringBuilder()
        val r = FingerspellReader(onLetter = { out.append(it) }, onSpace = {})
        // An I hand whose little finger sweeps down and around (palm lengths).
        for (i in 0..9) {
            val a = i / 9.0 * Math.PI
            r.add(FingerspellReader.Frame(i * 66L, true, 'I', pinkyTip = (Math.cos(a) * 0.8).toFloat() to (Math.sin(a) * 0.8).toFloat()))
        }
        assertEquals("J", out.toString())
    }
}
