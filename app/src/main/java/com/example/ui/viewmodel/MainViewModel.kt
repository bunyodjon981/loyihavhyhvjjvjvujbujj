package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.ActionLogEntity
import com.example.data.local.AnalyticsSnapshotEntity
import com.example.data.local.AppDatabase
import com.example.data.local.ProtectedProfileEntity
import com.example.data.local.SessionStorage
import com.example.data.model.AccountAnalytics
import com.example.data.model.AutomationLogItem
import com.example.data.model.AutomationStatus
import com.example.data.model.IgProfile
import com.example.data.model.IgSession
import com.example.data.model.IgUserItem
import com.example.data.model.IgVideoPost
import com.example.data.model.LoginResult
import com.example.data.model.UnfollowMode
import com.example.data.remote.InstagramApiClient
import com.example.data.remote.InstagramApiException
import com.example.data.remote.WebViewApiBridge
import com.example.data.repository.InstagramRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface AuthUiState {
    data object Checking : AuthUiState
    data object LoggedOut : AuthUiState
    data object Connecting : AuthUiState
    data class Connected(val session: IgSession) : AuthUiState
}

data class WebAuthDialogState(
    val url: String,
    val reason: String,
    val usernameHint: String,
)

data class DashboardUiState(
    val profile: IgProfile? = null,
    val followers: List<IgUserItem> = emptyList(),
    val followersNextMaxId: String? = null,
    val following: List<IgUserItem> = emptyList(),
    val followingNextMaxId: String? = null,
    val videos: List<IgVideoPost> = emptyList(),
    val analytics: AccountAnalytics = AccountAnalytics(),
    val isLoading: Boolean = false,
    val isLoadingMoreFollowers: Boolean = false,
    val isLoadingMoreFollowing: Boolean = false,
    val errorMessage: String? = null,
    val sessionExpiredWarning: Boolean = false,
)

data class AutoFollowUiState(
    val targetInput: String = "",
    val isSearchingTarget: Boolean = false,
    val targetError: String? = null,
    val foundTarget: IgProfile? = null,
    val targetFollowersLoadedForId: String? = null,
    val isLoadingTargetFollowers: Boolean = false,
    val targetFollowers: List<IgUserItem> = emptyList(),
    val targetFollowersNextMaxId: String? = null,
    val status: AutomationStatus = AutomationStatus.IDLE,
    val statusMessage: String = "",
    val countdownSeconds: Int = 0,
    val currentUser: IgUserItem? = null,
    val followedCount: Int = 0,
    val skippedCount: Int = 0,
    val errorCount: Int = 0,
    val logs: List<AutomationLogItem> = emptyList(),
)

data class UnfollowUiState(
    val selectedMode: UnfollowMode = UnfollowMode.FOLLOWING_ME,
    val status: AutomationStatus = AutomationStatus.IDLE,
    val statusMessage: String = "",
    val countdownSeconds: Int = 0,
    val currentUser: IgUserItem? = null,
    val checkedCount: Int = 0,
    val unfollowedCount: Int = 0,
    val skippedProtectedCount: Int = 0,
    val skippedConditionCount: Int = 0,
    val errorCount: Int = 0,
    val logs: List<AutomationLogItem> = emptyList(),
)

