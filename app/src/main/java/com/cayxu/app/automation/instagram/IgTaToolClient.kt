package com.cayxu.app.automation.instagram

import android.util.Base64
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Instagram Mobile App API Client (100% i.instagram.com/api/v1/ + Bearer IGT:2:...).
 *
 * - Tự động nhận cả `Bearer IGT:2:...` lẫn Cookie thường (`ds_user_id` + `sessionid`)
 *   và âm thầm chuyển đổi Cookie -> `Bearer IGT:2:...` Token.
 * - Loại bỏ hoàn toàn logic Web Chrome (`www.instagram.com`, `fb_dtsg`, `lsd`, `graphql`).
 * - Tuyệt đối KHÔNG gửi `X-IG-App-ID: 567310203415052` (gây lỗi "Sorry, this content isn't available").
 */
object IgTaToolClient {

    const val MOBILE_USER_AGENT =
        "Instagram 459.0.0.47.68 Android (30/11; 420dpi; 1080x2400; samsung; SM-A525F; a52q; qcom; en_US; 900000000)"

    private const val API_BASE = "https://i.instagram.com/api/v1"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    data class Igt2Auth(
        val token: String,
        val userId: String,
        val sessionId: String,
        val csrfToken: String,
        val rawInput: String
    ) {
        val isValid: Boolean get() = token.startsWith("Bearer IGT:2:") && userId.isNotBlank()
    }

    data class MobileDeviceIds(
        val deviceId: String,
        val familyDeviceId: String,
        val androidId: String,
        val pigeonSessionId: String
    )

    private val midCache = ConcurrentHashMap<String, String>()
    private val claimCache = ConcurrentHashMap<String, String>()

    // ================= 1. CHUYỂN ĐỔI NGẦM COOKIE -> BEARER IGT:2 TOKEN =================

    fun isValidCookieOrToken(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return false
        if (trimmed.contains("IGT:2:", ignoreCase = true)) {
            return cookieOrTokenToIgt2(trimmed).isValid
        }
        return trimmed.contains("sessionid=") && (trimmed.contains("ds_user_id=") || cookieOrTokenToIgt2(trimmed).isValid)
    }

