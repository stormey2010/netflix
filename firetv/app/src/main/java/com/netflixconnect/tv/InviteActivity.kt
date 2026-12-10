package com.netflixconnect.tv

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

class InviteActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val from = intent.getStringExtra("from") ?: "Partner"
        val title = intent.getStringExtra("title") ?: "Netflix"
        val inviteJson = intent.getStringExtra("invite_json")
        val invite = inviteJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val msg = TextView(this).apply {
            text = "$from invited you to watch $title"
            setTextColor(Color.WHITE)
            textSize = 22f
            setPadding(64, 48, 64, 24)
        }
        val accept = Button(this).apply { text = "Accept" }
        val decline = Button(this).apply { text = "Decline" }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(accept)
            addView(decline)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0D0D"))
            addView(msg)
            addView(row)
        }
        setContentView(col)
        accept.requestFocus()
        accept.setOnClickListener {
            if (invite != null) acceptInvite(invite)
            finish()
        }
        decline.setOnClickListener {
            Thread { runCatching { Prefs.token?.let { ApiClient.inviteReject(it) } } }.start()
            finish()
        }
    }

    private fun acceptInvite(invite: JSONObject) {
        Thread {
            try {
                val token = Prefs.token ?: return@Thread
                ApiClient.inviteAccept(token)
                val watch = invite.optJSONObject("watch")
                if (watch != null) {
                    runOnUiThread { NetflixLauncher.launchWatch(this, watch) }
                }
            } catch (_: Exception) {
            }
        }.start()
    }
}