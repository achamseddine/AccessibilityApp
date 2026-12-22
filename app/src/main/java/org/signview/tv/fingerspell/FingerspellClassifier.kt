package org.signview.tv.fingerspell

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tells which letter of the one-handed manual alphabet a hand shows, from the 21
 * MediaPipe hand landmarks. Each letter has a typical shape (30 hand measurements:
 * how straight each finger is, where the thumb tip is, where the hand points...),
 * built by tools/fingerspell_prototypes.py. The nearest shape wins.
 *
 * Shapes the user taught (see [teach]) count as extra examples of their letter, so a
 * signer whose hands differ from the built-in shapes can fix the letters that fail.
 */
class FingerspellClassifier(prototypes: JSONObject) {

    data class Result(val letter: Char?, val distance: Float, val runnerUp: Char?, val runnerUpDistance: Float)

    val letters: List<Char>
    private val center: Array<FloatArray>
    private val scale: Array<FloatArray>
    private val rejectAbove: Float
    private val taught = HashMap<Char, MutableList<FloatArray>>()

    init {
        letters = prototypes.getJSONArray("letters").let { a -> List(a.length()) { a.getString(it)[0] } }
        center = rows(prototypes.getJSONArray("center"))
        scale = rows(prototypes.getJSONArray("scale"))
        rejectAbove = prototypes.getDouble("rejectAbove").toFloat()
        require(center.all { it.size == FEATURES }) { "prototypes.json does not match the feature list" }
    }

    /** [landmarks]: 21 points x, y, z (y down, any scale), as a right hand seen by the camera. */
    fun classify(landmarks: FloatArray): Result = classifyFeatures(features(landmarks))

    fun classifyFeatures(f: FloatArray): Result {
        var best = -1; var bestD = Float.MAX_VALUE
        var second = -1; var secondD = Float.MAX_VALUE
        for (i in letters.indices) {
            var d = distance(f, center[i], scale[i])
            taught[letters[i]]?.forEach { d = minOf(d, distance(f, it, scale[i])) }
            if (d < bestD) { second = best; secondD = bestD; best = i; bestD = d }
            else if (d < secondD) { second = i; secondD = d }
        }
        val letter = if (bestD <= rejectAbove) letters[best] else null
        return Result(letter, bestD, letters.getOrNull(second), secondD)
    }

    fun teach(letter: Char, f: FloatArray) { taught.getOrPut(letter) { mutableListOf() } += f }
    fun forget() = taught.clear()
    fun taughtLetters(): Set<Char> = taught.keys

    fun taughtJson(): String = JSONObject().apply {
        taught.forEach { (k, v) -> put(k.toString(), JSONArray(v.map { JSONArray(it.map(Float::toDouble)) })) }
    }.toString()

    fun loadTaught(json: String?) {
        taught.clear()
        if (json.isNullOrBlank()) return
        runCatching {
            val o = JSONObject(json)
            o.keys().forEach { k ->
                val rows = rows(o.getJSONArray(k)).filter { it.size == FEATURES }
                if (rows.isNotEmpty()) taught[k[0]] = rows.toMutableList()
            }
        }
    }

    private fun distance(f: FloatArray, c: FloatArray, s: FloatArray): Float {
        var sum = 0f
        for (j in f.indices) { val v = (f[j] - c[j]) / s[j]; sum += v * v }
        return sqrt(sum / f.size)
    }

    companion object {
        const val FEATURES = 30
        private val FINGERS = arrayOf(intArrayOf(5, 6, 7, 8), intArrayOf(9, 10, 11, 12), intArrayOf(13, 14, 15, 16), intArrayOf(17, 18, 19, 20))

        private fun rows(a: JSONArray) = Array(a.length()) { i ->
            val r = a.getJSONArray(i); FloatArray(r.length()) { r.getDouble(it).toFloat() }
        }

        /** The 30 measurements; must match features() in tools/fingerspell_prototypes.py. */
        fun features(p: FloatArray): FloatArray {
            // Hand frame: wrist at 0, wrist -> middle knuckle pointing up, palm length 1.
            val ax = p[27] - p[0]; val ay = p[28] - p[1]
            val s = sqrt(ax * ax + ay * ay).coerceAtLeast(1e-6f)
            val th = Math.toDegrees(atan2(ax, -ay).toDouble()).toFloat()
            val c = cos(Math.toRadians(th.toDouble())).toFloat()
            val si = sin(Math.toRadians(th.toDouble())).toFloat()
            val h = FloatArray(63)
            for (i in 0 until 21) {
                val qx = p[3 * i] - p[0]; val qy = p[3 * i + 1] - p[1]; val qz = p[3 * i + 2] - p[2]
                h[3 * i] = (qx * c + qy * si) / s
                h[3 * i + 1] = (qx * si - qy * c) / s
                h[3 * i + 2] = qz / s
            }
            fun d(i: Int, j: Int): Float {
                val dx = h[3 * i] - h[3 * j]; val dy = h[3 * i + 1] - h[3 * j + 1]; val dz = h[3 * i + 2] - h[3 * j + 2]
                return sqrt(dx * dx + dy * dy + dz * dz)
            }
            fun up(i: Int) = h[3 * i + 1]
            val out = FloatArray(FEATURES)
            var n = 0
            for ((a, b, cc, t) in FINGERS.map { it.toList() }) {
                out[n++] = d(a, t) / (d(a, b) + d(b, cc) + d(cc, t)).coerceAtLeast(1e-6f)
                out[n++] = up(t) - up(a)
                out[n++] = up(b) - up(a)
            }
            out[n++] = h[12]; out[n++] = h[13]; out[n++] = h[14]
            for (j in intArrayOf(5, 6, 8, 10, 12, 14, 16, 18, 20)) out[n++] = d(4, j)
            out[n++] = d(8, 12)
            out[n++] = h[24] - h[36]
            out[n++] = th / 60f
            out[n++] = d(2, 4) / (d(2, 3) + d(3, 4)).coerceAtLeast(1e-6f)
            out[n++] = h[24]; out[n++] = h[25]
            return out
        }
    }
}

/**
 * Puts each hand in the form the letter shapes use (a right hand as the camera sees it).
 * MediaPipe says which hand it sees; left hands are mirrored. Cameras and drivers do not
 * all agree on mirroring, so if the other way keeps matching the letters much better,
 * switch to it.
 */
class HandOrientation(private val classifier: FingerspellClassifier) {
    private var asLabel = 1.5f
    private var flipped = 1.5f
    private var useFlipped = false

    /** Returns the landmarks in canonical form and the letter they show. */
    fun read(points: FloatArray, rightLabel: Boolean): Pair<FloatArray, FingerspellClassifier.Result> {
        val a = mirror(points, rightLabel)
        val b = mirror(points, !rightLabel)
        val ra = classifier.classify(a)
        val rb = classifier.classify(b)
        asLabel = 0.95f * asLabel + 0.05f * ra.distance.coerceAtMost(5f)
        flipped = 0.95f * flipped + 0.05f * rb.distance.coerceAtMost(5f)
        if (!useFlipped && flipped < asLabel * 0.75f) useFlipped = true
        else if (useFlipped && asLabel < flipped * 0.75f) useFlipped = false
        return if (useFlipped) b to rb else a to ra
    }

    private fun mirror(p: FloatArray, flip: Boolean): FloatArray =
        if (!flip) p else FloatArray(p.size) { if (it % 3 == 0) -p[it] else p[it] }
}
