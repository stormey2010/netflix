package com.netflixconnect.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONObject

object InviteNotifier {
    private const val CH = "nc_invite"
    private const val ID = 77

    fun show(ctx: Context, from: String, title: String, invite: JSONObject) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Invites", NotificationManager.IMPORTANCE_HIGH),
            )
        }
        val data = Intent(ctx, InviteActivity::class.java)
            .putExtra("invite_json", invite.toString())
            .putExtra("from", from)
            .putExtra("title", title)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            ctx, 0, data,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(ctx, CH)
            .setContentTitle("Watch party invite")
            .setContentText("$from invited you to watch $title")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(Notification.PRIORITY_HIGH)
            .build()
        nm.notify(ID, n)
    }
}