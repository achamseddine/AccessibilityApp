package org.signview.tv

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the last problem so the settings screen can show it: on a TV there is
 * usually no way to read the system log.
 */
object Problems {
    private const val FILE = "last_problem.txt"

    /** Saves crashes of any thread before the process dies. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(app, "Crash in ${thread.name}", error) }
            previous?.uncaughtException(thread, error)
        }
    }

    fun record(context: Context, what: String, error: Throwable? = null) {
        Log.e("SignView", what, error)
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val trace = error?.stackTraceToString()?.lines()?.take(12)?.joinToString("\n") ?: ""
        runCatching { File(context.filesDir, FILE).writeText("$time  $what\n$trace") }
    }

    /** The last saved problem, plus how the process last ended if it was not normal. */
    fun describe(context: Context): String? {
        val parts = mutableListOf<String>()
        runCatching { File(context.filesDir, FILE).takeIf { it.exists() }?.readText() }.getOrNull()?.let { parts += it }
        if (Build.VERSION.SDK_INT >= 30) {
            val am = context.getSystemService(ActivityManager::class.java)
            val exit = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() }.getOrNull()
            val started = context.getSharedPreferences("signview", Context.MODE_PRIVATE).getLong("started", 0)
            if (exit != null && exit.timestamp > started && exit.reason in listOf(
                    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                    ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_LOW_MEMORY,
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                )) {
                val kind = when (exit.reason) {
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash (3D drawing or speech library)"
                    ApplicationExitInfo.REASON_ANR -> "stopped responding"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "closed for low memory"
                    else -> "crash"
                }
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(exit.timestamp))
                parts += "Last exit $time: $kind. ${exit.description ?: ""}".trim()
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }

    /** Called when the interpreter starts fine: older problems no longer matter. */
    fun started(context: Context) {
        File(context.filesDir, FILE).delete()
        context.getSharedPreferences("signview", Context.MODE_PRIVATE).edit()
            .putLong("started", System.currentTimeMillis()).apply()
    }
}