data class ProtectedSearchUiState(
    val query: String = "",
    val isSearchingRemote: Boolean = false,
    val remoteResults: List<IgUserItem> = emptyList(),
    val searchError: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val webBridge = WebViewApiBridge(application.applicationContext)
    private val api = InstagramApiClient(webBridge)
    private val sessionStorage = SessionStorage(application)
    private val dao = AppDatabase.getInstance(application).appDao()
    private val repository = InstagramRepository(api, sessionStorage, dao)

    private val _authState = MutableStateFlow<AuthUiState>(AuthUiState.Checking)
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _loginError = MutableStateFlow<String?>(null)
    val loginError: StateFlow<String?> = _loginError.asStateFlow()

    private val _loginPreviewProfile = MutableStateFlow<IgProfile?>(null)
    val loginPreviewProfile: StateFlow<IgProfile?> = _loginPreviewProfile.asStateFlow()

    private val _isPreviewingLoginProfile = MutableStateFlow(false)
    val isPreviewingLoginProfile: StateFlow<Boolean> = _isPreviewingLoginProfile.asStateFlow()

    private val _webAuthDialog = MutableStateFlow<WebAuthDialogState?>(null)
    val webAuthDialog: StateFlow<WebAuthDialogState?> = _webAuthDialog.asStateFlow()

    private val _dashboardState = MutableStateFlow(DashboardUiState())
    val dashboardState: StateFlow<DashboardUiState> = _dashboardState.asStateFlow()

    private val _autoFollowState = MutableStateFlow(AutoFollowUiState())
    val autoFollowState: StateFlow<AutoFollowUiState> = _autoFollowState.asStateFlow()

    private val _unfollowState = MutableStateFlow(UnfollowUiState())
    val unfollowState: StateFlow<UnfollowUiState> = _unfollowState.asStateFlow()

    private val _protectedSearchState = MutableStateFlow(ProtectedSearchUiState())
    val protectedSearchState: StateFlow<ProtectedSearchUiState> = _protectedSearchState.asStateFlow()

    val protectedProfiles: StateFlow<List<ProtectedProfileEntity>> =
        repository.protectedProfilesFlow.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList(),
        )

    val protectedIds: StateFlow<Set<String>> =
        repository.protectedIdsFlow.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptySet(),
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val actionLogs: StateFlow<List<ActionLogEntity>> = repository.sessionFlow
        .flatMapLatest { session ->
            if (session == null) flowOf(emptyList()) else repository.observeActionLogs(session.userId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val analyticsSnapshots: StateFlow<List<AnalyticsSnapshotEntity>> = repository.sessionFlow
        .flatMapLatest { session ->
            if (session == null) flowOf(emptyList()) else repository.observeAnalyticsSnapshots(session.userId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var autoFollowJob: Job? = null
    private var unfollowJob: Job? = null
    private var remoteSearchJob: Job? = null
    private var previewJob: Job? = null

    init {
        viewModelScope.launch {
            repository.sessionFlow.collect { session ->
                if (session != null && session.isValid) {
                    val prev = _authState.value
                    _authState.value = AuthUiState.Connected(session)
                    if (prev !is AuthUiState.Connected || prev.session.userId != session.userId) {
                        refreshDashboard()
                    }
                } else {
                    _authState.value = AuthUiState.LoggedOut
                }
            }
        }
    }

    fun clearLoginError() {
        _loginError.value = null
    }

    fun previewAccountByUsername(input: String) {
        previewJob?.cancel()
        if (input.trim().length < 2) {
            _loginPreviewProfile.value = null
            return
        }
        previewJob = viewModelScope.launch {
            delay(450)
            _isPreviewingLoginProfile.value = true
            runCatching {
                repository.fetchTargetProfile(input, null)
            }.onSuccess { profile ->
                _loginPreviewProfile.value = profile
            }.onFailure {
                _loginPreviewProfile.value = null
            }
            _isPreviewingLoginProfile.value = false
        }
    }

    fun login(username: String, password: String) {
        viewModelScope.launch {
            _loginError.value = null
            _authState.value = AuthUiState.Connecting
            when (val result = repository.login(username, password)) {
                is LoginResult.Success -> {
                    _authState.value = AuthUiState.Connected(result.session)
                }
                is LoginResult.WebVerificationRequired -> {
                    _authState.value = AuthUiState.LoggedOut
                    _webAuthDialog.value = WebAuthDialogState(
                        url = result.checkpointUrl,
                        reason = result.reason,
                        usernameHint = username.trim().removePrefix("@"),
                    )
                }
                is LoginResult.Error -> {
                    _authState.value = AuthUiState.LoggedOut
                    _loginError.value = result.message
                }
            }
        }
    }

    fun openWebViewLogin(usernameHint: String = "") {
        _loginError.value = null
        _webAuthDialog.value = WebAuthDialogState(
            url = "https://www.instagram.com/accounts/login/",
            reason = "Instagram rasmiy sahifasi orqali kiring — sessiya avtomatik ulanadi.",
            usernameHint = usernameHint.trim().removePrefix("@"),
        )
    }

    fun dismissWebAuthDialog() {
        _webAuthDialog.value = null
    }

    fun onWebViewSessionCaptured(rawSession: IgSession) {
        viewModelScope.launch {
            _webAuthDialog.value = null
            _authState.value = AuthUiState.Connecting
            val saved = repository.saveWebViewSession(rawSession)
            val prev = _authState.value
            _authState.value = AuthUiState.Connected(saved)
            if (prev !is AuthUiState.Connected) {
                refreshDashboard()
            }
        }
    }

    fun logout() {
        autoFollowJob?.cancel()
        unfollowJob?.cancel()
        viewModelScope.launch {
            repository.logout()
            _dashboardState.value = DashboardUiState()
            _autoFollowState.value = AutoFollowUiState()
            _unfollowState.value = UnfollowUiState()
            _loginPreviewProfile.value = null
            _authState.value = AuthUiState.LoggedOut
        }
    }

    fun refreshDashboard() {
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        viewModelScope.launch {
            _dashboardState.update { it.copy(isLoading = true, errorMessage = null, sessionExpiredWarning = false) }
            try {
                val profile = repository.fetchOwnProfile(session)
                val followersPage = runCatching {
                    repository.fetchAllFollowersUpToLimit(profile.userId, session, maxPages = 4)
                }.getOrElse { e ->
                    if (e is InstagramApiException && e.isChallengeOrExpired) throw e
                    com.example.data.model.UsersPage(emptyList(), null)
                }
                val followingPage = runCatching {
                    repository.fetchAllFollowingUpToLimit(profile.userId, session, maxPages = 4)
                }.getOrElse { e ->
                    if (e is InstagramApiException && e.isChallengeOrExpired) throw e
                    com.example.data.model.UsersPage(emptyList(), null)
                }
                val videos = runCatching {
                    repository.fetchVideos(profile.userId, profile.username, session)
                }.getOrElse { emptyList() }

                val followerIds = followersPage.users.map { it.userId }.toSet()
                val followingIds = followingPage.users.map { it.userId }.toSet()

                val annotatedFollowers = followersPage.users.map { u ->
                    u.copy(followsMe = true, followedByMe = u.userId in followingIds)
                }
                val annotatedFollowing = followingPage.users.map { u ->
                    u.copy(followedByMe = true, followsMe = u.userId in followerIds)
                }

                val analytics = repository.computeAnalytics(
                    profile = profile,
                    followers = annotatedFollowers,
                    following = annotatedFollowing,
                    videos = videos,
                )

                repository.recordAnalyticsSnapshot(profile, analytics)

                _dashboardState.value = DashboardUiState(
                    profile = profile,
                    followers = annotatedFollowers,
                    followersNextMaxId = followersPage.nextMaxId,
                    following = annotatedFollowing,
                    followingNextMaxId = followingPage.nextMaxId,
                    videos = videos,
                    analytics = analytics,
                    isLoading = false,
                )
            } catch (e: InstagramApiException) {
                _dashboardState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.message,
                        sessionExpiredWarning = e.isChallengeOrExpired,
                    )
                }
            } catch (e: Exception) {
                _dashboardState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = e.localizedMessage ?: "Ma'lumotlarni yuklashda xatolik",
                    )
                }
            }
        }
    }

    fun loadMoreFollowers() {
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        val state = _dashboardState.value
        val profile = state.profile ?: return
        val cursor = state.followersNextMaxId ?: return
        if (state.isLoadingMoreFollowers) return

        viewModelScope.launch {
            _dashboardState.update { it.copy(isLoadingMoreFollowers = true) }
            runCatching {
                repository.fetchFollowersPage(profile.userId, cursor, session)
            }.onSuccess { page ->
                _dashboardState.update { cur ->
                    val followingIds = cur.following.map { it.userId }.toSet()
                    val merged = (cur.followers + page.users.map {
                        it.copy(followsMe = true, followedByMe = it.userId in followingIds)
                    }).distinctBy { it.userId }
                    cur.copy(
                        followers = merged,
                        followersNextMaxId = page.nextMaxId,
                        isLoadingMoreFollowers = false,
                        analytics = repository.computeAnalytics(profile, merged, cur.following, cur.videos),
                    )
                }
            }.onFailure { e ->
                _dashboardState.update {
                    it.copy(isLoadingMoreFollowers = false, errorMessage = e.localizedMessage)
                }
            }
        }
    }

    fun loadMoreFollowing() {
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        val state = _dashboardState.value
        val profile = state.profile ?: return
        val cursor = state.followingNextMaxId ?: return
        if (state.isLoadingMoreFollowing) return

        viewModelScope.launch {
            _dashboardState.update { it.copy(isLoadingMoreFollowing = true) }
            runCatching {
                repository.fetchFollowingPage(profile.userId, cursor, session)
            }.onSuccess { page ->
                _dashboardState.update { cur ->
                    val followerIds = cur.followers.map { it.userId }.toSet()
                    val merged = (cur.following + page.users.map {
                        it.copy(followedByMe = true, followsMe = it.userId in followerIds)
                    }).distinctBy { it.userId }
                    cur.copy(
                        following = merged,
                        followingNextMaxId = page.nextMaxId,
                        isLoadingMoreFollowing = false,
                        analytics = repository.computeAnalytics(profile, cur.followers, merged, cur.videos),
                    )
                }
            }.onFailure { e ->
                _dashboardState.update {
                    it.copy(isLoadingMoreFollowing = false, errorMessage = e.localizedMessage)
                }
            }
        }
    }

    // --- Target Profile Lookup & Auto-Follow ---

    fun updateTargetInput(input: String) {
        _autoFollowState.update { it.copy(targetInput = input, targetError = null) }
    }

    fun searchTargetProfile() {
        val session = (_authState.value as? AuthUiState.Connected)?.session
        val input = _autoFollowState.value.targetInput
        if (input.isBlank()) {
            _autoFollowState.update { it.copy(targetError = "Profil havolasi yoki username kiriting") }
            return
        }
        viewModelScope.launch {
            _autoFollowState.update {
                it.copy(
                    isSearchingTarget = true,
                    targetError = null,
                    foundTarget = null,
                    targetFollowersLoadedForId = null,
                    targetFollowers = emptyList(),
                    targetFollowersNextMaxId = null,
                )
            }
            runCatching {
                repository.fetchTargetProfile(input, session)
            }.onSuccess { profile ->
                _autoFollowState.update {
                    it.copy(isSearchingTarget = false, foundTarget = profile)
                }
            }.onFailure { e ->
                _autoFollowState.update {
                    it.copy(
                        isSearchingTarget = false,
                        targetError = e.localizedMessage ?: "Profil topilmadi",
                    )
                }
            }
        }
    }

    fun loadTargetFollowers() {
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        val target = _autoFollowState.value.foundTarget ?: return
        if (_autoFollowState.value.isLoadingTargetFollowers) return

        viewModelScope.launch {
            _autoFollowState.update {
                it.copy(
                    isLoadingTargetFollowers = true,
                    targetError = null,
                    targetFollowersLoadedForId = target.userId,
                )
            }
            runCatching {
                repository.fetchFollowersPage(target.userId, null, session)
            }.onSuccess { page ->
                _autoFollowState.update {
                    it.copy(
                        isLoadingTargetFollowers = false,
                        targetFollowers = page.users,
                        targetFollowersNextMaxId = page.nextMaxId,
                    )
                }
            }.onFailure { e ->
                _autoFollowState.update {
                    it.copy(
                        isLoadingTargetFollowers = false,
                        targetError = e.localizedMessage ?: "Obunachilarni yuklab bo'lmadi",
                    )
                }
            }
        }
    }

    fun startAutoFollow() {
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        val target = _autoFollowState.value.foundTarget ?: return
        if (autoFollowJob?.isActive == true) return

        autoFollowJob = viewModelScope.launch {
            _autoFollowState.update {
                it.copy(
                    status = AutomationStatus.RUNNING,
                    statusMessage = "@${target.username} obunachilariga avtomatik obuna boshlandi...",
                    countdownSeconds = 0,
                    currentUser = null,
                    followedCount = 0,
                    skippedCount = 0,
                    errorCount = 0,
                    logs = emptyList(),
                )
            }

            try {
                // Ensure we have initial followers list loaded
                var queue = _autoFollowState.value.targetFollowers.toMutableList()
                var nextCursor = _autoFollowState.value.targetFollowersNextMaxId
                if (queue.isEmpty() && _autoFollowState.value.targetFollowersLoadedForId != target.userId) {
                    val firstPage = repository.fetchFollowersPage(target.userId, null, session)
                    queue = firstPage.users.toMutableList()
                    nextCursor = firstPage.nextMaxId
                    _autoFollowState.update {
                        it.copy(
                            targetFollowersLoadedForId = target.userId,
                            targetFollowers = queue.toList(),
                            targetFollowersNextMaxId = nextCursor,
                        )
                    }
                }

                val myFollowerIds = _dashboardState.value.followers.map { it.userId }.toMutableSet()
                val myFollowingIds = _dashboardState.value.following.map { it.userId }.toMutableSet()
                val processedIds = HashSet<String>()
                var index = 0

                while (isActive) {
                    if (index >= queue.size) {
                        if (!nextCursor.isNullOrBlank()) {
                            _autoFollowState.update {
                                it.copy(statusMessage = "Keyingi obunachilar sahifasi yuklanmoqda...")
                            }
                            val nextPage = repository.fetchFollowersPage(target.userId, nextCursor, session)
                            nextCursor = nextPage.nextMaxId
                            val fresh = nextPage.users.filter { it.userId !in processedIds }
                            queue.addAll(fresh)
                            _autoFollowState.update {
                                it.copy(
                                    targetFollowers = queue.toList(),
                                    targetFollowersNextMaxId = nextCursor,
                                )
                            }
                            if (index >= queue.size) break
                        } else {
                            break
                        }
                    }

                    val candidate = queue[index++]
                    if (!processedIds.add(candidate.userId)) continue
                    if (candidate.userId == session.userId) continue

                    _autoFollowState.update {
                        it.copy(
                            currentUser = candidate,
                            statusMessage = "@${candidate.username} holati tekshirilmoqda...",
                        )
                    }

                    // Check local cache first, then verify live with Instagram friendship status
                    val alreadyFollowingLocal = candidate.userId in myFollowingIds
                    val followsMeLocal = candidate.userId in myFollowerIds

                    var skipReason: String? = when {
                        alreadyFollowingLocal -> "Allaqachon obuna bo'lgansiz — o'tkazildi"
                        followsMeLocal -> "Sizga obuna bo'lgan — o'tkazildi"
                        else -> null
                    }

                    if (skipReason == null) {
                        val liveStatus = runCatching {
                            repository.fetchFriendshipStatus(candidate.userId, session)
                        }.getOrNull()

                        if (liveStatus != null) {
                            if (liveStatus.following || liveStatus.outgoingRequest) {
                                myFollowingIds.add(candidate.userId)
                                skipReason = "Allaqachon obuna bo'lgansiz — o'tkazildi"
                            } else if (liveStatus.followedBy) {
                                myFollowerIds.add(candidate.userId)
                                skipReason = "Sizga obuna bo'lgan — o'tkazildi"
                            }
                        }
                    }

                    if (skipReason != null) {
                        appendAutoFollowLog(
                            session.userId,
                            candidate,
                            actionType = "SKIP",
                            label = skipReason,
                            isSuccess = false,
                            isSkipped = true,
                        )
                        _autoFollowState.update { it.copy(skippedCount = it.skippedCount + 1) }
                        delay(350)
                        continue
                    }

                    // 5-second countdown per new account
                    for (sec in 5 downTo 1) {
                        if (!isActive) break
                        _autoFollowState.update {
                            it.copy(
                                countdownSeconds = sec,
                                statusMessage = "@${candidate.username} ga obuna bo'lish: $sec soniya...",
                            )
                        }
                        repeat(5) {
                            if (!isActive) return@repeat
                            delay(200)
                        }
                    }
                    if (!isActive) break
                    _autoFollowState.update { it.copy(countdownSeconds = 0) }

                    try {
                        val resultStatus = repository.followUser(candidate.userId, session)
                        myFollowingIds.add(candidate.userId)
                        val note = if (resultStatus.outgoingRequest) {
                            "So'rov yuborildi (yopiq profil)"
                        } else {
                            "Muvaffaqiyatli obuna bo'lindi"
                        }
                        appendAutoFollowLog(
                            session.userId,
                            candidate,
                            actionType = "FOLLOW",
                            label = note,
                            isSuccess = true,
                            isSkipped = false,
                        )
                        _autoFollowState.update { it.copy(followedCount = it.followedCount + 1) }
                    } catch (e: InstagramApiException) {
                        appendAutoFollowLog(
                            session.userId,
                            candidate,
                            actionType = "ERROR",
                            label = e.message,
                            isSuccess = false,
                            isSkipped = false,
                        )
                        _autoFollowState.update { it.copy(errorCount = it.errorCount + 1) }
                        if (e.isRateLimited || e.isChallengeOrExpired) {
                            _autoFollowState.update {
                                it.copy(
                                    status = AutomationStatus.RATE_LIMITED,
                                    statusMessage = e.message,
                                    countdownSeconds = 0,
                                )
                            }
                            return@launch
                        }
                    }
                }

                if (isActive) {
                    _autoFollowState.update {
                        it.copy(
                            status = AutomationStatus.COMPLETED,
                            statusMessage = "Tugadi! Barcha obunachilar ko'rib chiqildi.",
                            countdownSeconds = 0,
                            currentUser = null,
                        )
                    }
                    refreshDashboard()
                }
            } catch (_: CancellationException) {
                _autoFollowState.update {
                    it.copy(
                        status = AutomationStatus.STOPPED,
                        statusMessage = "Avtomatik obuna to'xtatildi.",
                        countdownSeconds = 0,
                    )
                }
            } catch (e: InstagramApiException) {
                _autoFollowState.update {
                    it.copy(
                        status = if (e.isRateLimited) AutomationStatus.RATE_LIMITED else AutomationStatus.ERROR,
                        statusMessage = e.message,
                        countdownSeconds = 0,
                    )
                }
            } catch (e: Exception) {
                _autoFollowState.update {
                    it.copy(
                        status = AutomationStatus.ERROR,
                        statusMessage = e.localizedMessage ?: "Kutilmagan xatolik",
                        countdownSeconds = 0,
                    )
                }
            }
        }
    }

    fun stopAutoFollow() {
        autoFollowJob?.cancel()
        _autoFollowState.update {
            it.copy(
                status = AutomationStatus.STOPPED,
                statusMessage = "Avtomatik obuna to'xtatildi.",
                countdownSeconds = 0,
            )
        }
    }

    private suspend fun appendAutoFollowLog(
        ownerUserId: String,
        user: IgUserItem,
        actionType: String,
        label: String,
        isSuccess: Boolean,
        isSkipped: Boolean,
    ) {
        val logItem = AutomationLogItem(
            id = "${user.userId}_${System.currentTimeMillis()}",
            username = user.username,
            avatarUrl = user.profilePicUrl,
            statusLabel = label,
            isSuccess = isSuccess,
            isSkipped = isSkipped,
        )
        _autoFollowState.update { it.copy(logs = listOf(logItem) + it.logs.take(149)) }
        repository.logAction(
            ownerUserId = ownerUserId,
            targetUserId = user.userId,
            targetUsername = user.username,
            targetAvatarUrl = user.profilePicUrl,
            actionType = actionType,
            note = label,
        )
    }

    // --- Unfollow Manager ---

    fun selectUnfollowMode(mode: UnfollowMode) {
        if (_unfollowState.value.status == AutomationStatus.RUNNING) return
        _unfollowState.update { it.copy(selectedMode = mode) }
    }

    fun startUnfollow() {
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        if (unfollowJob?.isActive == true) return
        val mode = _unfollowState.value.selectedMode

        unfollowJob = viewModelScope.launch {
            _unfollowState.update {
                it.copy(
                    status = AutomationStatus.RUNNING,
                    statusMessage = "Obunalar ro'yxati tekshirilmoqda...",
                    countdownSeconds = 0,
                    currentUser = null,
                    checkedCount = 0,
                    unfollowedCount = 0,
                    skippedProtectedCount = 0,
                    skippedConditionCount = 0,
                    errorCount = 0,
                    logs = emptyList(),
                )
            }

            try {
                // Fetch fresh following list pages if not yet loaded
                val followingList = _dashboardState.value.following.ifEmpty {
                    repository.fetchAllFollowingUpToLimit(session.userId, session, maxPages = 6).users
                }
                val protectedSet = protectedIds.value
                val knownFollowerIds = _dashboardState.value.followers.map { it.userId }.toSet()

                for (user in followingList) {
                    if (!isActive) break

                    _unfollowState.update {
                        it.copy(
                            currentUser = user,
                            checkedCount = it.checkedCount + 1,
                            statusMessage = "@${user.username} tekshirilmoqda...",
                        )
                    }

                    // 1. Check whitelist ("Obunani uzmaydigan profillar")
                    if (user.userId in protectedSet) {
                        appendUnfollowLog(
                            session.userId,
                            user,
                            actionType = "SKIP_PROTECTED",
                            label = "Himoyalangan profil — obuna saqlandi",
                            isSuccess = false,
                            isSkipped = true,
                        )
                        _unfollowState.update { it.copy(skippedProtectedCount = it.skippedProtectedCount + 1) }
                        delay(250)
                        continue
                    }

                    // 2. Check mode condition
                    val shouldUnfollow: Boolean
                    val skipConditionLabel: String?

                    when (mode) {
                        UnfollowMode.ALL -> {
                            shouldUnfollow = true
                            skipConditionLabel = null
                        }
                        UnfollowMode.FOLLOWING_ME -> {
                            // Check live status to verify if this person follows our account
                            val liveStatus = runCatching {
                                repository.fetchFriendshipStatus(user.userId, session)
                            }.getOrNull()
                            val followsMe = liveStatus?.followedBy ?: (user.userId in knownFollowerIds)
                            if (followsMe) {
                                shouldUnfollow = true
                                skipConditionLabel = null
                            } else {
                                shouldUnfollow = false
                                skipConditionLabel = "Sizga obuna bo'lmagan — o'tkazib yuborildi"
                            }
                        }
                        UnfollowMode.NOT_FOLLOWING_ME -> {
                            val liveStatus = runCatching {
                                repository.fetchFriendshipStatus(user.userId, session)
                            }.getOrNull()
                            val followsMe = liveStatus?.followedBy ?: (user.userId in knownFollowerIds)
                            if (!followsMe) {
                                shouldUnfollow = true
                                skipConditionLabel = null
                            } else {
                                shouldUnfollow = false
                                skipConditionLabel = "Sizga obuna bo'lgan — saqlandi"
                            }
                        }
                    }

                    if (!shouldUnfollow) {
                        appendUnfollowLog(
                            session.userId,
                            user,
                            actionType = "SKIP_CONDITION",
                            label = skipConditionLabel ?: "Shartga mos emas",
                            isSuccess = false,
                            isSkipped = true,
                        )
                        _unfollowState.update { it.copy(skippedConditionCount = it.skippedConditionCount + 1) }
                        delay(300)
                        continue
                    }

                    // 4-second safe delay countdown before unfollowing
                    for (sec in 4 downTo 1) {
                        if (!isActive) break
                        _unfollowState.update {
                            it.copy(
                                countdownSeconds = sec,
                                statusMessage = "@${user.username} dan obunani uzish: $sec soniya...",
                            )
                        }
                        repeat(5) {
                            if (!isActive) return@repeat
                            delay(200)
                        }
                    }
                    if (!isActive) break
                    _unfollowState.update { it.copy(countdownSeconds = 0) }

                    try {
                        repository.unfollowUser(user.userId, session)
                        appendUnfollowLog(
                            session.userId,
                            user,
                            actionType = "UNFOLLOW",
                            label = "Obuna uzildi",
                            isSuccess = true,
                            isSkipped = false,
                        )
                        _unfollowState.update { it.copy(unfollowedCount = it.unfollowedCount + 1) }
                    } catch (e: InstagramApiException) {
                        appendUnfollowLog(
                            session.userId,
                            user,
                            actionType = "ERROR",
                            label = e.message,
                            isSuccess = false,
                            isSkipped = false,
                        )
                        _unfollowState.update { it.copy(errorCount = it.errorCount + 1) }
                        if (e.isRateLimited || e.isChallengeOrExpired) {
                            _unfollowState.update {
                                it.copy(
                                    status = AutomationStatus.RATE_LIMITED,
                                    statusMessage = e.message,
                                    countdownSeconds = 0,
                                )
                            }
                            return@launch
                        }
                    }
                }

                if (isActive) {
                    _unfollowState.update {
                        it.copy(
                            status = AutomationStatus.COMPLETED,
                            statusMessage = "Tugadi! Barcha tanlangan obunalar tekshirildi.",
                            countdownSeconds = 0,
                            currentUser = null,
                        )
                    }
                    refreshDashboard()
                }
            } catch (_: CancellationException) {
                _unfollowState.update {
                    it.copy(
                        status = AutomationStatus.STOPPED,
                        statusMessage = "Obunani uzish to'xtatildi.",
                        countdownSeconds = 0,
                    )
                }
            } catch (e: Exception) {
                _unfollowState.update {
                    it.copy(
                        status = AutomationStatus.ERROR,
                        statusMessage = e.localizedMessage ?: "Kutilmagan xatolik",
                        countdownSeconds = 0,
                    )
                }
            }
        }
    }

    fun stopUnfollow() {
        unfollowJob?.cancel()
        _unfollowState.update {
            it.copy(
                status = AutomationStatus.STOPPED,
                statusMessage = "Obunani uzish to'xtatildi.",
                countdownSeconds = 0,
            )
        }
    }

    private suspend fun appendUnfollowLog(
        ownerUserId: String,
        user: IgUserItem,
        actionType: String,
        label: String,
        isSuccess: Boolean,
        isSkipped: Boolean,
    ) {
        val logItem = AutomationLogItem(
            id = "${user.userId}_${System.currentTimeMillis()}",
            username = user.username,
            avatarUrl = user.profilePicUrl,
            statusLabel = label,
            isSuccess = isSuccess,
            isSkipped = isSkipped,
        )
        _unfollowState.update { it.copy(logs = listOf(logItem) + it.logs.take(149)) }
        repository.logAction(
            ownerUserId = ownerUserId,
            targetUserId = user.userId,
            targetUsername = user.username,
            targetAvatarUrl = user.profilePicUrl,
            actionType = actionType,
            note = label,
        )
    }

    // --- Protected Profiles ("Obunani uzmaydigan profillar") ---

    fun updateProtectedSearchQuery(query: String) {
        _protectedSearchState.update { it.copy(query = query, searchError = null) }
        remoteSearchJob?.cancel()
        val trimmed = query.trim().removePrefix("@")
        if (trimmed.length < 2) {
            _protectedSearchState.update { it.copy(remoteResults = emptyList(), isSearchingRemote = false) }
            return
        }
        val session = (_authState.value as? AuthUiState.Connected)?.session ?: return
        remoteSearchJob = viewModelScope.launch {
            delay(400)
            _protectedSearchState.update { it.copy(isSearchingRemote = true, searchError = null) }
            runCatching {
                repository.searchUsers(trimmed, session)
            }.onSuccess { list ->
                _protectedSearchState.update {
                    it.copy(isSearchingRemote = false, remoteResults = list)
                }
            }.onFailure { e ->
                _protectedSearchState.update {
                    it.copy(isSearchingRemote = false, searchError = e.localizedMessage)
                }
            }
        }
    }

    fun toggleProtectedProfile(user: IgUserItem, protect: Boolean) {
        viewModelScope.launch {
            repository.toggleProtectedProfile(user, protect)
        }
    }

    fun removeProtectedProfileById(profile: ProtectedProfileEntity) {
        viewModelScope.launch {
            repository.toggleProtectedProfile(
                user = IgUserItem(
                    userId = profile.userId,
                    username = profile.username,
                    fullName = profile.fullName,
                    profilePicUrl = profile.profilePicUrl,
                    isVerified = profile.isVerified,
                ),
                protect = false,
            )
        }
    }
}
