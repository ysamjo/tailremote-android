package de.tailremote.app

import android.webkit.CookieManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * Signaling-Client für den TailRemote-Host (siehe web/api.js + session.js im
 * Upstream-Repo). Alle Aufrufe sind JSON über HTTPS; Cookies (Auth-Token im
 * Direct-Modus) kommen vom systemweiten CookieManager.
 */
class TailRemoteApi(baseUrl: String) {
    private val normalizedBase = baseUrl.trim().trimEnd('/')
    private val origin: String = runCatching {
        val u = URI(normalizedBase)
        val host = u.host
        if (!u.scheme.isNullOrBlank() && !host.isNullOrBlank()) {
            if (u.port > 0) "${u.scheme}://$host:${u.port}" else "${u.scheme}://$host"
        } else {
            normalizedBase
        }
    }.getOrDefault(normalizedBase)

    data class Display(
        val id: String,
        val width: Int,
        val height: Int,
        val primary: Boolean,
    )

    data class Status(
        val name: String,
        val platform: String,
        val codecs: List<String>,
        val displays: List<Display>,
        val lastSessionError: String? = null,
        val sessionIds: Set<String> = emptySet(),
        val hasSessionsField: Boolean = false,
    )

    data class OfferAnswer(val sessionId: String, val sdp: String)

    private fun join(path: String) =
        if (path.startsWith("/")) normalizedBase + path else "$normalizedBase/$path"

    private fun request(path: String, method: String, body: JSONObject?): String {
        val url = URL(join(path))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8000
            readTimeout = 15000
            if (body != null) {
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
            }
            val cookie = CookieManager.getInstance().getCookie(normalizedBase)
            if (!cookie.isNullOrBlank()) setRequestProperty("Cookie", cookie)
            // Der Host prüft bei Nicht-GET den Origin gegen die Serve-URL
            setRequestProperty("Origin", origin)
        }
        body?.let { conn.outputStream.use { it.write(body.toString().toByteArray()) } }
        val code = conn.responseCode
        val setCookie = conn.getHeaderField("Set-Cookie")
        if (setCookie != null) {
            CookieManager.getInstance().setCookie(normalizedBase, setCookie)
        }
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            val err = runCatching { JSONObject(text).optString("error").takeIf { it.isNotBlank() } }.getOrNull()
            throw ApiException(code, err ?: "HTTP $code")
        }
        return text
    }

    fun status(): Status {
        val root = JSONObject(request("/api/status", "GET", null))
        val displays = mutableListOf<Display>()
        val arr = root.optJSONArray("displays") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val d = arr.getJSONObject(i)
            displays.add(
                Display(
                    id = d.optString("id", i.toString()),
                    width = d.optInt("width", d.optInt("pixelWidth", 1920)),
                    height = d.optInt("height", d.optInt("pixelHeight", 1080)),
                    primary = d.optBoolean("primary", i == 0),
                )
            )
        }
        val host = root.optJSONObject("host") ?: root
        val codecs = mutableListOf<String>()
        val codecArr = host.optJSONArray("codecs")
        if (codecArr != null) for (i in 0 until codecArr.length()) codecs.add(codecArr.getString(i))
        val lastSessionError = if (root.isNull("lastSessionError")) {
            null
        } else {
            root.optString("lastSessionError").takeIf { it.isNotBlank() }
        }
        val sessionIds = mutableSetOf<String>()
        val sessArr = root.optJSONArray("sessions")
        if (sessArr != null) {
            for (i in 0 until sessArr.length()) {
                val sid = sessArr.optJSONObject(i)?.optString("id")
                if (!sid.isNullOrBlank()) sessionIds.add(sid)
            }
        }
        return Status(
            name = host.optString("name", host.optString("hostname", "Mac")),
            platform = host.optString("platform", "macos"),
            codecs = codecs,
            displays = displays.ifEmpty { listOf(Display("0", 1920, 1080, true)) },
            lastSessionError = lastSessionError,
            sessionIds = sessionIds,
            hasSessionsField = sessArr != null,
        )
    }

    /** POST /api/offer -> { sessionID, sdp } */
    fun offer(offerSdp: String, displayId: String): OfferAnswer {
        val body = JSONObject()
            .put("sdp", offerSdp)
            .put("displayID", displayId)
            .put("fps", 60)
            .put("audio", true)
            .put("showCursor", false)
            .put("clientId", clientId())
            .put("preferredCodec", "H264")
        val answer = JSONObject(request("/api/offer", "POST", body))
        return OfferAnswer(answer.optString("sessionID"), answer.optString("sdp"))
    }

    fun auth(token: String) {
        val body = JSONObject().put("token", token)
        request("/api/auth", "POST", body)
    }

    fun deleteSession(sessionId: String) {
        runCatching { request("/api/sessions/" + URLEncoder.encode(sessionId, "UTF-8"), "DELETE", null) }
    }

    private fun clientId(): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder()
        repeat(32) { sb.append(hex[(Math.random() * 16).toInt()]) }
        return sb.toString()
    }

    class ApiException(val status: Int, message: String) : Exception(message)
}
