package org.signview.tv.overlay

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.signview.tv.Prefs

/**
 * The interpreter window drawn on top of the meeting, in a corner of the TV. It
 * never takes focus or clicks, so the remote keeps controlling the meeting app.
 * It is taken off the screen while the device is locked, so it never covers
 * the PIN pad or the lock screen.
 */
class OverlayPanel(private val context: Context, private val prefs: Prefs) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density

    val textureView = TextureView(context).apply { isOpaque = true }
    private val status = label(13f, Color.WHITE, bold = true).apply {
        background = rounded(Color.argb(220, 14, 17, 22), 999f)
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }
    private val gloss = label(16f, Color.rgb(245, 179, 66), bold = true).apply {
        background = rounded(Color.argb(225, 14, 17, 22), 10f)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        visibility = View.GONE
    }
    private val caption = label(18f, Color.rgb(232, 236, 242)).apply {
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.START
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        setLineSpacing(0f, 1.15f)
    }
    private val captionBox = FrameLayout(context).apply {
        background = rounded(Color.argb(235, 22, 27, 34), 14f)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        addView(caption)
    }
    private val card = FrameLayout(context).apply {
        background = rounded(Color.rgb(46, 59, 78), 18f)
        clipToOutline = true
        addView(textureView, FrameLayout.LayoutParams(-1, -1))
        addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(10), dp(10), 0, 0) })
        addView(gloss, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(10) })
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(card)
        addView(captionBox)
    }
    private var shown = false
    private var wanted = false
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            update()
            // Some devices report the unlock a moment after the event.
            root.postDelayed({ update() }, 700)
        }
    }
    private var listening = false

    fun show() {
        wanted = true
        if (!listening) {
            listening = true
            context.registerReceiver(screenEvents, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            })
        }
        update()
    }

    fun hide() {
        wanted = false
        if (listening) {
            listening = false
            runCatching { context.unregisterReceiver(screenEvents) }
        }
        update()
    }

    private fun locked(): Boolean =
        runCatching { keyguard.isKeyguardLocked || !power.isInteractive }.getOrDefault(false)

    private fun update() {
        val visible = wanted && !locked()
        if (visible == shown) return
        runCatching { if (visible) wm.addView(root, layoutParams()) else wm.removeView(root) }
            .onSuccess { shown = visible }
    }

    /** Re-applies position, size and captions after a settings change. */
    fun relayout() {
        val width = panelWidth()
        card.layoutParams = LinearLayout.LayoutParams(width, width) // square: room for the hands at the sides
        captionBox.layoutParams = LinearLayout.LayoutParams(width, -2).apply { topMargin = dp(8) }
        captionBox.visibility = if (prefs.captions) View.VISIBLE else View.GONE
        if (shown) wm.updateViewLayout(root, layoutParams())
    }

    fun setStatus(text: String) { status.text = text }

    fun setGloss(text: String?) {
        gloss.text = text ?: ""
        gloss.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    fun setCaption(text: String) { caption.text = text }

    private fun layoutParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or // a sleeping screen also drops Wi-Fi
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or if (prefs.side == Prefs.Side.RIGHT) Gravity.END else Gravity.START
        x = dp(32)
        y = dp(32)
    }

    private fun panelWidth(): Int {
        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        // Upright tablets and phones: the sizes are meant for a wide TV screen, so
        // scale them down, and never let the panel take more than about half the height.
        if (h <= w) return (w * prefs.size.widthFraction).toInt()
        return minOf((w * prefs.size.widthFraction * 0.75f).toInt(), (h * 0.45f).toInt())
    }

    init { relayout() }

    private fun label(sp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusDp * density
    }

    private fun dp(v: Int) = (v * density).toInt()
}