    fun extractUsernameFromInput(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.contains("|") && !trimmed.startsWith("Bearer ", ignoreCase = true)) {
            val first = trimmed.substringBefore("|").trim().removePrefix("@")
            if (first.isNotBlank() && !first.contains("=") && !first.contains("IGT:2:", ignoreCase = true) && !first.contains(" ")) {
                return first
            }
        }
        return ""
    }

    fun cookieOrTokenToIgt2(rawInput: String): Igt2Auth {
        val cleaned = rawInput.trim().trim('"').trim('\'')
        if (cleaned.isBlank()) return Igt2Auth("", "", "", "", rawInput)

        // Hỗ trợ định dạng username|pass|token|cookie hoặc username|pass|cookie
        var candidate = cleaned
        if (cleaned.contains("|") && !cleaned.startsWith("Bearer ", ignoreCase = true)) {
            val parts = cleaned.split("|").map { it.trim() }.filter { it.isNotBlank() }
            candidate = parts.firstOrNull { it.contains("IGT:2:", ignoreCase = true) }
                ?: parts.firstOrNull { it.contains("sessionid=") }
                ?: cleaned
        }

        // Trường hợp 1: Đã là Bearer IGT:2:... hoặc IGT:2:...
        val igtIdx = candidate.indexOf("IGT:2:", ignoreCase = true)
        if (igtIdx >= 0) {
            val tokenPart = candidate.substring(igtIdx).trim().split(Regex("[\\s|]"))[0]
            val b64 = tokenPart.substringAfter("IGT:2:", "").substringAfter("igt:2:", "")
            val fullToken = "Bearer IGT:2:$b64"
            var uid = ""
            var sid = ""
            try {
                val decodedBytes = Base64.decode(b64, Base64.DEFAULT)
                val json = JSONObject(String(decodedBytes, StandardCharsets.UTF_8))
                uid = json.optString("ds_user_id", "")
                sid = json.optString("sessionid", "")
            } catch (_: Exception) {
            }
            if (uid.isBlank() && sid.contains(":")) {
                uid = sid.substringBefore(":")
            }
            return Igt2Auth(
                token = fullToken,
                userId = uid,
                sessionId = sid,
                csrfToken = extractCookieField(candidate, "csrftoken"),
                rawInput = rawInput
            )
        }

        // Trường hợp 2: Cookie thường -> tự động đổi ngầm sang Bearer IGT:2:...
        val rawSid = extractCookieField(candidate, "sessionid")
        val decodedSid = safeUrlDecode(rawSid)
        var uid = extractCookieField(candidate, "ds_user_id")
        if (uid.isBlank() && decodedSid.contains(":")) {
            uid = decodedSid.substringBefore(":")
        }
        val csrf = extractCookieField(candidate, "csrftoken")

        if (decodedSid.isBlank() || uid.isBlank()) {
            return Igt2Auth("", uid, decodedSid, csrf, rawInput)
        }

        val payloadJson = JSONObject().apply {
            put("ds_user_id", uid)
            put("sessionid", decodedSid)
        }.toString()
        val b64 = Base64.encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        return Igt2Auth(
            token = "Bearer IGT:2:$b64",
            userId = uid,
            sessionId = decodedSid,
            csrfToken = csrf,
            rawInput = rawInput
        )
    }

    private fun extractCookieField(cookie: String, name: String): String {
        val m = Pattern.compile("(?:^|;|\\s)$name=([^;\\s]+)").matcher(cookie)
        return if (m.find()) m.group(1)?.trim().orEmpty() else ""
    }

    private fun safeUrlDecode(value: String): String {
        if (value.isBlank() || !value.contains("%")) return value
        return try {
            URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            value.replace("%3A", ":").replace("%3a", ":")
        }
    }

    fun getDeviceIdsForUid(uid: String): MobileDeviceIds {
        val seed = uid.ifBlank { "default_ig_uid" }
        fun deterministicUuid(tag: String): String {
            val md = MessageDigest.getInstance("SHA-256")
                .digest("$seed:$tag".toByteArray(StandardCharsets.UTF_8))
            return UUID.nameUUIDFromBytes(md).toString()
        }
        val hex16 = MessageDigest.getInstance("MD5")
            .digest("$seed:android_id".toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
        return MobileDeviceIds(
            deviceId = deterministicUuid("device"),
            familyDeviceId = deterministicUuid("family"),
            androidId = "android-$hex16",
            pigeonSessionId = "UFS-${deterministicUuid("pigeon")}-0"
        )
    }

    // ================= 2. PROXY & OKHTTP CLIENT =================

    fun buildClient(proxyStr: String?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)

        if (!proxyStr.isNullOrBlank()) {
            val parts = proxyStr.trim().split(":")
            if (parts.size >= 2) {
                val host = parts[0].trim()
                val port = parts[1].trim().toIntOrNull() ?: 0
                if (host.isNotBlank() && port > 0) {
                    builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port)))
                    if (parts.size >= 4) {
                        val user = parts[2].trim()
                        val pass = parts[3].trim()
                        builder.proxyAuthenticator { _, response ->
                            response.request.newBuilder()
                                .header("Proxy-Authorization", Credentials.basic(user, pass))
                                .build()
                        }
                    }
                }
            }
        }
        return builder.build()
    }

    // ================= 3. MOBILE APP HEADERS =================

    fun getMobileHeaders(
        auth: Igt2Auth,
        userAgent: String = MOBILE_USER_AGENT
    ): Headers {
        val effectiveUa = if (userAgent.contains("Instagram", ignoreCase = true)) userAgent else MOBILE_USER_AGENT
        val dev = getDeviceIdsForUid(auth.userId)
        val b = Headers.Builder()
            .add("User-Agent", effectiveUa)
            .add("Authorization", auth.token)
            .add("Accept", "*/*")
            .add("Accept-Language", "vi-VN, en-US")
            .add("X-IG-Capabilities", "3brTv10=")
            .add("X-IG-Connection-Type", "WIFI")
            .add("X-FB-HTTP-Engine", "Liger")
            .add("X-IG-Device-ID", dev.deviceId)
            .add("X-IG-Family-Device-ID", dev.familyDeviceId)
            .add("X-IG-Android-ID", dev.androidId)
            .add("X-Pigeon-Session-Id", dev.pigeonSessionId)
        midCache[auth.userId]?.takeIf { it.isNotBlank() }?.let { b.add("X-MID", it) }
        claimCache[auth.userId]?.takeIf { it.isNotBlank() }?.let { b.add("X-IG-WWW-Claim", it) }
        return b.build()
    }

    // Giữ tên hàm cũ để không vỡ compile nếu có chỗ gọi
    fun getIgHeaders(
        cookie: String,
        csrftoken: String = "",
        lsd: String = "",
        referer: String = "https://i.instagram.com/"
    ): Headers {
        val auth = cookieOrTokenToIgt2(cookie)
        return getMobileHeaders(auth)
    }

    private fun captureSessionHeaders(uid: String, res: Response) {
        if (uid.isBlank()) return
        res.header("ig-set-x-mid")?.takeIf { it.isNotBlank() }?.let { midCache[uid] = it }
        res.header("x-ig-set-www-claim")?.takeIf { it.isNotBlank() }?.let { claimCache[uid] = it }
    }

    fun executeMobileGet(
        client: OkHttpClient,
        auth: Igt2Auth,
        url: String,
        userAgent: String = MOBILE_USER_AGENT
    ): Pair<Int, String> {
        val req = Request.Builder()
            .url(url)
            .headers(getMobileHeaders(auth, userAgent))
            .get()
            .build()
        return try {
            client.newCall(req).execute().use { res ->
                captureSessionHeaders(auth.userId, res)
                Pair(res.code, res.body?.string()?.trim().orEmpty())
            }
        } catch (e: Exception) {
            Pair(0, "{\"status\":\"fail\",\"message\":\"${e.message}\"}")
        }
    }

    fun executeMobilePost(
        client: OkHttpClient,
        auth: Igt2Auth,
        url: String,
        params: Map<String, String>,
        userAgent: String = MOBILE_USER_AGENT
    ): Pair<Int, String> {
        val form = FormBody.Builder()
        params.forEach { (k, v) -> form.add(k, v) }
        val req = Request.Builder()
            .url(url)
            .headers(getMobileHeaders(auth, userAgent))
            .post(form.build())
            .build()
        return try {
            client.newCall(req).execute().use { res ->
                captureSessionHeaders(auth.userId, res)
                Pair(res.code, res.body?.string()?.trim().orEmpty())
            }
        } catch (e: Exception) {
            Pair(0, "{\"status\":\"fail\",\"message\":\"${e.message}\"}")
        }
    }

    // ================= 4. CHECK LIVE BẰNG MOBILE TOKEN API =================

    data class IgCookieInfo(
        val isLive: Boolean,
        val username: String = "",
        val userId: String = "",
        val errorMessage: String? = null,
        val fullName: String = "",
        val biography: String = "",
        val profilePicUrl: String = "",
        val email: String = "",
        val phoneNumber: String = "",
        val rawJson: String = ""
    )

    fun checkCookieIg(client: OkHttpClient, cookie: String): IgCookieInfo {
        val auth = cookieOrTokenToIgt2(cookie)
        if (!auth.isValid) {
            return IgCookieInfo(false, errorMessage = "Cookie/Token thiếu ds_user_id hoặc sessionid")
        }

        val (code, body) = executeMobileGet(client, auth, "$API_BASE/accounts/current_user/?edit=true")
        if (code == 0) {
            return IgCookieInfo(false, userId = auth.userId, errorMessage = "Lỗi kết nối mạng/Proxy", rawJson = body)
        }

        val json = try { JSONObject(body) } catch (_: Exception) { null }
        val userObj = json?.optJSONObject("user")
        val statusStr = json?.optString("status", "")?.lowercase().orEmpty()
        val msgStr = json?.optString("message", "")?.lowercase().orEmpty()
        val errType = json?.optString("error_type", "")?.lowercase().orEmpty()

        val isBlockedError = msgStr.contains("challenge_required") ||
            msgStr.contains("checkpoint_required") ||
            msgStr.contains("login_required") ||
            msgStr.contains("user_has_logged_out") ||
            errType.contains("checkpoint") ||
            errType.contains("challenge") ||
            errType.contains("login_required") ||
            errType.contains("disabled") ||
            errType.contains("suspended")

        // Nếu HTTP 200 và có object `user` hợp lệ (không bị fail/challenge/login_required) -> chắc chắn LIVE
        if (code == 200 && userObj != null && statusStr != "fail" && !isBlockedError) {
            val uname = userObj.optString("username", "")
            val pk = userObj.optString("pk", auth.userId).ifBlank { auth.userId }
            if (uname.isNotBlank() || pk.isNotBlank()) {
                return IgCookieInfo(
                    isLive = true,
                    username = uname,
                    userId = pk,
                    fullName = userObj.optString("full_name", ""),
                    biography = userObj.optString("biography", ""),
                    profilePicUrl = userObj.optString("profile_pic_url", ""),
                    email = userObj.optString("email", ""),
                    phoneNumber = userObj.optString("phone_number", ""),
                    rawJson = body
                )
            }
        }

        val lower = body.lowercase()
        val errorMsg = when {
            msgStr.contains("challenge_required") || msgStr.contains("checkpoint_required") ||
                errType.contains("checkpoint") || errType.contains("challenge") ||
                lower.contains("\"challenge_url\"") -> "Dính Checkpoint / Xác minh danh tính"
            msgStr.contains("login_required") || msgStr.contains("user_has_logged_out") ||
                errType.contains("login_required") || code == 401 -> "Token/Cookie DIE hoặc đã đăng xuất"
            errType.contains("disabled") || errType.contains("suspended") ||
                msgStr.contains("suspended") || msgStr.contains("disabled") -> "Tài khoản bị khóa / đình chỉ"
            lower.contains("sorry, this content isn't available") -> "Token bị từ chối (content unavailable)"
            else -> json?.optString("message", "")?.takeIf { it.isNotBlank() }
                ?: "HTTP $code: Tài khoản DIE hoặc không hoạt động"
        }
        return IgCookieInfo(false, userId = auth.userId, errorMessage = errorMsg, rawJson = body)
    }

    // Giữ stub tương thích cho các chỗ cũ còn gọi extractPageTokens (không còn cào web)
    data class PageTokens(val dtsg: String, val lsd: String, val jazoest: String)

    fun extractPageTokens(
        client: OkHttpClient,
        cookie: String,
        targetUrl: String = "https://i.instagram.com/",
        cachedDtsg: String? = null,
        cachedLsd: String? = null
    ): PageTokens = PageTokens(cachedDtsg.orEmpty(), cachedLsd.orEmpty(), "")

    // ================= 5. FOLLOW / LIKE / COMMENT MOBILE APP API =================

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
        val effectiveInput = if (rawCookie.isNotBlank()) rawCookie else cookie
        val auth = cookieOrTokenToIgt2(effectiveInput)
        if (!auth.isValid) {
            return "{\"status\":\"fail\",\"message\":\"Token/Cookie không hợp lệ\"}"
        }

        var uid = targetId.trim()
        if (uid.isBlank() || !uid.all { it.isDigit() }) {
            val lookupSource = profileUrl.ifBlank { uid }
            uid = extractTargetIdFromUrl(client, effectiveInput, lookupSource) ?: ""
        }
        if (uid.isBlank() || !uid.all { it.isDigit() }) {
            return "{\"status\":\"fail\",\"message\":\"Không tìm thấy Target User ID\"}"
        }

        val dev = getDeviceIdsForUid(auth.userId)
        val (_, body) = executeMobilePost(
            client = client,
            auth = auth,
            url = "$API_BASE/friendships/create/$uid/",
            params = mapOf(
                "user_id" to uid,
                "_uid" to auth.userId,
                "_uuid" to dev.deviceId,
                "device_id" to dev.androidId,
                "radio_type" to "wifi-none"
            )
        )
        return body
    }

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
        val effectiveInput = if (rawCookie.isNotBlank()) rawCookie else cookie
        val auth = cookieOrTokenToIgt2(effectiveInput)
        if (!auth.isValid) {
            return "{\"status\":\"fail\",\"message\":\"Token/Cookie không hợp lệ\"}"
        }

        var mid = mediaId.trim().substringBefore("_")
        if (mid.isBlank() || !mid.all { it.isDigit() }) {
            val sc = extractShortcode(linkJob) ?: extractShortcode(mediaId)
            if (!sc.isNullOrBlank()) {
                mid = shortcodeToMediaId(sc) ?: mid
            }
        }
        if (mid.isBlank() || !mid.all { it.isDigit() }) {
            return "{\"status\":\"fail\",\"message\":\"Không tìm thấy Media ID để Like\"}"
        }

        val dev = getDeviceIdsForUid(auth.userId)
        val (_, body) = executeMobilePost(
            client = client,
            auth = auth,
            url = "$API_BASE/media/$mid/like/",
            params = mapOf(
                "media_id" to mid,
                "_uid" to auth.userId,
                "_uuid" to dev.deviceId,
                "device_id" to dev.androidId,
                "module_name" to "feed_timeline",
                "d" to "0",
                "radio_type" to "wifi-none"
            )
        )
        return body
    }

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
        val effectiveInput = if (rawCookie.isNotBlank()) rawCookie else cookie
        val auth = cookieOrTokenToIgt2(effectiveInput)
        if (!auth.isValid) {
            return "{\"status\":\"fail\",\"message\":\"Token/Cookie không hợp lệ\"}"
        }

        var mid = mediaId.trim().substringBefore("_")
        if (mid.isBlank() || !mid.all { it.isDigit() }) {
            val sc = extractShortcode(linkJob) ?: extractShortcode(mediaId)
            if (!sc.isNullOrBlank()) {
                mid = shortcodeToMediaId(sc) ?: mid
            }
        }
        if (mid.isBlank() || !mid.all { it.isDigit() }) {
            return "{\"status\":\"fail\",\"message\":\"Không tìm thấy Media ID để Comment\"}"
        }

        val dev = getDeviceIdsForUid(auth.userId)
        val (_, body) = executeMobilePost(
            client = client,
            auth = auth,
            url = "$API_BASE/media/$mid/comment/",
            params = mapOf(
                "comment_text" to text,
                "_uid" to auth.userId,
                "_uuid" to dev.deviceId,
                "device_id" to dev.androidId,
                "radio_type" to "wifi-none"
            )
        )
        return body
    }

    // ================= 6. RESOLVE USERNAME -> USER ID (PK) BẰNG MOBILE API =================

    fun extractTargetIdFromUrl(client: OkHttpClient, cookie: String, targetUrl: String): String? {
        val clean = targetUrl.trim().trim('/')
        if (clean.isBlank()) return null
        if (clean.all { it.isDigit() }) return clean

        val username = clean
            .substringBefore("?")
            .substringAfterLast("/")
            .removePrefix("@")
            .trim()
        if (username.isBlank()) return null
        if (username.all { it.isDigit() }) return username

        val auth = cookieOrTokenToIgt2(cookie)
        if (!auth.isValid) return null

        val (code, body) = executeMobileGet(client, auth, "$API_BASE/users/$username/usernameinfo/")
        if (code != 200 || body.isBlank()) return null
        return try {
            val userObj = JSONObject(body).optJSONObject("user") ?: return null
            userObj.optString("pk", "").ifBlank { userObj.optString("id", "") }.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun extractShortcode(url: String): String? {
        val m = Pattern.compile("/(?:p|reel|tv|reels)/([A-Za-z0-9_-]+)").matcher(url)
        return if (m.find()) m.group(1) else null
    }

    fun shortcodeToMediaId(shortcode: String): String? {
        if (shortcode.isBlank()) return null
        var id = BigInteger.ZERO
        val base = BigInteger.valueOf(64)
        for (c in shortcode) {
            val idx = ALPHABET.indexOf(c)
            if (idx == -1) return null
            id = id.multiply(base).add(BigInteger.valueOf(idx.toLong()))
        }
        return id.toString()
    }

    // ================= 7. PHÂN TÍCH KẾT QUẢ MOBILE APP API =================

    data class ParseResult(val isSuccess: Boolean, val message: String? = null)

    private fun detectCommonError(rawBody: String): String? {
        val lower = rawBody.lowercase()
        return when {
            lower.contains("feedback_required") -> "Chặn tính năng (feedback_required)"
            lower.contains("checkpoint_required") || lower.contains("challenge_required") -> "Dính Checkpoint Instagram"
            lower.contains("login_required") || lower.contains("user_has_logged_out") -> "Token/Cookie DIE (login_required)"
            lower.contains("sorry, this content isn't available") -> "Instagram từ chối nội dung"
            else -> null
        }
    }

    fun parseFollowResponseV2(rawBody: String): ParseResult {
        detectCommonError(rawBody)?.let { return ParseResult(false, it) }
        try {
            val json = JSONObject(rawBody)
            val fs = json.optJSONObject("friendship_status")
            if (fs != null) {
                if (fs.optBoolean("following", false) || fs.optBoolean("outgoing_request", false)) {
                    return ParseResult(true)
                }
            }
            if (json.optString("status") == "ok" && fs == null) {
                return ParseResult(true)
            }
            val msg = json.optString("message", "")
            if (msg.isNotBlank()) return ParseResult(false, msg)
        } catch (_: Exception) {
        }
        if (rawBody.contains("\"following\":true") || rawBody.contains("\"outgoing_request\":true") || rawBody.contains("xdt_create_friendship")) {
            return ParseResult(true)
        }
        return ParseResult(false, "Follow thất bại (following=false)")
    }

    fun parseTymResponseV2(rawBody: String): ParseResult {
        detectCommonError(rawBody)?.let { return ParseResult(false, it) }
        try {
            val json = JSONObject(rawBody)
            if (json.optString("status") == "ok") return ParseResult(true)
            val msg = json.optString("message", "")
            if (msg.isNotBlank()) return ParseResult(false, msg)
        } catch (_: Exception) {
        }
        if (rawBody.contains("\"status\":\"ok\"") || rawBody.contains("\"status\": \"ok\"") || rawBody.contains("\"viewer_has_liked\":true")) {
            return ParseResult(true)
        }
        return ParseResult(false, "Like thất bại")
    }

    fun parseCmtResponseV2(rawBody: String): ParseResult {
        detectCommonError(rawBody)?.let { return ParseResult(false, it) }
        try {
            val json = JSONObject(rawBody)
            if (json.optString("status") == "ok" || json.has("comment")) return ParseResult(true)
            val msg = json.optString("message", "")
            if (msg.isNotBlank()) return ParseResult(false, msg)
        } catch (_: Exception) {
        }
        if (rawBody.contains("\"status\":\"ok\"") || rawBody.contains("\"status\": \"ok\"") || rawBody.contains("\"id\":")) {
            return ParseResult(true)
        }
        return ParseResult(false, "Comment thất bại")
    }
}
