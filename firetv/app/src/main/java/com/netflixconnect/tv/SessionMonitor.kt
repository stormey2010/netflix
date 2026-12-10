package com.netflixconnect.tv

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.util.UUID

const val TAG = "NCTv"

object SessionMonitor {
    private val main = Handler(Looper.getMainLooper())
    private var msm: MediaSessionManager? = null
    private var listenerComponent: ComponentName? = null
    var controller: MediaController? = null; private set
    var activePackage: String? = null; private set
    var visibleSessions: List<String> = emptyList(); private set
    var started = false; private set

    private var prev: PlaybackState? = null
    private var suppressUntil = 0L
    private var lastRemoteCmdAt = 0L
    private var launchedWatchId: String? = null
    private var launchAt = 0L
    private var previewAdvanceStart = 0L
    private var previewAdvanceFrom = 0L
    private var lastEmitAt = 0L
    private var pendingPauseSeek: Long? = null

    var onLocalSync: ((JSONObject) -> Unit)? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list ?: emptyList())
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(s: PlaybackState?) = onState(s, "callback")
        override fun onSessionDestroyed() { attach(null); prev = null }
    }

    private var appCtx: Context? = null

    fun start(ctx: Context) {
        appCtx = ctx.applicationContext
        if (started) return
        val m = ctx.getSystemService(MediaSessionManager::class.java)
        val comp = ComponentName(ctx, MediaListener::class.java)
        msm = m
        listenerComponent = comp
        try {
            m.addOnActiveSessionsChangedListener(sessionsListener, comp, main)
            pick(m.getActiveSessions(comp))
            started = true
            main.removeCallbacks(tickLoop)
            main.postDelayed(tickLoop, 1000)
        } catch (e: SecurityException) {
            AppLog.w(TAG, "Media sessions denied: ${e.message}")
        }
    }

    fun stop() {
        main.removeCallbacks(tickLoop)
        msm?.removeOnActiveSessionsChangedListener(sessionsListener)
        attach(null)
        started = false
    }

    fun rescan() {
        val m = msm ?: return
        val c = listenerComponent ?: return
        try {
            pick(m.getActiveSessions(c))
        } catch (_: SecurityException) {
        }
    }

    fun markLaunchedContent(watchId: String) {
        launchedWatchId = watchId
        launchAt = SystemClock.elapsedRealtime()
        previewAdvanceStart = 0
    }

    fun isPlayingReal(): Boolean {
        val s = controller?.playbackState ?: return false
        return s.state == PlaybackState.STATE_PLAYING && isRealPlayback(s)
    }

    fun suppressEcho(ms: Long = 1500) {
        suppressUntil = SystemClock.elapsedRealtime() + ms
        lastRemoteCmdAt = SystemClock.elapsedRealtime()
    }

    private fun pick(list: List<MediaController>) {
        visibleSessions = list.map { it.packageName }
        val playing = list.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val nf = playing.firstOrNull { it.packageName == NetflixLauncher.NETFLIX }
            ?: list.firstOrNull { it.packageName == NetflixLauncher.NETFLIX }
            ?: playing.firstOrNull()
            ?: list.firstOrNull()
        if (nf?.sessionToken != controller?.sessionToken) attach(nf)
    }

    private fun attach(c: MediaController?) {
        controller?.unregisterCallback(callback)
        controller = c
        activePackage = c?.packageName
        prev = null
        c?.registerCallback(callback, main)
        c?.playbackState?.let { onState(it, "attach") }
    }

    private fun onState(s: PlaybackState?, source: String) {
        val p = prev
        val now = SystemClock.elapsedRealtime()
        val kind = when {
            s == null -> "state_null"
            p == null || p.state != s.state -> "state_change"
            p.state == PlaybackState.STATE_PLAYING && s.state == PlaybackState.STATE_PLAYING -> {
                val expected = p.position + ((s.lastPositionUpdateTime - p.lastPositionUpdateTime) * p.playbackSpeed).toLong()
                if (kotlin.math.abs(s.position - expected) > 1500) "seek" else "tick"
            }
            s.state == PlaybackState.STATE_PAUSED && p.position != s.position -> "seek"
            else -> "tick"
        }
        if (kind == "tick") {
            prev = s
            return
        }
        if (p?.state == PlaybackState.STATE_PAUSED && s?.state == PlaybackState.STATE_PLAYING &&
            now - (p.lastPositionUpdateTime) < 1000 && kind == "state_change"
        ) {
            prev = s
            return
        }
        prev = s
        if (now < suppressUntil) return
        if (!Prefs.syncEnabled) return
        if (!isRealPlayback(s)) return
        val debounce = if (kind == "seek") 400L else 800L
        if (now - lastEmitAt < debounce && kind != "state_change") return
        lastEmitAt = now
        emitLocalSync(s, kind)
    }

    private fun isRealPlayback(s: PlaybackState?): Boolean {
        if (s == null) return false
        if (launchAt > 0 && SystemClock.elapsedRealtime() - launchAt < 120_000) return true
        if (s.state == PlaybackState.STATE_PLAYING) {
            val pos = s.position
            if (previewAdvanceStart == 0L) {
                previewAdvanceStart = SystemClock.elapsedRealtime()
                previewAdvanceFrom = pos
            } else if (pos - previewAdvanceFrom > 10_000 &&
                SystemClock.elapsedRealtime() - previewAdvanceStart > 8_000
            ) {
                return true
            }
            return false
        }
        if (s.state == PlaybackState.STATE_PAUSED && s.position > 30_000) return true
        return launchAt > 0
    }

    private fun emitLocalSync(s: PlaybackState?, kind: String) {
        // While we're opening a title for the partner (and doing the initial seek),
        // don't broadcast Netflix's startup states (e.g. "play @ 0s") back to them.
        if (SystemClock.elapsedRealtime() - launchAt < 15_000) return
        val paused = s?.state != PlaybackState.STATE_PLAYING
        val seconds = (estimatedPosition() ?: s?.position ?: 0L) / 1000.0
        val cmd = when {
            kind == "seek" -> "seek"
            paused -> "pause"
            else -> "play"
        }
        val pkg = activePackage ?: "unknown"
        val service = if (pkg == NetflixLauncher.NETFLIX) "netflix" else pkg
        val body = JSONObject()
            .put("type", "sync")
            .put("command", cmd)
            .put("seconds", seconds)
            .put("paused", paused)
            .put("service", service)
            .apply { launchedWatchId?.let { put("media_id", it) } }
            .put("event_id", UUID.randomUUID().toString())
        onLocalSync?.invoke(body)
    }

    fun estimatedPosition(): Long? {
        val s = controller?.playbackState ?: return null
        if (s.state != PlaybackState.STATE_PLAYING) return s.position
        return s.position + ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
    }

    fun applyRemoteCommand(event: JSONObject) {
        if (!Prefs.syncEnabled) return
        var cmd = event.optString("command")
        when (cmd) {
            "tick" -> return
            "sync_pause" -> cmd = "pause"
            "sync_play" -> cmd = "play"
            "sync_seek", "sync_skip" -> cmd = "seek"
            "align", "sync_align" -> return // Chrome follows the TV, not the other way round
        }
        val seconds = event.optDouble("seconds", Double.NaN)
        // Partner is playing a different title (or Netflix isn't on it yet): open it on the TV.
        val service = event.optString("service")
        val mediaId = event.optString("media_id")
        if (service == "netflix" && mediaId.isNotBlank() && mediaId != launchedWatchId && cmd != "pause") {
            val ctx = appCtx
            if (ctx != null) {
                AppLog.i(TAG, "Partner is on netflix:$mediaId -> opening it")
                val watch = JSONObject().put("service", "netflix").put("watch_id", mediaId)
                if (!seconds.isNaN()) watch.put("position_s", seconds)
                NetflixLauncher.launchWatch(ctx, watch)
                return
            }
        }
        val toleranceMs = (Prefs.driftToleranceS * 1000).toLong()
        val source = "remote"
        suppressEcho()
        // Chrome does the fine alignment (it can change speed; the TV can't).
        // The TV only jumps when the gap is big, e.g. Chrome resumed somewhere else.
        val bigGapMs = maxOf((Prefs.driftToleranceS * 1000).toLong(), 10_000L)
        when (cmd) {
            "pause" -> commandPause(source)
            "play" -> {
                if (!seconds.isNaN()) alignIfDrift(seconds, bigGapMs, source)
                commandPlay(source)
            }
            "seek" -> if (!seconds.isNaN()) {
                suppressEcho(2500)
                // Netflix on Fire TV lands ~0-4.6 s early; aim a bit ahead.
                commandSeekMs((seconds * 1000).toLong() + SEEK_LEAD_MS, source)
            }
        }
    }

    private const val SEEK_LEAD_MS = 2000L

    /** Chrome opened a title: open the same one here. */
    fun followNav(event: JSONObject) {
        if (!Prefs.syncEnabled || event.optString("action") != "navigate") return
        val mediaId = event.optString("media_id")
        if (event.optString("service") != "netflix" || mediaId.isBlank() || mediaId == launchedWatchId) return
        val ctx = appCtx ?: return
        AppLog.i(TAG, "Following partner to netflix:$mediaId")
        val watch = JSONObject().put("service", "netflix").put("watch_id", mediaId)
        val secs = event.optDouble("seconds", Double.NaN)
        if (!secs.isNaN() && secs > 5) watch.put("position_s", secs)
        NetflixLauncher.launchWatch(ctx, watch)
    }

    // ---- position heartbeat: lets Chrome match the TV's clock precisely ----
    private val tickLoop = object : Runnable {
        override fun run() {
            main.postDelayed(this, 1000)
            sendTick()
        }
    }

    private fun sendTick() {
        if (!Prefs.syncEnabled) return
        val c = controller ?: return
        if (c.packageName != NetflixLauncher.NETFLIX) return
        val id = launchedWatchId ?: return
        val s = c.playbackState ?: return
        val now = SystemClock.elapsedRealtime()
        if (now < suppressUntil || now - launchAt < 6_000) return
        if (!isRealPlayback(s)) return
        if (s.state != PlaybackState.STATE_PLAYING && s.state != PlaybackState.STATE_PAUSED) return
        val pos = estimatedPosition() ?: return
        onLocalSync?.invoke(
            JSONObject()
                .put("type", "sync")
                .put("command", "tick")
                .put("seconds", pos / 1000.0)
                .put("paused", s.state != PlaybackState.STATE_PLAYING)
                .put("service", "netflix")
                .put("media_id", id)
        )
    }

    private fun alignIfDrift(seconds: Double, toleranceMs: Long, source: String, forceSeek: Boolean = false) {
        val targetMs = (seconds * 1000).toLong()
        val drift = kotlin.math.abs((estimatedPosition() ?: 0) - targetMs)
        if (drift > toleranceMs) syncTo(targetMs, source)
        else if (forceSeek) commandSeekMs(targetMs, source)
    }

    fun commandPause(source: String): Boolean {
        val c = controller ?: return false
        c.transportControls.pause()
        AppLog.i(TAG, "CMD pause source=$source")
        return true
    }

    fun commandPlay(source: String): Boolean {
        val c = controller ?: return false
        pendingPauseSeek?.let { pos ->
            pendingPauseSeek = null
            c.transportControls.seekTo(pos)
        }
        c.transportControls.play()
        AppLog.i(TAG, "CMD play source=$source")
        return true
    }

    fun commandSeekSeconds(seconds: Double, source: String): Boolean {
        return commandSeekMs((seconds * 1000).toLong(), source)
    }

    fun commandSeekMs(ms: Long, source: String): Boolean {
        val c = controller ?: return false
        val st = c.playbackState
        if (st?.state == PlaybackState.STATE_PAUSED) {
            pendingPauseSeek = ms
            AppLog.i(TAG, "CMD seek deferred (paused) to $ms")
            return true
        }
        c.transportControls.seekTo(ms)
        AppLog.i(TAG, "CMD seek to $ms source=$source")
        return true
    }

    private const val OVERSHOOT = 6_000L
    private const val PAUSE_BIAS = 280L

    fun syncTo(targetMs: Long, source: String, attempt: Int = 1): Boolean {
        val c = controller ?: return false
        val t0 = SystemClock.elapsedRealtime()
        fun room() = targetMs + (SystemClock.elapsedRealtime() - t0)
        val seekAt = room() + OVERSHOOT * attempt
        c.transportControls.seekTo(seekAt)
        var polls = 0
        fun awaitLanding() {
            val s = controller?.playbackState
            val landed = s != null && s.state == PlaybackState.STATE_PLAYING &&
                s.lastPositionUpdateTime > t0 && kotlin.math.abs(s.position - seekAt) < 8_000
            if (!landed && ++polls < 60) {
                main.postDelayed({ awaitLanding() }, 100)
                return
            }
            val ahead = (estimatedPosition() ?: 0) - room()
            if (ahead < -300 && attempt < 3) {
                syncTo(room(), source, attempt + 1)
                return
            }
            if (ahead > 150) {
                controller?.transportControls?.pause()
                main.postDelayed({ controller?.transportControls?.play() }, ahead + PAUSE_BIAS)
            }
        }
        main.postDelayed({ awaitLanding() }, 300)
        AppLog.i(TAG, "CMD syncto target=$targetMs source=$source")
        return true
    }
}