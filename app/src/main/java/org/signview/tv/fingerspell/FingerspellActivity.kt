package org.signview.tv.fingerspell

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.json.JSONObject
import org.signview.tv.Prefs
import java.util.Locale

/**
 * The Deaf participant fingerspells to the camera; the letters are typed on the screen
 * in large text, and each word can be spoken aloud for the hearing people in the room.
 */
class FingerspellActivity : Activity(), LifecycleOwner {

    private val registry = LifecycleRegistry(this)
    override fun getLifecycle(): Lifecycle = registry

    private lateinit var prefs: Prefs
    private lateinit var classifier: FingerspellClassifier
    private lateinit var orientation: HandOrientation
    private lateinit var reader: FingerspellReader
    private var tracker: HandTracker? = null
    private var tts: TextToSpeech? = null

    private lateinit var camera: CameraView
    private lateinit var typed: TextView
    private lateinit var hint: TextView
    private lateinit var teachButton: Button
    private lateinit var speakWordsButton: Button
    private val text = StringBuilder()

    // Teaching: which letter is being shown, and the samples collected for it.
    private var teaching = -1
    private val samples = mutableListOf<FloatArray>()
    private var teachFrame = 0
    private var teachStart = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = Prefs(this)
        classifier = FingerspellClassifier(JSONObject(assets.open("fingerspell/prototypes.json").bufferedReader().readText()))
        classifier.loadTaught(prefs.fingerspellTaught)
        orientation = HandOrientation(classifier)
        reader = FingerspellReader(onLetter = ::typeLetter, onSpace = ::typeSpace)

        camera = CameraView(this)
        typed = label(40f, Color.WHITE, bold = true).apply {
            minLines = 2
            background = box(Color.rgb(22, 27, 34), Color.TRANSPARENT)
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        hint = label(16f, Color.rgb(154, 164, 178))
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, 0, 0)
            addView(label(26f, Color.WHITE, bold = true).apply { text = "Fingerspelling" })
            addView(hint)
            addView(typed, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun add(label: String, onClick: () -> Unit) = button(label, onClick).also { buttons.addView(it) }
        val speak = add("Speak") { speak(text.toString().trim()) }
        add("Space") { typeSpace() }
        add("Delete") { if (text.isNotEmpty()) text.setLength(text.length - 1); show() }
        add("Clear") { text.setLength(0); reader.reset(); show() }
        speakWordsButton = add("") { prefs.speakWords = !prefs.speakWords; show() }
        teachButton = add("Teach letters") { teachMenu() }
        add("Close") { finish() }

        val wide = resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
        val top = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (wide) {
                addView(camera, LinearLayout.LayoutParams(0, -1, 0.55f))
                addView(side, LinearLayout.LayoutParams(0, -1, 0.45f))
            } else {
                addView(camera, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(side, LinearLayout.LayoutParams(-1, -2))
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(14, 17, 22))
            setPadding(dp(32), dp(24), dp(32), dp(16))
            addView(top, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(android.widget.HorizontalScrollView(this@FingerspellActivity).apply { addView(buttons) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        })
        speak.requestFocus()

        tts = TextToSpeech(this) { status -> if (status == TextToSpeech.SUCCESS) tts?.language = Locale.ENGLISH }
        show()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), 2)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
        else problem("SignView needs the camera to read fingerspelling. Allow it in the app's permissions.")
    }

    private fun startCamera() {
        tracker = HandTracker(this, this, onFrame = { seen -> runOnUiThread { frame(seen) } },
            onError = { msg -> runOnUiThread { problem(msg) } }).also { it.start() }
    }

    private fun frame(seen: HandTracker.Seen) {
        if (isDestroyed) return
        val points = seen.landmarks
        var letter: Char? = null
        if (points != null) {
            val (canonical, result) = orientation.read(points, seen.rightLabel)
            letter = result.letter
            if (teaching >= 0 && seen.time - teachStart > 1500) collect(canonical)
        }
        if (teaching < 0) {
            val palm = points?.let { palmLength(it) } ?: 1f
            reader.add(FingerspellReader.Frame(seen.time, points != null, letter,
                pinkyTip = points?.let { it[60] / palm to it[61] / palm },
                indexTip = points?.let { it[24] / palm to it[25] / palm }))
        }
        camera.update(seen, if (teaching >= 0) TEACH[teaching] else reader.candidate ?: letter, if (teaching >= 0) teachProgress() else reader.progress)
    }

    private fun typeLetter(c: Char) {
        text.append(c)
        show()
    }

    private fun typeSpace() {
        if (text.isEmpty() || text.last() == ' ') return
        val word = text.substring(text.lastIndexOf(' ') + 1)
        text.append(' ')
        if (prefs.speakWords) speak(word)
        show()
    }

    private fun speak(s: String) {
        if (s.isNotEmpty()) tts?.speak(s.lowercase(Locale.ENGLISH), TextToSpeech.QUEUE_ADD, null, "w${System.nanoTime()}")
    }

