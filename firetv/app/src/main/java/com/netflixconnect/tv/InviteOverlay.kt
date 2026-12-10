package com.netflixconnect.tv

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * Small Fire OS-style notification card in the top-right corner.
 * "Parker invited you to start watching" with Join / Dismiss.
 * SELECT joins, BACK dismisses; disappears on its own after 30 s.
 */
class InviteOverlay(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var wm: WindowManager? = null
    private var timeout: Runnable? = null

    // Fire OS system UI palette
    private val cardBg = Color.parseColor("#F21F2227")
    private val textPrimary = Color.parseColor("#F2F2F2")
    private val textSecondary = Color.parseColor("#9EA3AA")
    private val chipBg = Color.parseColor("#33383F")
    private val focusBg = Color.WHITE
    private val focusText = Color.parseColor("#0F1111")

    @Suppress("UNUSED_PARAMETER")
    fun show(from: String, title: String, invite: JSONObject, done: (Boolean) -> Unit): Boolean {
        if (!Settings.canDrawOverlays(ctx)) return false
        dismiss()
        wm = ctx.getSystemService(WindowManager::class.java)

        // App badge + app name row (like Fire OS notifications)
        val badge = TextView(ctx).apply {
            text = "N"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(Color.parseColor("#E50914")) }
        }
        val appName = text("Netflix Connect", 13f, textSecondary).apply { setPadding(dp(10), 0, 0, 0) }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(badge, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(appName)
        }

        val message = text("$from invited you to start watching", 17f, textPrimary).apply {
            setPadding(0, dp(12), 0, dp(16))
        }

        val join = chip("Join")
        val dismissBtn = chip("Dismiss")
        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(join, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(10) })
            addView(dismissBtn, LinearLayout.LayoutParams(0, dp(40), 1f))
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(18))
            background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(cardBg) }
            elevation = dp(12).toFloat()
            addView(header)
            addView(message)
            addView(actions)
        }

        var finished = false
        fun complete(ok: Boolean) {
            if (finished) return
            finished = true
            card.animate().alpha(0f).translationX(dp(40).toFloat()).setDuration(160)
                .withEndAction { dismiss(); done(ok) }.start()
        }
        val keys = View.OnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_BACK) { complete(false); true } else false
        }
        join.setOnKeyListener(keys); dismissBtn.setOnKeyListener(keys)
        join.setOnClickListener { complete(true) }
        dismissBtn.setOnClickListener { complete(false) }

        val lp = WindowManager.LayoutParams(
            dp(380),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(40)
            y = dp(32)
        }
        wm?.addView(card, lp)
        view = card

        card.alpha = 0f
        card.translationX = dp(40).toFloat()
        card.animate().alpha(1f).translationX(0f).setInterpolator(DecelerateInterpolator()).setDuration(220).start()
        join.requestFocus()

        timeout = Runnable { complete(false) }
        main.postDelayed(timeout!!, TIMEOUT_MS)
        return true
    }

    fun dismiss() {
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        view?.let { runCatching { wm?.removeView(it) } }
        view = null
    }

    private fun chip(label: String) = Button(ctx).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        isFocusable = true
        stateListAnimator = null
        setPadding(0, 0, 0, 0)
        setTextColor(textPrimary)
        background = chipBg(false)
        setOnFocusChangeListener { v, f ->
            v.background = chipBg(f)
            (v as Button).setTextColor(if (f) focusText else textPrimary)
        }
    }

    private fun chipBg(focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(4).toFloat()
        setColor(if (focused) focusBg else chipBg)
    }

    private fun text(s: String, size: Float, color: Int) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    companion object { private const val TIMEOUT_MS = 30_000L }
}
