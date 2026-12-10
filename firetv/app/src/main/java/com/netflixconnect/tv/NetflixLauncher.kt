package com.netflixconnect.tv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

object NetflixLauncher {
    private const val TAG = "NCTv"
    const val NETFLIX = "com.netflix.ninja"
    private val main = Handler(Looper.getMainLooper())

    /** Proven FTV SDK deeplink shape; only `m` and `movieId` are swapped per watch_id. */
    fun netflixDeeplinkUrl(watchId: String): String {
        val expireAt = System.currentTimeMillis() / 1000 + 86400 * 365
        val rrid = UUID.randomUUID().toString()
        val partnerPayload =
            "groupIndex%3D0%26tileIndex%3D0%26action%3Dmdp%26category%3DContinueWatching%26partnerId%3Damazon-e045ea9c%26partnerVdid%3DBQFmAAEBEAoqp-1WDMUVsJEXpvXh19xgMg-5gKK2xVmcSDQVx4rba6Pj0VsfKLtjMkl82KpCi_SDdwcWB2hJF1kjz1p4pR1nwubjDthpjLvu-0uC3XRPKcUn9-JCV67aJc_xrXPKCQQ1trPFFlyTTvDdJq2Txnfo%26rrid%3D$rrid"
        val payload = buildString {
            append("expireAt=$expireAt")
            append("&iid=736ab158")
            append("&m=$watchId")
            append("&source_type=27")
            append("&source_type_payload=$partnerPayload")
            append("&movieId=$watchId")
            append("&trackId=286442260")
        }
        return "https://www.netflix.com/deeplink?payload=" + URLEncoder.encode(payload, Charsets.UTF_8.name())
    }

    fun launchWatch(ctx: Context, watch: JSONObject, onReadySeek: (() -> Unit)? = null) {
        val service = watch.optString("service", "")
        when (service) {
            "netflix" -> {
                val id = watch.optString("watch_id").ifEmpty { watch.optString("media_id") }
                if (id.isNullOrBlank()) {
                    openUrl(ctx, watch.optString("url"))
                    return
                }
                SessionMonitor.markLaunchedContent(id)
                launchNetflixEpisode(ctx, id) {
                    val posS = watch.optDouble("position_s", Double.NaN)
                    if (!posS.isNaN() && posS > 0) {
                        waitForPlaying { SessionMonitor.commandSeekSeconds(posS, "launch") }
                    }
                    onReadySeek?.invoke()
                }
            }
            else -> openUrl(ctx, watch.optString("url"))
        }
    }

    private fun launchNetflixEpisode(ctx: Context, watchId: String, after: () -> Unit) {
        val pm = ctx.packageManager
        val netflixRunning = runCatching { pm.getPackageInfo(NETFLIX, 0) }.isSuccess &&
            ctx.getSystemService(android.app.ActivityManager::class.java)
                ?.runningAppProcesses?.any { it.processName == NETFLIX } == true
        fun sendLink() {
            val uri = Uri.parse(netflixDeeplinkUrl(watchId))
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(NETFLIX)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            main.postDelayed({ after() }, 3000)
        }
        if (netflixRunning) {
            sendLink()
        } else {
            val launch = pm.getLaunchIntentForPackage(NETFLIX)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (launch != null) ctx.startActivity(launch)
            else AppLog.w(TAG, "Netflix not installed")
            main.postDelayed({ sendLink() }, 8000)
        }
    }

    private fun openUrl(ctx: Context, url: String?) {
        if (url.isNullOrBlank()) return
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun waitForPlaying(tries: Int = 0, block: () -> Unit) {
        if (SessionMonitor.isPlayingReal()) {
            block()
            return
        }
        if (tries > 40) return
        main.postDelayed({ waitForPlaying(tries + 1, block) }, 500)
    }
}