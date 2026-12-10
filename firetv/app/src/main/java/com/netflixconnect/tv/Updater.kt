package com.netflixconnect.tv

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Over-the-air updates from the Netflix Connect server (/app/latest, /app/apk). */
object Updater {
    data class Release(val versionCode: Int, val versionName: String, val sha256: String, val notes: String)

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    /** Returns a newer release, or null if up to date. Throws on network errors. */
    fun check(): Release? {
        val token = Prefs.token ?: return null
        val req = Request.Builder().url("${Prefs.serverUrl.trimEnd('/')}/app/latest")
            .header("Authorization", "Bearer $token").get().build()
        ApiClient.http.newCall(req).execute().use { r ->
            if (r.code == 404) return null
            if (!r.isSuccessful) throw ApiException(r.code, "")
            val j = JSONObject(r.body!!.string())
            val rel = Release(j.getInt("version_code"), j.optString("version_name"), j.getString("sha256"), j.optString("notes"))
            return if (rel.versionCode > BuildConfig.VERSION_CODE) rel else null
        }
    }

    /** Download, verify SHA-256, then hand to the system installer (shows one "Install" prompt). */
    fun downloadAndInstall(ctx: Context, rel: Release, progress: (String) -> Unit) {
        val token = Prefs.token ?: throw IllegalStateException("Not signed in")
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "update.apk")
        progress("Downloading…")
        val req = Request.Builder().url("${Prefs.serverUrl.trimEnd('/')}/app/apk")
            .header("Authorization", "Bearer $token").get().build()
        val md = MessageDigest.getInstance("SHA-256")
        ApiClient.http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "")
            r.body!!.byteStream().use { input ->
                apk.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        md.update(buf, 0, n); out.write(buf, 0, n)
                    }
                }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(rel.sha256, ignoreCase = true)) {
            apk.delete()
            throw SecurityException("Update failed verification (checksum mismatch)")
        }
        progress("Installing…")
        AppLog.i("update", "Installing v${rel.versionName} (${rel.versionCode})")
        AppLog.flushNow()
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(ctx.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallResultReceiver::class.java), flags)
            s.commit(pi.intentSender)
        }
    }
}
