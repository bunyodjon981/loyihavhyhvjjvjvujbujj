package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.AutoFollowScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.InstagramWebLoginDialog
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.ProtectedProfilesScreen
import com.example.ui.screens.UnfollowScreen
import com.example.ui.theme.CoralPrimary
import com.example.ui.viewmodel.AuthUiState
import com.example.ui.viewmodel.MainViewModel

enum class MainTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String,
) {
    DASHBOARD("Profil", Icons.Filled.Analytics, Icons.Outlined.Analytics, "nav_dashboard"),
    AUTO_FOLLOW("Avto-obuna", Icons.Filled.GroupAdd, Icons.Outlined.GroupAdd, "nav_auto_follow"),
    UNFOLLOW("Uzish", Icons.Filled.PersonRemove, Icons.Outlined.PersonRemove, "nav_unfollow"),
}

@Composable
fun ProfilAnalizApp(
    viewModel: MainViewModel = viewModel(),
) {
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val loginError by viewModel.loginError.collectAsStateWithLifecycle()
    val loginPreview by viewModel.loginPreviewProfile.collectAsStateWithLifecycle()
    val isPreviewLoading by viewModel.isPreviewingLoginProfile.collectAsStateWithLifecycle()
    val webAuthDialog by viewModel.webAuthDialog.collectAsStateWithLifecycle()

    val dashboardState by viewModel.dashboardState.collectAsStateWithLifecycle()
    val autoFollowState by viewModel.autoFollowState.collectAsStateWithLifecycle()
    val unfollowState by viewModel.unfollowState.collectAsStateWithLifecycle()
    val protectedProfiles by viewModel.protectedProfiles.collectAsStateWithLifecycle()
    val protectedIds by viewModel.protectedIds.collectAsStateWithLifecycle()
    val protectedSearchState by viewModel.protectedSearchState.collectAsStateWithLifecycle()
    val actionLogs by viewModel.actionLogs.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(MainTab.DASHBOARD) }
    var showProtectedSubScreen by rememberSaveable { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        when (authState) {
        AuthUiState.Checking -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = CoralPrimary)
            }
        }
        AuthUiState.LoggedOut, AuthUiState.Connecting -> {
            LoginScreen(
                isConnecting = authState is AuthUiState.Connecting,
                errorMessage = loginError,
                previewProfile = loginPreview,
                isPreviewLoading = isPreviewLoading,
                onUsernameChange = {
                    viewModel.clearLoginError()
                    viewModel.previewAccountByUsername(it)
                },
                onLoginClick = viewModel::login,
                onWebLoginClick = viewModel::openWebViewLogin,
            )
        }
        is AuthUiState.Connected -> {
            if (showProtectedSubScreen) {
                ProtectedProfilesScreen(
                    searchState = protectedSearchState,
                    followingList = dashboardState.following,
                    protectedProfiles = protectedProfiles,
                    protectedIds = protectedIds,
                    onSearchQueryChange = viewModel::updateProtectedSearchQuery,
                    onToggleProtect = viewModel::toggleProtectedProfile,
                    onBack = { showProtectedSubScreen = false },
                )
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useRail = maxWidth >= 700.dp

                    Scaffold(
                        contentWindowInsets = WindowInsets.safeDrawing,
                        bottomBar = {
                            if (!useRail) {
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    windowInsets = WindowInsets.navigationBars,
                                ) {
                                    MainTab.entries.forEach { tab ->
                                        val selected = currentTab == tab
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { currentTab = tab },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                    contentDescription = tab.label,
                                                )
                                            },
                                            label = { Text(tab.label) },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = CoralPrimary,
                                                selectedTextColor = CoralPrimary,
                                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            ),
                                            modifier = Modifier.testTag(tab.tag),
                                        )
                                    }
                                }
                            }
                        },
                    ) { innerPadding ->
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            if (useRail) {
                                NavigationRail(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .windowInsetsPadding(WindowInsets.statusBars),
                                ) {
                                    MainTab.entries.forEach { tab ->
                                        val selected = currentTab == tab
                                        NavigationRailItem(
                                            selected = selected,
                                            onClick = { currentTab = tab },
                                            icon = {
                                                Icon(
                                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                    contentDescription = tab.label,
                                                )
                                            },
                                            label = { Text(tab.label) },
                                            modifier = Modifier.testTag(tab.tag),
                                        )
                                    }
                                }
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                                when (currentTab) {
                                    MainTab.DASHBOARD -> DashboardScreen(
                                        state = dashboardState,
                                        protectedIds = protectedIds,
                                        recentLogs = actionLogs,
                                        onRefresh = viewModel::refreshDashboard,
                                        onLoadMoreFollowers = viewModel::loadMoreFollowers,
                                        onLoadMoreFollowing = viewModel::loadMoreFollowing,
                                        onToggleProtect = viewModel::toggleProtectedProfile,
                                        onReauthenticate = {
                                            viewModel.openWebViewLogin(dashboardState.profile?.username.orEmpty())
                                        },
                                        onLogout = viewModel::logout,
                                    )
                                    MainTab.AUTO_FOLLOW -> AutoFollowScreen(
                                        state = autoFollowState,
                                        onInputChange = viewModel::updateTargetInput,
                                        onSearchTarget = viewModel::searchTargetProfile,
                                        onOpenTargetFollowers = viewModel::loadTargetFollowers,
                                        onStartAutoFollow = viewModel::startAutoFollow,
                                        onStopAutoFollow = viewModel::stopAutoFollow,
                                    )
                                    MainTab.UNFOLLOW -> UnfollowScreen(
                                        state = unfollowState,
                                        protectedCount = protectedProfiles.size,
                                        onSelectMode = viewModel::selectUnfollowMode,
                                        onOpenProtectedProfiles = { showProtectedSubScreen = true },
                                        onStartUnfollow = viewModel::startUnfollow,
                                        onStopUnfollow = viewModel::stopUnfollow,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

        webAuthDialog?.let { dialogState ->
            InstagramWebLoginDialog(
                dialogState = dialogState,
                onSessionCaptured = viewModel::onWebViewSessionCaptured,
                onDismiss = viewModel::dismissWebAuthDialog,
            )
        }
    }
}
