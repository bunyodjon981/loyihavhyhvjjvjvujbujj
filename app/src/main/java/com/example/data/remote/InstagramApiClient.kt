package com.example.data.remote

import com.example.data.local.SessionStorage
import com.example.data.model.IgFriendshipStatus
import com.example.data.model.IgProfile
import com.example.data.model.IgSession
import com.example.data.model.IgUserItem
import com.example.data.model.IgVideoPost
import com.example.data.model.LoginResult
import com.example.data.model.UsersPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class InstagramApiException(
    val code: Int,
    override val message: String,
    val isRateLimited: Boolean = false,
    val isChallengeOrExpired: Boolean = false,
) : Exception(message)

class InstagramApiClient(
    private val webBridge: WebViewApiBridge? = null,
) {

    private class MemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val host = url.host
            val existing = store.getOrPut(host) { mutableListOf() }
            synchronized(existing) {
                for (cookie in cookies) {
                    existing.removeAll { it.name == cookie.name }
                    if (cookie.value.isNotBlank()) {
                        existing.add(cookie)
                    }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            return store[url.host]?.toList() ?: emptyList()
        }

        fun getAllCookiesForDomain(): Map<String, String> {
            val merged = LinkedHashMap<String, String>()
            store.values.forEach { list ->
                synchronized(list) {
                    list.forEach { merged[it.name] = it.value }
                }
            }
            return merged
        }

        fun clear() = store.clear()
    }

    private val cookieJar = MemoryCookieJar()

    @Volatile
    private var preferWebBridge: Boolean = false

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private companion object {
        const val USER_AGENT = WebViewApiBridge.CHROME_UA
        const val MOBILE_IG_UA =
            "Instagram 275.0.0.27.98 Android (33/13; 420dpi; 1080x2400; Google/oriole; Pixel 6; oriole; gs101; en_US; 458229237)"
        const val IG_APP_ID = "936619743392459"
        const val ASBD_ID = "129477"
        const val BASE_URL = "https://www.instagram.com"
        const val MOBILE_BASE_URL = "https://i.instagram.com"
    }

    suspend fun resetSessionState() {
        preferWebBridge = false
        cookieJar.clear()
        webBridge?.reset()
    }

    suspend fun loginWithCredentials(rawUsername: String, password: String): LoginResult =
        withContext(Dispatchers.IO) {
            val cleanUser = InstagramUrlParser.extractUsername(rawUsername) ?: rawUsername.trim()
            if (cleanUser.isBlank() || password.isBlank()) {
                return@withContext LoginResult.Error("Username va parolni kiriting")
            }

            cookieJar.clear()
            preferWebBridge = false

            val initReq = Request.Builder()
                .url("$BASE_URL/accounts/login/")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()

            var csrfToken = ""
            runCatching {
                client.newCall(initReq).execute().use { resp ->
                    val html = resp.body?.string().orEmpty()
                    csrfToken = cookieJar.getAllCookiesForDomain()["csrftoken"].orEmpty()
                    if (csrfToken.isBlank()) {
                        val match = Regex("\"csrf_token\"\\s*:\\s*\"([^\"]+)\"").find(html)
                        csrfToken = match?.groupValues?.getOrNull(1).orEmpty()
                    }
                }
            }

            if (csrfToken.isBlank()) {
                val sharedDataReq = Request.Builder()
                    .url("$BASE_URL/api/v1/web/data/shared_data/")
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "*/*")
                    .header("X-IG-App-ID", IG_APP_ID)
                    .get()
                    .build()
                runCatching {
                    client.newCall(sharedDataReq).execute().use { resp ->
                        resp.body?.string()
                        csrfToken = cookieJar.getAllCookiesForDomain()["csrftoken"].orEmpty()
                    }
                }
            }

            val epochSeconds = System.currentTimeMillis() / 1000L
            val encPassword = "#PWD_INSTAGRAM_BROWSER:0:$epochSeconds:$password"

            val formBody = FormBody.Builder()
                .add("enc_password", encPassword)
                .add("username", cleanUser)
                .add("queryParams", "{}")
                .add("optIntoOneTap", "false")
                .build()

            val loginReq = Request.Builder()
                .url("$BASE_URL/api/v1/web/accounts/login/ajax/")
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*")
                .header("X-CSRFToken", csrfToken)
                .header("X-IG-App-ID", IG_APP_ID)
                .header("X-ASBD-ID", ASBD_ID)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "$BASE_URL/accounts/login/")
                .header("Origin", BASE_URL)
                .post(formBody)
                .build()

            return@withContext runCatching {
                client.newCall(loginReq).execute().use { resp ->
                    val bodyStr = stripJsonPrefix(resp.body?.string().orEmpty())
                    val json = runCatching { JSONObject(bodyStr) }.getOrNull()

                    if (json == null) {
                        return@use LoginResult.WebVerificationRequired(
                            checkpointUrl = "$BASE_URL/accounts/login/",
                            reason = "Instagram xavfsizlik tekshiruvini talab qilmoqda. Brauzer oynasida kiring.",
                        )
                    }

                    val authenticated = json.optBoolean("authenticated", false)
                    val userId = json.optString("userId", "")
                    val twoFactor = json.optBoolean("two_factor_required", false)
                    val checkpointUrl = json.optString("checkpoint_url", "")
                    val message = json.optString("message", "")
                    val errorType = json.optString("error_type", "")

                    if (authenticated && userId.isNotBlank()) {
                        val cookiesMap = cookieJar.getAllCookiesForDomain()
                        val sessionId = cookiesMap["sessionid"].orEmpty()
                        val finalCsrf = cookiesMap["csrftoken"].orEmpty().ifBlank { csrfToken }
                        val cookiesRaw = cookiesMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
                        syncCookiesToWebView(cookiesMap)

                        if (sessionId.isNotBlank()) {
                            LoginResult.Success(
                                IgSession(
                                    userId = userId,
                                    username = cleanUser,
                                    sessionId = sessionId,
                                    csrfToken = finalCsrf,
                                    cookiesRaw = cookiesRaw,
                                )
                            )
                        } else {
                            LoginResult.WebVerificationRequired(
                                checkpointUrl = "$BASE_URL/accounts/login/",
                                reason = "Brauzer orqali sessiyani tasdiqlang.",
                            )
                        }
                    } else if (twoFactor || checkpointUrl.isNotBlank() ||
                        message.contains("checkpoint", ignoreCase = true) ||
                        message.contains("challenge", ignoreCase = true) ||
                        errorType.contains("checkpoint", ignoreCase = true)
                    ) {
                        val cookiesMap = cookieJar.getAllCookiesForDomain()
                        syncCookiesToWebView(cookiesMap)
                        val fullCheckpoint = when {
                            checkpointUrl.startsWith("http") && !checkpointUrl.contains("applink") -> checkpointUrl
                            checkpointUrl.startsWith("/") -> "$BASE_URL$checkpointUrl"
                            else -> "$BASE_URL/accounts/login/"
                        }
                        LoginResult.WebVerificationRequired(
                            checkpointUrl = fullCheckpoint,
                            reason = when {
                                twoFactor -> "Ikki bosqichli himoya (2FA) kodi talab qilinadi."
                                else -> "Instagram xavfsizlik tekshiruvini yakunlang."
                            },
                        )
                    } else if (json.has("user") && !json.optBoolean("user", true)) {
                        LoginResult.Error("Bunday Instagram username topilmadi")
                    } else if (json.has("authenticated") && !authenticated) {
                        LoginResult.Error("Parol noto'g'ri. Tekshirib qayta kiriting yoki brauzer orqali kiring.")
                    } else if (resp.code == 400 || resp.code == 403 || resp.code == 429) {
                        syncCookiesToWebView(cookieJar.getAllCookiesForDomain())
                        LoginResult.WebVerificationRequired(
                            checkpointUrl = "$BASE_URL/accounts/login/",
                            reason = "Instagram qo'shimcha tasdiqlash so'ramoqda. Brauzer orqali kiring.",
                        )
                    } else {
                        LoginResult.Error(
                            message.ifBlank { "Kirishda xatolik (${resp.code}). Brauzer orqali ulanishni sinab ko'ring." }
                        )
                    }
                }
            }.getOrElse { e ->
                LoginResult.Error("Tarmoq xatoligi: ${e.localizedMessage ?: "ulanib bo'lmadi"}")
            }
        }

    suspend fun fetchUserProfile(username: String, session: IgSession?): IgProfile =
        withContext(Dispatchers.IO) {
            val clean = InstagramUrlParser.extractUsername(username)
                ?: throw InstagramApiException(400, "Noto'g'ri username yoki havola")
            val encoded = URLEncoder.encode(clean, "UTF-8")

            // Primary: web_profile_info
            val primaryResult = runCatching {
                val json = executeGet("$BASE_URL/api/v1/users/web_profile_info/?username=$encoded", session)
                val userObj = json.optJSONObject("data")?.optJSONObject("user")
                    ?: json.optJSONObject("graphql")?.optJSONObject("user")
                if (userObj != null) parseWebProfileUser(userObj, clean) else null
            }

            val profile = primaryResult.getOrNull()
            if (profile != null && profile.userId.isNotBlank()) {
                return@withContext profile
            }

            // Secondary fallback when authenticated: topsearch -> user info
            if (session != null) {
                val matched = runCatching {
                    searchUsers(clean, session).firstOrNull {
                        it.username.equals(clean, ignoreCase = true)
                    }
                }.getOrNull()
                if (matched != null) {
                    return@withContext runCatching {
                        fetchProfileById(matched.userId, session)
                    }.getOrElse {
                        IgProfile(
                            userId = matched.userId,
                            username = matched.username,
                            fullName = matched.fullName,
                            biography = "",
                            profilePicUrl = matched.profilePicUrl,
                            isVerified = matched.isVerified,
                            isPrivate = matched.isPrivate,
                            followersCount = 0,
                            followingCount = 0,
                            postsCount = 0,
                        )
                    }
                }
            }

            throw (primaryResult.exceptionOrNull() as? InstagramApiException)
                ?: InstagramApiException(404, "@$clean profili topilmadi")
        }

    private fun parseWebProfileUser(userObj: JSONObject, fallbackUsername: String): IgProfile {
        val picHd = userObj.optString("profile_pic_url_hd", "")
        val picNormal = userObj.optString("profile_pic_url", "")
        return IgProfile(
            userId = userObj.optString("id", "").ifBlank { userObj.optString("pk", "") },
            username = userObj.optString("username", fallbackUsername),
            fullName = userObj.optString("full_name", "").ifBlank { fallbackUsername },
            biography = userObj.optString("biography", ""),
            profilePicUrl = picHd.ifBlank { picNormal },
            isVerified = userObj.optBoolean("is_verified", false),
            isPrivate = userObj.optBoolean("is_private", false),
            followersCount = userObj.optJSONObject("edge_followed_by")?.optInt("count", 0)
                ?: userObj.optInt("follower_count", 0),
            followingCount = userObj.optJSONObject("edge_follow")?.optInt("count", 0)
                ?: userObj.optInt("following_count", 0),
            postsCount = userObj.optJSONObject("edge_owner_to_timeline_media")?.optInt("count", 0)
                ?: userObj.optInt("media_count", 0),
            externalUrl = userObj.optString("external_url", ""),
        )
    }

    suspend fun fetchCurrentAccountUsername(session: IgSession): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val json = executeGet("$BASE_URL/api/v1/accounts/current_user/?edit=true", session)
                json.optJSONObject("user")?.optString("username")?.takeIf { it.isNotBlank() }
                    ?: json.optJSONObject("form_data")?.optString("username")?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }

    suspend fun fetchProfileById(userId: String, session: IgSession): IgProfile =
        withContext(Dispatchers.IO) {
            // 1. Try www.instagram.com/api/v1/users/$userId/info/ (via OkHttp/WebViewBridge)
            val webAttempt = runCatching {
                val json = executeGet("$BASE_URL/api/v1/users/$userId/info/", session)
                parseMobileUserInfo(json, userId)
            }.getOrNull()
            if (webAttempt != null && webAttempt.username.isNotBlank()) return@withContext webAttempt

            // 2. Try mobile endpoint i.instagram.com with Android IG User-Agent
            val mobileAttempt = runCatching {
                val json = executeMobileGet("$MOBILE_BASE_URL/api/v1/users/$userId/info/", session)
                parseMobileUserInfo(json, userId)
            }.getOrNull()
            if (mobileAttempt != null && mobileAttempt.username.isNotBlank()) return@withContext mobileAttempt

            // 3. If querying own account, resolve username via current_user and call web_profile_info
            if (userId == session.userId) {
                val username = fetchCurrentAccountUsername(session)
                if (!username.isNullOrBlank()) {
                    return@withContext fetchUserProfile(username, session)
                }
            }

            throw InstagramApiException(404, "Profil ma'lumotini yuklab bo'lmadi")
        }

    private fun parseMobileUserInfo(json: JSONObject, fallbackUserId: String): IgProfile? {
        val userObj = json.optJSONObject("user") ?: return null
        val hdUrl = userObj.optJSONObject("hd_profile_pic_url_info")?.optString("url").orEmpty()
        return IgProfile(
            userId = userObj.optString("pk", fallbackUserId).ifBlank { fallbackUserId },
            username = userObj.optString("username", ""),
            fullName = userObj.optString("full_name", ""),
            biography = userObj.optString("biography", ""),
            profilePicUrl = hdUrl.ifBlank { userObj.optString("profile_pic_url", "") },
            isVerified = userObj.optBoolean("is_verified", false),
            isPrivate = userObj.optBoolean("is_private", false),
            followersCount = userObj.optInt("follower_count", 0),
            followingCount = userObj.optInt("following_count", 0),
            postsCount = userObj.optInt("media_count", 0),
            externalUrl = userObj.optString("external_url", ""),
        )
    }

    suspend fun fetchUserVideos(userId: String, username: String, session: IgSession): List<IgVideoPost> =
        withContext(Dispatchers.IO) {
            val resultMap = LinkedHashMap<String, IgVideoPost>()

            // 1. Clips (Reels) endpoint
            runCatching {
                val params = mapOf(
                    "target_user_id" to userId,
                    "page_size" to "24",
                    "include_feed_video" to "true",
                )
                val json = executePost("$BASE_URL/api/v1/clips/user/", params, session)
                val items = json.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val media = items.optJSONObject(i)?.optJSONObject("media") ?: items.optJSONObject(i)
                        if (media != null) {
                            parseFeedVideoItem(media)?.let { resultMap[it.id] = it }
                        }
                    }
                }
            }

            // 2. User feed endpoint for regular video posts
            runCatching {
                val json = executeGet("$BASE_URL/api/v1/feed/user/$userId/?count=33", session)
                val items = json.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val media = items.optJSONObject(i) ?: continue
                        val mediaType = media.optInt("media_type", 1)
                        val hasVideo = mediaType == 2 || media.has("video_versions")
                        if (hasVideo) {
                            parseFeedVideoItem(media)?.let { post ->
                                if (!resultMap.containsKey(post.id)) {
                                    resultMap[post.id] = post
                                }
                            }
                        }
                    }
                }
            }

            // 3. Fallback from web_profile_info timeline edges
            if (resultMap.isEmpty() && username.isNotBlank()) {
                runCatching {
                    val encoded = URLEncoder.encode(username, "UTF-8")
                    val json = executeGet("$BASE_URL/api/v1/users/web_profile_info/?username=$encoded", session)
                    val edges = json.optJSONObject("data")
                        ?.optJSONObject("user")
                        ?.optJSONObject("edge_owner_to_timeline_media")
                        ?.optJSONArray("edges")
                    if (edges != null) {
                        for (i in 0 until edges.length()) {
                            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                            if (node.optBoolean("is_video", false)) {
                                val id = node.optString("id", "")
                                if (id.isNotBlank()) {
                                    val captionEdges = node.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")
                                    val caption = captionEdges?.optJSONObject(0)?.optJSONObject("node")?.optString("text").orEmpty()
                                    resultMap[id] = IgVideoPost(
                                        id = id,
                                        shortCode = node.optString("shortcode", ""),
                                        thumbnailUrl = node.optString("thumbnail_src", "").ifBlank { node.optString("display_url", "") },
                                        videoUrl = node.optString("video_url", ""),
                                        caption = caption,
                                        viewCount = node.optLong("video_view_count", 0L),
                                        likeCount = node.optJSONObject("edge_liked_by")?.optLong("count", 0L)
                                            ?: node.optJSONObject("edge_media_preview_like")?.optLong("count", 0L) ?: 0L,
                                        commentCount = node.optJSONObject("edge_media_to_comment")?.optLong("count", 0L) ?: 0L,
                                        durationSeconds = 0.0,
                                        takenAtEpochSeconds = node.optLong("taken_at_timestamp", 0L),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            resultMap.values.sortedByDescending { it.takenAtEpochSeconds }
        }

    suspend fun fetchFollowers(userId: String, maxId: String?, session: IgSession): UsersPage =
        withContext(Dispatchers.IO) {
            val urlBuilder = StringBuilder("$BASE_URL/api/v1/friendships/$userId/followers/?count=50&search_surface=follow_list_page")
            if (!maxId.isNullOrBlank()) {
                urlBuilder.append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
            }
            val json = runCatching {
                executeGet(urlBuilder.toString(), session)
            }.getOrElse {
                val mobileUrl = StringBuilder("$MOBILE_BASE_URL/api/v1/friendships/$userId/followers/?count=50")
                if (!maxId.isNullOrBlank()) {
                    mobileUrl.append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
                }
                executeMobileGet(mobileUrl.toString(), session)
            }
            val users = parseUsersArray(json.optJSONArray("users"))
            val next = json.optString("next_max_id", "").takeIf { it.isNotBlank() && it != "null" }
            UsersPage(users = users, nextMaxId = next)
        }

    suspend fun fetchFollowing(userId: String, maxId: String?, session: IgSession): UsersPage =
        withContext(Dispatchers.IO) {
            val urlBuilder = StringBuilder("$BASE_URL/api/v1/friendships/$userId/following/?count=50")
            if (!maxId.isNullOrBlank()) {
                urlBuilder.append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
            }
            val json = runCatching {
                executeGet(urlBuilder.toString(), session)
            }.getOrElse {
                val mobileUrl = StringBuilder("$MOBILE_BASE_URL/api/v1/friendships/$userId/following/?count=50")
                if (!maxId.isNullOrBlank()) {
                    mobileUrl.append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
                }
                executeMobileGet(mobileUrl.toString(), session)
            }
            val users = parseUsersArray(json.optJSONArray("users"))
            val next = json.optString("next_max_id", "").takeIf { it.isNotBlank() && it != "null" }
            UsersPage(users = users, nextMaxId = next)
        }

    suspend fun fetchFriendshipStatus(targetUserId: String, session: IgSession): IgFriendshipStatus =
        withContext(Dispatchers.IO) {
            val json = executeGet("$BASE_URL/api/v1/friendships/show/$targetUserId/", session)
            IgFriendshipStatus(
                following = json.optBoolean("following", false),
                followedBy = json.optBoolean("followed_by", false),
                outgoingRequest = json.optBoolean("outgoing_request", false),
                incomingRequest = json.optBoolean("incoming_request", false),
            )
        }

    suspend fun followUser(targetUserId: String, session: IgSession): IgFriendshipStatus =
        withContext(Dispatchers.IO) {
            val json = executePost("$BASE_URL/api/v1/friendships/create/$targetUserId/", emptyMap(), session)
            val statusObj = json.optJSONObject("friendship_status")
            IgFriendshipStatus(
                following = statusObj?.optBoolean("following", true) ?: true,
                followedBy = statusObj?.optBoolean("followed_by", false) ?: false,
                outgoingRequest = statusObj?.optBoolean("outgoing_request", false) ?: false,
                incomingRequest = statusObj?.optBoolean("incoming_request", false) ?: false,
            )
        }

    suspend fun unfollowUser(targetUserId: String, session: IgSession): IgFriendshipStatus =
        withContext(Dispatchers.IO) {
            val json = executePost("$BASE_URL/api/v1/friendships/destroy/$targetUserId/", emptyMap(), session)
            val statusObj = json.optJSONObject("friendship_status")
            IgFriendshipStatus(
                following = statusObj?.optBoolean("following", false) ?: false,
                followedBy = statusObj?.optBoolean("followed_by", false) ?: false,
                outgoingRequest = statusObj?.optBoolean("outgoing_request", false) ?: false,
                incomingRequest = statusObj?.optBoolean("incoming_request", false) ?: false,
            )
        }

    suspend fun searchUsers(query: String, session: IgSession): List<IgUserItem> =
        withContext(Dispatchers.IO) {
            val clean = query.trim().removePrefix("@")
            if (clean.isBlank()) return@withContext emptyList()
            val encoded = URLEncoder.encode(clean, "UTF-8")
            val json = executeGet(
                "$BASE_URL/api/v1/web/search/topsearch/?context=blended&query=$encoded&include_reel=false",
                session,
            )
            val usersArr = json.optJSONArray("users") ?: return@withContext emptyList()
            val out = ArrayList<IgUserItem>(usersArr.length())
            for (i in 0 until usersArr.length()) {
                val u = usersArr.optJSONObject(i)?.optJSONObject("user") ?: continue
                val id = u.optString("pk", "").ifBlank { u.optString("id", "") }
                if (id.isNotBlank()) {
                    out.add(
                        IgUserItem(
                            userId = id,
                            username = u.optString("username", ""),
                            fullName = u.optString("full_name", ""),
                            profilePicUrl = u.optString("profile_pic_url", ""),
                            isVerified = u.optBoolean("is_verified", false),
                            isPrivate = u.optBoolean("is_private", false),
                        )
                    )
                }
            }
            out
        }

    private fun parseUsersArray(arr: JSONArray?): List<IgUserItem> {
        if (arr == null) return emptyList()
        val list = ArrayList<IgUserItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("pk", "").ifBlank { obj.optString("id", "") }
            if (id.isBlank()) continue
            list.add(
                IgUserItem(
                    userId = id,
                    username = obj.optString("username", ""),
                    fullName = obj.optString("full_name", ""),
                    profilePicUrl = obj.optString("profile_pic_url", ""),
                    isVerified = obj.optBoolean("is_verified", false),
                    isPrivate = obj.optBoolean("is_private", false),
                )
            )
        }
        return list
    }

    private fun parseFeedVideoItem(media: JSONObject): IgVideoPost? {
        val id = media.optString("pk", "").ifBlank { media.optString("id", "") }
        if (id.isBlank()) return null

        val imageCandidates = media.optJSONObject("image_versions2")?.optJSONArray("candidates")
        val thumbUrl = imageCandidates?.optJSONObject(0)?.optString("url").orEmpty()
        val videoVersions = media.optJSONArray("video_versions")
        val videoUrl = videoVersions?.optJSONObject(0)?.optString("url").orEmpty()
        val caption = media.optJSONObject("caption")?.optString("text").orEmpty()

        val playCount = media.optLong("play_count", 0L)
        val viewCount = media.optLong("view_count", 0L)

        return IgVideoPost(
            id = id,
            shortCode = media.optString("code", ""),
            thumbnailUrl = thumbUrl,
            videoUrl = videoUrl,
            caption = caption,
            viewCount = if (playCount > 0) playCount else viewCount,
            likeCount = media.optLong("like_count", 0L),
            commentCount = media.optLong("comment_count", 0L),
            durationSeconds = media.optDouble("video_duration", 0.0),
            takenAtEpochSeconds = media.optLong("taken_at", 0L),
        )
    }

    private suspend fun executeGet(url: String, session: IgSession?): JSONObject {
        if (preferWebBridge && session != null && webBridge != null) {
            return executeViaWebBridge(url, "GET", emptyMap(), session.csrfToken)
        }

        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("X-IG-App-ID", IG_APP_ID)
            .header("X-ASBD-ID", ASBD_ID)
            .header("X-IG-WWW-Claim", "0")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("Referer", "$BASE_URL/")
            .get()

        if (session != null) {
            val cookieHeader = buildCookieHeader(session)
            if (cookieHeader.isNotBlank()) builder.header("Cookie", cookieHeader)
            if (session.csrfToken.isNotBlank()) builder.header("X-CSRFToken", session.csrfToken)
        }

        return try {
            executeAndParse(builder.build())
        } catch (e: InstagramApiException) {
            if (session != null && webBridge != null && !e.isRateLimited) {
                preferWebBridge = true
                executeViaWebBridge(url, "GET", emptyMap(), session.csrfToken)
            } else {
                throw e
            }
        }
    }

    private suspend fun executePost(
        url: String,
        formParams: Map<String, String>,
        session: IgSession,
    ): JSONObject {
        if (preferWebBridge && webBridge != null) {
            return executeViaWebBridge(url, "POST", formParams, session.csrfToken)
        }

        val formBuilder = FormBody.Builder()
        formParams.forEach { (k, v) -> formBuilder.add(k, v) }
        val cookieHeader = buildCookieHeader(session)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("X-IG-App-ID", IG_APP_ID)
            .header("X-ASBD-ID", ASBD_ID)
            .header("X-IG-WWW-Claim", "0")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("X-CSRFToken", session.csrfToken)
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("Referer", "$BASE_URL/")
            .header("Origin", BASE_URL)
            .apply {
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
            }
            .post(formBuilder.build())
            .build()

        return try {
            executeAndParse(req)
        } catch (e: InstagramApiException) {
            if (webBridge != null && !e.isRateLimited) {
                preferWebBridge = true
                executeViaWebBridge(url, "POST", formParams, session.csrfToken)
            } else {
                throw e
            }
        }
    }

    private fun executeMobileGet(url: String, session: IgSession): JSONObject {
        val cookieHeader = buildCookieHeader(session)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_IG_UA)
            .header("Accept", "*/*")
            .header("X-IG-App-ID", "936619743392459")
            .apply {
                if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                if (session.csrfToken.isNotBlank()) header("X-CSRFToken", session.csrfToken)
            }
            .get()
            .build()
        return executeAndParse(req)
    }

    private suspend fun executeViaWebBridge(
        url: String,
        method: String,
        formParams: Map<String, String>,
        csrfToken: String,
    ): JSONObject {
        val bridge = webBridge ?: throw InstagramApiException(500, "Brauzer ko'prigi mavjud emas")
        val resp = bridge.request(url, method, formParams, csrfToken)
        if (!resp.error.isNullOrBlank()) {
            throw InstagramApiException(resp.statusCode, "Tarmoq xatoligi: ${resp.error}")
        }
        return parseJsonOrThrow(resp.statusCode, resp.body)
    }

    private fun buildCookieHeader(session: IgSession): String {
        val map = LinkedHashMap<String, String>()
        map.putAll(SessionStorage.parseCookieString(session.cookiesRaw))
        runCatching {
            val live = android.webkit.CookieManager.getInstance().getCookie("https://www.instagram.com").orEmpty()
            map.putAll(SessionStorage.parseCookieString(live))
        }
        if (session.sessionId.isNotBlank()) map["sessionid"] = session.sessionId
        if (session.userId.isNotBlank()) map["ds_user_id"] = session.userId
        if (session.csrfToken.isNotBlank() && !map.containsKey("csrftoken")) {
            map["csrftoken"] = session.csrfToken
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun syncCookiesToWebView(cookies: Map<String, String>) {
        if (cookies.isEmpty()) return
        runCatching {
            val manager = android.webkit.CookieManager.getInstance()
            manager.setAcceptCookie(true)
            cookies.forEach { (k, v) ->
                manager.setCookie("https://www.instagram.com", "$k=$v; Path=/; Domain=.instagram.com")
            }
            manager.flush()
        }
    }

    private fun executeAndParse(request: Request): JSONObject {
        client.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            return parseJsonOrThrow(resp.code, raw)
        }
    }

    private fun parseJsonOrThrow(code: Int, rawBody: String): JSONObject {
        val cleaned = stripJsonPrefix(rawBody)
        val json = runCatching { JSONObject(cleaned) }.getOrNull()

        if (code == 429) {
            throw InstagramApiException(
                code = 429,
                message = "Instagram so'rovlar limitiga yetdi (429). Biroz kuting.",
                isRateLimited = true,
            )
        }
        if (code == 401 || code == 403 || json?.optBoolean("require_login", false) == true) {
            throw InstagramApiException(
                code = code,
                message = json?.optString("message").orEmpty()
                    .ifBlank { "Sessiya tugagan yoki tekshiruv kerak. Qaytadan kiring." },
                isChallengeOrExpired = true,
            )
        }
        if (code !in 200..299) {
            val msg = json?.optString("message").orEmpty().ifBlank { "Server xatoligi ($code)" }
            val isChallenge = msg.contains("challenge", ignoreCase = true) ||
                msg.contains("feedback_required", ignoreCase = true) ||
                msg.contains("login_required", ignoreCase = true)
            throw InstagramApiException(
                code = code,
                message = msg,
                isRateLimited = code == 429 || msg.contains("wait", ignoreCase = true),
                isChallengeOrExpired = isChallenge,
            )
        }
        if (json == null) {
            val trimmed = rawBody.trimStart()
            if (trimmed.startsWith("<") && (trimmed.contains("login", ignoreCase = true) || trimmed.contains("challenge", ignoreCase = true))) {
                throw InstagramApiException(
                    code = code,
                    message = "Instagram sessiyani tasdiqlashni so'ramoqda. Qayta ulaning.",
                    isChallengeOrExpired = true,
                )
            }
            throw InstagramApiException(code, "Instagram javobini o'qib bo'lmadi ($code)")
        }
        return json
    }

    private fun stripJsonPrefix(raw: String): String {
        val trimmed = raw.trimStart()
        return if (trimmed.startsWith("for (;;);")) {
            trimmed.removePrefix("for (;;);").trimStart()
        } else {
            trimmed
        }
    }
}
