package com.netflixconnect.tv

import android.os.Build
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object ApiClient {
    val json = "application/json; charset=utf-8".toMediaType()
    val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    private fun base(): String {
        val u = Prefs.serverUrl
        require(u.startsWith("https://")) { "Server URL must use HTTPS" }
        return u.trimEnd('/')
    }

    private fun auth(token: String) = "Bearer $token"

    fun pairStart(name: String): JSONObject {
        val body = JSONObject().put("kind", "tv").put("name", name.take(60)).toString()
        return post("/pair/start", body, null)
    }

    fun pairPassword(user: String, password: String, name: String): JSONObject {
        val body = JSONObject().put("kind", "tv").put("user", user).put("password", password)
            .put("name", name.take(60)).toString()
        return post("/pair/password", body, null)
    }

    fun publicBase(): String = base()

    fun pairPoll(pairId: String, pollSecret: String): JSONObject {
        val body = JSONObject().put("pair_id", pairId).put("poll_secret", pollSecret).toString()
        return post("/pair/poll", body, null)
    }

    fun devicesMe(token: String): JSONObject {
        return get("/devices/me", token)
    }

    fun deleteDevice(token: String, deviceId: String) {
        val req = Request.Builder()
            .url("${base()}/devices/$deviceId")
            .delete()
            .header("Authorization", auth(token))
            .build()
        http.newCall(req).execute().use { it.body?.close() }
    }

    fun inviteAccept(token: String): JSONObject {
        return post("/invite/accept", "{}", token)
    }

    fun inviteStatus(token: String): JSONObject = get("/invite/status", token)

    fun inviteReject(token: String): JSONObject {
        return post("/invite/reject", "{}", token)
    }

    private fun get(path: String, token: String): JSONObject {
        val req = Request.Builder().url("${base()}$path").header("Authorization", auth(token)).get().build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string() ?: "{}"
            if (r.code == 401) throw UnauthorizedException()
            if (!r.isSuccessful) throw ApiException(r.code, text)
            return JSONObject(text)
        }
    }

    private fun post(path: String, body: String, token: String?): JSONObject {
        val b = Request.Builder().url("${base()}$path").post(body.toRequestBody(json))
        token?.let { b.header("Authorization", auth(it)) }
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string() ?: "{}"
            if (r.code == 401 && token != null) throw UnauthorizedException()
            if (r.code == 404 && path == "/pair/poll") return JSONObject(text.ifEmpty { "{\"status\":\"expired\"}" })
            if (!r.isSuccessful) throw ApiException(r.code, text)
            return JSONObject(text)
        }
    }

    fun defaultDeviceName(): String =
        "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Fire TV" }
}

class ApiException(val code: Int, val body: String) : Exception("HTTP $code")
class UnauthorizedException : Exception("unauthorized")