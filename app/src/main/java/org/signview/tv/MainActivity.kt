package org.signview.tv

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Set-up screen, used with the TV remote. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var problem: TextView
    private lateinit var micButton: Button
    private lateinit var serviceButton: Button
    private lateinit var sideButton: Button
    private lateinit var sizeButton: Button
    private lateinit var captionsButton: Button
    private lateinit var arabicButton: Button
    private lateinit var languageButton: Button
    private lateinit var keyButton: Button
    private lateinit var spellButton: Button
    private lateinit var characterButton: Button
    private lateinit var safeButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(64), dp(40), dp(64), dp(40))
            setBackgroundColor(Color.rgb(14, 17, 22))
        }
        column.addView(text("${packageManager.getApplicationLabel(applicationInfo)} — meeting interpreter", 30f, bold = true))
        column.addView(text("Signs what is said in English, French or Arabic in International Sign, on top of your meeting.", 17f, Color.rgb(154, 164, 178)))
        status = text("", 17f, Color.rgb(245, 179, 66)).also { column.addView(it) }
        problem = text("", 14f, Color.rgb(255, 138, 128)).also { column.addView(it) }

        safeButton = button {
            prefs.safeMode = 0
            toast("Normal mode: turn SignView off and on in Accessibility to restart it")
            refresh()
        }
        micButton = button { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
        serviceButton = button {
            val stopped = serviceEnabled() && InterpreterService.instance == null
            val done = if (stopped) restartInterpreter() else !serviceEnabled() && ServiceSwitch.turnOn(this)
            if (done) main.postDelayed({ refresh() }, 2500)
            else startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        sideButton = button {
            prefs.side = if (prefs.side == Prefs.Side.RIGHT) Prefs.Side.LEFT else Prefs.Side.RIGHT
            changed()
        }
        sizeButton = button {
            val all = Prefs.Size.entries
            prefs.size = all[(prefs.size.ordinal + 1) % all.size]
            changed()
        }
        captionsButton = button { prefs.captions = !prefs.captions; changed() }
        characterButton = button {
            prefs.character = if (prefs.character == "nour") "interpreter" else "nour"
            changed()
        }
        spellButton = button { prefs.spellUnknown = !prefs.spellUnknown; changed() }
        keyButton = button { keyFromPhone() }
        languageButton = button {
            val all = listOf("auto", "en", "fr", "ar")
            prefs.meetingLanguage = all[(all.indexOf(prefs.meetingLanguage) + 1) % all.size]
            InterpreterService.instance?.startListening()
            refresh()
        }
        arabicButton = button {
            val all = Prefs.ARABIC_LOCALES
            prefs.arabicLocale = all[(all.indexOf(prefs.arabicLocale) + 1) % all.size]
            InterpreterService.instance?.startListening()
            refresh()
        }
        button("Fingerspell to the camera (letters become text)") {
            startActivity(Intent(this, org.signview.tv.fingerspell.FingerspellActivity::class.java))
        }
        button("Play a demo (no microphone needed)") {
            val s = InterpreterService.instance
            if (s == null) toast(if (serviceEnabled()) "The interpreter has stopped: turn it off and on in Accessibility" else "Turn on the interpreter first") else { s.runDemo(); toast("Demo playing on the interpreter panel") }
        }
        column.addView(text("Prototype: the signs are placeholders until they are recorded with Deaf International Sign signers. Captions stay on as a backup.", 14f, Color.rgb(154, 164, 178)))
        buttons.forEach { column.addView(it, column.childCount - 1) }
        // The interpreter character (docs/character-reference.png) beside the settings.
        val portrait = ImageView(this).apply {
            setImageResource(R.drawable.character_portrait)
            scaleType = ImageView.ScaleType.FIT_END
            adjustViewBounds = true
            contentDescription = "The SignView interpreter"
            setBackgroundColor(Color.rgb(201, 212, 224))
        }
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.rgb(14, 17, 22))
            addView(portrait, LinearLayout.LayoutParams(0, -1, 0.32f))
            addView(ScrollView(this@MainActivity).apply { addView(column) }, LinearLayout.LayoutParams(0, -1, 0.68f))
        }
        setContentView(screen)
        micButton.requestFocus()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onResume() {
        super.onResume()
        refresh()
        // Switched on but not running (the app was force-closed): restart it, after giving
        // a just-started interpreter a moment to come up by itself.
        main.postDelayed({
            if (serviceEnabled() && InterpreterService.instance == null && restartInterpreter()) {
                main.postDelayed({ refresh() }, 2500)
            }
        }, 3000)
    }

    override fun onPause() {
        main.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun restartInterpreter(): Boolean {
        val ok = ServiceSwitch.restart(this)
        if (ok) toast("Restarting the interpreter…")
        return ok
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        InterpreterService.instance?.startListening()
        refresh()
    }

    /**
     * Shows a QR code: the phone opens a small page served by the TV on the local
     * network, and the key pasted there is saved here.
     */
    private fun keyFromPhone() {
        var dialog: android.app.AlertDialog? = null
        val server = org.signview.tv.setup.PhoneKeyServer(prefs.azureRegion, onSaved = { key, region ->
            runOnUiThread {
                prefs.azureKey = key
                prefs.azureRegion = region
                InterpreterService.instance?.startListening()
                dialog?.dismiss()
                refresh()
                Toast.makeText(this, "Azure key saved ✓", Toast.LENGTH_LONG).show()
            }
        })
        val url = runCatching { server.start() }.getOrNull()
        if (url == null) {
            Toast.makeText(this, "The TV is not on a network: type the key instead", Toast.LENGTH_LONG).show()
            askForKey()
            return
        }
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(12), dp(24), dp(4))
            addView(ImageView(context).apply {
                setImageBitmap(org.signview.tv.setup.PhoneKeyServer.qr(url, dp(240)))
                layoutParams = LinearLayout.LayoutParams(dp(240), dp(240))
            })
            addView(TextView(context).apply {
                text = "1. Connect your phone to the same Wi-Fi as the TV.\n" +
                    "2. Scan this code with the phone camera, or open:\n    ${url.substringBefore('?')}\n" +
                    "3. Paste Key 1 from the Azure portal and tap Save.\n\nCode: ${server.code}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setPadding(0, dp(12), 0, 0)
            })
        }
        dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Azure Speech key: enter it from your phone")
            .setView(view)
            .setNeutralButton("Type it on the TV") { _, _ -> askForKey() }
            .setNegativeButton("Close", null)
            .setOnDismissListener { server.stop() }
            .show()
    }

    /** Key and region are typed (or pasted) here once; they stay on this device. */
    private fun askForKey() {
        val keyField = android.widget.EditText(this).apply {
            hint = "Key 1 from the Azure portal"
            setText(prefs.azureKey)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
        }
        val regionField = android.widget.EditText(this).apply {
            hint = "Region, e.g. westeurope"
            setText(prefs.azureRegion.ifEmpty { "westeurope" })
            isSingleLine = true
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(keyField)
            addView(regionField)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Azure Speech key")
            .setMessage("Stored only on this device. Leave the key empty to use the built-in recognizer.")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                prefs.azureKey = keyField.text.toString()
                prefs.azureRegion = regionField.text.toString()
                InterpreterService.instance?.startListening()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun changed() {
        InterpreterService.instance?.applySettings()
        refresh()
    }

    private fun refresh() {
        // Never let a status check close the settings screen.
        try { refreshNow() } catch (e: Exception) { Problems.record(this, "Settings screen", e) }
    }

    private fun refreshNow() {
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val on = serviceEnabled()
        micButton.text = if (mic) "1. Microphone: allowed ✓" else "1. Allow the microphone"
        serviceButton.text = if (on) "2. Interpreter: on ✓ (open Accessibility to turn off)" else "2. Turn on the interpreter (Accessibility → SignView)"
        sideButton.text = "Panel position: ${if (prefs.side == Prefs.Side.RIGHT) "bottom right" else "bottom left"}"
        sizeButton.text = "Panel size: ${prefs.size.label}"
        captionsButton.text = "Captions: ${if (prefs.captions) "on" else "off"}"
        safeButton.visibility = if (prefs.safeMode > 0) android.view.View.VISIBLE else android.view.View.GONE
        safeButton.text = "Safe mode is on (${SafeStart.describe(prefs.safeMode)}): select to try the normal mode again"
        characterButton.text = "Character: " + if (prefs.character == "nour") "Nour (friendly, for children)" else "Interpreter (adult)"
        spellButton.text = "Words without a sign: " + if (prefs.spellUnknown) "spelled out letter by letter" else "captions only"
        val autoWorks = prefs.speechKey.isNotEmpty() || android.os.Build.VERSION.SDK_INT >= 34
        keyButton.text = if (prefs.speechKey.isNotEmpty()) "Azure Speech: on ✓ (${prefs.speechRegion}) — change key (from your phone)"
            else "Azure Speech key: not set — add it from your phone (better recognition)"
        languageButton.text = "Meeting language: " + when (prefs.meetingLanguage) {
            "en" -> "English"; "fr" -> "French"; "ar" -> "Arabic"
            else -> if (autoWorks) "automatic" else "automatic (English or French only on this device; choose Arabic for Arabic)"
        }
        arabicButton.text = "Arabic dialect: ${prefs.arabicLocale}"
        val engine = if (prefs.speechKey.isNotEmpty()) "Azure AI Speech (English, French, Arabic detected automatically)"
        else "the TV's built-in recognizer (add an Azure Speech key for automatic language switching)"
        status.text = "Speech: $engine"

        val stopped = on && InterpreterService.instance == null
        val last = Problems.describe(this)
        problem.text = buildString {
            if (stopped) {
                append("The interpreter is switched on but not running (the app was fully closed). ")
                if (ServiceSwitch.allowed(this@MainActivity)) append("Restarting it…\n\n")
                else append("In Accessibility, turn SignView off, then on again.\nTo make SignView restart by itself next time, run once from a computer:\n${ServiceSwitch.grantCommand(this@MainActivity)}\nTip: leave with the Home button instead of closing the app.\n\n")
            }
            if (last != null) append("Last problem (please send a photo of this):\n").append(last)
        }
        problem.visibility = if (problem.text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        serviceButton.text = when {
            stopped && ServiceSwitch.allowed(this) -> "2. Interpreter stopped — select to restart it"
            stopped -> "2. Interpreter stopped — open Accessibility, turn it off and on"
            on -> "2. Interpreter: on ✓ (open Accessibility to turn off)"
            else -> "2. Turn on the interpreter (Accessibility → SignView)"
        }
    }

    private fun serviceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, InterpreterService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private val buttons = mutableListOf<Button>()

    private fun button(label: String = "", onClick: () -> Unit): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTextColor(Color.WHITE)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(14), dp(20), dp(14))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), box(Color.rgb(42, 34, 19), Color.rgb(245, 179, 66)))
            addState(intArrayOf(), box(Color.rgb(28, 36, 48), Color.TRANSPARENT))
        }
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
        buttons += this
    }

    private fun box(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(12).toFloat()
        setStroke(dp(3), stroke)
    }

    private fun text(s: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(8), 0, dp(8))
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
