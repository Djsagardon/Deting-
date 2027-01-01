package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.NotificationPayload
import com.example.R
import com.example.ads.BondlyAdManager
import com.example.ads.findActivity
import com.example.data.model.CallSession
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.service.BondlyNotificationManager
import com.example.service.IncomingCallRingtoneController
import com.example.ui.components.IncomingCallDialog
import com.example.ui.components.NoInternetScreen
import com.example.ui.components.PrimaryButton
import com.example.ui.screens.*
import com.example.ui.theme.*
import com.example.ui.viewmodel.AppAuthState
import com.example.ui.viewmodel.AuthViewModel
import com.example.ui.viewmodel.BondlySessionUiViewModel
import com.example.ui.viewmodel.OnboardingViewModel
import com.example.util.AppLifecycleStateTracker
import com.example.util.ForegroundNotificationPolicy
import com.example.util.NetworkConnectivityManager
import com.example.util.NotificationDeduplicator
import com.example.util.UserLevelManager
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

@Composable
fun BondlyApp(
    repository: BondlyRepository = remember { BondlyRepository() },
    incomingNotification: NotificationPayload? = null,
    onConsumeNotification: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        NetworkConnectivityManager.initialize(context)
    }

    val authViewModel: AuthViewModel = viewModel()
    val onboardingViewModel: OnboardingViewModel = viewModel()
    val sessionUiViewModel: BondlySessionUiViewModel = viewModel()
    val authState by authViewModel.authState.collectAsState()
    val isOnline by NetworkConnectivityManager.isOnline.collectAsState()

    LaunchedEffect(authState, incomingNotification) {
        if (authState is AppAuthState.Unauthenticated) {
            onboardingViewModel.resetForSignOut()
            sessionUiViewModel.resetForSignOut()
        }
        val isCallNotif = incomingNotification?.type?.lowercase() in setOf("call", "voice_call", "video_call")
        if (isCallNotif) {
            BondlyAdManager.cancelColdStartWindow()
        }
        // Keep Onboarding form entry protected from App Open Ad overlays;
        // Initializing splash and Home/Main are eligible.
        val isOnboarding = authState is AppAuthState.AuthenticatedProfileNotCreated ||
            authState is AppAuthState.AuthenticatedProfileIncomplete ||
            authState is AppAuthState.ProfileSetupInProgress
        if (authState !is AppAuthState.AuthenticatedProfileCompleted) {
            BondlyAdManager.setRuntimeAdContext(
                isCallActive = isCallNotif,
                isImportantFlowActive = isOnboarding
            )
        }
    }

    // Strict online-only barrier for authenticated users
    if (!isOnline && authState !is AppAuthState.Unauthenticated) {
        NoInternetScreen(
            onRetry = {
                authViewModel.retry()
            }
        )
        return
    }

    when (val state = authState) {
        is AppAuthState.Initializing -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.background)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(
                        painter = painterResource(
                            id = if (palette.isDark) {
                                R.drawable.img_mini_match_logo_dark
                            } else {
                                R.drawable.img_mini_match_logo_light
                            }
                        ),
                        contentDescription = "Mini Match Logo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(210.dp)
                            .testTag("mini_match_splash_logo")
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    CircularProgressIndicator(color = palette.brandPrimary, strokeWidth = 3.dp)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Connecting to Mini Match...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textMuted
                    )
                }
            }
        }

        is AppAuthState.Unauthenticated, is AppAuthState.AuthFailed -> {
            AuthScreen(
                externalErrorMessage = (state as? AppAuthState.AuthFailed)?.message,
                onAuthSuccess = { authedUser ->
                    authViewModel.resolveUserProfile(authedUser, forceRefresh = false)
                }
            )
        }

        is AppAuthState.NetworkUnavailable -> {
            NoInternetScreen(
                onRetry = {
                    authViewModel.retry()
                }
            )
        }

        is AppAuthState.RequestFailed -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.background)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Filled.Warning, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(48.dp))
                    Text(
                        text = "Could not connect to Mini Match",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted,
                        textAlign = TextAlign.Center
                    )
                    if (state.canRetry) {
                        PrimaryButton(text = "Retry", onClick = { authViewModel.retry() })
                    }
                }
            }
        }

        is AppAuthState.AuthenticatedProfileNotCreated,
        is AppAuthState.AuthenticatedProfileIncomplete,
        is AppAuthState.ProfileSetupInProgress -> {
            val onboardingUserId = when (state) {
                is AppAuthState.AuthenticatedProfileNotCreated -> state.userId
                is AppAuthState.AuthenticatedProfileIncomplete -> state.userId
                is AppAuthState.ProfileSetupInProgress -> state.userId
                else -> ""
            }
            val onboardingInitialProfile = (state as? AppAuthState.AuthenticatedProfileIncomplete)?.profile
            LaunchedEffect(onboardingUserId, isOnline) {
                if (onboardingUserId.isNotBlank() && isOnline) {
                    syncDeviceFcmToken(
                        context = context,
                        userId = onboardingUserId,
                        repository = repository,
                        onlyIfChanged = false,
                        logTag = "Onboarding FCM"
                    )
                }
            }
            key(onboardingUserId) {
                OnboardingProfileScreen(
                    currentUserId = onboardingUserId,
                    repository = repository,
                    initialProfile = onboardingInitialProfile,
                    onboardingViewModel = onboardingViewModel,
                    onProfileCreated = { completedProfile ->
                        onboardingViewModel.resetForSignOut()
                        authViewModel.onProfileCreationSuccess(completedProfile)
                    }
                )
            }
        }

        is AppAuthState.AuthenticatedProfileCompleted -> {
            key(state.userId) {
                AuthenticatedAppContent(
                    currentUserId = state.userId,
                    initialProfile = state.profile,
                    repository = repository,
                    sessionUiViewModel = sessionUiViewModel,
                    incomingNotification = incomingNotification,
                    onConsumeNotification = onConsumeNotification,
                    onSignOut = {
                        onboardingViewModel.resetForSignOut()
                        sessionUiViewModel.resetForSignOut()
                        authViewModel.signOut(context)
                    }
                )
            }
        }
    }
}

