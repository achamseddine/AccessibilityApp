package org.signview.tv.core

/** One clip to play on the character. */
data class SignClip(val clip: String, val label: String, val question: Boolean)

/**
 * Queue between translation and animation. Keeps the character close to live
 * speech: it plays faster when signs pile up and drops old sentences when far behind.
 */
class SignSequencer(
    private val hasClip: (String) -> Boolean,
    private val maxQueue: Int = 24,
    private val keepAfterTrim: Int = 10,
) {
    private val queue = ArrayDeque<SignClip>()

    @Synchronized
    fun enqueue(gloss: Gloss) {
        for (t in gloss.tokens) {
            when (t) {
                is SignToken.Sign -> if (hasClip(t.id)) queue += SignClip(t.id, t.id, gloss.isQuestion)
                is SignToken.Fingerspell -> for (ch in t.word) {
                    val clip = "FS_$ch"
                    if (hasClip(clip)) queue += SignClip(clip, t.word, gloss.isQuestion)
                }
            }
        }
        if (queue.size > maxQueue) {
            while (queue.size > keepAfterTrim) queue.removeFirst()
        }
    }

    @Synchronized
    fun next(): SignClip? = queue.removeFirstOrNull()

    @Synchronized
    fun size(): Int = queue.size

    @Synchronized
    fun clear() = queue.clear()

    /** Playback speed for the current backlog. */
    @Synchronized
    fun speed(): Float = when {
        queue.size <= 2 -> 1.25f
        queue.size <= 6 -> 1.6f
        else -> 2.0f
    }
}
