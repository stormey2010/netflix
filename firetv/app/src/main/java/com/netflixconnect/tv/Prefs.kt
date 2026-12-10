package com.netflixconnect.tv

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object Prefs {
    private const val SECURE = "nc_secure"
    private const val PLAIN = "nc_settings"
    private lateinit var secure: SharedPreferences
    private lateinit var plain: SharedPreferences

    const val DEFAULT_SERVER = "https://netflix-api.faredrop.xyz"

    fun init(ctx: Context) {
        val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        secure = EncryptedSharedPreferences.create(
            ctx, SECURE, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        plain = ctx.getSharedPreferences(PLAIN, Context.MODE_PRIVATE)
    }

    var token: String?
        get() = secure.getString("token", null)
        set(v) = secure.edit().putString("token", v).apply().let { }

    var pairId: String?
        get() = secure.getString("pair_id", null)
        set(v) = secure.edit().putString("pair_id", v).apply().let { }

    var pollSecret: String?
        get() = secure.getString("poll_secret", null)
        set(v) = secure.edit().putString("poll_secret", v).apply().let { }

    fun wipePairingSecrets() {
        secure.edit().remove("pair_id").remove("poll_secret").apply()
    }

    fun wipeAll() {
        secure.edit().clear().apply()
        plain.edit().clear().apply()
    }

    var serverUrl: String
        get() = plain.getString("server_url", DEFAULT_SERVER) ?: DEFAULT_SERVER
        set(v) = plain.edit().putString("server_url", v.trimEnd('/')).apply().let { }

    /** Title the TV last opened for the session (survives app restarts/updates). */
    var lastWatchId: String?
        get() = plain.getString("last_watch_id", null)
        set(v) = plain.edit().putString("last_watch_id", v).putLong("last_watch_at", System.currentTimeMillis()).apply().let { }
    val lastWatchAt: Long get() = plain.getLong("last_watch_at", 0L)

    var deviceId: String?
        get() = plain.getString("device_id", null)
        set(v) = plain.edit().putString("device_id", v).apply().let { }

    var userName: String?
        get() = plain.getString("user_name", null)
        set(v) = plain.edit().putString("user_name", v).apply().let { }

    var deviceName: String?
        get() = plain.getString("device_name", null)
        set(v) = plain.edit().putString("device_name", v).apply().let { }

    var autoAcceptInvites: Boolean
        get() = plain.getBoolean("auto_accept", false)
        set(v) = plain.edit().putBoolean("auto_accept", v).apply().let { }

    var syncEnabled: Boolean
        get() = plain.getBoolean("sync_enabled", true)
        set(v) = plain.edit().putBoolean("sync_enabled", v).apply().let { }

    var showInvitePopups: Boolean
        get() = plain.getBoolean("invite_popups", true)
        set(v) = plain.edit().putBoolean("invite_popups", v).apply().let { }

    var driftToleranceS: Float
        get() = plain.getFloat("drift_tolerance_s", 1f)
        set(v) = plain.edit().putFloat("drift_tolerance_s", v).apply().let { }

    fun isPaired(): Boolean = !token.isNullOrBlank()
}