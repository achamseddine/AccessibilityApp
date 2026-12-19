package org.signview.tv

import android.content.Context
import java.io.File

/**
 * Notices an interpreter that dies while starting (for example a crash inside the
 * 3D or speech library) and starts it more carefully next time, so a crash can never
 * lock the app: the settings screen runs in the same process and would die with it.
 *
 * Levels (kept in [Prefs.safeMode] until the user tries the normal mode again):
 *   1 = the adult character instead of Nour
 *   2 = no 3D character: captions only
 *   3 = also the TV's built-in speech recognizer instead of Azure
 */
object SafeStart {
    private const val FILE = "interpreter_starting"
    const val HEALTHY_AFTER_MS = 20_000L
    const val MAX_LEVEL = 3

    /** Call when the interpreter starts. Returns true if the previous start died early. */
    fun begin(context: Context, prefs: Prefs): Boolean {
        val f = File(context.filesDir, FILE)
        val crashed = f.exists()
        if (crashed) {
            var level = (prefs.safeMode + 1).coerceAtMost(MAX_LEVEL)
            if (level == 1 && prefs.character == org.signview.tv.avatar.AvatarRenderer.DEFAULT_CHARACTER) level = 2
            prefs.safeMode = level
            Problems.record(context, "The interpreter stopped while starting. It now starts in safe mode: ${describe(level)}.")
        }
        runCatching { f.writeText(System.currentTimeMillis().toString()) }
        return crashed
    }

    /** Running fine for a while, or stopped normally: not a failed start. */
    fun ended(context: Context) {
        File(context.filesDir, FILE).delete()
    }

    fun describe(level: Int): String = when (level) {
        1 -> "the adult character instead of Nour"
        2 -> "captions only, without the 3D character"
        3 -> "captions only, with the TV's own speech recognition"
        else -> "normal"
    }
}
