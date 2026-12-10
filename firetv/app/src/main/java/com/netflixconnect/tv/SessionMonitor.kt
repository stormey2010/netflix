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
        // Remember what we were watching across restarts/updates (for 8 h).
        if (launchedWatchId == null && System.currentTimeMillis() - Prefs.lastWatchAt < 8 * 3600_000L) {
            launchedWatchId = Prefs.lastWatchId
        }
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
        Prefs.lastWatchId = watchId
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
        if (lobbyActive) {
            if (lobbyReady && s?.state == PlaybackState.STATE_PLAYING) controller?.transportControls?.pause()
            return
        }
        if (kind == "seek" && now < expectSeekUntil) { expectSeekUntil = 0; return } // landing of a seek we were told to do
        if (now < suppressUntil) return
        if (!Prefs.syncEnabled) return
        if (kind == "state_change" && s?.state == predictedState && now - predictedAt < 3000) {
            predictedState = -1
            return
        }
        if (!isRealPlayback(s)) return
        val debounce = if (kind == "seek") 400L else 800L
        if (now - lastEmitAt < debounce && kind != "state_change") return
        lastEmitAt = now
        emitLocalSync(s, kind)
    }

    // ---- instant play/pause from the remote (KeyWatcher) ----
    private var predictedState = -1
    private var predictedAt = 0L

    /** Returns true to swallow the key. */
    fun onRemoteKey(keyCode: Int): Boolean {
        if (lobbyActive) return true // only the host starts playback
        if (TvOverlay.mode == TvOverlay.Mode.PAUSED) { resumeFromOverlay(); return true }
        val c = controller ?: return false
        if (c.packageName != NetflixLauncher.NETFLIX || launchedWatchId == null) return false
        val s = c.playbackState ?: return false
        if (!Prefs.syncEnabled || !isRealPlayback(s)) return false
        val now = SystemClock.elapsedRealtime()
        if (now < suppressUntil || now - launchAt < 15_000) return false
        val playing = s.state == PlaybackState.STATE_PLAYING
        val willPause = when (keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> if (playing) true else return false
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> if (!playing) false else return false
            else -> playing // PLAY_PAUSE toggles
        }
        predictedState = if (willPause) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING
        predictedAt = now
        lastEmitAt = now
        val pos = estimatedPosition() ?: s.position
        AppLog.d(TAG, "key ${if (willPause) "pause" else "play"} @ ${pos / 1000.0}")
        onLocalSync?.invoke(
            JSONObject()
                .put("type", "sync")
                .put("command", if (willPause) "pause" else "play")
                .put("seconds", pos / 1000.0)
                .put("paused", willPause)
                .put("service", "netflix")
                .put("media_id", launchedWatchId)
                .put("event_id", UUID.randomUUID().toString())
        )
        if (willPause) showPausedIfWatching(null, currentTitle, pos) { resumeFromOverlay() }
        else TvOverlay.hideIf(TvOverlay.Mode.PAUSED)
        return false
    }

    private fun isRealPlayback(s: PlaybackState?): Boolean {
        if (s == null) return false
        if (launchedWatchId != null && s.state == PlaybackState.STATE_PLAYING && s.position > 60_000) return true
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
        if (lobbyActive) return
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
        // Netflix's pause while scrubbing isn't a pause: the seek that follows is what counts.
        if (cmd == "pause" && SystemClock.elapsedRealtime() < scrubUntil) return
        if (cmd != "seek") AppLog.d(TAG, "emit $cmd @ ${"%.1f".format(seconds)}")
        if (cmd == "pause") showPausedIfWatching(null, currentTitle, (seconds * 1000).toLong()) { resumeFromOverlay() }
        if (cmd == "play") TvOverlay.hideIf(TvOverlay.Mode.PAUSED)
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
        if (cmd.startsWith("lobby_")) { onLobbyMessage(event); return }
        if (cmd == "host_left") { onHostLeft(event.optString("source_user").ifBlank { partnerName() }); return }
        when (cmd) {
            "tick" -> return
            "sync_pause" -> cmd = "pause"
            "sync_play" -> cmd = "play"
            "sync_seek", "sync_skip" -> cmd = "seek"
            "sync_tab_away" -> cmd = "pause"   // Chrome tab hidden -> pause here too
            "sync_tab_back" -> if (event.optBoolean("resume")) cmd = "play" else return
            "align", "sync_align" -> return // Chrome follows the TV, not the other way round
        }
        val seconds = event.optDouble("seconds", Double.NaN)
        // Play/pause apply to whatever is playing here, even a different service.
        // Opening titles is handled by followNav (when Chrome opens something).
        val sameTitle = event.optString("media_id").let { it.isBlank() || it == launchedWatchId }
        if (cmd == "seek" && !sameTitle) return
        val source = "remote"
        suppressEcho()
        // Chrome does the fine alignment (it can change speed; the TV can't).
        // The TV only jumps when the gap is big, e.g. Chrome resumed somewhere else.
        val by = event.optString("source_user").ifBlank { partnerName() }
        if (lobbyActive) {
            // Host pressed play in the browser instead of "Start": treat it as start from their spot.
            if (cmd == "play" && !seconds.isNaN()) startFromLobby(seconds, "host")
            return
        }
        when (cmd) {
            "pause" -> {
                commandPause(source)
                showPausedIfWatching(by, currentTitle, estimatedPosition()) { resumeFromOverlay() }
            }
            "play" -> {
                TvOverlay.hideIf(TvOverlay.Mode.PAUSED)
                commandPlay(source)
            }
            "seek" -> if (!seconds.isNaN()) {
                suppressEcho(2500)
                expectSeekUntil = SystemClock.elapsedRealtime() + 10_000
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
        if (event.optString("service") != "netflix" || mediaId.isBlank()) return
        // Already on it? Only if Netflix is actually showing that title right now.
        val st = controller?.takeIf { it.packageName == NetflixLauncher.NETFLIX }?.playbackState?.state
        val onIt = mediaId == launchedWatchId &&
            (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_BUFFERING)
        if (onIt) return
        AppLog.i(TAG, "Following partner to netflix:$mediaId")
        enterLobby(mediaId, null, null)
    }

    // ---- lobby: both sides load the title paused; the host picks where to start ----
    var lobbyActive = false; private set
    private var lobbyReady = false
    private var lobbyMedia: String? = null
    private var lobbyPoll: Runnable? = null
    var currentTitle: String? = null
    private var expectSeekUntil = 0L

    fun partnerName(): String = when (Prefs.userName) { "Parker" -> "Emily"; "Emily" -> "Parker"; else -> "your partner" }

    fun enterLobby(mediaId: String, title: String?, host: String?) {
        val ctx = appCtx ?: return
        if (!sessionOn) return
        if (!title.isNullOrBlank()) currentTitle = title
        val hostName = host?.takeIf { it.isNotBlank() } ?: partnerName()
        if (lobbyActive && lobbyMedia == mediaId) {
            TvOverlay.showWaiting(hostName, currentTitle) { closeLobbyFromTv() }
            if (lobbyReady) sendLobbyReady()
            return
        }
        if (lobbyMedia != mediaId && title.isNullOrBlank()) currentTitle = null
        val st = controller?.takeIf { it.packageName == NetflixLauncher.NETFLIX }?.playbackState?.state
        val onIt = mediaId == launchedWatchId &&
            (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_PAUSED || st == PlaybackState.STATE_BUFFERING)
        lobbyActive = true
        lobbyReady = false
        lobbyMedia = mediaId
        TvOverlay.showWaiting(hostName, currentTitle) { closeLobbyFromTv() }
        lobbyOpenedAt = SystemClock.elapsedRealtime()
        main.removeCallbacks(lobbyTimeout)
        main.postDelayed(lobbyTimeout, 15 * 60_000L)
        markLaunchedContent(mediaId)
        if (!onIt) NetflixLauncher.launchWatch(ctx, JSONObject().put("service", "netflix").put("watch_id", mediaId))
        AppLog.i(TAG, "Lobby for netflix:$mediaId (already open: $onIt)")

        // Wait until Netflix is actually on the title, then hold it paused there.
        val started = SystemClock.elapsedRealtime()
        val minWait = if (onIt) 0L else 12_000L
        var sawPlaying = onIt
        lobbyPoll?.let { main.removeCallbacks(it) }
        lobbyPoll = object : Runnable {
            override fun run() {
                if (!lobbyActive || lobbyMedia != mediaId) return
                val c = controller
                val s = c?.playbackState
                val waited = SystemClock.elapsedRealtime() - started
                if (c?.packageName == NetflixLauncher.NETFLIX && s != null && waited >= minWait) {
                    if (s.state == PlaybackState.STATE_PLAYING) {
                        sawPlaying = true
                        suppressEcho(1500)
                        c.transportControls.pause()
                    } else if (s.state == PlaybackState.STATE_PAUSED && sawPlaying) {
                        lobbyReady = true
                        sendLobbyReady()
                        return
                    }
                }
                if (waited > 180_000 && !lobbyReady) { AppLog.w(TAG, "Lobby: Netflix never got ready"); closeLobbyFromTv(); return }
                main.postDelayed(this, 400)
            }
        }
        main.postDelayed(lobbyPoll!!, 300)
    }

    private fun sendLobbyReady() {
        val pos = controller?.playbackState?.position ?: return
        AppLog.i(TAG, "Lobby ready at ${pos / 1000}s")
        onLocalSync?.invoke(
            JSONObject().put("type", "sync").put("command", "lobby_ready")
                .put("seconds", pos / 1000.0).put("paused", true)
                .put("service", "netflix").put("media_id", lobbyMedia)
                .put("event_id", UUID.randomUUID().toString())
        )
    }

    private fun onLobbyMessage(event: JSONObject) {
        when (event.optString("command")) {
            "lobby_open" -> {
                val id = event.optString("media_id")
                if (id.isNotBlank()) enterLobby(id, event.optString("title").takeIf { it.isNotBlank() }, event.optString("source_user"))
            }
            "lobby_start" -> startFromLobby(event.optDouble("seconds", Double.NaN), event.optString("choice"))
            "lobby_cancel" -> { exitLobby(); TvOverlay.hideIf(TvOverlay.Mode.PAUSED) }
        }
    }

    private fun startFromLobby(seconds: Double, choice: String) {
        if (!lobbyActive) return
        exitLobby()
        // Allow emits/ticks right away (we're past the launch).
        launchAt = SystemClock.elapsedRealtime() - 20_000
        suppressEcho(2500)
        if (choice == "host" && !seconds.isNaN()) {
            expectSeekUntil = SystemClock.elapsedRealtime() + 10_000
            commandSeekMs((seconds * 1000).toLong() + SEEK_LEAD_MS, "lobby")
        }
        commandPlay("lobby")
        AppLog.i(TAG, "Lobby start: choice=$choice at ${seconds}s")
    }

    private var lobbyOpenedAt = 0L
    private val lobbyTimeout = Runnable { if (lobbyActive) { AppLog.i(TAG, "Lobby timed out"); closeLobbyFromTv() } }

    /** TV side closed the waiting screen (Close/Back, left Netflix, timeout): tell the host too. */
    fun closeLobbyFromTv() {
        if (!lobbyActive) return
        AppLog.i(TAG, "Lobby closed on TV")
        val id = lobbyMedia
        exitLobby()
        onLocalSync?.invoke(
            JSONObject().put("type", "sync").put("command", "lobby_cancel")
                .put("seconds", (estimatedPosition() ?: 0L) / 1000.0)
                .put("service", "netflix").apply { id?.let { put("media_id", it) } }
                .put("event_id", UUID.randomUUID().toString())
        )
    }

    /** Foreground app changed (from KeyWatcher). Leaving Netflix ends any waiting/pause screen. */
    @Volatile private var fgPkg: String? = null

    fun onForegroundApp(pkg: String?) {
        if (pkg == null || pkg == appCtx?.packageName) return
        val p = pkg.lowercase()
        if (p == "android" || "systemui" in p || "ime" in p || "keyboard" in p || "notification" in p || "volume" in p) return
        fgPkg = pkg
        if (pkg == NetflixLauncher.NETFLIX) return
        if (lobbyActive) { AppLog.i(TAG, "Left Netflix ($pkg) -> closing lobby"); closeLobbyFromTv() }
        if (TvOverlay.mode == TvOverlay.Mode.PAUSED) TvOverlay.hide()
    }

    /** True only while we're connected to the partner (invite accepted, not disconnected). */
    @Volatile var sessionOn = false
        private set

    fun setSession(on: Boolean) {
        if (sessionOn == on) return
        sessionOn = on
        AppLog.i(TAG, "Session ${if (on) "connected" else "disconnected"}")
        if (!on) {
            if (lobbyActive) exitLobby()
            TvOverlay.hide()
        }
    }

    /** Host went back to browsing: pause here and say so. */
    private fun onHostLeft(by: String) {
        if (!sessionOn) return
        AppLog.i(TAG, "Host left the title")
        if (lobbyActive) exitLobby()
        val c = controller
        if (c?.packageName == NetflixLauncher.NETFLIX && c.playbackState?.state == PlaybackState.STATE_PLAYING) {
            suppressEcho(2000)
            commandPause("host_left")
        }
        val fg = fgPkg
        if (fg != null && fg != NetflixLauncher.NETFLIX) return
        TvOverlay.showNotice("$by went back to browse", "Paused until they pick something to watch", "OK")
    }

    /** Only show the pause screen while Netflix is actually on screen. */
    private fun showPausedIfWatching(by: String?, title: String?, pos: Long?, onResume: () -> Unit) {
        if (!sessionOn) return
        val fg = fgPkg
        if (fg != null && fg != NetflixLauncher.NETFLIX) return
        if (controller?.packageName != NetflixLauncher.NETFLIX || launchedWatchId == null) return
        TvOverlay.showPaused(by, title, pos, onResume)
    }

    /** Fast-forward/rewind/◀▶: Netflix pauses while scrubbing; that's not a real pause. */
    @Volatile private var scrubUntil = 0L

    fun onSeekKey() {
        val c = controller
        if (c?.packageName != NetflixLauncher.NETFLIX || launchedWatchId == null) return
        val now = SystemClock.elapsedRealtime()
        val newScrub = now >= scrubUntil
        scrubUntil = now + 4000
        TvOverlay.hideIf(TvOverlay.Mode.PAUSED)
        // Partner waits on a "skipping around" screen and jumps here when we're done.
        if (newScrub && sessionOn && !lobbyActive) {
            onLocalSync?.invoke(
                JSONObject().put("type", "sync").put("command", "scrub")
                    .put("seconds", (estimatedPosition() ?: 0L) / 1000.0).put("paused", true)
                    .put("service", "netflix").put("media_id", launchedWatchId)
                    .put("event_id", UUID.randomUUID().toString())
            )
        }
    }

    /** Back on the remote: closes our screens instead of reaching Netflix underneath. */
    fun onBackKey(): Boolean {
        if (lobbyActive) { closeLobbyFromTv(); return true }
        if (TvOverlay.mode == TvOverlay.Mode.PAUSED) { TvOverlay.hide(); return true }
        return false
    }

    private fun exitLobby() {
        main.removeCallbacks(lobbyTimeout)
        lobbyActive = false
        lobbyReady = false
        lobbyPoll?.let { main.removeCallbacks(it) }
        TvOverlay.hideIf(TvOverlay.Mode.WAITING)
    }

    /** Resume button on the pause screen (or ⏯ while it's showing). */
    fun resumeFromOverlay() {
        val now = SystemClock.elapsedRealtime()
        predictedState = PlaybackState.STATE_PLAYING
        predictedAt = now
        lastEmitAt = now
        TvOverlay.hideIf(TvOverlay.Mode.PAUSED)
        val pos = estimatedPosition() ?: 0L
        onLocalSync?.invoke(
            JSONObject().put("type", "sync").put("command", "play")
                .put("seconds", pos / 1000.0).put("paused", false)
                .put("service", "netflix").apply { launchedWatchId?.let { put("media_id", it) } }
                .put("event_id", UUID.randomUUID().toString())
        )
        commandPlay("overlay")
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
        if (lobbyActive || now < suppressUntil || now - launchAt < 6_000) return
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