package com.netflixconnect.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Home = simple settings: status at the top, a few big buttons. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var updateBtn: Button
    private var pending: Updater.Release? = null
    private val red = Color.parseColor("#E50914")
    private val muted = Color.parseColor("#9A9AA3")

    private val tick = object : Runnable {
        override fun run() { renderStatus(); main.postDelayed(this, 2000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        if (!Prefs.isPaired()) {
            startActivity(Intent(this, PairingActivity::class.java)); finish(); return
        }
        ConnectService.start(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            setPadding(dp(64), dp(40), dp(64), dp(32))
            clipChildren = false
        }
        root.addView(text("Netflix Connect", 30f, Color.WHITE, true))
        status = text("", 22f, Color.WHITE, true).apply { setPadding(0, dp(18), 0, 0) }
        detail = text("", 15f, muted).apply { setPadding(0, dp(4), 0, dp(28)) }
        root.addView(status); root.addView(detail)

        val grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        updateBtn = bigButton("Check for update", "⟳") { onUpdate() }
        grid.addView(updateBtn, cell())
        grid.addView(bigButton("Restart", "↻") {
            AppLog.i("ui", "Restart pressed"); ConnectService.restart(this); toast("Restarting connection…")
        }, cell())
        grid.addView(bigButton("Send logs", "✉") {
            toast("Sending logs…")
            Thread { val ok = AppLog.flushNow(); main.post { toast(if (ok) "Logs sent ✓" else "Couldn't send logs") } }.start()
        }, cell())
        grid.addView(bigButton("More", "⚙") { startActivity(Intent(this, SettingsActivity::class.java)) }, cell(last = true))
        root.addView(grid, LinearLayout.LayoutParams(-1, dp(150)))

        root.addView(text("", 15f, muted).also { hint = it; it.setPadding(0, dp(24), 0, 0) })
        setContentView(root)
        updateBtn.requestFocus()
        checkUpdate(silent = true)
    }

    private var hint: TextView? = null

    override fun onResume() { super.onResume(); main.post(tick) }
    override fun onPause() { main.removeCallbacks(tick); super.onPause() }

    private fun renderStatus() {
        if (!Prefs.isPaired()) { startActivity(Intent(this, PairingActivity::class.java)); finish(); return }
        val online = ConnectService.connected
        status.text = if (online) "● Connected" else "● Connecting…"
        status.setTextColor(if (online) Color.parseColor("#2DD573") else Color.parseColor("#F5B942"))
        val missing = buildList {
            if (!Settings.canDrawOverlays(this@MainActivity)) add("invite popups")
            val listeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
            if (!listeners.contains(packageName)) add("playback sync")
        }
        detail.text = "Signed in as ${Prefs.userName ?: "?"} · ${Prefs.deviceName ?: "TV"} · v${Updater.currentVersion}" +
            if (missing.isEmpty()) "" else "\nNeeds permission for: ${missing.joinToString()} (see More)"
    }

    private fun onUpdate() {
        val rel = pending
        if (rel == null) { checkUpdate(silent = false); return }
        updateBtn.isEnabled = false
        Thread {
            try {
                Updater.downloadAndInstall(this, rel) { msg -> main.post { setUpdateLabel(msg) } }
                main.post { setUpdateLabel("Confirm install…"); updateBtn.isEnabled = true }
            } catch (e: Exception) {
                AppLog.e("update", "Update failed", e)
                main.post { setUpdateLabel("Update failed — retry"); updateBtn.isEnabled = true }
            }
        }.start()
    }

    private fun checkUpdate(silent: Boolean) {
        if (!silent) setUpdateLabel("Checking…")
        Thread {
            try {
                val rel = Updater.check()
                main.post {
                    pending = rel
                    setUpdateLabel(if (rel != null) "Install update v${rel.versionName}" else "Up to date")
                    if (rel != null) { updateBtn.background = tile(true, updateBtn.isFocused); hint?.text = rel.notes }
                }
            } catch (e: Exception) {
                main.post { if (!silent) setUpdateLabel("Can't check — retry") }
            }
        }.start()
    }

    private fun setUpdateLabel(s: String) { updateBtn.text = "⟳\n$s" }

    private fun bigButton(label: String, icon: String, onClick: () -> Unit) = Button(this).apply {
        text = "$icon\n$label"
        textSize = 19f
        isAllCaps = false
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = tile(false, false)
        setOnFocusChangeListener { v, f ->
            v.background = tile(v === updateBtn && pending != null, f)
            v.animate().scaleX(if (f) 1.05f else 1f).scaleY(if (f) 1.05f else 1f).setDuration(120).start()
        }
        setOnClickListener { onClick() }
    }

    private fun tile(highlight: Boolean, focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(18).toFloat()
        setColor(if (highlight) Color.parseColor("#3A0C10") else Color.parseColor("#1A1A21"))
        setStroke(dp(3), if (focused) Color.WHITE else if (highlight) red else Color.parseColor("#2A2A33"))
    }

    private fun cell(last: Boolean = false) = LinearLayout.LayoutParams(0, -1, 1f).apply { if (!last) marginEnd = dp(20) }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun toast(s: String) { hint?.text = s }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
