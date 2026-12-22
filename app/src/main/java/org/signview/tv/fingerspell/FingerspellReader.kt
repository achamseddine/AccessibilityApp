package org.signview.tv.fingerspell

/**
 * Turns the letter seen in each camera frame into typed text: a letter counts once
 * the hand has held it steadily for a moment. To type the same letter twice, move
 * the hand away or change shape in between, or keep holding. Dropping the hand out of
 * view adds a space. J and Z are drawn in the air: I plus a hook of the little finger,
 * and the index finger tracing a Z.
 */
class FingerspellReader(
    private val holdMs: Long = 500,
    private val repeatMs: Long = 1600,
    private val spaceAfterMs: Long = 1300,
    private val onLetter: (Char) -> Unit,
    private val onSpace: () -> Unit,
) {
    /** One camera frame. [letter] null: a hand but no clear letter. [hand] false: no hand. */
    class Frame(val time: Long, val hand: Boolean, val letter: Char?, val pinkyTip: Pair<Float, Float>? = null, val indexTip: Pair<Float, Float>? = null)

    /** The letter being held and how far along the hold is (0..1), for the screen. */
    var candidate: Char? = null; private set
    var progress = 0f; private set

    private val window = ArrayDeque<Frame>()
    private var candidateSince = 0L
    private var accepted: Char? = null
    private var acceptedAt = 0L
    private var released = true
    private var lastHand = 0L
    private var typedSinceSpace = false

    fun reset() {
        window.clear(); candidate = null; progress = 0f; accepted = null; released = true; typedSinceSpace = false
    }

    fun add(f: Frame) {
        window.addLast(f)
        while (window.isNotEmpty() && f.time - window.first().time > WINDOW_MS) window.removeFirst()

        if (!f.hand) {
            candidate = null; progress = 0f; released = true
            if (typedSinceSpace && lastHand > 0 && f.time - lastHand >= spaceAfterMs) {
                typedSinceSpace = false
                accepted = null
                onSpace()
            }
            return
        }
        lastHand = f.time

        motionLetter(f.time)?.let { accept(it, f.time); window.clear(); return }

        val seen = window.filter { it.hand }
        val top = seen.mapNotNull { it.letter }.groupingBy { it }.eachCount().maxByOrNull { it.value }
        val steady = top != null && seen.size >= MIN_FRAMES && top.value >= seen.size * 0.7f
        val now = if (steady) top!!.key else null
        if (now != candidate) {
            candidate = now
            candidateSince = f.time
            if (!same(now, accepted)) released = true
        }
        if (now == null) { progress = 0f; return }

        val repeat = same(now, accepted) && !released
        val needed = if (repeat) repeatMs else holdMs
        val held = f.time - (if (repeat) acceptedAt else candidateSince)
        progress = (held.toFloat() / needed).coerceIn(0f, 1f)
        if (held >= needed) accept(now, f.time)
    }

    private fun accept(letter: Char, time: Long) {
        onLetter(letter)
        accepted = letter
        acceptedAt = time
        released = false
        typedSinceSpace = true
        progress = 0f
    }

    /** J ends on an I hand and Z on an index hand: holding that shape on is not a new letter. */
    private fun same(a: Char?, b: Char?) = a == b ||
        (b == 'J' && (a == 'I' || a == 'J')) || (b == 'Z' && a != null && a in "ZDGXLR")

    /** J: an I hand whose little finger hooks; Z: an index hand that zigzags. Tip paths are in palm lengths. */
    private fun motionLetter(now: Long): Char? {
        val recent = window.filter { it.hand && now - it.time <= MOTION_MS }
        if (recent.size < MIN_FRAMES) return null
        val shapes = recent.mapNotNull { it.letter }
        if (accepted == 'J' || accepted == 'Z') { if (!released) return null }
        if (shapes.count { it == 'I' || it == 'J' } >= recent.size * 0.6f) {
            val path = path(recent.mapNotNull { it.pinkyTip })
            if (path.first > 1.2f && path.second > 0.5f) return 'J'
        }
        if (shapes.count { it in "ZDGXLR" } >= recent.size * 0.6f) {
            val path = path(recent.mapNotNull { it.indexTip })
            if (path.first > 2.4f && path.third >= 2) return 'Z'
        }
        return null
    }

    /** Length travelled, straight distance end to end, and how often the sideways direction turned. */
    private fun path(p: List<Pair<Float, Float>>): Triple<Float, Float, Int> {
        if (p.size < 2) return Triple(0f, 0f, 0)
        var len = 0f; var turns = 0; var lastSign = 0
        for (i in 1 until p.size) {
            val dx = p[i].first - p[i - 1].first; val dy = p[i].second - p[i - 1].second
            len += kotlin.math.sqrt(dx * dx + dy * dy)
            val sign = if (dx > 0.15f) 1 else if (dx < -0.15f) -1 else 0
            if (sign != 0) { if (lastSign != 0 && sign != lastSign) turns++; lastSign = sign }
        }
        val ex = p.last().first - p.first().first; val ey = p.last().second - p.first().second
        return Triple(len, kotlin.math.sqrt(ex * ex + ey * ey), turns)
    }

    private companion object {
        const val WINDOW_MS = 400L
        const val MOTION_MS = 900L
        const val MIN_FRAMES = 4
    }
}
