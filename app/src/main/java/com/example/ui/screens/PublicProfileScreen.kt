package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.ui.components.*
import com.example.ui.components.InsufficientBcoinPrompt
import com.example.ui.theme.*
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier
import com.example.util.InsufficientBcoinException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PublicProfileScreen(
    targetUserId: String,
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit,
    onReportUser: (targetUid: String, targetName: String) -> Unit,
    onNavigateToChat: ((String) -> Unit)? = null,
    adminStatusRefreshKey: String = "",
    onInsufficientBcoin: (InsufficientBcoinPrompt) -> Unit = {},
    onAccountRequired: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var retryKey by remember(targetUserId) { mutableIntStateOf(0) }
    val usePublicStream = remember(targetUserId, currentUserId) {
        BondlyRepository.shouldUsePublicProfileStream(targetUserId, currentUserId)
    }
    val publicProfileStateFlow = remember(targetUserId, currentUserId, retryKey) {
        if (usePublicStream) {
            repository.observePublicProfileState(targetUserId)
        } else {
            null
        }
    }
    val privateProfileFlow = remember(targetUserId, currentUserId, retryKey) {
        if (!usePublicStream) {
            repository.observeProfile(targetUserId)
        } else {
            null
        }
    }
    val publicProfileState = publicProfileStateFlow?.collectAsState(initial = BondlyRepository.PublicProfileState.Loading)?.value
    val privateProfile = privateProfileFlow?.collectAsState(initial = null)?.value
    val targetProfile = if (usePublicStream) {
        (publicProfileState as? BondlyRepository.PublicProfileState.Found)?.profile
    } else {
        privateProfile
    }
    val effectiveTargetUid = targetProfile?.userId?.ifBlank { targetUserId } ?: targetUserId

    var profileLoadTimedOut by remember(targetUserId, retryKey) {
        mutableStateOf(targetUserId.isBlank())
    }
    LaunchedEffect(targetUserId, publicProfileState, targetProfile, retryKey) {
        if (targetUserId.isBlank()) {
            profileLoadTimedOut = true
            return@LaunchedEffect
        }
        if (usePublicStream && publicProfileState is BondlyRepository.PublicProfileState.NotFound) {
            // Immediately show unavailable when Firestore confirms document missing or deleted
            profileLoadTimedOut = true
            return@LaunchedEffect
        }
        if (targetProfile == null) {
            profileLoadTimedOut = false
            delay(5000L)
            if (targetProfile == null) {
                profileLoadTimedOut = true
            }
        } else {
            profileLoadTimedOut = false
        }
    }

    var isCurrentAdmin by remember(currentUserId) { mutableStateOf(false) }
    LaunchedEffect(currentUserId, adminStatusRefreshKey) {
        isCurrentAdmin = if (currentUserId.isNotBlank()) {
            repository.checkIsAdmin(currentUserId)
        } else {
            false
        }
    }

    val incomingRequestFlow = remember(effectiveTargetUid, currentUserId) {
        repository.observeMatchRequest(senderUid = effectiveTargetUid, receiverUid = currentUserId)
    }
    val outgoingRequestFlow = remember(currentUserId, effectiveTargetUid) {
        repository.observeMatchRequest(senderUid = currentUserId, receiverUid = effectiveTargetUid)
    }
    val existingMatchFlow = remember(currentUserId, effectiveTargetUid) {
        repository.observeMatchBetween(currentUserId, effectiveTargetUid)
    }
    val incomingRequest by incomingRequestFlow.collectAsState(initial = null)
    val outgoingRequest by outgoingRequestFlow.collectAsState(initial = null)
    val existingMatch by existingMatchFlow.collectAsState(initial = null)

    var likeSent by remember(targetUserId) { mutableStateOf(false) }
    var isProcessingAction by remember(targetUserId) { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = targetProfile?.displayName?.ifBlank { "Member Profile" } ?: "Profile",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("public_profile_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.textPrimary
                        )
                    }
                },
                actions = {
                    val profile = targetProfile
                    if (profile != null && profile.userId != currentUserId) {
                        IconButton(
                            onClick = { onReportUser(profile.userId, profile.displayName) },
                            modifier = Modifier.testTag("public_profile_report_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = "Report or Block",
                                tint = palette.textMuted
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.background)
            )
        },
        containerColor = palette.background
    ) { innerPadding ->
        BondlyScreenContainer(
            innerPadding = innerPadding,
            maxWidth = 640.dp
        ) {
            val profile = targetProfile
            if (profile == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    if (profileLoadTimedOut) {
                        EmptyState(
                            title = "Profile unavailable",
                            description = "This member profile could not be loaded or is no longer active.",
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.PersonOff,
                                    contentDescription = null,
                                    tint = palette.brandPrimary,
                                    modifier = Modifier.size(34.dp)
                                )
                            },
                            actionButton = {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (targetUserId.isNotBlank()) {
                                        PrimaryButton(
                                            text = "Retry",
                                            onClick = { retryKey += 1 },
                                            modifier = Modifier
                                                .widthIn(min = 160.dp)
                                                .testTag("public_profile_retry_button")
                                        )
                                    }
                                    SecondaryButton(
                                        text = "Go Back",
                                        onClick = onBack,
                                        modifier = Modifier.widthIn(min = 160.dp)
                                    )
                                }
                            }
                        )
                    } else {
                        LoadingState(message = "Loading profile...")
                    }
                }
            } else {
                val photos = remember(profile.profilePhotoUrls) {
                    profile.profilePhotoUrls.filter { it.isNotBlank() }
                }
                val isGenuineVerified = remember(profile.verificationStatus, profile.isAdmin) {
                    profile.verificationStatus.equals("verified", ignoreCase = true) || profile.isAdmin
                }
                var selectedPhotoIndex by remember { mutableIntStateOf(0) }
                var showFullScreenViewer by remember { mutableStateOf(false) }

                if (showFullScreenViewer && photos.isNotEmpty()) {
                    FullScreenImageViewer(
                        photoUrls = photos,
                        initialIndex = selectedPhotoIndex,
                        onDismiss = { showFullScreenViewer = false }
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                // Hero Swipeable Photo Gallery
                item {
                    if (photos.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                                .clip(RoundedCornerShape(28.dp))
                                .background(palette.cardElevated)
                                .border(1.dp, palette.border, RoundedCornerShape(28.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    imageVector = Icons.Filled.Person,
                                    contentDescription = profile.displayName,
                                    tint = palette.textMuted,
                                    modifier = Modifier.size(64.dp)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "No photos added",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textMuted
                                )
                            }
                        }
                    } else {
                        val pagerState = rememberPagerState(pageCount = { photos.size })
                        LaunchedEffect(pagerState.currentPage, photos) {
                            val nextIdx = pagerState.currentPage + 1
                            if (nextIdx in photos.indices) {
                                BondlyImageCache.preloadThumbnails(
                                    context = context,
                                    urls = listOf(photos[nextIdx]),
                                    tier = BondlyImageTier.PROFILE_HERO,
                                    maxCount = 1
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.84f)
                                .clip(RoundedCornerShape(28.dp))
                                .border(1.dp, palette.border, RoundedCornerShape(28.dp))
                        ) {
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.fillMaxSize()
                            ) { page ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable {
                                            selectedPhotoIndex = page
                                            showFullScreenViewer = true
                                        }
                                ) {
                                    BondlyNetworkImage(
                                        model = photos[page],
                                        contentDescription = "Photo ${page + 1}",
                                        tier = BondlyImageTier.PROFILE_HERO,
                                        contentScale = ContentScale.Crop,
                                        showRetryOnError = true,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(60.dp)
                                    .align(Alignment.TopCenter)
                                    .background(PhotoTopScrim)
                            )

                            if (photos.size > 1) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .align(Alignment.TopCenter)
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    repeat(photos.size) { idx ->
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(3.5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (idx == pagerState.currentPage) TextWhite
                                                    else TextWhite.copy(alpha = 0.35f)
                                                )
                                        )
                                    }
                                }
                            }

                            // Bottom overlay with Name, Age, Verified badge, Online state
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                Color.Transparent,
                                                Color(0x990C0B13),
                                                Color(0xEB0C0B13)
                                            )
                                        )
                                    )
                                    .padding(start = 18.dp, end = 18.dp, top = 40.dp, bottom = 18.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = buildString {
                                                    append(profile.displayName.ifBlank { "Mini Match Member" })
                                                    if (profile.age > 0) append(", ${profile.age}")
                                                },
                                                style = MaterialTheme.typography.headlineMedium,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = TextWhite,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (isGenuineVerified) {
                                                VerifiedBadge()
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val locationText = listOf(profile.city, profile.state)
                                                .filter { it.isNotBlank() }
                                                .joinToString(", ")
                                                .ifEmpty { "India" }
                                            Icon(
                                                imageVector = Icons.Filled.LocationOn,
                                                contentDescription = null,
                                                tint = BondlyRose,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = locationText,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = TextWhite.copy(alpha = 0.9f)
                                            )
                                            if (profile.isVisibleOnlineTo(isCurrentAdmin)) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(OnlineGreenBright)
                                                )
                                                Text(
                                                    text = "Online",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = OnlineGreenBright
                                                )
                                            }
                                        }
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color(0x88000000)
                                    ) {
                                        Text(
                                            text = "${pagerState.currentPage + 1}/${photos.size}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextWhite,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Member ID & Badges Strip
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (profile.effectiveMemberId.isNotEmpty()) {
                                UserIdChip(publicUserId = profile.effectiveMemberId)
                            } else {
                                Spacer(modifier = Modifier.width(1.dp))
                            }
                            LevelBadge(level = profile.userLevel, isAdmin = profile.isAdmin)
                        }
                    }
                }

                // Actions Card (Prominent near top for effortless interaction)
                item {
                    var actionFeedback by remember(targetUserId) { mutableStateOf<String?>(null) }
                    val isPendingRequest = incomingRequest?.status == "pending"
                    val isMatched = existingMatch != null

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(
                            1.2.dp,
                            when {
                                isPendingRequest -> palette.brandPrimary
                                isMatched -> OnlineGreen
                                else -> palette.border
                            }
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            if (actionFeedback != null) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.brandPrimarySoft,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp)
                                ) {
                                    Text(
                                        text = actionFeedback!!,
                                        color = palette.brandPrimary,
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            if (isCurrentAdmin) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    ExclusiveAccountBadge()
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "Admin Access: Direct Communication",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = BondlyGold
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        PublicActionCircle(
                                            icon = Icons.AutoMirrored.Filled.Chat,
                                            label = "Message",
                                            tint = palette.brandPrimary,
                                            onClick = {
                                                coroutineScope.launch {
                                                    val res = repository.getOrCreateAdminMatch(profile.userId)
                                                    res.onSuccess { match ->
                                                        onNavigateToChat?.invoke(match.id)
                                                    }.onFailure { err ->
                                                        actionFeedback = err.localizedMessage ?: "Unable to open chat"
                                                    }
                                                }
                                            }
                                        )
                                        PublicActionCircle(
                                            icon = Icons.Filled.Call,
                                            label = "Voice",
                                            tint = OnlineGreen,
                                            onClick = { onStartCall(profile.userId, profile.displayName, false) }
                                        )
                                        PublicActionCircle(
                                            icon = Icons.Filled.Videocam,
                                            label = "Video",
                                            tint = SuperLikeBlue,
                                            onClick = { onStartCall(profile.userId, profile.displayName, true) }
                                        )
                                    }
                                }
                            } else if (isPendingRequest) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = palette.brandPrimarySoft,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 14.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Favorite,
                                            contentDescription = null,
                                            tint = palette.brandPrimary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "${profile.displayName} wants to match with you!",
                                            color = palette.textPrimary,
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    SecondaryButton(
                                        text = "Decline",
                                        onClick = {
                                            if (!isProcessingAction) {
                                                isProcessingAction = true
                                                coroutineScope.launch {
                                                    val res = repository.rejectMatchRequest(
                                                        senderUid = profile.userId,
                                                        requestId = incomingRequest?.id.orEmpty()
                                                    )
                                                    isProcessingAction = false
                                                    if (res.isSuccess) {
                                                        Toast.makeText(context, "Match request declined", Toast.LENGTH_SHORT).show()
                                                        onBack()
                                                    } else {
                                                        actionFeedback = res.exceptionOrNull()?.localizedMessage ?: "Failed to decline request"
                                                    }
                                                }
                                            }
                                        },
                                        enabled = !isProcessingAction,
                                        modifier = Modifier.weight(1f),
                                        leadingIcon = {
                                            Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp), tint = ErrorRed)
                                        }
                                    )

                                    PrimaryButton(
                                        text = "Accept",
                                        onClick = {
                                            if (!isProcessingAction) {
                                                isProcessingAction = true
                                                coroutineScope.launch {
                                                    val res = repository.acceptMatchRequest(
                                                        senderUid = profile.userId,
                                                        requestId = incomingRequest?.id.orEmpty()
                                                    )
                                                    isProcessingAction = false
                                                    res.onSuccess {
                                                        actionFeedback = "It's a Match! Chat and calls are now unlocked."
                                                        Toast.makeText(context, "Matched with ${profile.displayName}!", Toast.LENGTH_SHORT).show()
                                                    }.onFailure {
                                                        actionFeedback = it.localizedMessage ?: "Could not accept request"
                                                    }
                                                }
                                            }
                                        },
                                        enabled = !isProcessingAction,
                                        isLoading = isProcessingAction,
                                        modifier = Modifier.weight(1f),
                                        leadingIcon = {
                                            Icon(Icons.Filled.Favorite, contentDescription = null, modifier = Modifier.size(18.dp), tint = TextWhite)
                                        }
                                    )
                                }
                            } else if (isMatched) {
                                Row(
                                    modifier = Modifier.padding(bottom = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Filled.Celebration, contentDescription = null, tint = palette.brandPrimary, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "You and ${profile.displayName} are matched",
                                        color = OnlineGreen,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    PublicActionCircle(
                                        icon = Icons.AutoMirrored.Filled.Chat,
                                        label = "Chat",
                                        tint = palette.brandPrimary,
                                        onClick = { onNavigateToChat?.invoke(existingMatch?.id ?: profile.userId) }
                                    )
                                    PublicActionCircle(
                                        icon = Icons.Filled.Call,
                                        label = "Voice",
                                        tint = OnlineGreen,
                                        onClick = { onStartCall(profile.userId, profile.displayName, false) }
                                    )
                                    PublicActionCircle(
                                        icon = Icons.Filled.Videocam,
                                        label = "Video",
                                        tint = SuperLikeBlue,
                                        onClick = { onStartCall(profile.userId, profile.displayName, true) }
                                    )
                                }
                            } else {
                                val isOutgoingPending = likeSent || outgoingRequest?.status == "pending"
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            IconButton(
                                                onClick = {
                                                    if (!isProcessingAction) {
                                                        isProcessingAction = true
                                                        coroutineScope.launch {
                                                            repository.rejectUser(profile.userId)
                                                            isProcessingAction = false
                                                            actionFeedback = "Profile hidden for 48 hours"
                                                            likeSent = false
                                                        }
                                                    }
                                                },
                                                enabled = !isProcessingAction,
                                                modifier = Modifier
                                                    .size(56.dp)
                                                    .clip(CircleShape)
                                                    .background(palette.cardElevated)
                                                    .border(1.5.dp, palette.border, CircleShape)
                                                    .testTag("public_profile_pass_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Close,
                                                    contentDescription = "Pass",
                                                    tint = palette.textMuted,
                                                    modifier = Modifier.size(26.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text("Pass", style = MaterialTheme.typography.labelSmall, color = palette.textMuted)
                                        }

                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            IconButton(
                                                onClick = {
                                                    if (currentUserId.isBlank()) {
                                                        onAccountRequired()
                                                        return@IconButton
                                                    }
                                                    if (!isProcessingAction && !isOutgoingPending) {
                                                        isProcessingAction = true
                                                        coroutineScope.launch {
                                                            if (!repository.verifyPublicProfileActive(profile.userId)) {
                                                                profileLoadTimedOut = true
                                                                isProcessingAction = false
                                                                return@launch
                                                            }
                                                            val matchRes = repository.sendLike(profile.userId)
                                                            isProcessingAction = false
                                                            matchRes.onSuccess { mutual ->
                                                                likeSent = true
                                                                actionFeedback = if (mutual) "It's a Mutual Match! Chat is now unlocked." else "Match request sent!"
                                                            }.onFailure { err ->
                                                                if (err is InsufficientBcoinException) {
                                                                    onInsufficientBcoin(
                                                                        InsufficientBcoinPrompt(
                                                                            actionLabel = "send a match request",
                                                                            required = err.required,
                                                                            available = err.available
                                                                        )
                                                                    )
                                                                } else {
                                                                    actionFeedback = err.localizedMessage ?: "Failed to send request"
                                                                }
                                                            }
                                                        }
                                                    }
                                                },
                                                enabled = !isProcessingAction && !isOutgoingPending,
                                                modifier = Modifier
                                                    .size(58.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isOutgoingPending) palette.brandPrimary else palette.brandPrimarySoft)
                                                    .border(1.5.dp, palette.brandPrimary, CircleShape)
                                                    .testTag("public_profile_like_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Favorite,
                                                    contentDescription = "Send Match Request",
                                                    tint = if (isOutgoingPending) TextWhite else palette.brandPrimary,
                                                    modifier = Modifier.size(28.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text(
                                                text = if (isOutgoingPending) "Sent" else "Connect",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = palette.brandPrimary
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = if (isOutgoingPending) {
                                            "Match request pending response"
                                        } else {
                                            "Messaging and calls unlock once you both match"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isOutgoingPending) palette.brandPrimary else palette.textMuted
                                    )
                                }
                            }
                        }
                    }
                }

                // About & Details Card
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "About",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )

                            if (profile.bio.isNotBlank()) {
                                Text(
                                    text = profile.bio,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = palette.textSecondary
                                )
                                HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                            }

                            PublicDetailRow(Icons.Filled.Person, "Gender", profile.gender.ifEmpty { "Not specified" })
                            PublicDetailRow(Icons.Filled.Favorite, "Looking For", profile.datingPreference.ifEmpty { "Everyone" })
                            PublicDetailRow(
                                Icons.Filled.LocationOn,
                                "Location",
                                listOf(profile.city, profile.state)
                                    .filter { it.isNotBlank() }
                                    .joinToString(", ")
                                    .ifEmpty { "India" }
                            )
                        }
                    }
                }

                // Interests
                if (profile.interests.isNotEmpty()) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.card),
                            border = BorderStroke(1.dp, palette.border),
                            elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                        ) {
                            Column(modifier = Modifier.padding(18.dp)) {
                                Text(
                                    text = "Interests",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    profile.interests.forEach { interest ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(palette.brandPrimarySoft)
                                                .border(
                                                    1.dp,
                                                    palette.brandPrimary.copy(alpha = 0.35f),
                                                    RoundedCornerShape(14.dp)
                                                )
                                                .padding(horizontal = 13.dp, vertical = 7.dp)
                                        ) {
                                            Text(
                                                text = interest,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = palette.textPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
            }
        }
    }
}

@Composable
private fun PublicActionCircle(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    val palette = BondlyTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(palette.cardElevated)
                .border(1.5.dp, tint, CircleShape)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.textSecondary
        )
    }
}

@Composable
private fun PublicDetailRow(icon: ImageVector, label: String, value: String) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = palette.brandPrimary, modifier = Modifier.size(17.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Text(text = label, style = MaterialTheme.typography.bodyMedium, color = palette.textMuted)
        }
        Text(text = value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
    }
}
