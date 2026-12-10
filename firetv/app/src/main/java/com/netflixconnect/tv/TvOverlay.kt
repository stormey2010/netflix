package com.netflixconnect.tv

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Full-screen, Netflix-pause-screen style overlays shown over the Netflix app:
 *  - Waiting: "Waiting for Parker" while the host picks where to start (not focusable,
 *    so the remote still reaches Netflix underneath).
 *  - Paused: "Parker paused" / "You paused" with a Resume button (focusable).
 */
object TvOverlay {
    enum class Mode { NONE, WAITING, PAUSED }

    private val main = Handler(Looper.getMainLooper())
    private var ctx: Context? = null
    private var wm: WindowManager? = null
    private var root: View? = null
    private var dots: List<ValueAnimator> = emptyList()
    var mode = Mode.NONE; private set

    fun init(c: Context) { ctx = c.applicationContext }

    fun showWaiting(host: String, title: String?, onClose: () -> Unit) = main.post {
        val c = ctx ?: return@post
        if (!Settings.canDrawOverlays(c)) return@post
        if (mode == Mode.WAITING) { (root?.tag as? TextView)?.text = subtitleFor(title, host); return@post }
        removeNow(animated = false)
        val content = column(c)
        content.addView(kicker(c, "WATCH TOGETHER"))
        content.addView(headline(c, "Waiting for $host"))
        val sub = text(c, subtitleFor(title, host), 22f, Color.parseColor("#C8FFFFFF"))
        sub.setPadding(0, dp(c, 10), 0, dp(c, 34))
        content.addView(sub)
        content.addView(dotsRow(c))
        // Not focusable: taking focus stops Netflix from starting the video underneath.
        // Back is caught by KeyWatcher (SessionMonitor.onBackKey) and closes this screen.
        content.addView(text(c, "$host starts it from their browser  ·  Press Back to close", 17f, Color.parseColor("#80FFFFFF")).apply {
            setPadding(0, dp(c, 40), 0, 0)
        })
        attach(c, content, focusable = false, Mode.WAITING)
        root?.tag = sub
    }

