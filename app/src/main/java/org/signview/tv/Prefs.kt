package org.signview.tv

import android.content.Context

/** The few settings the TV owner can change with the remote. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("signview", Context.MODE_PRIVATE)

    enum class Side { RIGHT, LEFT }
    enum class Size(val widthFraction: Float, val label: String) {
        SMALL(0.22f, "Small"), MEDIUM(0.28f, "Medium"), LARGE(0.36f, "Large")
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

    val speechLocales: List<String> get() = listOf("en-US", "fr-FR", arabicLocale)

    companion object {
        val ARABIC_LOCALES = listOf("ar-LB", "ar-JO", "ar-SY", "ar-EG", "ar-SA", "ar-AE", "ar-MA")
    }
}
