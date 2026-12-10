package com.netflixconnect.tv

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

class InviteOverlay(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var wm: WindowManager? = null
    private var timeout: Runnable? = null

    fun show(from: String, title: String, invite: JSONObject, done: (Boolean) -> Unit): Boolean {
        if (!Settings.canDrawOverlays(ctx)) return false
        dismiss()
        wm = ctx.getSystemService(WindowManager::class.java)
        val msg = TextView(ctx).apply {
            text = "$from invited you to watch $title"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 20f
            setPadding(48, 32, 48, 16)
        }
        val accept = Button(ctx).apply { text = "Accept"; isFocusable = true }
        val decline = Button(ctx).apply { text = "Decline"; isFocusable = true }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(accept)
            addView(decline)
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xEE1A1A1A.toInt())
            setPadding(32, 32, 32, 32)
            addView(msg)
            addView(row)
            isFocusable = true
        }
        var finished = false
        fun complete(ok: Boolean) {
            if (finished) return
            finished = true
            dismiss()
            done(ok)
        }
        box.setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_BACK) {
                complete(false)
                true
            } else false
        }
        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        var lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        accept.setOnClickListener { complete(true) }
        decline.setOnClickListener { complete(false) }
        wm?.addView(box, lp)
        view = box
        accept.requestFocus()
        timeout = Runnable { complete(false) }
        main.postDelayed(timeout!!, 60_000)
        return true
    }

    fun dismiss() {
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        view?.let { runCatching { wm?.removeView(it) } }
        view = null
    }
}