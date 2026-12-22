package org.signview.tv

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Turns the interpreter (an accessibility service) off and on by itself.
 *
 * When an app is fully closed (cleared from recent apps, or a TV "close all"),
 * Android force-stops it: the interpreter stays "on" in Accessibility but is no
 * longer running until someone turns it off and on. With the secure-settings
 * permission, granted once from a computer, the app does that itself:
 *
 *   adb shell pm grant org.signview.tv android.permission.WRITE_SECURE_SETTINGS
 */
object ServiceSwitch {
    /** The one-time adb command, for this copy of the app (SignView or SignView Beta). */
    fun grantCommand(context: android.content.Context) =
        "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"

    fun allowed(context: Context): Boolean =
        context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    private fun me(context: Context) = ComponentName(context, InterpreterService::class.java)

    private fun others(context: Context): List<String> {
        val all = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return all.split(':').filter { it.isNotBlank() && ComponentName.unflattenFromString(it) != me(context) }
    }

    private fun write(context: Context, services: List<String>) {
        val r = context.contentResolver
        Settings.Secure.putString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":"))
        if (services.isNotEmpty()) Settings.Secure.putInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    /** Turns the interpreter on. Returns false without the permission. */
    fun turnOn(context: Context): Boolean = runCatching {
        if (!allowed(context)) return false
        write(context, others(context) + me(context).flattenToString())
        true
    }.getOrDefault(false)

    /** Off, then on again a moment later, so Android starts the interpreter afresh. */
    fun restart(context: Context, done: () -> Unit = {}): Boolean = runCatching {
        if (!allowed(context)) return false
        val app = context.applicationContext
        write(app, others(app))
        Handler(Looper.getMainLooper()).postDelayed({ turnOn(app); done() }, 800)
        true
    }.getOrDefault(false)
}