    private fun pillButton(c: Context, label: String, primary: Boolean, onClick: () -> Unit) = Button(c).apply {
        text = label
        textSize = 20f
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        stateListAnimator = null
        setPadding(dp(c, 36), 0, dp(c, 36), 0)
        fun bg(f: Boolean) = GradientDrawable().apply {
            cornerRadius = dp(c, 6).toFloat()
            setColor(if (primary || f) Color.WHITE else Color.parseColor("#996D6D6E"))
        }
        background = bg(false)
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        setOnFocusChangeListener { v, f ->
            v.background = bg(f)
            (v as Button).setTextColor(if (primary || f) Color.BLACK else Color.WHITE)
            v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(140).start()
        }
        setOnClickListener { onClick() }
        setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_BACK) { onClick(); true } else false
        }
    }

    /** by = null means this TV paused. */
    /** Full-screen message with one dismiss button (uses the PAUSED slot so leaving Netflix clears it). */
    fun showNotice(head: String, sub: String, button: String) = main.post {
        val c = ctx ?: return@post
        if (!Settings.canDrawOverlays(c) || mode == Mode.WAITING) return@post
        removeNow(animated = false)
        val content = column(c)
        content.addView(kicker(c, "PAUSED"))
        content.addView(headline(c, head))
        content.addView(text(c, sub, 22f, Color.parseColor("#C8FFFFFF")).apply { setPadding(0, dp(c, 10), 0, dp(c, 40)) })
        val ok = pillButton(c, button, primary = true) { hide() }
        content.addView(ok, LinearLayout.LayoutParams(-2, dp(c, 60)))
        attach(c, content, focusable = true, Mode.PAUSED)
        ok.requestFocus()
    }

    fun showPaused(by: String?, title: String?, positionMs: Long?, onResume: () -> Unit) = main.post {
        val c = ctx ?: return@post
        if (!Settings.canDrawOverlays(c) || mode == Mode.WAITING) return@post
        removeNow(animated = false)
        val content = column(c)
        content.addView(kicker(c, "PAUSED"))
        content.addView(headline(c, if (by == null) "You paused" else "$by paused"))
        val meta = listOfNotNull(title?.takeIf { it.isNotBlank() }, positionMs?.let { fmt(it / 1000) }).joinToString("  ·  ")
        content.addView(text(c, meta.ifEmpty { "Netflix" }, 22f, Color.parseColor("#C8FFFFFF")).apply {
            setPadding(0, dp(c, 10), 0, dp(c, 40))
        })
        val resume = Button(c).apply {
            text = if (by == null) "▶   Play" else "▶   Resume"
            textSize = 22f
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            stateListAnimator = null
            setPadding(dp(c, 40), 0, dp(c, 44), 0)
            background = GradientDrawable().apply { cornerRadius = dp(c, 6).toFloat(); setColor(Color.WHITE) }
            setOnFocusChangeListener { v, f -> v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(140).start() }
            setOnClickListener { hide(); onResume() }
            setOnKeyListener { _, code, ev ->
                if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (code) {
                    KeyEvent.KEYCODE_BACK -> { hide(); true }
                    else -> false
                }
            }
        }
        content.addView(resume, LinearLayout.LayoutParams(-2, dp(c, 64)))
        content.addView(text(c, if (by == null) "Paused for your partner too" else "Resume plays it for both of you", 17f, Color.parseColor("#80FFFFFF")).apply {
            setPadding(0, dp(c, 28), 0, 0)
        })
        attach(c, content, focusable = true, Mode.PAUSED)
        resume.requestFocus()
    }

    fun hide() = main.post { removeNow(animated = true) }

    fun hideIf(m: Mode) = main.post { if (mode == m) removeNow(animated = true) }

    // ------------------------------------------------------------------ building

    private fun attach(c: Context, content: View, focusable: Boolean, m: Mode) {
        wm = c.getSystemService(WindowManager::class.java)
        val frame = FrameLayout(c).apply {
            background = scrim()
            clipChildren = false
            addView(content, FrameLayout.LayoutParams(dp(c, 900), -2, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                marginStart = dp(c, 96)
            })
        }
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_FULLSCREEN
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { wm?.addView(frame, lp) }.onFailure { AppLog.w(TAG, "overlay failed: ${it.message}"); return }
        root = frame
        mode = m
        frame.alpha = 0f
        frame.animate().alpha(1f).setDuration(260).start()
        content.translationX = -dp(c, 24).toFloat()
        content.animate().translationX(0f).setInterpolator(DecelerateInterpolator()).setDuration(380).start()
    }

    private fun removeNow(animated: Boolean) {
        val v = root ?: return
        if (mode == Mode.WAITING) { dots.forEach { it.cancel() }; dots = emptyList() }
        root = null
        mode = Mode.NONE
        if (animated) {
            v.animate().alpha(0f).setDuration(200).withEndAction { runCatching { wm?.removeView(v) } }.start()
        } else runCatching { wm?.removeView(v) }
    }

    private fun scrim(): LayerDrawable {
        val side = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.parseColor("#F2000000"), Color.parseColor("#C8000000"), Color.parseColor("#55000000"), Color.parseColor("#22000000")))
        val bottom = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(Color.parseColor("#99000000"), Color.TRANSPARENT, Color.TRANSPARENT))
        return LayerDrawable(arrayOf(side, bottom))
    }

    private fun column(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    private fun kicker(c: Context, label: String) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(c).apply {
            text = "N"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(c, 4).toFloat(); setColor(Color.parseColor("#E50914")) }
        }, LinearLayout.LayoutParams(dp(c, 28), dp(c, 28)))
        addView(text(c, label, 15f, Color.parseColor("#B8FFFFFF"), bold = true).apply {
            letterSpacing = 0.22f; setPadding(dp(c, 14), 0, 0, 0)
        })
    }

    private fun headline(c: Context, s: String) = text(c, s, 54f, Color.WHITE, bold = true).apply {
        setPadding(0, dp(c, 18), 0, 0)
        setShadowLayer(16f, 0f, 2f, Color.parseColor("#66000000"))
        maxLines = 2
    }

    private fun dotsRow(c: Context) = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL
        val anims = mutableListOf<ValueAnimator>()
        repeat(3) { i ->
            val d = View(c).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E50914")) }
                alpha = 0.25f
            }
            addView(d, LinearLayout.LayoutParams(dp(c, 14), dp(c, 14)).apply { marginEnd = dp(c, 12) })
            anims += ObjectAnimator.ofFloat(d, View.ALPHA, 0.25f, 1f).apply {
                duration = 600; startDelay = i * 200L
                repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
        dots = anims
    }

    private fun text(c: Context, s: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun subtitleFor(title: String?, host: String) =
        title?.takeIf { it.isNotBlank() }?.let { "$it  ·  $host will start it for both of you" }
            ?: "$host will start the episode for both of you"

    private fun fmt(sec: Long): String {
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun dp(c: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), c.resources.displayMetrics).toInt()
}