    private fun show() {
        typed.text = if (text.isEmpty()) "…" else text.toString()
        speakWordsButton.text = if (prefs.speakWords) "Speak words: on" else "Speak words: off"
        hint.text = when {
            teaching >= 0 -> "Teaching: show the letter ${TEACH[teaching]} and keep your hand still. (${teaching + 1} of ${TEACH.length})"
            else -> "Spell with one hand, palm toward the camera. Hold each letter still for a moment; " +
                "drop your hand out of view to end a word. Letters you taught: " +
                (classifier.taughtLetters().sorted().joinToString("").ifEmpty { "none" }) + "."
        }
        teachButton.text = if (teaching >= 0) "Skip ${TEACH[teaching]}" else "Teach letters"
    }

    // ---------------------------------------------------------------- teaching

    private fun teachMenu() {
        if (teaching >= 0) { nextLetter(); return }
        AlertDialog.Builder(this)
            .setTitle("Teach the camera your letters")
            .setMessage("If some letters are not recognised, show each letter once and the reader will learn your hand shapes. " +
                "This takes about a minute. J and Z are moving letters and are not taught.")
            .setPositiveButton("Start") { _, _ -> teaching = -1; nextLetter() }
            .setNeutralButton("Forget my letters") { _, _ ->
                classifier.forget(); prefs.fingerspellTaught = ""; show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun collect(canonical: FloatArray) {
        if (teachFrame++ % 2 != 0) return
        samples += FingerspellClassifier.features(canonical)
        if (samples.size >= SAMPLES) {
            // Keep the middle of the hold: the hand settles in, then drifts away.
            samples.drop(3).take(SAMPLES - 6).forEach { classifier.teach(TEACH[teaching], it) }
            prefs.fingerspellTaught = classifier.taughtJson()
            nextLetter()
        }
    }

    private fun teachProgress() = samples.size / SAMPLES.toFloat()

    private fun nextLetter() {
        samples.clear()
        teachStart = android.os.SystemClock.uptimeMillis()
        teaching = if (teaching + 1 < TEACH.length) teaching + 1 else -1
        reader.reset()
        show()
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onStart() { super.onStart(); registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
    override fun onResume() { super.onResume(); registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
    override fun onPause() { registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE); super.onPause() }
    override fun onStop() { registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP); super.onStop() }

    override fun onDestroy() {
        tracker?.stop()
        tts?.shutdown()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    private fun problem(msg: String) {
        hint.text = msg
        hint.setTextColor(Color.rgb(255, 138, 128))
    }

    private fun palmLength(p: FloatArray): Float {
        val dx = p[27] - p[0]; val dy = p[28] - p[1]
        return kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
    }

    private fun label(sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.WHITE)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), box(Color.rgb(42, 34, 19), Color.rgb(245, 179, 66)))
            addState(intArrayOf(), box(Color.rgb(28, 36, 48), Color.TRANSPARENT))
        }
        isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) }
    }

    private fun box(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(12).toFloat()
        setStroke(dp(3), stroke)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val TEACH = "ABCDEFGHIKLMNOPQRSTUVWXY"
        const val SAMPLES = 16
    }
}

/** The camera picture, the tracked hand, and the letter being held with its progress ring. */
private class CameraView(context: Context) : View(context) {
    private var picture: Bitmap? = null
    private var points: FloatArray? = null
    private var mirrored = false
    private var letter: Char? = null
    private var progress = 0f
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 179, 66) }
    private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 255, 255, 255); strokeWidth = 4f }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 179, 66); style = Paint.Style.STROKE; strokeWidth = 12f; strokeCap = Paint.Cap.ROUND }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 14, 17, 22) }
    private val frame = Paint().apply { color = Color.rgb(28, 36, 48) }

    fun update(seen: HandTracker.Seen, letter: Char?, progress: Float) {
        picture = seen.picture; points = seen.landmarks; mirrored = seen.mirrored
        this.letter = letter; this.progress = progress
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), frame)
        val pic = picture ?: return
        val scale = minOf(width / pic.width.toFloat(), height / pic.height.toFloat())
        val w = pic.width * scale; val h = pic.height * scale
        val left = (width - w) / 2; val top = (height - h) / 2
        canvas.save()
        if (mirrored) canvas.scale(-1f, 1f, width / 2f, height / 2f)
        canvas.drawBitmap(pic, null, RectF(left, top, left + w, top + h), null)
        points?.let { p ->
            fun x(i: Int) = left + p[3 * i] * scale
            fun y(i: Int) = top + p[3 * i + 1] * scale
            for ((a, b) in BONES) canvas.drawLine(x(a), y(a), x(b), y(b), bone)
            for (i in 0 until 21) canvas.drawCircle(x(i), y(i), 7f, dot)
        }
        canvas.restore()
        letter?.let {
            val r = minOf(width, height) * 0.13f
            val cx = left + r + 24; val cy = top + r + 24
            canvas.drawCircle(cx, cy, r, back)
            canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * progress, false, ring)
            big.textSize = r * 1.1f
            canvas.drawText(it.toString(), cx, cy + r * 0.38f, big)
        }
    }

    private companion object {
        val BONES = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 4, 0 to 5, 5 to 6, 6 to 7, 7 to 8, 5 to 9, 9 to 10, 10 to 11,
            11 to 12, 9 to 13, 13 to 14, 14 to 15, 15 to 16, 13 to 17, 0 to 17, 17 to 18, 18 to 19, 19 to 20)
    }
}