@Composable
private fun AuthenticatedAppContent(
    currentUserId: String,
    initialProfile: UserProfile,
    repository: BondlyRepository,
    sessionUiViewModel: BondlySessionUiViewModel,
    incomingNotification: NotificationPayload? = null,
    onConsumeNotification: () -> Unit = {},
    onSignOut: () -> Unit
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(currentUserId) {
        sessionUiViewModel.bindSession(currentUserId)
    }

    val isOnline by NetworkConnectivityManager.isOnline.collectAsState()
    var refreshTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(isOnline) {
        if (isOnline) {
            refreshTrigger++
        }
    }

    if (!isOnline) {
        NoInternetScreen(
            onRetry = {
                coroutineScope.launch {
                    val live = NetworkConnectivityManager.probeLiveInternet()
                    if (live) {
                        NetworkConnectivityManager.checkConnectivity(false)
                        refreshTrigger++
                    }
                }
            }
        )
        return
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val isAppInForeground by AppLifecycleStateTracker.isAppInForeground.collectAsState()

    // Sync FCM Token on session start and reconnect with bounded retry (also flushes any unsynced pending token)
    LaunchedEffect(currentUserId, isOnline) {
        if (currentUserId.isNotEmpty() && isOnline) {
            syncDeviceFcmToken(
                context = context,
                userId = currentUserId,
                repository = repository,
                onlyIfChanged = false,
                logTag = "FCM"
            )
        }
    }

    // Re-sync on background -> foreground return if the installation token rotated or a new pending token arrived
    var wasInBackground by remember(currentUserId) { mutableStateOf(false) }
    LaunchedEffect(currentUserId, isOnline, isAppInForeground) {
        if (!isAppInForeground) {
            wasInBackground = true
        } else if (wasInBackground && currentUserId.isNotEmpty() && isOnline) {
            wasInBackground = false
            syncDeviceFcmToken(
                context = context,
                userId = currentUserId,
                repository = repository,
                onlyIfChanged = true,
                logTag = "FCM foreground"
            )
        }
    }
    val currentScreen by sessionUiViewModel.currentScreen.collectAsState()
    val selectedTab by sessionUiViewModel.selectedTab.collectAsState()
    val pendingChatPartnerUid by sessionUiViewModel.pendingChatPartnerUid.collectAsState()
    val bcoinWalletState by remember(currentUserId) {
        repository.bcoinRepository.observeWallet(currentUserId)
    }.collectAsState(initial = com.example.data.model.BcoinWalletState.Loading)
    var isInActiveChat by remember(currentUserId) { mutableStateOf(false) }
    var activeChatMatchId by remember(currentUserId) { mutableStateOf<String?>(null) }

    LaunchedEffect(currentScreen, selectedTab) {
        if (currentScreen != Screen.Main || selectedTab != 1) {
            isInActiveChat = false
            activeChatMatchId = null
        }
    }

    LaunchedEffect(activeChatMatchId) {
        AppLifecycleStateTracker.setActiveChat(activeChatMatchId)
    }

    LaunchedEffect(currentScreen, selectedTab) {
        val callScreen = currentScreen as? Screen.Call
        AppLifecycleStateTracker.setCallScreenState(callScreen != null, callScreen?.callId)
        AppLifecycleStateTracker.setInAlertsScreen(currentScreen == Screen.Main && selectedTab == 2)
        if (callScreen != null && callScreen.callId.isNotBlank()) {
            IncomingCallRingtoneController.stop(callScreen.callId)
            BondlyNotificationManager.cancelCallNotification(context, callScreen.callId)
        }
    }

    // Helper for deduplicated, foreground-aware notification processing
    fun handleIncomingNotificationItem(
        notif: com.example.data.model.NotificationItem,
        markDeliveredAction: () -> Unit
    ) {
        val notifId = notif.id.trim()
        val dedupKey = notifId.ifBlank { "${notif.type}_${notif.targetId}" }
        val alreadyDispatchedByFcm = ForegroundNotificationPolicy.shouldSuppressTrayNotification(
            alreadyDisplayedOrDelivered = notif.isDelivered || notif.read,
            pushDispatched = notif.pushDispatched,
            deliveryStatus = notif.deliveryStatus
        )
        val isNew = NotificationDeduplicator.markIfNew(context, currentUserId, dedupKey)
        if (alreadyDispatchedByFcm) {
            return
        }
        val shouldPost = ForegroundNotificationPolicy.shouldPostSystemNotification(
            isAppInForeground = AppLifecycleStateTracker.isAppInForeground.value,
            type = notif.type,
            targetId = notif.targetId,
            activeChatMatchId = AppLifecycleStateTracker.activeChatMatchId.value,
            isOnCallScreen = AppLifecycleStateTracker.isOnCallScreen.value,
            activeCallId = AppLifecycleStateTracker.activeCallId.value
        )
        val posted = if (isNew && shouldPost) {
            BondlyNotificationManager.showSystemNotification(
                context = context,
                title = notif.title,
                message = notif.message,
                type = notif.type,
                targetId = notif.targetId,
                senderName = notif.senderName,
                notificationIdKey = dedupKey,
                notificationDocId = notifId
            )
        } else {
            false
        }
        // Only mark delivered if the system tray post actually succeeded, or the user is actively in-app.
        if (notifId.isNotBlank() && (posted || !shouldPost)) {
            markDeliveredAction()
        }
    }

    // Real-time live incoming notification listener (suppresses tray duplicates while active in foreground)
    LaunchedEffect(currentUserId) {
        if (currentUserId.isNotEmpty()) {
            BondlyNotificationManager.createNotificationChannels(context)
            try {
                repository.observeLiveIncomingNotifications(currentUserId).collect { notif ->
                    try {
                        handleIncomingNotificationItem(notif) {
                            coroutineScope.launch {
                                repository.markNotificationAsDelivered(notif.id, currentUserId)
                            }
                        }
                    } catch (itemErr: Exception) {
                        android.util.Log.e(
                            "BondlyApp",
                            "Failed to process incoming notification id=${notif.id}: ${itemErr.message}",
                            itemErr
                        )
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("BondlyApp", "Live notification listener error: ${e.message}", e)
            }
        }
    }

    // Offline recovery sync when connectivity returns or app resumes to foreground
    LaunchedEffect(currentUserId, isOnline, isAppInForeground) {
        if (currentUserId.isNotEmpty() && isOnline) {
            val missed = repository.syncUndeliveredNotificationsOnReconnect(currentUserId)
            for (item in missed) {
                handleIncomingNotificationItem(item) {
                    coroutineScope.launch {
                        repository.markNotificationAsDelivered(item.id, currentUserId)
                    }
                }
            }
        }
    }

    // Accurate User Session Tracking
    DisposableEffect(currentUserId) {
        val sessionStart = System.currentTimeMillis()
        onDispose {
            val duration = (System.currentTimeMillis() - sessionStart) / 1000L
            coroutineScope.launch {
                repository.logUserSession(duration)
            }
        }
    }

    val liveProfile by remember(currentUserId) { repository.observeProfile(currentUserId) }.collectAsState(initial = initialProfile)
    val currentProfile = liveProfile ?: initialProfile
    val incomingCall by remember(currentUserId) { repository.observeIncomingCalls() }.collectAsState(initial = null)
    val matchesForBadges by remember(currentUserId) { repository.observeMatches() }.collectAsState(initial = emptyList())
    val pendingRequestsForBadges by remember(currentUserId) { repository.observePendingIncomingMatchRequests(currentUserId) }.collectAsState(initial = emptyList())
    val unreadMessagesCount = remember(matchesForBadges, currentUserId) {
        matchesForBadges.sumOf { it.unreadCountFor(currentUserId) }
    }
    val pendingAlertsCount = remember(pendingRequestsForBadges) {
        pendingRequestsForBadges.distinctBy { it.senderId.ifBlank { it.id } }.size
    }

    var tappedRingingCall by remember(currentUserId) { mutableStateOf<CallSession?>(null) }
    var previousRingingCallId by remember(currentUserId) { mutableStateOf<String?>(null) }
    LaunchedEffect(incomingCall?.callId) {
        val prev = previousRingingCallId
        val next = incomingCall?.callId
        if (!prev.isNullOrBlank() && prev != next) {
            IncomingCallRingtoneController.stop(prev)
            BondlyNotificationManager.cancelCallNotification(context, prev)
            if (tappedRingingCall?.callId == prev) {
                tappedRingingCall = null
            }
        }
        if (next != null && tappedRingingCall?.callId == next) {
            tappedRingingCall = null
        }
        previousRingingCallId = next
    }

    var isCurrentAdmin by remember(currentUserId) { mutableStateOf(false) }
    LaunchedEffect(currentUserId, liveProfile?.role, liveProfile?.accountStatus) {
        isCurrentAdmin = if (currentUserId.isNotEmpty()) {
            repository.checkIsAdmin(currentUserId)
        } else {
            false
        }
    }

    // Real-time lifecycle-driven online & foreground/background presence
    LaunchedEffect(currentUserId, isOnline, isAppInForeground, activeChatMatchId) {
        if (currentUserId.isEmpty() || !isOnline) return@LaunchedEffect
        repository.updatePresenceState(
            isOnline = isAppInForeground,
            appState = if (isAppInForeground) "foreground" else "background",
            activeChatMatchId = if (isAppInForeground) activeChatMatchId.orEmpty() else ""
        )
    }

    // Keep BondlyAdManager synchronized with live call, active chat, and notification context.
    // Cold-start & foreground-return App Open Ads are orchestrated by BondlyAdManager +
    // AppLifecycleStateTracker so initial cold launch never loses the race before ad load completes.
    val isAnyCallActive = currentScreen is Screen.Call ||
        AppLifecycleStateTracker.isOnCallScreen.value ||
        incomingCall != null ||
        tappedRingingCall != null ||
        incomingNotification?.type?.lowercase() in setOf("call", "voice_call", "video_call")

    LaunchedEffect(isAnyCallActive, isInActiveChat) {
        BondlyAdManager.setRuntimeAdContext(
            isCallActive = isAnyCallActive,
            isImportantFlowActive = isInActiveChat
        )
    }

    DisposableEffect(currentUserId) {
        if (currentUserId.isNotEmpty()) {
            BondlyAdManager.onRewardVerifiedForCredit = { sessionToken, isTestMode ->
                repository.bcoinRepository.creditForRewardedAd(
                    userId = currentUserId,
                    sessionToken = sessionToken,
                    isTestMode = isTestMode
                )
            }
        }
        onDispose {
            BondlyAdManager.onRewardVerifiedForCredit = null
            AppLifecycleStateTracker.setActiveChat(null)
            AppLifecycleStateTracker.setCallScreenState(false, null)
            if (currentUserId.isNotEmpty()) {
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    repository.updatePresenceState(
                        isOnline = false,
                        appState = "background",
                        activeChatMatchId = ""
                    )
                }
            }
        }
    }

    LaunchedEffect(currentUserId, isOnline, isAppInForeground) {
        while (isOnline && isAppInForeground && currentUserId.isNotEmpty()) {
            kotlinx.coroutines.delay(com.example.util.PresencePolicy.HEARTBEAT_INTERVAL_MS)
            repository.updatePresenceState(
                isOnline = true,
                appState = "foreground",
                activeChatMatchId = activeChatMatchId.orEmpty()
            )
        }
    }

    fun navigateTo(screen: Screen) {
        sessionUiViewModel.navigateTo(screen)
    }

    var pendingIncomingAcceptCall by remember { mutableStateOf<CallSession?>(null) }
    val incomingAnswerPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val session = pendingIncomingAcceptCall
        pendingIncomingAcceptCall = null
        val audioOk = permissions[Manifest.permission.RECORD_AUDIO] == true
        val videoOk = if (session?.callType == "video") permissions[Manifest.permission.CAMERA] == true else true
        if (audioOk && videoOk && session != null) {
            IncomingCallRingtoneController.stop(session.callId)
            BondlyNotificationManager.cancelCallNotification(context, session.callId)
            coroutineScope.launch {
                val res = repository.updateCallStatus(
                    session.callId,
                    "active",
                    bypassConnectivityCheck = true
                )
                if (res.isSuccess) {
                    navigateTo(
                        Screen.Call(
                            callId = session.callId,
                            targetUid = session.callerUid,
                            targetName = session.callerName,
                            isVideo = session.callType == "video",
                            isIncoming = true,
                            targetPhoto = session.callerPhotoUrl
                        )
                    )
                } else {
                    Toast.makeText(context, "This call has already ended.", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            Toast.makeText(context, "Microphone/camera permissions are required to answer this call.", Toast.LENGTH_SHORT).show()
        }
    }

    // Automatic Notification Tap Navigation handler
    LaunchedEffect(incomingNotification) {
        val payload = incomingNotification ?: return@LaunchedEffect
        if (payload.recipientUid.isNotBlank() && payload.recipientUid != currentUserId) {
            onConsumeNotification()
            return@LaunchedEffect
        }
        if (payload.notificationDocId.isNotBlank()) {
            NotificationDeduplicator.markIfNew(context, currentUserId, payload.notificationDocId)
            coroutineScope.launch {
                repository.markNotificationAsRead(payload.notificationDocId)
            }
        }
        when (payload.type.lowercase()) {
            "voice_call", "video_call", "call" -> {
                if (payload.targetId.isNotBlank()) {
                    IncomingCallRingtoneController.stop(payload.targetId)
                    BondlyNotificationManager.cancelCallNotification(context, payload.targetId)
                    val session = repository.getCallSession(payload.targetId)
                    val isParticipant = session != null &&
                        (session.callerUid == currentUserId || session.receiverUid == currentUserId || isCurrentAdmin)
                    if (session == null) {
                        Toast.makeText(context, "This call record is no longer available.", Toast.LENGTH_SHORT).show()
                    } else if (!isParticipant) {
                        Toast.makeText(context, "You do not have access to this call.", Toast.LENGTH_SHORT).show()
                    } else if (session.status !in listOf("ringing", "active", "accepted")) {
                        // Ended/missed/declined call notifications open Call Details, never auto-reconnect
                        navigateTo(Screen.CallDetails(session.callId))
                    } else if (payload.callAction == "accept") {
                        val isVideo = session.callType == "video" || payload.callType == "video"
                        val hasAudio = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        val hasCam = !isVideo || ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasAudio && hasCam) {
                            val res = repository.updateCallStatus(
                                session.callId,
                                "active",
                                bypassConnectivityCheck = true
                            )
                            if (res.isSuccess) {
                                navigateTo(
                                    Screen.Call(
                                        callId = session.callId,
                                        targetUid = session.callerUid,
                                        targetName = session.callerName.ifBlank { payload.senderName },
                                        isVideo = isVideo,
                                        isIncoming = true,
                                        targetPhoto = session.callerPhotoUrl
                                    )
                                )
                            } else {
                                navigateTo(Screen.CallDetails(session.callId))
                            }
                        } else {
                            pendingIncomingAcceptCall = session
                            val perms = if (isVideo) {
                                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                            } else {
                                arrayOf(Manifest.permission.RECORD_AUDIO)
                            }
                            incomingAnswerPermissionLauncher.launch(perms)
                        }
                    } else if (session.status in listOf("active", "accepted")) {
                        val isVideo = session.callType == "video"
                        val hasAudio = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        val hasCam = !isVideo || ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasAudio && hasCam) {
                            navigateTo(
                                Screen.Call(
                                    callId = session.callId,
                                    targetUid = if (session.callerUid == currentUserId) session.receiverUid else session.callerUid,
                                    targetName = if (session.callerUid == currentUserId) {
                                        session.receiverName.ifBlank { payload.senderName }
                                    } else {
                                        session.callerName.ifBlank { payload.senderName }
                                    },
                                    isVideo = isVideo,
                                    isIncoming = session.receiverUid == currentUserId,
                                    targetPhoto = if (session.callerUid == currentUserId) session.receiverPhotoUrl else session.callerPhotoUrl
                                )
                            )
                        } else {
                            pendingIncomingAcceptCall = session
                            val perms = if (isVideo) {
                                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                            } else {
                                arrayOf(Manifest.permission.RECORD_AUDIO)
                            }
                            incomingAnswerPermissionLauncher.launch(perms)
                        }
                    } else {
                        tappedRingingCall = session
                    }
                }
            }
            "missed_call" -> {
                if (payload.targetId.isNotBlank()) {
                    val session = repository.getCallSession(payload.targetId)
                    val isParticipant = session != null &&
                        (session.callerUid == currentUserId || session.receiverUid == currentUserId || isCurrentAdmin)
                    if (isParticipant) {
                        navigateTo(Screen.CallDetails(session.callId))
                    } else {
                        navigateTo(Screen.CallHistory)
                    }
                } else {
                    navigateTo(Screen.CallHistory)
                }
            }
            "match_request", "profile" -> {
                if (payload.targetId.isNotBlank()) {
                    navigateTo(Screen.PublicProfile(payload.targetId))
                } else {
                    sessionUiViewModel.resetToMainTab(2)
                }
            }
            "chat", "message" -> {
                if (payload.targetId.isNotBlank()) {
                    sessionUiViewModel.setPendingChatPartner(payload.targetId)
                }
                sessionUiViewModel.resetToMainTab(1)
            }
            "match", "match_accepted" -> {
                if (payload.targetId.isNotBlank()) {
                    sessionUiViewModel.setPendingChatPartner(payload.targetId)
                }
                sessionUiViewModel.resetToMainTab(1)
            }
            "welcome" -> {
                sessionUiViewModel.resetToMainTab(0)
            }
            "admin_announcement", "announcement", "system", "match_rejected" -> {
                sessionUiViewModel.resetToMainTab(2)
            }
            else -> {
                if (payload.targetId.isNotBlank()) {
                    navigateTo(Screen.PublicProfile(payload.targetId))
                }
            }
        }
        onConsumeNotification()
    }

    fun navigateBack() {
        sessionUiViewModel.navigateBack()
    }

    BackHandler(enabled = currentScreen != Screen.Main) {
        navigateBack()
    }

    var insufficientBcoinPrompt by remember {
        mutableStateOf<com.example.ui.components.InsufficientBcoinPrompt?>(null)
    }
    var showAccountRequiredDialog by remember { mutableStateOf(false) }

    var offlineCallMessage by remember { mutableStateOf<String?>(null) }
    // Call permissions launcher
    var pendingCallParams by remember { mutableStateOf<Triple<String, String, Boolean>?>(null) }
    val callPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val pending = pendingCallParams
        pendingCallParams = null
        if (pending != null) {
            val (targetUid, targetName, isVideo) = pending
            val recordAudioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true
            val cameraGranted = !isVideo || permissions[Manifest.permission.CAMERA] == true
            if (recordAudioGranted && cameraGranted) {
                coroutineScope.launch {
                    val result = repository.initiateCall(targetUid, isVideo)
                    result.onSuccess { session ->
                        navigateTo(Screen.Call(session.callId, targetUid, targetName, isVideo, false, targetPhoto = session.receiverPhotoUrl))
                    }.onFailure { err ->
                        when (err) {
                            is com.example.util.InsufficientBcoinException -> {
                                insufficientBcoinPrompt = com.example.ui.components.InsufficientBcoinPrompt(
                                    actionLabel = if (isVideo) "start a video call" else "start an audio call",
                                    required = err.required,
                                    available = err.available
                                )
                            }
                            is com.example.util.RecipientOfflineException -> {
                                offlineCallMessage = err.message
                                    ?: com.example.util.PresencePolicy.offlineCallBengaliMessage(targetName)
                            }
                            else -> {
                                Toast.makeText(context, "Could not start call: ${err.localizedMessage}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            } else {
                val msg = if (isVideo) {
                    "Camera and microphone permissions are required to start a video call."
                } else {
                    "Microphone permission is required to start a voice call."
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleStartCall(targetUid: String, targetName: String, isVideo: Boolean) {
        if (!NetworkConnectivityManager.isConnected()) {
            Toast.makeText(context, "No internet connection. Please connect to the internet and try again.", Toast.LENGTH_SHORT).show()
            return
        }
        val profile = currentProfile
        val progression = UserLevelManager.calculateProgression(profile)
        if (!isCurrentAdmin) {
            if (isVideo) {
                if (!progression.isVideoCallAllowed) {
                    Toast.makeText(
                        context,
                        "Video Calling unlocks at Level 3 (Trusted): 30+ days on Mini Match and 15 active days.",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
            } else {
                if (!progression.isVoiceCallAllowed) {
                    Toast.makeText(
                        context,
                        "Voice Calling unlocks at Level 2 (Member): 7+ days on Mini Match and 5 active days.",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
            }
        }

        coroutineScope.launch {
            // Check recipient's real-time online status before prompting for call permissions or ringing.
            val recipientPresence = repository.checkRecipientOnlineForCall(targetUid, targetName, isVideo)
            if (recipientPresence != null) {
                offlineCallMessage = recipientPresence.message
                    ?: com.example.util.PresencePolicy.offlineCallBengaliMessage(targetName)
                return@launch
            }
            if (!isCurrentAdmin) {
                val insufficient = repository.bcoinRepository.checkSufficientBalanceForCall(currentUserId, isVideo)
                if (insufficient != null) {
                    insufficientBcoinPrompt = com.example.ui.components.InsufficientBcoinPrompt(
                        actionLabel = if (isVideo) "start a video call" else "start an audio call",
                        required = insufficient.required,
                        available = insufficient.available
                    )
                    return@launch
                }
            }
            val eligibility = repository.checkDailyCallEligibility()
            eligibility.onSuccess { status ->
                if (!status.allowed && !status.isUnlimited) {
                    val msg = status.reason.ifBlank {
                        "Daily call limit reached (1 connected voice/video call per day). Resets at midnight IST."
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    return@launch
                }
                pendingCallParams = Triple(targetUid, targetName, isVideo)
                val perms = if (isVideo) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                else arrayOf(Manifest.permission.RECORD_AUDIO)
                callPermissionLauncher.launch(perms)
            }.onFailure { err ->
                Toast.makeText(context, err.localizedMessage ?: "Unable to verify call eligibility.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleAdminDirectMessage(targetUid: String) {
        val cleanUid = targetUid.trim()
        if (cleanUid.isEmpty()) return
        coroutineScope.launch {
            val res = repository.getOrCreateAdminMatch(cleanUid)
            res.onSuccess { match ->
                sessionUiViewModel.setPendingChatPartner(match.id)
                sessionUiViewModel.resetToMainTab(1)
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    err.localizedMessage ?: "Unable to start direct conversation.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // Incoming Call Dialog (with foreground ringtone + permission & status verification)
    val call = incomingCall ?: tappedRingingCall
    if (call != null && currentScreen !is Screen.Call) {
        DisposableEffect(call.callId) {
            IncomingCallRingtoneController.start(context, call.callId)
            onDispose {
                IncomingCallRingtoneController.stop(call.callId)
            }
        }
        IncomingCallDialog(
            call = call,
            onAccept = {
                IncomingCallRingtoneController.stop(call.callId)
                BondlyNotificationManager.cancelCallNotification(context, call.callId)
                tappedRingingCall = null
                val isVideo = call.callType == "video"
                val hasAudio = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                val hasCam = !isVideo || ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasAudio || !hasCam) {
                    pendingIncomingAcceptCall = call
                    val perms = if (isVideo) {
                        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                    } else {
                        arrayOf(Manifest.permission.RECORD_AUDIO)
                    }
                    incomingAnswerPermissionLauncher.launch(perms)
                } else {
                    coroutineScope.launch {
                        val res = repository.updateCallStatus(
                            call.callId,
                            "active",
                            bypassConnectivityCheck = true
                        )
                        if (res.isSuccess) {
                            navigateTo(
                                Screen.Call(
                                    callId = call.callId,
                                    targetUid = call.callerUid,
                                    targetName = call.callerName,
                                    isVideo = isVideo,
                                    isIncoming = true,
                                    targetPhoto = call.callerPhotoUrl
                                )
                            )
                        } else {
                            Toast.makeText(context, "This call has already ended.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onDecline = {
                IncomingCallRingtoneController.stop(call.callId)
                BondlyNotificationManager.cancelCallNotification(context, call.callId)
                tappedRingingCall = null
                coroutineScope.launch {
                    repository.updateCallStatus(
                        call.callId,
                        "rejected",
                        bypassConnectivityCheck = true
                    )
                }
            }
        )
    }

    val showBottomBar = currentScreen == Screen.Main && !isInActiveChat

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                Column {
                    HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                    NavigationBar(
                        containerColor = palette.navBarContainer,
                        tonalElevation = 0.dp,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        NavigationBarItem(
                            selected = selectedTab == 0,
                            onClick = {
                                if (selectedTab != 0) BondlyAdManager.recordMeaningfulAction()
                                sessionUiViewModel.setSelectedTab(0)
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selectedTab == 0) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = "Discover",
                                    tint = if (selectedTab == 0) palette.brandPrimary else palette.textMuted
                                )
                            },
                            label = {
                                Text(
                                    "Discover",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selectedTab == 0) palette.brandPrimary else palette.textMuted
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = palette.navBarIndicator
                            ),
                            modifier = Modifier.testTag("nav_discover")
                        )

                        NavigationBarItem(
                            selected = selectedTab == 1,
                            onClick = {
                                if (selectedTab != 1) BondlyAdManager.recordMeaningfulAction()
                                sessionUiViewModel.setSelectedTab(1)
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (unreadMessagesCount > 0) {
                                            Badge(containerColor = palette.brandPrimary, contentColor = TextWhite) {
                                                Text(if (unreadMessagesCount > 99) "99+" else unreadMessagesCount.toString())
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (selectedTab == 1) Icons.AutoMirrored.Filled.Chat else Icons.AutoMirrored.Outlined.Chat,
                                        contentDescription = "Matches",
                                        tint = if (selectedTab == 1) palette.brandPrimary else palette.textMuted
                                    )
                                }
                            },
                            label = {
                                Text(
                                    "Matches",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selectedTab == 1) palette.brandPrimary else palette.textMuted
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = palette.navBarIndicator
                            ),
                            modifier = Modifier.testTag("nav_matches")
                        )

                        NavigationBarItem(
                            selected = selectedTab == 2,
                            onClick = {
                                if (selectedTab != 2) BondlyAdManager.recordMeaningfulAction()
                                sessionUiViewModel.setSelectedTab(2)
                            },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (pendingAlertsCount > 0) {
                                            Badge(containerColor = palette.brandPrimary, contentColor = TextWhite) {
                                                Text(if (pendingAlertsCount > 99) "99+" else pendingAlertsCount.toString())
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (selectedTab == 2) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                                        contentDescription = "Alerts",
                                        tint = if (selectedTab == 2) palette.brandPrimary else palette.textMuted
                                    )
                                }
                            },
                            label = {
                                Text(
                                    "Alerts",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 2) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selectedTab == 2) palette.brandPrimary else palette.textMuted
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = palette.navBarIndicator
                            ),
                            modifier = Modifier.testTag("nav_alerts")
                        )

                        NavigationBarItem(
                            selected = selectedTab == 3,
                            onClick = {
                                if (selectedTab != 3) BondlyAdManager.recordMeaningfulAction()
                                sessionUiViewModel.setSelectedTab(3)
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selectedTab == 3) Icons.Filled.Person else Icons.Outlined.Person,
                                    contentDescription = "Profile",
                                    tint = if (selectedTab == 3) palette.brandPrimary else palette.textMuted
                                )
                            },
                            label = {
                                Text(
                                    "Profile",
                                    fontSize = 11.sp,
                                    fontWeight = if (selectedTab == 3) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selectedTab == 3) palette.brandPrimary else palette.textMuted
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = palette.navBarIndicator
                            ),
                            modifier = Modifier.testTag("nav_profile")
                        )
                    }
                }
            }
        },
        containerColor = palette.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .then(
                    if (showBottomBar) {
                        Modifier
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                    } else {
                        Modifier
                    }
                )
        ) {
            when (val screen = currentScreen) {
                is Screen.Main -> {
                    when (selectedTab) {
                        0 -> DiscoverScreen(
                            currentUserId = currentUserId,
                            currentUserProfile = currentProfile,
                            repository = repository,
                            onNavigateToSearchById = { navigateTo(Screen.SearchById) },
                            onNavigateToProfileDetails = { uid -> navigateTo(Screen.PublicProfile(uid)) },
                            onNavigateToChat = { targetUid ->
                                sessionUiViewModel.setPendingChatPartner(targetUid)
                                sessionUiViewModel.setSelectedTab(1)
                            },
                            onStartCall = { targetUid, targetName, isVideo ->
                                handleStartCall(targetUid, targetName, isVideo)
                            },
                            isCurrentAdmin = isCurrentAdmin,
                            onAdminDirectMessage = { targetUid ->
                                handleAdminDirectMessage(targetUid)
                            },
                            onInsufficientBcoin = { prompt -> insufficientBcoinPrompt = prompt },
                            onAccountRequired = { showAccountRequiredDialog = true }
                        )
                        1 -> MatchesAndChatScreen(
                            currentUserId = currentUserId,
                            currentUserProfile = currentProfile,
                            repository = repository,
                            onStartCall = { targetUid, targetName, isVideo ->
                                handleStartCall(targetUid, targetName, isVideo)
                            },
                            onNavigateToPublicProfile = { uid ->
                                navigateTo(Screen.PublicProfile(uid))
                            },
                            initialPartnerUid = pendingChatPartnerUid,
                            onClearInitialPartner = { sessionUiViewModel.setPendingChatPartner(null) },
                            onChatActiveChanged = { active -> isInActiveChat = active },
                            onActiveMatchChanged = { matchId -> activeChatMatchId = matchId },
                            onInsufficientBcoin = { prompt -> insufficientBcoinPrompt = prompt },
                            onAccountRequired = { showAccountRequiredDialog = true }
                        )
                        2 -> NotificationsScreen(
                            currentUserId = currentUserId,
                            repository = repository,
                            onBack = { sessionUiViewModel.setSelectedTab(0) },
                            onNavigateToMatches = { sessionUiViewModel.setSelectedTab(1) },
                            onNavigateToProfile = { uid -> navigateTo(Screen.PublicProfile(uid)) }
                        )
                        3 -> ProfileScreen(
                            currentUserId = currentUserId,
                            userProfile = currentProfile,
                            onNavigateToSettings = { navigateTo(Screen.Settings) },
                            isCurrentAdmin = isCurrentAdmin,
                            onNavigateToEditProfile = { navigateTo(Screen.EditProfile) },
                            onNavigateToPhotoManagement = { navigateTo(Screen.PhotoManagement) },
                            onNavigateToPrivacySafety = { navigateTo(Screen.PrivacySafetySettings) }
                        )
                    }
                }

                is Screen.SearchById -> {
                    SearchByIdScreen(
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() },
                        onViewProfile = { uid -> navigateTo(Screen.PublicProfile(uid)) },
                        onStartCall = { targetUid, targetName, isVideo ->
                            handleStartCall(targetUid, targetName, isVideo)
                        },
                        isCurrentAdmin = isCurrentAdmin,
                        onNavigateToChat = { targetUid ->
                            handleAdminDirectMessage(targetUid)
                        },
                        onInsufficientBcoin = { prompt -> insufficientBcoinPrompt = prompt },
                        onAccountRequired = { showAccountRequiredDialog = true }
                    )
                }

                is Screen.PublicProfile -> {
                    PublicProfileScreen(
                        targetUserId = screen.userId,
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() },
                        onStartCall = { targetUid, targetName, isVideo ->
                            handleStartCall(targetUid, targetName, isVideo)
                        },
                        onReportUser = { targetUid, targetName ->
                            navigateTo(Screen.ReportUser(targetUid, targetName))
                        },
                        onNavigateToChat = { targetUid ->
                            sessionUiViewModel.setPendingChatPartner(targetUid)
                            sessionUiViewModel.resetToMainTab(1)
                        },
                        adminStatusRefreshKey = "${liveProfile?.role.orEmpty()}:${liveProfile?.accountStatus.orEmpty()}",
                        onInsufficientBcoin = { prompt -> insufficientBcoinPrompt = prompt },
                        onAccountRequired = { showAccountRequiredDialog = true }
                    )
                }

                is Screen.EditProfile -> {
                    EditProfileScreen(
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.PhotoManagement -> {
                    PhotoManagementScreen(
                        currentUserId = currentUserId,
                        profile = currentProfile,
                        repository = repository,
                        sessionUiViewModel = sessionUiViewModel,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.CallHistory -> {
                    CallHistoryScreen(
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() },
                        onStartCall = { targetUid, targetName, isVideo ->
                            handleStartCall(targetUid, targetName, isVideo)
                        },
                        onOpenCallDetails = { callId ->
                            navigateTo(Screen.CallDetails(callId))
                        }
                    )
                }

                is Screen.CallDetails -> {
                    CallDetailsScreen(
                        callId = screen.callId,
                        currentUserId = currentUserId,
                        isCurrentAdmin = isCurrentAdmin,
                        repository = repository,
                        onBack = { navigateBack() },
                        onStartCall = { targetUid, targetName, isVideo ->
                            handleStartCall(targetUid, targetName, isVideo)
                        }
                    )
                }

                is Screen.Settings -> {
                    SettingsScreen(
                        currentUserId = currentUserId,
                        userProfile = currentProfile,
                        repository = repository,
                        onBack = { navigateBack() },
                        onNavigateToEditProfile = { navigateTo(Screen.EditProfile) },
                        onNavigateToPhotoManagement = { navigateTo(Screen.PhotoManagement) },
                        onNavigateToCallHistory = { navigateTo(Screen.CallHistory) },
                        onNavigateToBcoinCenter = { navigateTo(Screen.BcoinCenter) },
                        bcoinBalanceLabel = when (val w = bcoinWalletState) {
                            is com.example.data.model.BcoinWalletState.Ready -> "${w.wallet.balance} Bcoin available"
                            is com.example.data.model.BcoinWalletState.Loading -> "Loading balance..."
                            is com.example.data.model.BcoinWalletState.Error -> "Tap to view wallet"
                            is com.example.data.model.BcoinWalletState.NotInitialized -> "0 Bcoin available"
                        },
                        onNavigateToPrivacySafety = { navigateTo(Screen.PrivacySafetySettings) },
                        onNavigateToBlockedUsers = { navigateTo(Screen.BlockedUsers) },
                        onNavigateToAccountDeletion = { navigateTo(Screen.AccountDeletion) },
                        onNavigateToHelp = { navigateTo(Screen.HelpSupport) },
                        onNavigateToTerms = { navigateTo(Screen.TermsAndConditions) },
                        onNavigateToPrivacyPolicy = { navigateTo(Screen.PrivacyPolicy) },
                        onNavigateToContactUs = { navigateTo(Screen.ContactUs) },
                        onSignOut = onSignOut
                    )
                }

                is Screen.TermsAndConditions -> {
                    LegalDocumentScreen(
                        type = LegalDocumentType.TERMS_AND_CONDITIONS,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.PrivacyPolicy -> {
                    LegalDocumentScreen(
                        type = LegalDocumentType.PRIVACY_POLICY,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.ContactUs -> {
                    ContactUsScreen(
                        onBack = { navigateBack() },
                        onNavigateToHelp = { navigateTo(Screen.HelpSupport) }
                    )
                }

                is Screen.PrivacySafetySettings -> {
                    PrivacySafetySettingsScreen(
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.BlockedUsers -> {
                    BlockedUsersScreen(
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.ReportUser -> {
                    ReportUserScreen(
                        targetUid = screen.targetUid,
                        targetName = screen.targetName,
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.AccountDeletion -> {
                    AccountDeletionScreen(
                        currentUserId = currentUserId,
                        repository = repository,
                        onBack = { navigateBack() },
                        onAccountDeleted = onSignOut
                    )
                }

                is Screen.HelpSupport -> {
                    HelpAndSupportScreen(
                        onBack = { navigateBack() }
                    )
                }

                is Screen.BcoinCenter -> {
                    BcoinCenterScreen(
                        currentUserId = currentUserId,
                        bcoinRepository = repository.bcoinRepository,
                        onBack = { navigateBack() },
                        onNavigateToHistory = { navigateTo(Screen.BcoinHistory) }
                    )
                }

                is Screen.BcoinHistory -> {
                    BcoinHistoryScreen(
                        currentUserId = currentUserId,
                        bcoinRepository = repository.bcoinRepository,
                        onBack = { navigateBack() }
                    )
                }

                is Screen.Call -> {
                    CallScreen(
                        callId = screen.callId,
                        targetUid = screen.targetUid,
                        targetName = screen.targetName,
                        targetPhoto = screen.targetPhoto,
                        isVideo = screen.isVideo,
                        isIncoming = screen.isIncoming,
                        repository = repository,
                        onCallFinished = { navigateBack() }
                    )
                }
            }
        }

        if (showAccountRequiredDialog) {
            com.example.ui.components.AccountRequiredDialog(
                onCreateAccount = {
                    showAccountRequiredDialog = false
                    onSignOut()
                },
                onDismiss = { showAccountRequiredDialog = false }
            )
        }

        insufficientBcoinPrompt?.let { prompt ->
            com.example.ui.components.InsufficientBcoinDialog(
                prompt = prompt,
                onEarnCoins = {
                    insufficientBcoinPrompt = null
                    navigateTo(Screen.BcoinCenter)
                },
                onDismiss = { insufficientBcoinPrompt = null }
            )
        }

        offlineCallMessage?.let { msg ->
            AlertDialog(
                onDismissRequest = { offlineCallMessage = null },
                title = { Text("কল করা যাচ্ছে না") },
                text = { Text(msg) },
                confirmButton = {
                    TextButton(onClick = { offlineCallMessage = null }) {
                        Text("ঠিক আছে")
                    }
                }
            )
        }
    }
}

private suspend fun syncDeviceFcmToken(
    context: android.content.Context,
    userId: String,
    repository: BondlyRepository,
    onlyIfChanged: Boolean,
    logTag: String
) {
    val delaysMs = if (onlyIfChanged) listOf(0L) else listOf(0L, 2_000L, 6_000L)
    for (attemptDelay in delaysMs) {
        if (attemptDelay > 0L) delay(attemptDelay)
        try {
            val previousToken = com.example.service.BondlyFirebaseMessagingService.getLastSyncedToken(context, userId)
            val pending = com.example.service.BondlyFirebaseMessagingService.getPendingToken(context)
            val fetched = try {
                FirebaseMessaging.getInstance().token.await()?.trim().orEmpty()
            } catch (fetchErr: Exception) {
                android.util.Log.w("BondlyApp", "$logTag token fetch failed: ${fetchErr.message}")
                ""
            }
            val token = when {
                fetched.isNotEmpty() -> fetched
                com.example.service.BondlyFirebaseMessagingService.shouldUsePendingTokenFallback(pending, previousToken) -> pending.orEmpty()
                else -> ""
            }
            if (token.isEmpty()) continue
            if (onlyIfChanged && token == previousToken &&
                !com.example.service.BondlyFirebaseMessagingService.shouldUsePendingTokenFallback(pending, previousToken)
            ) {
                break
            }
            if (repository.registerFcmToken(token, previousDeviceToken = previousToken)) {
                com.example.service.BondlyFirebaseMessagingService.saveLastSyncedToken(context, userId, token)
                com.example.service.BondlyFirebaseMessagingService.clearPendingTokenIfMatches(context, token)
                break
            }
        } catch (e: Exception) {
            android.util.Log.w("BondlyApp", "$logTag token sync deferred: ${e.message}")
        }
    }
}
