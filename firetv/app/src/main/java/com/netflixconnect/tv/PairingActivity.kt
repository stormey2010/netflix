package com.netflixconnect.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder

/**
 * Sign in once, stay signed in. Two ways:
 *  - Left: scan the QR with your phone (or type the short code on the dashboard).
 *  - Right: pick Parker/Emily and type the app password with the remote.
 */
class PairingActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var polling = false
    private var selectedUser: String? = null

    private lateinit var qr: ImageView
    private lateinit var codeView: TextView
    private lateinit var status: TextView
    private lateinit var pw: EditText
    private lateinit var signIn: Button
    private val userButtons = mutableListOf<Button>()

    private val red = Color.parseColor("#E50914")
    private val muted = Color.parseColor("#9A9AA3")
    private val card = Color.parseColor("#17171D")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        if (Prefs.isPaired()) { goHome(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            setPadding(dp(56), dp(28), dp(56), dp(24))
        }
        root.addView(text("Netflix Connect", 30f, Color.WHITE, bold = true))
        root.addView(text("Sign in once — this TV stays connected.", 16f, muted).apply { setPadding(0, dp(4), 0, dp(18)) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))

        // ---- Left: QR ----
        val left = panel()
        left.addView(text("Scan with your phone", 20f, Color.WHITE, bold = true))
        qr = ImageView(this).apply { setBackgroundColor(Color.WHITE); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        left.addView(qr, LinearLayout.LayoutParams(dp(170), dp(170)).apply { topMargin = dp(12); bottomMargin = dp(8) })
        codeView = text("····-····", 26f, red, bold = true)
        left.addView(codeView)
        status = text("Getting a code…", 14f, muted).apply { setPadding(0, dp(6), 0, 0) }
        left.addView(status)
        row.addView(left, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(24) })

        // ---- Right: name + password ----
        val right = panel()
        right.addView(text("Or sign in here", 20f, Color.WHITE, bold = true))
        right.addView(text("Who's watching on this TV?", 14f, muted).apply { setPadding(0, dp(10), 0, dp(8)) })
        val who = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (name in listOf("Parker", "Emily")) {
            val b = Button(this).apply {
                text = name
                textSize = 18f
                isAllCaps = false
                setTextColor(Color.WHITE)
                background = pill(false, false)
                setOnClickListener { selectUser(name) }
                setOnFocusChangeListener { v, f -> v.background = pill(selectedUser == name, f) }
            }
            userButtons += b
            who.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = if (name == "Parker") dp(12) else 0 })
        }
        right.addView(who)
        pw = EditText(this).apply {
            hint = "Password"
            setHintTextColor(muted)
            setTextColor(Color.WHITE)
            textSize = 18f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = pill(false, false)
            setPadding(dp(18), 0, dp(18), 0)
            setOnFocusChangeListener { v, f -> v.background = pill(false, f) }
            setOnEditorActionListener { _, a, e ->
                if (a == EditorInfo.IME_ACTION_DONE || e?.keyCode == KeyEvent.KEYCODE_ENTER) { signIn.performClick(); true } else false
            }
        }
        right.addView(pw, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        signIn = Button(this).apply {
            text = "Sign in"
            textSize = 18f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(red) }
            setOnFocusChangeListener { v, f -> v.alpha = if (f) 1f else 0.85f; v.scaleX = if (f) 1.03f else 1f; v.scaleY = v.scaleX }
            setOnClickListener { passwordSignIn() }
        }
        right.addView(signIn, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        row.addView(right, LinearLayout.LayoutParams(0, -1, 1f))

        setContentView(root)
        userButtons.first().requestFocus()
        Thread { startPairing() }.start()
    }

    // ---------------- QR / code flow ----------------

    private fun startPairing() {
        try {
            val resp = ApiClient.pairStart(ApiClient.defaultDeviceName())
            Prefs.pairId = resp.getString("pair_id")
            Prefs.pollSecret = resp.getString("poll_secret")
            val code = resp.getString("code")
            val url = "${ApiClient.publicBase()}/pair?code=${URLEncoder.encode(code, "UTF-8")}"
            val bmp = qrBitmap(url, 400)
            main.post {
                codeView.text = code
                qr.setImageBitmap(bmp)
                status.text = "Waiting for your phone…"
                poll()
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "pair start failed: ${e.javaClass.simpleName}")
            main.post { status.text = "Can't reach the server. Retrying…" }
            main.postDelayed({ Thread { startPairing() }.start() }, 10_000)
        }
    }

    private fun poll() {
        if (polling) return
        polling = true
        fun tick() {
            if (!polling) return
            val pairId = Prefs.pairId ?: return
            val secret = Prefs.pollSecret ?: return
            Thread {
                try {
                    val r = ApiClient.pairPoll(pairId, secret)
                    when (r.optString("status")) {
                        "approved" -> main.post { finishSignIn(r.getString("token"), r.optString("user")) }
                        "expired" -> main.post { polling = false; Thread { startPairing() }.start() } // silently refresh
                        else -> main.postDelayed({ tick() }, 3000)
                    }
                } catch (e: Exception) {
                    main.postDelayed({ tick() }, 3000)
                }
            }.start()
        }
        tick()
    }

    // ---------------- password flow ----------------

    private fun selectUser(name: String) {
        selectedUser = name
        userButtons.forEach { it.background = pill(it.text == name, it.isFocused) }
        pw.requestFocus()
    }

    private fun passwordSignIn() {
        val user = selectedUser
        val password = pw.text.toString()
        if (user == null) { status.text = "Pick Parker or Emily first"; userButtons.first().requestFocus(); return }
        if (password.isEmpty()) { pw.requestFocus(); return }
        signIn.isEnabled = false
        signIn.text = "Signing in…"
        Thread {
            try {
                val r = ApiClient.pairPassword(user, password, ApiClient.defaultDeviceName())
                main.post { finishSignIn(r.getString("token"), r.optString("user", user)) }
            } catch (e: Exception) {
                val msg = when ((e as? ApiException)?.code) {
                    401 -> "Wrong password"
                    429 -> "Too many tries — wait 15 minutes"
                    else -> "Can't reach the server"
                }
                main.post {
                    pw.setText("")
                    signIn.isEnabled = true
                    signIn.text = msg
                    main.postDelayed({ signIn.text = "Sign in" }, 2500)
                    pw.requestFocus()
                }
            }
        }.start()
    }

    // ---------------- shared ----------------

    private fun finishSignIn(token: String, user: String) {
        polling = false
        Prefs.token = token
        Prefs.userName = user
        Prefs.wipePairingSecrets()
        Thread {
            try {
                val me = ApiClient.devicesMe(token)
                Prefs.userName = me.optString("user", user)
                me.optJSONObject("device")?.let {
                    Prefs.deviceId = it.optString("id")
                    Prefs.deviceName = it.optString("name")
                }
            } catch (_: Exception) { }
            main.post { goHome() }
        }.start()
    }

    private fun goHome() {
        polling = false
        ConnectService.start(this)
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onDestroy() {
        polling = false
        super.onDestroy()
    }

    // ---------------- view helpers ----------------

    private fun qrBitmap(content: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
        val px = IntArray(size * size) { i -> if (m.get(i % size, i / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
    }

    private fun panel() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(28), dp(20), dp(28), dp(20))
        background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(card) }
    }

    private fun pill(selected: Boolean, focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(if (selected) Color.parseColor("#3A0C10") else Color.parseColor("#22222A"))
        setStroke(dp(if (focused) 3 else 2), when {
            focused -> Color.WHITE
            selected -> red
            else -> Color.parseColor("#33333D")
        })
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
