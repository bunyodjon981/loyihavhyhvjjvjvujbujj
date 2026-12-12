package com.example.data.repository

import com.example.data.local.ActionLogEntity
import com.example.data.local.AnalyticsSnapshotEntity
import com.example.data.local.AppDao
import com.example.data.local.ProtectedProfileEntity
import com.example.data.local.SessionStorage
import com.example.data.model.AccountAnalytics
import com.example.data.model.IgFriendshipStatus
import com.example.data.model.IgProfile
import com.example.data.model.IgSession
import com.example.data.model.IgUserItem
import com.example.data.model.IgVideoPost
import com.example.data.model.LoginResult
import com.example.data.model.UsersPage
import com.example.data.remote.InstagramApiClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class InstagramRepository(
    private val api: InstagramApiClient,
    private val sessionStorage: SessionStorage,
    private val dao: AppDao,
) {
    val sessionFlow: Flow<IgSession?> = sessionStorage.sessionFlow

    val protectedProfilesFlow: Flow<List<ProtectedProfileEntity>> = dao.observeProtectedProfiles()

    val protectedIdsFlow: Flow<Set<String>> = dao.observeProtectedIds().map { it.toSet() }

    fun observeActionLogs(ownerUserId: String): Flow<List<ActionLogEntity>> =
        dao.observeRecentLogs(ownerUserId)

    fun observeAnalyticsSnapshots(ownerUserId: String): Flow<List<AnalyticsSnapshotEntity>> =
        dao.observeAnalyticsSnapshots(ownerUserId)

    suspend fun getCurrentSession(): IgSession? = sessionStorage.getCurrentSession()

    suspend fun login(username: String, password: String): LoginResult {
        val result = api.loginWithCredentials(username, password)
        if (result is LoginResult.Success) {
            val resolvedSession = resolveSessionUsername(result.session)
            sessionStorage.saveSession(resolvedSession)
            return LoginResult.Success(resolvedSession)
        }
        return result
    }

    suspend fun saveWebViewSession(rawSession: IgSession): IgSession {
        val resolved = resolveSessionUsername(rawSession)
        sessionStorage.saveSession(resolved)
        return resolved
    }

    private suspend fun resolveSessionUsername(session: IgSession): IgSession {
        if (session.username.isNotBlank()) return session
        val fromProfile = runCatching { api.fetchProfileById(session.userId, session).username }.getOrNull()
        val resolvedUsername = fromProfile?.takeIf { it.isNotBlank() }
            ?: api.fetchCurrentAccountUsername(session).orEmpty()
        return if (resolvedUsername.isNotBlank()) {
            session.copy(username = resolvedUsername)
        } else {
            session
        }
    }

    suspend fun logout() {
        sessionStorage.clearSession()
        api.resetSessionState()
    }

    suspend fun fetchOwnProfile(session: IgSession): IgProfile {
        val activeSession = if (session.username.isBlank()) {
            val resolved = resolveSessionUsername(session)
            if (resolved.username.isNotBlank()) {
                sessionStorage.saveSession(resolved)
            }
            resolved
        } else {
            session
        }
        return if (activeSession.username.isNotBlank()) {
            runCatching { api.fetchUserProfile(activeSession.username, activeSession) }
                .getOrElse { api.fetchProfileById(activeSession.userId, activeSession) }
        } else {
            api.fetchProfileById(activeSession.userId, activeSession)
        }
    }

    suspend fun fetchTargetProfile(input: String, session: IgSession?): IgProfile =
        api.fetchUserProfile(input, session)

    suspend fun fetchAllFollowersUpToLimit(
        userId: String,
        session: IgSession,
        maxPages: Int = 8,
    ): UsersPage {
        val collected = ArrayList<IgUserItem>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = api.fetchFollowers(userId, cursor, session)
            collected.addAll(page.users)
            cursor = page.nextMaxId
            pages++
        } while (!cursor.isNullOrBlank() && pages < maxPages)
        return UsersPage(users = collected.distinctBy { it.userId }, nextMaxId = cursor)
    }

    suspend fun fetchFollowersPage(userId: String, maxId: String?, session: IgSession): UsersPage =
        api.fetchFollowers(userId, maxId, session)

    suspend fun fetchAllFollowingUpToLimit(
        userId: String,
        session: IgSession,
        maxPages: Int = 8,
    ): UsersPage {
        val collected = ArrayList<IgUserItem>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = api.fetchFollowing(userId, cursor, session)
            collected.addAll(page.users)
            cursor = page.nextMaxId
            pages++
        } while (!cursor.isNullOrBlank() && pages < maxPages)
        return UsersPage(users = collected.distinctBy { it.userId }, nextMaxId = cursor)
    }

    suspend fun fetchFollowingPage(userId: String, maxId: String?, session: IgSession): UsersPage =
        api.fetchFollowing(userId, maxId, session)

    suspend fun fetchVideos(userId: String, username: String, session: IgSession): List<IgVideoPost> =
        api.fetchUserVideos(userId, username, session)

    suspend fun fetchFriendshipStatus(targetUserId: String, session: IgSession): IgFriendshipStatus =
        api.fetchFriendshipStatus(targetUserId, session)

    suspend fun followUser(targetUserId: String, session: IgSession): IgFriendshipStatus =
        api.followUser(targetUserId, session)

    suspend fun unfollowUser(targetUserId: String, session: IgSession): IgFriendshipStatus =
        api.unfollowUser(targetUserId, session)

    suspend fun searchUsers(query: String, session: IgSession): List<IgUserItem> =
        api.searchUsers(query, session)

    suspend fun toggleProtectedProfile(user: IgUserItem, protect: Boolean) {
        if (protect) {
            dao.upsertProtectedProfile(
                ProtectedProfileEntity(
                    userId = user.userId,
                    username = user.username,
                    fullName = user.fullName,
                    profilePicUrl = user.profilePicUrl,
                    isVerified = user.isVerified,
                )
            )
        } else {
            dao.removeProtectedProfile(user.userId)
        }
    }

    suspend fun logAction(
        ownerUserId: String,
        targetUserId: String,
        targetUsername: String,
        targetAvatarUrl: String,
        actionType: String,
        note: String,
    ) {
        dao.insertActionLog(
            ActionLogEntity(
                ownerUserId = ownerUserId,
                targetUserId = targetUserId,
                targetUsername = targetUsername,
                targetAvatarUrl = targetAvatarUrl,
                actionType = actionType,
                note = note,
            )
        )
    }

    suspend fun recordAnalyticsSnapshot(profile: IgProfile, analytics: AccountAnalytics) {
        dao.insertSnapshot(
            AnalyticsSnapshotEntity(
                ownerUserId = profile.userId,
                followersCount = profile.followersCount,
                followingCount = profile.followingCount,
                postsCount = profile.postsCount,
                engagementRate = analytics.engagementRatePercent,
            )
        )
    }

    fun computeAnalytics(
        profile: IgProfile,
        followers: List<IgUserItem>,
        following: List<IgUserItem>,
        videos: List<IgVideoPost>,
    ): AccountAnalytics {
        val followerIds = followers.map { it.userId }.toSet()
        val followingIds = following.map { it.userId }.toSet()

        val mutualCount = followingIds.count { it in followerIds }
        val notFollowingBack = followingIds.count { it !in followerIds }
        val fans = followerIds.count { it !in followingIds }
        val ratio = if (profile.followingCount > 0) {
            profile.followersCount.toFloat() / profile.followingCount.toFloat()
        } else {
            profile.followersCount.toFloat()
        }

        val totalViews = videos.sumOf { it.viewCount }
        val avgViews = if (videos.isNotEmpty()) totalViews / videos.size else 0L
        val avgLikes = if (videos.isNotEmpty()) videos.sumOf { it.likeCount } / videos.size else 0L
        val avgComments = if (videos.isNotEmpty()) videos.sumOf { it.commentCount } / videos.size else 0L
        val engagement = if (profile.followersCount > 0 && videos.isNotEmpty()) {
            (((avgLikes + avgComments).toFloat() / profile.followersCount.toFloat()) * 100f)
        } else {
            0f
        }

        return AccountAnalytics(
            followersCount = profile.followersCount,
            followingCount = profile.followingCount,
            postsCount = profile.postsCount,
            loadedFollowersCount = followers.size,
            loadedFollowingCount = following.size,
            mutualCount = mutualCount,
            notFollowingBackCount = notFollowingBack,
            fansCount = fans,
            followerToFollowingRatio = ratio,
            videoCount = videos.size,
            totalVideoViews = totalViews,
            averageVideoViews = avgViews,
            averageLikes = avgLikes,
            averageComments = avgComments,
            engagementRatePercent = engagement,
            topVideos = videos.sortedByDescending { it.viewCount.coerceAtLeast(it.likeCount) }.take(5),
        )
    }
}
