package com.cayxu.app.instagram

import com.cayxu.app.automation.instagram.IgTaToolClient
import com.cayxu.app.facebook.TotpGenerator
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Instagram Mobile App API Client (100% i.instagram.com/api/v1/ + Bearer IGT:2:...).
 *
 * - Tự động nhận cả `Bearer IGT:2:...` lẫn Cookie thường (`ds_user_id` + `sessionid`)
 *   và âm thầm chuyển đổi Cookie -> `Bearer IGT:2:...` Token qua `IgTaToolClient`.
 * - Loại bỏ hoàn toàn logic Web Chrome (`www.instagram.com`, `fb_dtsg`, `lsd`, `graphql`).
 */
class InstagramApiClient(
    var cookie: String = "",
    var userAgent: String = "",
    var proxyConfig: ProxyConfig? = null,
    var initialFbDtsg: String? = null,
    var initialLsd: String? = null
) {
    data class ProxyConfig(
        val host: String,
        val port: Int,
        val username: String? = null,
        val password: String? = null,
        val type: Proxy.Type = Proxy.Type.HTTP
    )

    data class CookieCheckResult(
        val isLive: Boolean,
        val username: String = "",
        val userId: String = "",
        val fullName: String = "",
        val biography: String = "",
        val email: String = "",
        val phoneNumber: String = "",
        val profilePicUrl: String = "",
        val rawJson: String = "",
        val fbDtsg: String = "",
        val lsd: String = "",
        val followersCount: Int = 0,
        val followingCount: Int = 0,
        val postsCount: Int = 0
    )

    data class IgActionResult(
        val success: Boolean,
        val message: String = "",
        val rawResponse: String = ""
    )

    data class IgLoginResult(
        val isSuccess: Boolean,
        val userId: String = "",
        val username: String = "",
        val fullName: String = "",
        val cookie: String = "",
        val avatarUrl: String = "",
        val isTwoFactorRequired: Boolean = false,
        val message: String = "",
        val rawResponse: String = ""
    )

    data class InstagramUserInfo(
        val username: String = "",
        val userId: String = "",
        val fullName: String = "",
        val profilePicUrl: String? = null,
        val biography: String = "",
        val followersCount: Int = 0,
        val followingCount: Int = 0,
        val postsCount: Int = 0,
        val isLive: Boolean = true,
        val fbDtsg: String? = null,
        val lsd: String? = null,
        val actorId: String? = null
    )

    data class DeviceProfile(
        val userAgent: String,
        val secChUa: String,
        val secChUaMobile: String,
        val secChUaModel: String,
        val secChUaPlatform: String,
        val secChUaPlatformVersion: String,
        val appId: String,
        val asbdId: String,
        val dpr: String = "3"
    )

    data class InstagramSession(
        val accountKey: String,
        val cookie: String,
        val csrfToken: String,
        val actorId: String,
        var fbDtsg: String,
        var lsd: String,
        var jazoest: String,
        var profilePicUrl: String,
        val deviceProfile: DeviceProfile,
        val baseHeaders: MutableMap<String, String>
    )

    var activeFbDtsg: String = ""
    var activeLsd: String = ""
    var activeActorId: String = ""

    private var currentSession: InstagramSession? = null

    init {
        cookie = normalizeToIosCookie(cookie)
        val uid = if (cookie.isNotBlank()) extractActorId(cookie) else ""
        if (userAgent.isBlank() || !userAgent.contains("Instagram", ignoreCase = true)) {
            userAgent = getDeviceProfileFor(uid).userAgent
        }
    }

    fun ensureSession(): InstagramSession {
        currentSession?.let { return it }
        cookie = normalizeToIosCookie(cookie)
        val session = getOrCreateSession(cookie, userAgent, proxyConfig, initialFbDtsg, initialLsd)
        currentSession = session
        activeFbDtsg = session.fbDtsg
        activeLsd = session.lsd
        activeActorId = session.actorId
        return session
    }

    // ============================================================================
    // INSTANCE METHODS
    // ============================================================================

    fun follow(targetId: String, profileUrl: String = ""): IgActionResult {
        val session = ensureSession()
        return executeFollow(session, targetId, profileUrl, proxyConfig)
    }

    fun tym(mediaId: String, linkJob: String = ""): IgActionResult {
        val session = ensureSession()
        return executeTym(session, mediaId, linkJob, proxyConfig)
    }

    fun cmt(mediaId: String, text: String, linkJob: String = ""): IgActionResult {
        val session = ensureSession()
        return executeCmt(session, mediaId, text, linkJob, proxyConfig)
    }

    fun checkCookieIg(): CookieCheckResult {
        return checkCookieIg(cookie, proxyConfig?.toProxyString())
    }

    fun fetchUserInfo(): InstagramUserInfo {
        val session = ensureSession()
        val check = checkCookieIg()
        if (!check.isLive) {
            throw IllegalStateException("Token/Cookie DIE hoặc không hợp lệ")
        }
        val pic = check.profilePicUrl.ifBlank { session.profilePicUrl }
        return InstagramUserInfo(
            username = check.username,
            userId = check.userId,
            fullName = check.fullName,
            profilePicUrl = pic.takeIf { it.isNotBlank() },
            biography = check.biography,
            isLive = true,
            fbDtsg = session.fbDtsg,
            lsd = session.lsd,
            actorId = check.userId
        )
    }

    fun fetchAccountDetails(targetUsername: String? = null): InstagramUserInfo {
        val session = ensureSession()
        val check = checkCookieIg()
        val targetName = targetUsername?.trim()?.removePrefix("@").orEmpty()
        val finalUsername = check.username.ifBlank {
            if (!targetName.startsWith("IG_")) targetName else ""
        }
        var pic = check.profilePicUrl
        val proxyStr = proxyConfig?.toProxyString()
        if ((pic.isBlank() || !pic.startsWith("http")) && finalUsername.isNotBlank()) {
            pic = fetchProfilePic(finalUsername, cookie, proxyStr) ?: ""
        }
        if ((pic.isBlank() || !pic.startsWith("http")) && check.userId.isNotBlank() && check.userId != "0") {
            pic = fetchProfilePic(check.userId, cookie, proxyStr) ?: ""
        }
        if (pic.isNotBlank() && pic.startsWith("http")) {
            session.profilePicUrl = pic
        }
        val finalPic = pic.takeIf { it.isNotBlank() && it.startsWith("http") }
            ?: session.profilePicUrl.takeIf { it.isNotBlank() && it.startsWith("http") }
        return InstagramUserInfo(
            username = finalUsername,
            userId = check.userId.ifBlank { session.actorId },
            fullName = check.fullName,
            profilePicUrl = finalPic,
            biography = check.biography,
            followersCount = check.followersCount,
            followingCount = check.followingCount,
            postsCount = check.postsCount,
            isLive = check.isLive,
            fbDtsg = session.fbDtsg,
            lsd = session.lsd,
            actorId = check.userId.ifBlank { session.actorId }
        )
    }

    fun followTarget(
        targetIdOrUsername: String,
        profileUrl: String = "",
        fbDtsg: String? = null,
        lsd: String? = null,
        actorId: String? = null
    ): Boolean {
        var finalId = targetIdOrUsername.trim().removePrefix("@")
        val proxyStr = proxyConfig?.toProxyString()
        if (!finalId.all { it.isDigit() }) {
            val resolved = resolveTargetUserId(profileUrl.ifBlank { finalId }, proxyStr)
            if (!resolved.isNullOrBlank()) finalId = resolved
        }
        val res = follow(finalId, profileUrl)
        if (!res.success) throw IllegalStateException(res.message)
        return true
    }

    fun likeTarget(
        mediaIdOrUrl: String,
        linkJob: String = "",
        fbDtsg: String? = null,
        lsd: String? = null,
        actorId: String? = null
    ): Boolean {
        var finalMediaId = mediaIdOrUrl.trim()
        val proxyStr = proxyConfig?.toProxyString()
        if (!finalMediaId.all { it.isDigit() }) {
            val resolved = resolveMediaId(linkJob.ifBlank { finalMediaId }, proxyStr)
            if (!resolved.isNullOrBlank()) finalMediaId = resolved
        }
        val res = tym(finalMediaId, linkJob.ifBlank { if (mediaIdOrUrl.startsWith("http")) mediaIdOrUrl else "" })
        if (!res.success) throw IllegalStateException(res.message)
        return true
    }

    fun commentTarget(
        mediaIdOrUrl: String,
        commentText: String,
        linkJob: String = ""
    ): Boolean {
        var finalMediaId = mediaIdOrUrl.trim()
        val proxyStr = proxyConfig?.toProxyString()
        if (!finalMediaId.all { it.isDigit() }) {
            val resolved = resolveMediaId(linkJob.ifBlank { finalMediaId }, proxyStr)
            if (!resolved.isNullOrBlank()) finalMediaId = resolved
        }
        val res = cmt(finalMediaId, commentText, linkJob)
        if (!res.success) throw IllegalStateException(res.message)
        return true
    }

    fun changeProfilePicture(imageBytes: ByteArray): String? {
        val session = ensureSession()
        val newUrl = changeProfilePicture(imageBytes, session.cookie, proxyConfig?.toProxyString())
        if (!newUrl.isNullOrBlank()) {
            session.profilePicUrl = newUrl
        }
        return newUrl
    }

    private fun ProxyConfig.toProxyString(): String =
        "$host:$port:${username.orEmpty()}:${password.orEmpty()}"

    companion object {
        private const val BASE_URL = "https://i.instagram.com/api/v1"
        private const val IG_APP_UA = IgTaToolClient.MOBILE_USER_AGENT
        private const val IG_CONN_TYPE = "WIFI"
        private const val IG_CAPABILITIES = "3brTv10="

        private val sessionCache = ConcurrentHashMap<String, InstagramSession>()

        fun getDeviceProfileFor(accountKey: String, userAgentHint: String? = null): DeviceProfile {
            val effectiveUa = if (!userAgentHint.isNullOrBlank() && userAgentHint.contains("Instagram", ignoreCase = true)) {
                userAgentHint
            } else {
                IG_APP_UA
            }
            return DeviceProfile(
                userAgent = effectiveUa,
                secChUa = "",
                secChUaMobile = "?1",
                secChUaModel = "\"SM-A525F\"",
                secChUaPlatform = "\"Android\"",
                secChUaPlatformVersion = "\"11\"",
                appId = "",
                asbdId = "",
                dpr = "3"
            )
        }

        fun getOrCreateSession(
            cookie: String,
            userAgent: String = "",
            proxyConfig: ProxyConfig? = null,
            initialFbDtsg: String? = null,
            initialLsd: String? = null
        ): InstagramSession {
            val auth = IgTaToolClient.cookieOrTokenToIgt2(cookie)
            val normalizedToken = auth.token.ifBlank { normalizeToIosCookie(cookie) }
            val uid = auth.userId.ifBlank { extractActorId(cookie) }
            val accountKey = uid.ifBlank { normalizedToken.hashCode().toString() }

            sessionCache[accountKey]?.let { cached ->
                if (cached.cookie == normalizedToken) return cached
            }

            val profile = getDeviceProfileFor(accountKey, userAgent)
            val session = InstagramSession(
                accountKey = accountKey,
                cookie = normalizedToken,
                csrfToken = auth.csrfToken,
                actorId = uid,
                fbDtsg = initialFbDtsg.orEmpty(),
                lsd = initialLsd.orEmpty(),
                jazoest = "",
                profilePicUrl = "",
                deviceProfile = profile,
                baseHeaders = mutableMapOf("Authorization" to normalizedToken, "User-Agent" to profile.userAgent)
            )
            sessionCache[accountKey] = session
            return session
        }

        fun shortcodeToMediaId(shortcode: String): String? = IgTaToolClient.shortcodeToMediaId(shortcode)

        fun extractShortcode(url: String): String? = IgTaToolClient.extractShortcode(url)

        private fun executeFollow(
            session: InstagramSession,
            targetId: String,
            profileUrl: String,
            proxyConfig: ProxyConfig?
        ): IgActionResult {
            val client = buildOkHttpClient(proxyConfig)
            val resBody = IgTaToolClient.follow(
                client = client,
                rawCookie = session.cookie,
                targetId = targetId,
                profileUrl = profileUrl,
                userId = session.actorId
            )
            val parsed = IgTaToolClient.parseFollowResponseV2(resBody)
            return IgActionResult(
                success = parsed.isSuccess,
                message = parsed.message ?: if (parsed.isSuccess) "Follow thành công" else "Follow thất bại",
                rawResponse = resBody
            )
        }

        private fun executeTym(
            session: InstagramSession,
            mediaId: String,
            linkJob: String,
            proxyConfig: ProxyConfig?
        ): IgActionResult {
            val client = buildOkHttpClient(proxyConfig)
            val resBody = IgTaToolClient.tym(
                client = client,
                rawCookie = session.cookie,
                mediaId = mediaId,
                linkJob = linkJob,
                userId = session.actorId
            )
            val parsed = IgTaToolClient.parseTymResponseV2(resBody)
            return IgActionResult(
                success = parsed.isSuccess,
                message = parsed.message ?: if (parsed.isSuccess) "Like thành công" else "Like thất bại",
                rawResponse = resBody
            )
        }

        private fun executeCmt(
            session: InstagramSession,
            mediaId: String,
            text: String,
            linkJob: String,
            proxyConfig: ProxyConfig?
        ): IgActionResult {
            val client = buildOkHttpClient(proxyConfig)
            val resBody = IgTaToolClient.cmt(
                client = client,
                rawCookie = session.cookie,
                mediaId = mediaId,
                text = text,
                linkJob = linkJob,
                userId = session.actorId
            )
            val parsed = IgTaToolClient.parseCmtResponseV2(resBody)
            return IgActionResult(
                success = parsed.isSuccess,
                message = parsed.message ?: if (parsed.isSuccess) "Comment thành công" else "Comment thất bại",
                rawResponse = resBody
            )
        }

        fun follow(
            targetId: String,
            cookie: String,
            csrftoken: String = "",
            profileUrl: String = "",
            proxy: String? = null
        ): IgActionResult {
            val proxyCfg = parseProxy(proxy)
            val session = getOrCreateSession(cookie, proxyConfig = proxyCfg)
            return executeFollow(session, targetId, profileUrl, proxyCfg)
        }

        fun tym(
            mediaId: String,
            cookie: String,
            csrftoken: String = "",
            linkJob: String = "",
            proxy: String? = null
        ): IgActionResult {
            val proxyCfg = parseProxy(proxy)
            val session = getOrCreateSession(cookie, proxyConfig = proxyCfg)
            return executeTym(session, mediaId, linkJob, proxyCfg)
        }

        fun cmt(
            mediaId: String,
            text: String,
            cookie: String,
            csrftoken: String = "",
            linkJob: String = "",
            proxy: String? = null
        ): IgActionResult {
            val proxyCfg = parseProxy(proxy)
            val session = getOrCreateSession(cookie, proxyConfig = proxyCfg)
            return executeCmt(session, mediaId, text, linkJob, proxyCfg)
        }

        /**
         * ĐỔI ẢNH ĐẠI DIỆN BẰNG MOBILE APP TOKEN (2 BƯỚC: rupload_igphoto -> change_profile_picture).
         */
        fun changeProfilePicture(
            imageBytes: ByteArray,
            cookie: String,
            proxy: String? = null
        ): String? {
            if (imageBytes.isEmpty()) return null
            val auth = IgTaToolClient.cookieOrTokenToIgt2(cookie)
            if (!auth.isValid) return null

            val client = buildOkHttpClient(parseProxy(proxy), timeoutSec = 35L)
            val uploadId = System.currentTimeMillis().toString()
            val ruploadParams = JSONObject().apply {
                put("upload_id", uploadId)
                put("media_type", "1")
                put("retry_context", "{\"num_step_auto_retry\":0,\"num_reupload\":0,\"num_step_manual_retry\":0}")
            }.toString()

            val headers = IgTaToolClient.getMobileHeaders(auth)

            // Bước 1: Upload raw JPEG lên rupload_igphoto
            val uploadReq = Request.Builder()
                .url("https://i.instagram.com/rupload_igphoto/fb_uploader_$uploadId")
                .headers(headers)
                .header("X-Instagram-Rupload-Params", ruploadParams)
                .header("X-Entity-Type", "image/jpeg")
                .header("X-Entity-Name", "fb_uploader_$uploadId")
                .header("X-Entity-Length", imageBytes.size.toString())
                .header("Offset", "0")
                .post(imageBytes.toRequestBody("application/octet-stream".toMediaType()))
                .build()

            val uploadOk = try {
                client.newCall(uploadReq).execute().use { res ->
                    val b = res.body?.string().orEmpty()
                    res.isSuccessful || b.contains("\"status\":\"ok\"")
                }
            } catch (_: Exception) {
                false
            }
            if (!uploadOk) return null

            // Bước 2: Gọi change_profile_picture với upload_id vừa up
            val dev = IgTaToolClient.getDeviceIdsForUid(auth.userId)
            val (code, body) = IgTaToolClient.executeMobilePost(
                client = client,
                auth = auth,
                url = "$BASE_URL/accounts/change_profile_picture/",
                params = mapOf(
                    "use_fbuploader" to "true",
                    "_uid" to auth.userId,
                    "_uuid" to dev.deviceId,
                    "upload_id" to uploadId
                )
            )
            val json = try { JSONObject(cleanJsonResponse(body)) } catch (_: Exception) { null }
            val directUrl = json?.optJSONObject("user")?.optString("profile_pic_url", "").orEmpty().ifBlank {
                json?.optString("profile_pic_url", "").orEmpty().ifBlank {
                    json?.optString("profile_pic_url_hd", "").orEmpty()
                }
            }
            if (directUrl.isNotBlank() && directUrl.startsWith("http")) {
                return directUrl
            }
            if (code == 200 || body.contains("\"status\":\"ok\"")) {
                return fetchProfilePic(auth.userId, cookie, proxy)
            }
            return null
        }

        /**
         * LẤY ẢNH ĐẠI DIỆN HD BẰNG MOBILE APP TOKEN.
         */
        fun fetchProfilePic(
            username: String,
            cookie: String,
            proxy: String? = null
        ): String? {
            val cleanUser = username.trim().removePrefix("@")
            if (cleanUser.isBlank()) return null
            val auth = IgTaToolClient.cookieOrTokenToIgt2(cookie)
            if (!auth.isValid) return null
            val client = buildOkHttpClient(parseProxy(proxy), timeoutSec = 15L)

            val endpoint = if (cleanUser.all { it.isDigit() }) {
                "$BASE_URL/users/$cleanUser/info/"
            } else {
                "$BASE_URL/users/$cleanUser/usernameinfo/"
            }
            val (code, body) = IgTaToolClient.executeMobileGet(client, auth, endpoint)
            if (code != 200 || body.isBlank()) return null
            return try {
                val user = JSONObject(body).optJSONObject("user") ?: return null
                val hd = user.optJSONObject("hd_profile_pic_url_info")?.optString("url")
                val reg = user.optString("profile_pic_url")
                hd?.takeIf { it.startsWith("http") } ?: reg.takeIf { it.startsWith("http") }
            } catch (_: Exception) {
                null
            }
        }

        fun getAvatar(
            targetUserId: String,
            cookie: String,
            proxy: String? = null
        ): InstagramUserInfo? {
            val auth = IgTaToolClient.cookieOrTokenToIgt2(cookie)
            if (!auth.isValid) return null
            val client = buildOkHttpClient(parseProxy(proxy), timeoutSec = 15L)
            val endpoint = if (targetUserId.all { it.isDigit() }) {
                "$BASE_URL/users/$targetUserId/info/"
            } else {
                "$BASE_URL/users/${targetUserId.removePrefix("@")}/usernameinfo/"
            }
            val (code, body) = IgTaToolClient.executeMobileGet(client, auth, endpoint)
            if (code != 200 || body.isBlank()) return null
            return try {
                val user = JSONObject(body).optJSONObject("user") ?: return null
                val hdPic = user.optJSONObject("hd_profile_pic_url_info")?.optString("url")
                val regPic = user.optString("profile_pic_url")
                val pic = hdPic?.takeIf { it.startsWith("http") } ?: regPic
                InstagramUserInfo(
                    username = user.optString("username", ""),
                    userId = user.optString("pk", targetUserId).ifBlank { targetUserId },
                    fullName = user.optString("full_name", ""),
                    profilePicUrl = pic,
                    biography = user.optString("biography", ""),
                    followersCount = user.optInt("follower_count", 0),
                    followingCount = user.optInt("following_count", 0),
                    postsCount = user.optInt("media_count", 0),
                    isLive = true
                )
            } catch (_: Exception) {
                null
            }
        }

        fun removeAvatar(cookie: String, proxy: String? = null): Boolean {
            val auth = IgTaToolClient.cookieOrTokenToIgt2(cookie)
            if (!auth.isValid) return false
            val client = buildOkHttpClient(parseProxy(proxy), timeoutSec = 15L)
            val dev = IgTaToolClient.getDeviceIdsForUid(auth.userId)
            val (code, body) = IgTaToolClient.executeMobilePost(
                client = client,
                auth = auth,
                url = "$BASE_URL/accounts/remove_profile_picture/",
                params = mapOf("_uid" to auth.userId, "_uuid" to dev.deviceId)
            )
            return code == 200 || body.contains("\"status\":\"ok\"")
        }

        /**
         * KIỂM TRA ĐỘ SỐNG BẰNG MOBILE APP TOKEN (`Bearer IGT:2:...`).
         */
        fun checkCookieIg(cookie: String, proxy: String? = null): CookieCheckResult {
            val client = buildOkHttpClient(parseProxy(proxy), timeoutSec = 15L)
            val info = IgTaToolClient.checkCookieIg(client, cookie)
            if (!info.isLive) {
                return CookieCheckResult(
                    isLive = false,
                    userId = info.userId,
                    rawJson = info.rawJson.ifBlank { info.errorMessage.orEmpty() }
                )
            }

            // Bổ sung follower/following/posts từ /users/{uid}/info/
            val detail = if (info.userId.isNotBlank()) getAvatar(info.userId, cookie, proxy) else null
            return CookieCheckResult(
                isLive = true,
                username = info.username,
                userId = info.userId,
                fullName = info.fullName.ifBlank { detail?.fullName.orEmpty() },
                biography = info.biography.ifBlank { detail?.biography.orEmpty() },
                email = info.email,
                phoneNumber = info.phoneNumber,
                profilePicUrl = detail?.profilePicUrl?.takeIf { it.startsWith("http") } ?: info.profilePicUrl,
                rawJson = info.rawJson,
                followersCount = detail?.followersCount ?: 0,
                followingCount = detail?.followingCount ?: 0,
                postsCount = detail?.postsCount ?: 0
            )
        }

        fun resolveTargetUserId(linkJob: String, proxy: String? = null): String? {
            val clean = linkJob.trim().trim('/')
            if (clean.isBlank()) return null
            if (clean.all { it.isDigit() }) return clean
            val anySession = sessionCache.values.firstOrNull() ?: return null
            val client = buildOkHttpClient(parseProxy(proxy), timeoutSec = 15L)
            return IgTaToolClient.extractTargetIdFromUrl(client, anySession.cookie, clean)
        }

        fun resolveMediaId(linkJob: String, proxy: String? = null): String? {
            val clean = linkJob.trim()
            if (clean.isBlank()) return null
            if (clean.all { it.isDigit() }) return clean
            val sc = extractShortcode(clean)
            if (!sc.isNullOrBlank()) return shortcodeToMediaId(sc)
            return null
        }

        fun cleanJsonResponse(raw: String): String {
            var s = raw.trim()
            if (s.startsWith("for (;;);")) s = s.removePrefix("for (;;);").trim()
            return s
        }

        fun extractTokensFromHtml(html: String, fallbackLsd: String = "", fallbackJazoest: String = ""): Triple<String, String, String> {
            return Triple("", fallbackLsd, fallbackJazoest)
        }

        fun normalizeToIosCookie(rawCookie: String): String {
            val unquoted = unquoteCookie(rawCookie)
            val auth = IgTaToolClient.cookieOrTokenToIgt2(unquoted)
            return if (auth.isValid) auth.token else unquoted
        }

        private fun unquoteCookie(raw: String): String {
            var s = raw.trim()
            if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
                s = s.substring(1, s.length - 1).trim()
            }
            return s
        }

        private fun extractActorId(input: String): String {
            val auth = IgTaToolClient.cookieOrTokenToIgt2(input)
            if (auth.userId.isNotBlank()) return auth.userId
            val m = Regex("ds_user_id=(\\d+)").find(input)
            return m?.groupValues?.get(1) ?: ""
        }

        fun parseProxy(proxyStr: String?): ProxyConfig? {
            val raw = proxyStr?.trim().orEmpty()
            if (raw.isBlank()) return null
            val parts = raw.split(":")
            if (parts.size < 2) return null
            val host = parts[0].trim()
            val port = parts[1].trim().toIntOrNull() ?: return null
            if (host.isBlank() || port <= 0) return null
            val user = parts.getOrNull(2)?.trim()?.takeIf { it.isNotBlank() }
            val pass = parts.getOrNull(3)?.trim()?.takeIf { it.isNotBlank() }
            return ProxyConfig(host = host, port = port, username = user, password = pass)
        }

        fun buildOkHttpClient(proxyConfig: ProxyConfig? = null, timeoutSec: Long = 25L): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(timeoutSec, TimeUnit.SECONDS)
                .readTimeout(timeoutSec, TimeUnit.SECONDS)
                .writeTimeout(timeoutSec, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)

            if (proxyConfig != null) {
                builder.proxy(Proxy(proxyConfig.type, InetSocketAddress(proxyConfig.host, proxyConfig.port)))
                if (!proxyConfig.username.isNullOrBlank()) {
                    builder.proxyAuthenticator { _, response ->
                        response.request.newBuilder()
                            .header("Proxy-Authorization", Credentials.basic(proxyConfig.username, proxyConfig.password.orEmpty()))
                            .build()
                    }
                }
            }
            return builder.build()
        }

        fun unescapeUnicode(str: String): String {
            if (!str.contains("\\u")) return str
            val regex = Regex("""\\u([0-9a-fA-F]{4})""")
            return regex.replace(str) { matchResult ->
                try {
                    matchResult.groupValues[1].toInt(16).toChar().toString()
                } catch (_: Exception) {
                    matchResult.value
                }
            }
        }

        fun fetchPasswordEncryptionKey(client: OkHttpClient): Pair<Int, String>? {
            val endpoints = listOf(
                "$BASE_URL/qe/sync/",
                "https://i.instagram.com/api/v2/qe/sync/"
            )
            for (ep in endpoints) {
                try {
                    val req = Request.Builder()
                        .url(ep)
                        .post(FormBody.Builder().build())
                        .header("User-Agent", IG_APP_UA)
                        .header("X-IG-Connection-Type", IG_CONN_TYPE)
                        .header("X-IG-Capabilities", IG_CAPABILITIES)
                        .build()
                    client.newCall(req).execute().use { res ->
                        val pubKey = res.header("ig-set-password-encryption-pub-key")
                        val keyIdStr = res.header("ig-set-password-encryption-key-id")
                        if (!pubKey.isNullOrEmpty() && !keyIdStr.isNullOrEmpty()) {
                            return Pair(keyIdStr.toInt(), pubKey)
                        }
                    }
                } catch (_: Exception) {}
            }
            return null
        }

        fun encryptPassword(password: String, keyId: Int, publicKeyBase64OrPem: String): String {
            val timestampSeconds = System.currentTimeMillis() / 1000L
            val timestampStr = timestampSeconds.toString()

            val random = java.security.SecureRandom()
            val aesKeyBytes = ByteArray(32).also { random.nextBytes(it) }
            val ivBytes = ByteArray(12).also { random.nextBytes(it) }

            var pemText = publicKeyBase64OrPem.trim()
            if (!pemText.contains("-----BEGIN")) {
                try {
                    val decodedBytes = android.util.Base64.decode(pemText, android.util.Base64.DEFAULT)
                    val decodedStr = String(decodedBytes, Charsets.UTF_8)
                    if (decodedStr.contains("-----BEGIN")) pemText = decodedStr
                } catch (_: Exception) {}
            }

            val cleanKey = pemText
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace("\r", "")
                .replace("\n", "")
                .trim()
            val keyBytes = android.util.Base64.decode(cleanKey, android.util.Base64.DEFAULT)
            val keySpec = java.security.spec.X509EncodedKeySpec(keyBytes)
            val rsaPublicKey = java.security.KeyFactory.getInstance("RSA").generatePublic(keySpec)

            val rsaCipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
            rsaCipher.init(javax.crypto.Cipher.ENCRYPT_MODE, rsaPublicKey)
            val encryptedAesKey = rsaCipher.doFinal(aesKeyBytes)

            val gcmCipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            val secretKey = javax.crypto.spec.SecretKeySpec(aesKeyBytes, "AES")
            val gcmSpec = javax.crypto.spec.GCMParameterSpec(128, ivBytes)
            gcmCipher.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey, gcmSpec)
            gcmCipher.updateAAD(timestampStr.toByteArray(Charsets.UTF_8))

            val gcmCiphertextAndTag = gcmCipher.doFinal(password.toByteArray(Charsets.UTF_8))
            val tagLength = 16
            val ciphertextLength = gcmCiphertextAndTag.size - tagLength
            val tagBytes = gcmCiphertextAndTag.copyOfRange(ciphertextLength, gcmCiphertextAndTag.size)
            val ciphertextBytes = gcmCiphertextAndTag.copyOfRange(0, ciphertextLength)

            val output = java.io.ByteArrayOutputStream()
            output.write(1)
            output.write(keyId)
            output.write(ivBytes)
            output.write(java.nio.ByteBuffer.allocate(2).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(encryptedAesKey.size.toShort()).array())
            output.write(encryptedAesKey)
            output.write(tagBytes)
            output.write(ciphertextBytes)

            val b64Payload = android.util.Base64.encodeToString(output.toByteArray(), android.util.Base64.NO_WRAP)
            return "#PWD_INSTAGRAM:4:$timestampStr:$b64Payload"
        }

        fun loginWithCredentials(
            usernameInput: String,
            passwordRaw: String,
            twoFaSecret: String? = null,
            proxy: String? = null
        ): IgLoginResult {
            val proxyConfig = parseProxy(proxy)
            val username = usernameInput.trim()

            val cookieStore = ConcurrentHashMap<String, String>()
            val client = buildOkHttpClient(proxyConfig, timeoutSec = 30L).newBuilder()
                .cookieJar(object : CookieJar {
                    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                        for (c in cookies) cookieStore[c.name] = c.value
                    }
                    override fun loadForRequest(url: HttpUrl): List<Cookie> {
                        return cookieStore.map { (name, value) ->
                            Cookie.Builder().domain(url.host).name(name).value(value).build()
                        }
                    }
                })
                .build()

            val keyInfo = fetchPasswordEncryptionKey(client)
            val encPassword = if (keyInfo != null) {
                try {
                    encryptPassword(passwordRaw, keyInfo.first, keyInfo.second)
                } catch (_: Exception) {
                    "#PWD_INSTAGRAM:0:${System.currentTimeMillis() / 1000L}:$passwordRaw"
                }
            } else {
                "#PWD_INSTAGRAM:0:${System.currentTimeMillis() / 1000L}:$passwordRaw"
            }

            fun buildFinalToken(): String {
                val sb = StringBuilder()
                cookieStore.forEach { (k, v) -> sb.append("$k=$v; ") }
                return normalizeToIosCookie(sb.toString())
            }

            val deviceId = "android-${UUID.randomUUID().toString().replace("-", "").take(16)}"
            val phoneId = UUID.randomUUID().toString()
            val guid = UUID.randomUUID().toString()

            val restBody = FormBody.Builder()
                .add("username", username)
                .add("enc_password", encPassword)
                .add("device_id", deviceId)
                .add("phone_id", phoneId)
                .add("guid", guid)
                .add("login_attempt_count", "0")
                .build()

            val restReq = Request.Builder()
                .url("$BASE_URL/accounts/login/")
                .post(restBody)
                .header("User-Agent", IG_APP_UA)
                .header("X-IG-Connection-Type", IG_CONN_TYPE)
                .header("X-IG-Capabilities", IG_CAPABILITIES)
                .header("Accept-Language", "vi-VN, en-US")
                .build()

            val restRaw: String
            val restJson: JSONObject?
            try {
                val restRes = client.newCall(restReq).execute()
                restRaw = restRes.body?.string().orEmpty()
                restJson = try { JSONObject(restRaw) } catch (_: Exception) { null }
            } catch (e: Exception) {
                return IgLoginResult(isSuccess = false, message = "Lỗi kết nối: ${e.message}")
            }

            val loggedInUser = restJson?.optJSONObject("logged_in_user")
            val isTwoFactor = restJson?.optBoolean("two_factor_required", false) == true

            if (loggedInUser != null) {
                val finalToken = buildFinalToken()
                val checkInfo = try { checkCookieIg(finalToken, proxy) } catch (_: Exception) { CookieCheckResult(isLive = true) }
                return IgLoginResult(
                    isSuccess = true,
                    userId = loggedInUser.optString("pk", "").ifBlank { checkInfo.userId },
                    username = loggedInUser.optString("username", "").ifBlank { checkInfo.username }.ifBlank { username },
                    fullName = loggedInUser.optString("full_name", "").ifBlank { checkInfo.fullName },
                    cookie = finalToken,
                    avatarUrl = loggedInUser.optString("profile_pic_url", "").ifBlank { checkInfo.profilePicUrl },
                    message = "Đăng nhập thành công",
                    rawResponse = restRaw
                )
            }

            if (isTwoFactor) {
                val twoFaInfo = restJson?.optJSONObject("two_factor_info")
                val identifier = twoFaInfo?.optString("two_factor_identifier").orEmpty()
                val secretClean = twoFaSecret?.trim().orEmpty()

                if (secretClean.isNotBlank()) {
                    val otpCode = if (secretClean.length == 6 && secretClean.all { it.isDigit() }) secretClean
                    else TotpGenerator.generateTotp(secretClean)

                    if (otpCode.isNotBlank()) {
                        val twoFaBody = FormBody.Builder()
                            .add("username", username)
                            .add("verification_code", otpCode)
                            .add("two_factor_identifier", identifier)
                            .add("trust_this_device", "1")
                            .add("device_id", deviceId)
                            .add("guid", guid)
                            .build()

                        val twoFaReq = Request.Builder()
                            .url("$BASE_URL/accounts/two_factor_login/")
                            .post(twoFaBody)
                            .header("User-Agent", IG_APP_UA)
                            .header("X-IG-Connection-Type", IG_CONN_TYPE)
                            .header("X-IG-Capabilities", IG_CAPABILITIES)
                            .build()

                        val twoFaRaw = try {
                            client.newCall(twoFaReq).execute().use { it.body?.string() ?: "" }
                        } catch (e: Exception) {
                            return IgLoginResult(
                                isSuccess = false,
                                isTwoFactorRequired = true,
                                message = "Lỗi kết nối 2FA: ${e.message}"
                            )
                        }

                        val twoFaJson = try { JSONObject(twoFaRaw) } catch (_: Exception) { null }
                        val loggedIn2fa = twoFaJson?.optJSONObject("logged_in_user")
                        if (loggedIn2fa != null) {
                            val finalToken = buildFinalToken()
                            val checkInfo = try { checkCookieIg(finalToken, proxy) } catch (_: Exception) { CookieCheckResult(isLive = true) }
                            return IgLoginResult(
                                isSuccess = true,
                                userId = loggedIn2fa.optString("pk", "").ifBlank { checkInfo.userId },
                                username = loggedIn2fa.optString("username", "").ifBlank { username },
                                fullName = loggedIn2fa.optString("full_name", "").ifBlank { checkInfo.fullName },
                                cookie = finalToken,
                                avatarUrl = loggedIn2fa.optString("profile_pic_url", "").ifBlank { checkInfo.profilePicUrl },
                                message = "Xác thực 2FA thành công",
                                rawResponse = twoFaRaw
                            )
                        }
                        val err2fa = twoFaJson?.optString("message", "").orEmpty()
                            .ifBlank { "Mã 2FA không chính xác hoặc đã hết hạn" }
                        return IgLoginResult(
                            isSuccess = false,
                            isTwoFactorRequired = true,
                            message = err2fa,
                            rawResponse = twoFaRaw
                        )
                    }
                }
                return IgLoginResult(
                    isSuccess = false,
                    isTwoFactorRequired = true,
                    message = "Tài khoản yêu cầu mã 2FA. Vui lòng nhập 2FA Secret hoặc OTP 6 số!"
                )
            }

            val igError = restJson?.optString("message", "").orEmpty().ifBlank {
                restJson?.optString("error_type", "").orEmpty()
            }.ifBlank {
                if (restJson?.optBoolean("user") == false) "Tài khoản không tồn tại"
                else "Sai mật khẩu hoặc tài khoản bị giới hạn"
            }
            return IgLoginResult(isSuccess = false, message = igError, rawResponse = restRaw)
        }

        fun reloginIfExpired(account: com.cayxu.app.data.local.InstagramAccount, context: android.content.Context): Boolean {
            if (account.password.isBlank()) return false
            val loginRes = loginWithCredentials(
                usernameInput = account.username,
                passwordRaw = account.password,
                twoFaSecret = account.twoFactor,
                proxy = account.proxy
            )
            if (loginRes.isSuccess && loginRes.cookie.isNotBlank()) {
                val updated = account.copy(
                    cookie = loginRes.cookie,
                    isLive = true,
                    avatar = if (loginRes.avatarUrl.isNotBlank()) loginRes.avatarUrl else account.avatar,
                    fullName = if (loginRes.fullName.isNotBlank()) loginRes.fullName else account.fullName
                )
                com.cayxu.app.data.local.InstagramAccountsStore.updateAccount(context, updated)
                return true
            }
            return false
        }
    }
}
