package com.netflixconnect.tv

import android.animation.ValueAnimator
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
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/** Full-screen invite shown over any app (needs SYSTEM_ALERT_WINDOW). */
class InviteOverlay(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var wm: WindowManager? = null
    private var timeout: Runnable? = null
    private var countdown: ValueAnimator? = null

    private val red = Color.parseColor("#E50914")
    private val muted = Color.parseColor("#A3A3AD")

    fun show(from: String, title: String, invite: JSONObject, done: (Boolean) -> Unit): Boolean {
        if (!Settings.canDrawOverlays(ctx)) return false
        dismiss()
        wm = ctx.getSystemService(WindowManager::class.java)

        val watch = invite.optJSONObject("watch") ?: invite.optJSONObject("invite")?.optJSONObject("watch")
        val pos = watch?.optDouble("position_s", Double.NaN) ?: Double.NaN
        val showTitle = title.takeIf { it.isNotBlank() && it != "Netflix" } ?: "Watch together"

        // ---- avatar + headline ----
        val avatar = TextView(ctx).apply {
            text = from.take(1).uppercase()
            textSize = 34f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(red, Color.parseColor("#8F0610")))
                .apply { shape = GradientDrawable.OVAL }
        }
        val kicker = text("${from.uppercase()} INVITED YOU", 14f, red, bold = true).apply { letterSpacing = 0.12f }
        val headline = text(showTitle, 32f, Color.WHITE, bold = true).apply { maxLines = 2 }
        val headCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, 0, 0)
            addView(kicker)
            addView(headline, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(avatar, LinearLayout.LayoutParams(dp(84), dp(84)))
            addView(headCol, LinearLayout.LayoutParams(0, -2, 1f))
        }

        val details = buildList {
            add("Netflix")
            if (!pos.isNaN() && pos > 5) add("Starts at ${fmt(pos)}")
            add("Synced with $from")
        }.joinToString("  ·  ")
        val sub = text(details, 17f, muted).apply { setPadding(0, dp(22), 0, dp(30)) }

        // ---- buttons ----
        val accept = button("▶  Watch now", primary = true)
        val decline = button("Not now", primary = false)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            addView(accept, LinearLayout.LayoutParams(0, dp(64), 1.4f).apply { marginEnd = dp(16) })
            addView(decline, LinearLayout.LayoutParams(0, dp(64), 1f))
        }

        // ---- countdown bar ----
        val track = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(Color.parseColor("#2A2A33")) }
        }
        val bar = View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(red) }
            pivotX = 0f
        }
        track.addView(bar, FrameLayout.LayoutParams(-1, -1))

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            setPadding(dp(44), dp(40), dp(44), dp(32))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#16161C"))
                setStroke(dp(1), Color.parseColor("#2E2E38"))
            }
            elevation = dp(24).toFloat()
            addView(head)
            addView(sub)
            addView(row)
            addView(track, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(28) })
        }

        val scrim = FrameLayout(ctx).apply {
            setBackgroundColor(Color.parseColor("#C0000000"))
            clipChildren = false
            addView(card, FrameLayout.LayoutParams(dp(760), -2, Gravity.CENTER))
            isFocusable = true
        }

        var finished = false
        fun complete(ok: Boolean) {
            if (finished) return
            finished = true
            card.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(140).start()
            scrim.animate().alpha(0f).setDuration(160).withEndAction { dismiss(); done(ok) }.start()
        }
        val back = View.OnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_BACK) { complete(false); true } else false
        }
        scrim.setOnKeyListener(back); accept.setOnKeyListener(back); decline.setOnKeyListener(back)
        accept.setOnClickListener { complete(true) }
        decline.setOnClickListener { complete(false) }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        wm?.addView(scrim, lp)
        view = scrim

        // entrance
        scrim.alpha = 0f
        card.alpha = 0f; card.translationY = dp(40).toFloat(); card.scaleX = 0.96f; card.scaleY = 0.96f
        scrim.animate().alpha(1f).setDuration(200).start()
        card.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setInterpolator(DecelerateInterpolator()).setDuration(320).start()
        accept.requestFocus()

        countdown = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = TIMEOUT_MS
            interpolator = LinearInterpolator()
            addUpdateListener { bar.scaleX = it.animatedValue as Float }
            start()
        }
        timeout = Runnable { complete(false) }
        main.postDelayed(timeout!!, TIMEOUT_MS)
        return true
    }

    fun dismiss() {
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        countdown?.cancel(); countdown = null
        view?.let { runCatching { wm?.removeView(it) } }
        view = null
    }

    private fun button(label: String, primary: Boolean) = Button(ctx).apply {
        text = label
        textSize = 20f
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        isFocusable = true
        stateListAnimator = null
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        background = pill(primary, false)
        setOnFocusChangeListener { v, f ->
            v.background = pill(primary, f)
            v.animate().scaleX(if (f) 1.04f else 1f).scaleY(if (f) 1.04f else 1f).setDuration(120).start()
        }
    }

    private fun pill(primary: Boolean, focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(if (primary) Color.WHITE else Color.parseColor(if (focused) "#3A3A46" else "#26262E"))
        if (focused) setStroke(dp(3), if (primary) red else Color.WHITE)
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun fmt(sec: Double): String {
        val t = sec.toLong(); val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    companion object { private const val TIMEOUT_MS = 60_000L }
}
