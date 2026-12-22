package org.signview.tv

import android.content.Context

/** The few settings the TV owner can change with the remote. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("signview", Context.MODE_PRIVATE)

    enum class Side { RIGHT, LEFT }
    enum class Size(val widthFraction: Float, val label: String) {
        SMALL(0.22f, "Small"), MEDIUM(0.28f, "Medium"), LARGE(0.36f, "Large"), EXTRA_LARGE(0.48f, "Extra large")
    }

    var side: Side
        get() = Side.valueOf(sp.getString("side", Side.RIGHT.name)!!)
        set(v) = sp.edit().putString("side", v.name).apply()

    var size: Size
        get() = Size.valueOf(sp.getString("size", Size.MEDIUM.name)!!)
        set(v) = sp.edit().putString("size", v.name).apply()

    var captions: Boolean
        get() = sp.getBoolean("captions", true)
        set(v) = sp.edit().putBoolean("captions", v).apply()

    /** Arabic varies by country; speech recognition works best with the local one. */
    var arabicLocale: String
        get() = sp.getString("arabic", "ar-LB")!!
        set(v) = sp.edit().putString("arabic", v).apply()

    /** 0 = normal; above 0 the interpreter starts more carefully after crashes (see SafeStart). */
    var safeMode: Int
        get() = sp.getInt("safeMode", 0)
        set(v) { sp.edit().putInt("safeMode", v).commit() }

    /** Which 3D character signs: "interpreter" (adult) or "nour" (child-friendly). */
    var character: String
        get() = sp.getString("character", "interpreter")!!
        set(v) = sp.edit().putString("character", v).apply()

    /** Fingerspell words that have no sign (instead of showing them in captions only). */
    var spellUnknown: Boolean
        get() = sp.getBoolean("spellUnknown", true)
        set(v) = sp.edit().putBoolean("spellUnknown", v).apply()

    /** Letter shapes the user taught the camera fingerspelling reader (JSON). */
    var fingerspellTaught: String
        get() = sp.getString("fingerspellTaught", "")!!
        set(v) = sp.edit().putString("fingerspellTaught", v).apply()

    /** Speak each finished word aloud when fingerspelling to the camera. */
    var speakWords: Boolean
        get() = sp.getBoolean("speakWords", true)
        set(v) = sp.edit().putBoolean("speakWords", v).apply()

    /** Azure Speech key and region, typed on the device (kept out of the APK and the repository). */
    var azureKey: String
        get() = sp.getString("azureKey", "")!!
        set(v) = sp.edit().putString("azureKey", v.trim()).apply()

    var azureRegion: String
        get() = sp.getString("azureRegion", "")!!
        set(v) = sp.edit().putString("azureRegion", v.trim().lowercase().replace(" ", "")).apply()

    /** The key in settings wins; a key built into the APK is the fallback. */
    val speechKey: String get() = azureKey.ifEmpty { org.signview.tv.BuildConfig.AZURE_SPEECH_KEY }
    val speechRegion: String get() = if (azureKey.isNotEmpty()) azureRegion.ifEmpty { "westeurope" }
        else org.signview.tv.BuildConfig.AZURE_SPEECH_REGION

    /**
     * The language spoken in the meeting. "auto" works with Azure Speech or on
     * Android 14+; older TVs' built-in recognizer hears one language at a time.
     */
    var meetingLanguage: String
        get() = sp.getString("meeting", "auto")!!
        set(v) = sp.edit().putString("meeting", v).apply()

    /** All three languages, the chosen one first. */
    val speechLocales: List<String> get() {
        val all = listOf("en-US", "fr-FR", arabicLocale)
        val first = when (meetingLanguage) { "en" -> "en-US"; "fr" -> "fr-FR"; "ar" -> arabicLocale; else -> null }
        return if (first == null) all else listOf(first) + (all - first)
    }

    companion object {
        val ARABIC_LOCALES = listOf("ar-LB", "ar-JO", "ar-SY", "ar-EG", "ar-SA", "ar-AE", "ar-MA")
    }
}
