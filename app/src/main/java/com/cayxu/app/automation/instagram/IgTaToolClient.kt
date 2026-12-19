package com.cayxu.app.automation.instagram

import android.util.Base64
import okhttp3.*
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Module tương tác Instagram sử dụng 100% Mobile App API (i.instagram.com/api/v1/)
 * Tự động chuyển đổi Cookie (ds_user_id + sessionid) sang Authorization: Bearer IGT:2:...
 */
object IgTaToolClient {
    private const val APP_USER_AGENT =
        "Instagram 459.0.0.47.68 Android (28/9; 420dpi; 1080x1920; samsung; SM-J730G; j7y17lte; samsungexynos7870; vi_VN; 1138961526)"
    private const val IG_APP_ID = "567310203415052"

    fun buildClient(proxyStr: String?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(true)

        if (!proxyStr.isNullOrBlank()) {
            val clean = proxyStr.trim().removePrefix("http://").removePrefix("https://")
            try {
                if (clean.contains("@")) {
                    val atParts = clean.split("@", limit = 2)
                    val auth = atParts[0].split(":", limit = 2)
                    val hostPort = atParts[1].split(":", limit = 2)
                    val host = hostPort[0].trim()
                    val port = hostPort.getOrNull(1)?.toIntOrNull() ?: 8080
                    builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port)))
                    if (auth.size >= 2) {
                        builder.proxyAuthenticator { _, response ->
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic(auth[0].trim(), auth[1].trim()))
                                .build()
                        }
                    }
                } else {
                    val p = clean.split(":")
                    if (p.size >= 2) {
                        val host = p[0].trim()
                        val port = p[1].trim().toIntOrNull() ?: 8080
                        builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port)))
                        if (p.size >= 4) {
                            builder.proxyAuthenticator { _, response ->
                                response.request.newBuilder()
                                    .header("Proxy-Authorization", Credentials.basic(p[2].trim(), p[3].trim()))
                                    .build()
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return builder.build()
    }

    /**
     * Đổi Cookie hoặc Token bất kỳ sang (Bearer IGT:2:..., uid)
     */
    fun cookieToBearerToken(rawInput: String): Pair<String, String> {
        val s = rawInput.trim().removeSurrounding("\"").removeSurrounding("'")
        if (s.startsWith("Bearer IGT:2:")) {
            val m = Pattern.compile("^(Bearer IGT:2:[A-Za-z0-9+/_-]+={0,2})").matcher(s)
            val tok = if (m.find()) m.group(1) ?: s else s
            val b64 = tok.removePrefix("Bearer IGT:2:")
            var uid = ""
            try {
                val decoded = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                uid = JSONObject(decoded).optString("ds_user_id", "")
            } catch (_: Exception) {}
            return tok to uid
        }

        val cleaned = if (s.lowercase().startsWith("cookie:")) s.substring(7).trim() else s
        var uid = ""
        var sid = ""
        for (kv in cleaned.split(";")) {
            val eqIdx = kv.indexOf('=')
            if (eqIdx <= 0) continue
            val k = kv.substring(0, eqIdx).trim()
            val v = kv.substring(eqIdx + 1).trim()
            if (k == "ds_user_id" && v.isNotBlank()) uid = v
            else if (k == "sessionid" && v.isNotBlank()) sid = v
        }
        if (uid.isBlank() && sid.isNotBlank()) {
            val potential = sid.substringBefore("%3A").substringBefore(":")
            if (potential.isNotBlank() && potential.all { it.isDigit() }) {
                uid = potential
            }
        }
        if (uid.isBlank() || sid.isBlank()) return "" to uid

        val payload = JSONObject().apply {
            put("ds_user_id", uid)
            put("sessionid", sid)
        }.toString()
        val encoded = Base64.encodeToString(payload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "Bearer IGT:2:$encoded" to uid
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun uuidFromHex32(hex32: String): String {
        return "${hex32.substring(0, 8)}-${hex32.substring(8, 12)}-${hex32.substring(12, 16)}-${hex32.substring(16, 20)}-${hex32.substring(20, 32)}"
    }

    private fun deterministicUuid(seed: String): String {
        return uuidFromHex32(sha256Hex(seed.ifBlank { "default" }).substring(0, 32))
    }

    private fun getAppHeaders(bearerToken: String, uid: String): Headers {
        val seed = sha256Hex(uid.ifBlank { "default" })
        val deviceId = uuidFromHex32(seed.substring(0, 32))
        val familyDeviceId = uuidFromHex32(seed.substring(32, 64))
        val pigeonSessionId = "UFS-${uuidFromHex32(seed.substring(16, 48))}-0"
        return Headers.Builder()
            .add("Authorization", bearerToken)
            .add("User-Agent", APP_USER_AGENT)
            .add("Accept", "*/*")
            .add("Accept-Language", "vi-VN, en-US")
            .add("X-IG-App-Locale", "vi_VN")
            .add("X-IG-Device-Locale", "vi_VN")
            .add("X-IG-Mapped-Locale", "vi_VN")
            .add("X-IG-Connection-Type", "WIFI")
            .add("X-IG-Capabilities", "3brTv10=")
            .add("X-IG-Device-ID", deviceId)
            .add("X-IG-Family-Device-ID", familyDeviceId)
            .add("X-IG-Android-ID", "android-${seed.take(16)}")
            .add("X-Pigeon-Session-Id", pigeonSessionId)
            .add("X-IG-WWW-Claim", "0")
            .add("X-FB-HTTP-Engine", "Liger")
            .add("X-FB-Client-IP", "True")
            .add("X-FB-Server-Cluster", "True")
            .add("Connection", "close")
            .build()
    }

    fun getIgHeaders(cookie: String, csrftoken: String, lsd: String = "", referer: String = "https://www.instagram.com/"): Headers {
        val (tok, uid) = cookieToBearerToken(cookie)
        return if (tok.isNotBlank()) getAppHeaders(tok, uid) else Headers.Builder().add("User-Agent", APP_USER_AGENT).build()
    }

    data class IgCookieInfo(
        val isLive: Boolean,
        val username: String = "",
        val userId: String = "",
        val errorMessage: String? = null
    )

    // ================= 1. CHECK LIVE BẰNG MOBILE APP API =================
    fun checkCookieIg(client: OkHttpClient, cookie: String): IgCookieInfo {
        val (bearerToken, parsedUid) = cookieToBearerToken(cookie)
        if (bearerToken.isBlank()) {
            return IgCookieInfo(isLive = false, userId = parsedUid, errorMessage = "Thiếu sessionid hoặc ds_user_id hợp lệ")
        }

        val req = Request.Builder()
            .url("https://i.instagram.com/api/v1/accounts/current_user/?edit=true")
            .headers(getAppHeaders(bearerToken, parsedUid))
            .get()
            .build()

        try {
            client.newCall(req).execute().use { res ->
                val body = res.body?.string() ?: ""
                val json = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                val user = json.optJSONObject("user")
                if (res.code == 200 && user != null) {
                    val username = user.optString("username", "")
                    val uid = user.optString("pk", "").ifBlank {
                        user.optString("id", "").ifBlank { parsedUid }
                    }
                    if (username.isNotBlank()) {
                        return IgCookieInfo(isLive = true, username = username, userId = uid)
                    }
                }
                val msg = json.optString("message", "")
                if (body.contains("challenge_required") || body.contains("checkpoint_required") || msg.contains("checkpoint")) {
                    return IgCookieInfo(isLive = false, userId = parsedUid, errorMessage = "Tài khoản dính Checkpoint Instagram")
                }
                if (body.contains("login_required") || msg.contains("login_required")) {
                    return IgCookieInfo(isLive = false, userId = parsedUid, errorMessage = "Token/Cookie DIE (login_required)")
                }
                val errMsg = if (msg.isNotBlank()) msg else "HTTP ${res.code}: Token/Cookie không hợp lệ"
                return IgCookieInfo(isLive = false, userId = parsedUid, errorMessage = errMsg)
            }
        } catch (e: Exception) {
            return IgCookieInfo(isLive = false, userId = parsedUid, errorMessage = e.message ?: "Lỗi kết nối Mobile App API")
        }
    }

    data class IgPageTokens(val dtsg: String, val lsd: String, val jazoest: String)

    fun extractPageTokens(
        client: OkHttpClient,
        cookie: String,
        targetUrl: String = "https://www.instagram.com/",
        cachedDtsg: String? = null,
        cachedLsd: String? = null
    ): IgPageTokens {
        return IgPageTokens(cachedDtsg.orEmpty(), cachedLsd.orEmpty(), "26328")
    }

    // ================= 2. FOLLOW BẰNG MOBILE APP API =================
    fun follow(
        client: OkHttpClient,
        cookie: String = "",
        targetId: String,
        profileUrl: String = "",
        cachedDtsg: String? = null,
        cachedLsd: String? = null,
        userId: String? = null,
        rawCookie: String = cookie
    ): String {
        if (targetId.isBlank()) return "{\"status\": \"error\", \"message\": \"Lỗi Target ID\"}"
        val effective = if (rawCookie.isNotBlank()) rawCookie else cookie
        val (bearerToken, parsedUid) = cookieToBearerToken(effective)
        if (bearerToken.isBlank()) return "{\"status\": \"error\", \"message\": \"Thiếu Token hợp lệ\"}"
        val uid = userId?.takeIf { it.isNotBlank() && it != "0" } ?: parsedUid
        val uuid = deterministicUuid(uid)

        val formBody = FormBody.Builder()
            .add("user_id", targetId)
            .add("_uid", uid)
            .add("_uuid", uuid)
            .add("radio_type", "wifi-none")
            .build()

        val req = Request.Builder()
            .url("https://i.instagram.com/api/v1/friendships/create/$targetId/")
            .headers(getAppHeaders(bearerToken, uid))
            .post(formBody)
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                res.body?.string()?.trim().orEmpty().ifBlank { "{\"status\": \"error\", \"message\": \"HTTP ${res.code}\"}" }
            }
        } catch (e: Exception) {
            "{\"status\": \"error\", \"message\": \"${e.message}\"}"
        }
    }

    // ================= 3. TYM / LIKE BẰNG MOBILE APP API =================
    fun tym(
        client: OkHttpClient,
        cookie: String = "",
        mediaId: String,
        linkJob: String = "",
        cachedDtsg: String? = null,
        cachedLsd: String? = null,
        userId: String? = null,
        rawCookie: String = cookie
    ): String {
        if (mediaId.isBlank()) return "{\"status\": \"error\", \"message\": \"Lỗi Media ID\"}"
        val effective = if (rawCookie.isNotBlank()) rawCookie else cookie
        val (bearerToken, parsedUid) = cookieToBearerToken(effective)
        if (bearerToken.isBlank()) return "{\"status\": \"error\", \"message\": \"Thiếu Token hợp lệ\"}"
        val uid = userId?.takeIf { it.isNotBlank() && it != "0" } ?: parsedUid
        val uuid = deterministicUuid(uid)

        val formBody = FormBody.Builder()
            .add("media_id", mediaId)
            .add("_uid", uid)
            .add("_uuid", uuid)
            .add("module_name", "feed_timeline")
            .add("d", "0")
            .build()

        val req = Request.Builder()
            .url("https://i.instagram.com/api/v1/media/$mediaId/like/")
            .headers(getAppHeaders(bearerToken, uid))
            .post(formBody)
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                res.body?.string()?.trim().orEmpty().ifBlank { "{\"status\": \"error\", \"message\": \"HTTP ${res.code}\"}" }
            }
        } catch (e: Exception) {
            "{\"status\": \"error\", \"message\": \"${e.message}\"}"
        }
    }

    // ================= 4. COMMENT BẰNG MOBILE APP API =================
    fun cmt(
        client: OkHttpClient,
        cookie: String = "",
        mediaId: String,
        text: String,
        linkJob: String = "",
        cachedDtsg: String? = null,
        cachedLsd: String? = null,
        userId: String? = null,
        rawCookie: String = cookie
    ): String {
        if (mediaId.isBlank()) return "{\"status\": \"error\", \"message\": \"Lỗi Media ID\"}"
        val effective = if (rawCookie.isNotBlank()) rawCookie else cookie
        val (bearerToken, parsedUid) = cookieToBearerToken(effective)
        if (bearerToken.isBlank()) return "{\"status\": \"error\", \"message\": \"Thiếu Token hợp lệ\"}"
        val uid = userId?.takeIf { it.isNotBlank() && it != "0" } ?: parsedUid
        val uuid = deterministicUuid(uid)

        val formBody = FormBody.Builder()
            .add("comment_text", text)
            .add("_uid", uid)
            .add("_uuid", uuid)
            .add("idempotence_token", UUID.randomUUID().toString())
            .build()

        val req = Request.Builder()
            .url("https://i.instagram.com/api/v1/media/$mediaId/comment/")
            .headers(getAppHeaders(bearerToken, uid))
            .post(formBody)
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                res.body?.string()?.trim().orEmpty().ifBlank { "{\"status\": \"error\", \"message\": \"HTTP ${res.code}\"}" }
            }
        } catch (e: Exception) {
            "{\"status\": \"error\", \"message\": \"${e.message}\"}"
        }
    }

    // ================= 5. TRÍCH XUẤT TARGET ID BẰNG MOBILE APP API =================
    fun extractTargetIdFromUrl(client: OkHttpClient, cookie: String, targetUrl: String): String? {
        val (bearerToken, parsedUid) = cookieToBearerToken(cookie)
        if (bearerToken.isBlank()) return null

        val clean = targetUrl.trim().substringBefore("?").trimEnd('/')
        val username = if (clean.contains("instagram.com/")) {
            clean.substringAfter("instagram.com/").substringBefore("/").removePrefix("@")
        } else {
            clean.removePrefix("@")
        }
        if (username.isBlank()) return null
        if (username.all { it.isDigit() }) return username

        val req = Request.Builder()
            .url("https://i.instagram.com/api/v1/users/$username/usernameinfo/")
            .headers(getAppHeaders(bearerToken, parsedUid))
            .get()
            .build()

        return try {
            client.newCall(req).execute().use { res ->
                val body = res.body?.string() ?: ""
                val user = JSONObject(body).optJSONObject("user")
                user?.optString("pk", "")?.takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    // ================= 6. HÀM PHÂN TÍCH KẾT QUẢ CHO CÁC RUNNER =================
    data class ParseResult(val isSuccess: Boolean, val message: String? = null)

    fun parseFollowResponseV2(rawBody: String): ParseResult {
        if (rawBody.contains("\"following\":true") || rawBody.contains("\"outgoing_request\":true") || rawBody.contains("xdt_create_friendship") || rawBody.contains("\"status\":\"ok\"") || rawBody.contains("\"status\": \"ok\"")) {
            return ParseResult(true)
        }
        val msg = try { JSONObject(rawBody).optString("message", "") } catch (_: Exception) { "" }
        return ParseResult(false, if (msg.isNotBlank()) msg else "Lỗi gửi Follow")
    }

    fun parseTymResponseV2(rawBody: String): ParseResult {
        if (rawBody.contains("\"status\":\"ok\"") || rawBody.contains("\"status\": \"ok\"") || rawBody.contains("xdt_like_media") || rawBody.contains("\"viewer_has_liked\":true")) {
            return ParseResult(true)
        }
        val msg = try { JSONObject(rawBody).optString("message", "") } catch (_: Exception) { "" }
        return ParseResult(false, if (msg.isNotBlank()) msg else "Lỗi gửi Tym")
    }

    fun parseCmtResponseV2(rawBody: String): ParseResult {
        if (rawBody.contains("\"status\":\"ok\"") || rawBody.contains("\"status\": \"ok\"") || rawBody.contains("xdt_comment") || rawBody.contains("\"id\":")) {
            return ParseResult(true)
        }
        val msg = try { JSONObject(rawBody).optString("message", "") } catch (_: Exception) { "" }
        return ParseResult(false, if (msg.isNotBlank()) msg else "Lỗi gửi Comment")
    }
}
