package com.netflixconnect.tv

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0D0D"))
            setPadding(48, 32, 48, 32)
        }
        col.addView(label("Server (HTTPS only)"))
        val server = EditText(this).apply {
            setText(Prefs.serverUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        col.addView(server)
        col.addView(label("Account"))
        col.addView(info("User: ${Prefs.userName ?: "—"}\nDevice: ${Prefs.deviceName ?: "—"}"))

        val autoAccept = check("Auto-accept invites", Prefs.autoAcceptInvites)
        val syncOn = check("Sync enabled", Prefs.syncEnabled)
        val popups = check("Show invite popups", Prefs.showInvitePopups)

        col.addView(label("Drift tolerance (seconds)"))
        val drift = EditText(this).apply {
            setText(Prefs.driftToleranceS.toString())
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        col.addView(drift)

        col.addView(label("Permissions"))
        col.addView(info(listenerStatus()))
        col.addView(info(overlayStatus()))
        col.addView(info(
            "Grant notification listener (one-time ADB):\n" +
                "adb shell cmd notification allow_listener com.netflixconnect.tv/com.netflixconnect.tv.MediaListener\n\n" +
                "Grant overlay:\n" +
                "adb shell appops set com.netflixconnect.tv SYSTEM_ALERT_WINDOW allow",
        ))

        val overlayBtn = Button(this).apply {
            text = "Open overlay settings"
            setOnClickListener {
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(i)
            }
        }
        col.addView(overlayBtn)

        val save = Button(this).apply {
            text = "Save"
            setOnClickListener {
                val url = server.text.toString().trim().trimEnd('/')
                if (!url.startsWith("https://")) {
                    server.error = "HTTPS required"
                    return@setOnClickListener
                }
                Prefs.serverUrl = url
                Prefs.autoAcceptInvites = autoAccept.isChecked
                Prefs.syncEnabled = syncOn.isChecked
                Prefs.showInvitePopups = popups.isChecked
                Prefs.driftToleranceS = drift.text.toString().toFloatOrNull()?.coerceIn(0f, 30f) ?: 1f
                finish()
            }
        }
        val unpair = Button(this).apply {
            text = "Unpair"
            setOnClickListener {
                Thread {
                    try {
                        val t = Prefs.token
                        val id = Prefs.deviceId
                        if (t != null && id != null) ApiClient.deleteDevice(t, id)
                    } catch (_: Exception) {
                    }
                    Prefs.wipeAll()
                    stopService(Intent(this@SettingsActivity, ConnectService::class.java))
                    runOnUiThread {
                        startActivity(Intent(this@SettingsActivity, PairingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                        finish()
                    }
                }.start()
            }
        }
        col.addView(save)
        col.addView(unpair)
        setContentView(ScrollView(this).apply { addView(col) })
        save.requestFocus()
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 18f
        setTextColor(Color.WHITE)
        setPadding(0, 24, 0, 8)
    }

    private fun info(t: String) = TextView(this).apply {
        text = t
        textSize = 14f
        setTextColor(Color.parseColor("#B3B3B3"))
    }

    private fun check(label: String, value: Boolean) = CheckBox(this).apply {
        text = label
        isChecked = value
        setTextColor(Color.WHITE)
    }

    private fun listenerEnabled(): Boolean =
        Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(ComponentName(this, MediaListener::class.java).flattenToString()) == true

    private fun listenerStatus() = "Notification listener: ${if (listenerEnabled()) "granted" else "not granted"}"
    private fun overlayStatus() = "Overlay (SYSTEM_ALERT_WINDOW): ${if (Settings.canDrawOverlays(this)) "granted" else "not granted"}"
}