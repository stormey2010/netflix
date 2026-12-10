package com.netflixconnect.tv

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Logs to logcat AND queues entries for upload to the server (/logs).
 * Errors flush within seconds; everything else every minute. Crashes are written
 * to disk and uploaded on the next start. Tokens are never logged.
 */
object AppLog {
    private const val MAX_QUEUE = 500
    private val queue = ArrayDeque<JSONObject>()
    private lateinit var crashFile: File
    private val worker by lazy { HandlerThread("nc-log").apply { start() } }
    private val handler by lazy { Handler(worker.looper) }
    private var scheduled = false

    fun init(ctx: Context) {
        crashFile = File(ctx.filesDir, "last_crash.txt")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                crashFile.writeText("Crash in thread ${t.name}: ${Log.getStackTraceString(e)}".take(7900))
            } catch (_: Exception) { }
            prev?.uncaughtException(t, e)
        }
        if (crashFile.exists()) {
            add("CRASH", "crash", crashFile.readText())
            crashFile.delete()
            schedule(3_000)
        }
        i("app", "Started v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    fun d(tag: String, msg: String) { Log.d(tag, msg) }
    fun i(tag: String, msg: String) { Log.i(tag, msg); add("I", tag, msg) }
    fun w(tag: String, msg: String, tr: Throwable? = null) { Log.w(tag, msg, tr); add("W", tag, withTrace(msg, tr)) }
    fun e(tag: String, msg: String, tr: Throwable? = null) {
        Log.e(tag, msg, tr); add("E", tag, withTrace(msg, tr)); schedule(5_000)
    }

    private fun withTrace(msg: String, tr: Throwable?) = if (tr == null) msg else "$msg\n${Log.getStackTraceString(tr)}"

    private fun add(level: String, tag: String, msg: String) {
        val o = JSONObject().put("ts", System.currentTimeMillis() / 1000.0).put("level", level)
            .put("tag", tag.take(64)).put("msg", msg.take(7900))
        synchronized(queue) {
            queue.addLast(o)
            while (queue.size > MAX_QUEUE) queue.removeFirst()
        }
        schedule(60_000)
    }

    private fun schedule(delayMs: Long) {
        synchronized(this) {
            if (scheduled && delayMs >= 60_000) return
            scheduled = true
        }
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ synchronized(this) { scheduled = false }; flushNow() }, delayMs)
    }

    /** Upload everything queued now. Returns true on success. Safe to call from any thread. */
    fun flushNow(): Boolean {
        val token = Prefs.token ?: return false
        val batch = synchronized(queue) { queue.take(200).toList() }
        if (batch.isEmpty()) return true
        return try {
            val body = JSONObject().put("app_version", BuildConfig.VERSION_NAME).put("entries", JSONArray(batch)).toString()
            val req = Request.Builder().url("${Prefs.serverUrl.trimEnd('/')}/logs")
                .header("Authorization", "Bearer $token").post(body.toRequestBody(ApiClient.json)).build()
            ApiClient.http.newCall(req).execute().use { r ->
                if (r.isSuccessful) {
                    synchronized(queue) { repeat(batch.size) { if (queue.isNotEmpty()) queue.removeFirst() } }
                    if (synchronized(queue) { queue.isNotEmpty() }) schedule(1_000)
                    true
                } else { schedule(120_000); false }
            }
        } catch (_: Exception) { schedule(120_000); false }
    }
}
