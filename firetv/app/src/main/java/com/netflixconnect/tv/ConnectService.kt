package com.netflixconnect.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.json.JSONObject

class ConnectService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var socket: EventSocket? = null
    private var inviteOverlay: InviteOverlay? = null

    override fun onCreate() {
        super.onCreate()
        inviteOverlay = InviteOverlay(this)
        TvOverlay.init(this)
        SessionMonitor.onLocalSync = { body -> socket?.send(body.toString()) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Prefs.isPaired()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIF_ID, buildNotification("Connecting…"))
        connectWs()
        return START_STICKY
    }

    private fun connectWs() {
        socket?.shutdown()
        socket = EventSocket(object : EventSocket.Callbacks {
            override fun onOpen() {
                connected = true
                AppLog.i("ws", "Connected")
                updateNotification("Connected")
                refreshDeviceInfo()
                Thread {
                    val on = try {
                        Prefs.token?.let { ApiClient.inviteStatus(it).optString("status") == "connected" }
                    } catch (e: Exception) { null }
                    if (on != null) main.post { SessionMonitor.setSession(on) }
                }.start()
            }

            override fun onAuthFailed() {
                // Only sign out if the server confirms the token is revoked (HTTP 401).
                // Timeouts / network blips just reconnect, so you never re-auth by accident.
                Thread {
                    val t = Prefs.token
                    val revoked = try {
                        t == null || run { ApiClient.devicesMe(t); false }
                    } catch (e: UnauthorizedException) { true } catch (e: Exception) { false }
                    main.post {
                        if (revoked) {
                            AppLog.w(TAG, "token revoked — sign in again")
                            Prefs.token = null
                            Prefs.wipePairingSecrets()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            startActivity(Intent(this@ConnectService, PairingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } else {
                            main.postDelayed({ socket?.connect() }, 10_000)
                        }
                    }
                }.start()
            }

            override fun onEvent(obj: JSONObject) {
                when (obj.optString("channel")) {
                    "command" -> SessionMonitor.applyRemoteCommand(obj)
                    "nav" -> SessionMonitor.followNav(obj)
                    "invite" -> when (obj.optString("event")) {
                        "invite_received" -> handleInviteReceived(obj)
                        "connected" -> SessionMonitor.setSession(true)
                        "disconnected" -> SessionMonitor.setSession(false)
                    }
                }
            }

            override fun onClosed(retry: Boolean) {
                connected = false
                if (retry) updateNotification("Reconnecting…") else updateNotification("Disconnected")
            }

            override fun sendSync(body: JSONObject) = socket?.send(body.toString()) == true
        })
        socket?.connect()
    }

    private fun handleInviteReceived(obj: JSONObject) {
        val to = obj.optString("to")
        val me = Prefs.userName ?: return
        if (to != me) return
        if (Prefs.autoAcceptInvites) {
            acceptInvitePayload(obj)
            return
        }
        if (!Prefs.showInvitePopups) return
        val from = obj.optString("from", "Partner")
        val watch = obj.optJSONObject("watch")
        val title = watch?.optString("title")?.takeIf { it.isNotBlank() } ?: "Netflix"
        inviteOverlay?.show(from, title, obj) { accepted ->
            if (accepted) acceptInvitePayload(obj) else rejectInvite()
        } ?: InviteNotifier.show(this, from, title, obj)
    }

    private fun acceptInvitePayload(payload: JSONObject) {
        Thread {
            try {
                val token = Prefs.token ?: return@Thread
                val res = ApiClient.inviteAccept(token)
                if (res.optString("status") == "connected") main.post { SessionMonitor.setSession(true) }
                val watch = payload.optJSONObject("watch")
                val id = watch?.optString("watch_id")?.ifBlank { null } ?: watch?.optString("media_id")?.ifBlank { null }
                if (watch != null && watch.optString("service", "netflix") == "netflix" && id != null) {
                    // Load it paused and wait for the host to pick where to start.
                    main.post { SessionMonitor.enterLobby(id, watch.optString("title").ifBlank { null }, payload.optString("from").ifBlank { null }) }
                } else if (watch != null) {
                    main.post { NetflixLauncher.launchWatch(this, watch) }
                }
            } catch (e: Exception) {
                AppLog.w(TAG, "accept invite failed: ${e.message}")
            }
        }.start()
    }

    private fun rejectInvite() {
        Thread {
            try {
                Prefs.token?.let { ApiClient.inviteReject(it) }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun refreshDeviceInfo() {
        Thread {
            try {
                val t = Prefs.token ?: return@Thread
                val me = ApiClient.devicesMe(t)
                Prefs.userName = me.optString("user", Prefs.userName)
                val dev = me.optJSONObject("device")
                Prefs.deviceId = dev?.optString("id", Prefs.deviceId)
                Prefs.deviceName = dev?.optString("name", Prefs.deviceName)
            } catch (e: UnauthorizedException) {
                main.post { onAuthFailedLocal() }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun onAuthFailedLocal() {
        Prefs.token = null
        stopSelf()
        startActivity(Intent(this, PairingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onDestroy() {
        connected = false
        socket?.shutdown()
        SessionMonitor.onLocalSync = null
        inviteOverlay?.dismiss()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "Netflix Connect", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CH_ID)
            .setContentTitle("Netflix Connect")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        private const val CH_ID = "nc_connect"
        private const val NOTIF_ID = 42

        @Volatile var connected = false

        fun restart(ctx: android.content.Context) {
            ctx.stopService(Intent(ctx, ConnectService::class.java))
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ start(ctx) }, 800)
        }

        fun start(ctx: android.content.Context) {
            val i = Intent(ctx, ConnectService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}