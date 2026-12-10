package com.netflixconnect.tv

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class EventSocket(private val callbacks: Callbacks) {
    interface Callbacks {
        fun onOpen()
        fun onAuthFailed()
        fun onEvent(obj: JSONObject)
        fun onClosed(retry: Boolean)
        fun sendSync(body: JSONObject): Boolean
    }

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).build()
    private var ws: WebSocket? = null
    private var backoff = 1_000L
    private var shouldReconnect = true
    private var fatal = false

    fun connect() {
        fatal = false
        shouldReconnect = true
        open()
    }

    fun shutdown() {
        shouldReconnect = false
        ws?.close(1000, "shutdown")
        ws = null
    }

    fun send(text: String): Boolean = ws?.send(text) == true

    private fun wsUrl(): String {
        val base = Prefs.serverUrl.trimEnd('/')
        val wsBase = base.replace("https://", "wss://").replace("http://", "ws://")
        return "$wsBase/events/ws"
    }

    private fun open() {
        if (fatal || !shouldReconnect) return
        val token = Prefs.token ?: run { callbacks.onAuthFailed(); return }
        ws = http.newWebSocket(Request.Builder().url(wsUrl()).build(), object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) {
                main.post {
                    val auth = JSONObject()
                        .put("type", "auth")
                        .put("token", token)
                        .put("channels", "command,invite,presence,nav")
                    w.send(auth.toString())
                }
            }

            override fun onMessage(w: WebSocket, text: String) {
                main.post {
                    val j = runCatching { JSONObject(text) }.getOrNull() ?: return@post
                    if (j.optString("type") == "pong") return@post
                    if (j.optString("channel") == "init") {
                        backoff = 1_000
                        callbacks.onOpen()
                    }
                    if (j.has("channel")) callbacks.onEvent(j)
                }
            }

            override fun onClosed(w: WebSocket, code: Int, reason: String) {
                main.post {
                    if (code == 1008) {
                        fatal = true
                        callbacks.onAuthFailed()
                        return@post
                    }
                    scheduleRetry()
                }
            }

            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) {
                main.post {
                    if (r?.code == 401) {
                        fatal = true
                        callbacks.onAuthFailed()
                        return@post
                    }
                    scheduleRetry()
                }
            }
        })
    }

    private fun scheduleRetry() {
        callbacks.onClosed(shouldReconnect && !fatal)
        if (!shouldReconnect || fatal) return
        val delay = backoff
        backoff = (backoff * 2).coerceAtMost(30_000)
        main.postDelayed({ open() }, delay)
        AppLog.i(TAG, "ws retry in ${delay}ms")
    }
}