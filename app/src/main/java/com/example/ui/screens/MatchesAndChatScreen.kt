package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ChatMessage
import com.example.data.model.ChatMessageParser
import com.example.data.model.ChatMessagesState
import com.example.data.model.DailyUsageQuota
import com.example.data.model.Match
import com.example.data.model.MatchesUiState
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyNetworkImage
import com.example.ui.components.EmptyState
import com.example.ui.components.ErrorState
import com.example.ui.components.FullScreenImageViewer
import com.example.ui.components.InsufficientBcoinPrompt
import com.example.ui.components.LoadingState
import com.example.ui.theme.*
import com.example.ads.BondlyAdManager
import com.example.ads.findActivity
import com.example.util.AppLifecycleStateTracker
import com.example.util.AsiaKolkataTime
import com.example.util.BondlyErrorClassifier
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier
import com.example.util.ChatModerationBlockedException
import com.example.util.ChatSafetyModerationEngine
import com.example.util.ContactProtectionBlockedException
import com.example.util.ContactProtectionDetector
import com.example.util.ContactSharingFilter
import com.example.util.InsufficientBcoinException
import com.example.util.NetworkConnectivityManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatchesAndChatScreen(
    currentUserId: String,
    currentUserProfile: UserProfile,
    repository: BondlyRepository,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit,
    onNavigateToPublicProfile: (String) -> Unit,
    initialPartnerUid: String? = null,
    onClearInitialPartner: () -> Unit = {},
    onChatActiveChanged: (Boolean) -> Unit = {},
    onActiveMatchChanged: (String?) -> Unit = {},
    onInsufficientBcoin: (InsufficientBcoinPrompt) -> Unit = {},
    onAccountRequired: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var refreshKey by remember { mutableIntStateOf(0) }
    val matchesStateFlow = remember(currentUserId, refreshKey) { repository.observeMatchesState() }
    val matchesState by matchesStateFlow.collectAsState(initial = MatchesUiState.Loading)
    val matches = remember(matchesState) {
        (matchesState as? MatchesUiState.Loaded)?.matches ?: emptyList()
    }
    var selectedMatch by remember { mutableStateOf<Match?>(null) }
    var actionSheetMatch by remember { mutableStateOf<Match?>(null) }
    var isTrustedAdmin by remember(currentUserId) { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val topAvatarUrls = remember(matches, currentUserId) {
        matches.take(5).map { it.partnerPhoto(currentUserId) }.filter { it.isNotBlank() }
    }
    LaunchedEffect(topAvatarUrls) {
        if (topAvatarUrls.isNotEmpty()) {
            BondlyImageCache.preloadThumbnails(
                context = context,
                urls = topAvatarUrls,
                tier = BondlyImageTier.AVATAR_SMALL,
                maxCount = 3
            )
        }
    }

    LaunchedEffect(selectedMatch?.id) {
        onChatActiveChanged(selectedMatch != null)
        onActiveMatchChanged(selectedMatch?.id)
    }
    DisposableEffect(Unit) {
        onDispose {
            onChatActiveChanged(false)
            onActiveMatchChanged(null)
        }
    }

    val canRequestAds by com.example.ads.ConsentManager.canRequestAds.collectAsState()
    val isAdsSdkReady by BondlyAdManager.isSdkInitialized.collectAsState()

    LaunchedEffect(currentUserId, currentUserProfile.role, currentUserProfile.accountStatus) {
        isTrustedAdmin = if (currentUserId.isNotBlank()) {
            repository.checkIsAdmin(currentUserId)
        } else {
            false
        }
    }

    LaunchedEffect(canRequestAds, isAdsSdkReady) {
        if (canRequestAds) {
            BondlyAdManager.preloadInterstitial(context)
        }
    }

    val openConversation: (Match) -> Unit = { targetMatch ->
        BondlyAdManager.recordMeaningfulAction()
        BondlyAdManager.showChatOpenInterstitial(
            activity = context.findActivity(),
            isCallActive = AppLifecycleStateTracker.isOnCallScreen.value,
            isImportantFlowActive = false,
            onProceed = { selectedMatch = targetMatch }
        )
    }

    // Open target chat from notifications or PublicProfileScreen directly without interrupting with an interstitial
    LaunchedEffect(initialPartnerUid, matches, isTrustedAdmin) {
        val target = initialPartnerUid?.trim().orEmpty()
        if (target.isNotEmpty()) {
            val existing = matches.find {
                it.id == target || it.user1Id == target || it.user2Id == target
            }
            if (existing != null) {
                onClearInitialPartner()
                selectedMatch = existing
            } else if (isTrustedAdmin && !target.contains("_")) {
                coroutineScope.launch {
                    val res = repository.getOrCreateAdminMatch(target)
                    res.onSuccess { m ->
                        onClearInitialPartner()
                        selectedMatch = m
                    }
                }
            }
        }
    }

    // Mark unread conversations as delivered once visible in the recipient's match list
    val unreadMatchSignature = remember(matches, currentUserId, selectedMatch?.id) {
        matches
            .filter { it.id != selectedMatch?.id && it.unreadCountFor(currentUserId) > 0 }
            .joinToString(",") { "${it.id}:${it.unreadCountFor(currentUserId)}" }
    }
    LaunchedEffect(unreadMatchSignature) {
        matches
            .filter { it.id != selectedMatch?.id && it.unreadCountFor(currentUserId) > 0 }
            .forEach { match ->
                repository.markConversationMessagesAsDelivered(match.id)
            }
    }

    BackHandler(enabled = selectedMatch != null) {
        selectedMatch = null
    }

    val activeMatch = selectedMatch
    if (activeMatch != null) {
        val liveMatch = matches.find { it.id == activeMatch.id } ?: activeMatch
        val partnerUid = liveMatch.partnerId(currentUserId)
        val partnerName = liveMatch.partnerName(currentUserId)
        val partnerPhoto = liveMatch.partnerPhoto(currentUserId)

        ActiveChatView(
            match = liveMatch,
            partnerUid = partnerUid,
            partnerName = partnerName,
            partnerPhoto = partnerPhoto,
            currentUserId = currentUserId,
            userLevel = currentUserProfile.userLevel,
            isAdmin = isTrustedAdmin,
            repository = repository,
            onBack = { selectedMatch = null },
            onStartCall = { isVideo -> onStartCall(partnerUid, partnerName, isVideo) },
            onViewProfile = { onNavigateToPublicProfile(partnerUid) },
            onInsufficientBcoin = onInsufficientBcoin,
            onAccountRequired = {
                if (currentUserId.isBlank() || !currentUserProfile.profileCompleted) {
                    onAccountRequired()
                }
            },
            isAccountComplete = currentUserId.isNotBlank() && currentUserProfile.profileCompleted
        )
        return
    }

    val filteredMatches = remember(matches, searchQuery, currentUserId) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            matches
        } else {
            matches.filter { m ->
                val pName = m.partnerName(currentUserId)
                val pMemberId = m.partnerMemberId(currentUserId)
                pName.contains(q, ignoreCase = true) ||
                    pMemberId.contains(q, ignoreCase = true) ||
                    m.lastMessage.contains(q, ignoreCase = true)
            }
        }
    }

    val totalUnread = remember(matches, currentUserId) {
        matches.sumOf { it.unreadCountFor(currentUserId) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        // Header
        Surface(
            color = palette.background,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
        ) {
            Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Messages",
                            style = MaterialTheme.typography.headlineMedium,
                            color = palette.textPrimary,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = if (matches.isEmpty()) "Your confirmed matches appear here"
                            else if (totalUnread > 0) "$totalUnread unread · ${matches.size} connections"
                            else "${matches.size} confirmed connection${if (matches.size == 1) "" else "s"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textMuted
                        )
                    }
                }

                if (matches.size >= 2) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                text = "Search conversations...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textMuted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = null,
                                tint = palette.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Clear search",
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.brandPrimary,
                            unfocusedBorderColor = palette.border,
                            focusedContainerColor = palette.card,
                            unfocusedContainerColor = palette.card,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            cursorColor = palette.brandPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("matches_search_input")
                    )
                }
            }
        }

        // Confirmed Matches Story Carousel
        if (matchesState is MatchesUiState.Loaded && matches.isNotEmpty() && searchQuery.isBlank()) {
            Text(
                text = "Your Matches",
                color = palette.brandPrimary,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, top = 2.dp, bottom = 8.dp)
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(matches, key = { "avatar_${it.id}" }) { match ->
                    MatchCarouselAvatar(
                        match = match,
                        currentUserId = currentUserId,
                        viewerIsAdmin = isTrustedAdmin,
                        repository = repository,
                        onClick = { actionSheetMatch = match }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.8.dp)
        }

        // Loading / Error / Empty / Conversations List
        when (val state = matchesState) {
            is MatchesUiState.Loading -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    LoadingState(message = "Loading your matches...")
                }
            }

            is MatchesUiState.Error -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    ErrorState(
                        message = state.message,
                        onRetry = { refreshKey++ }
                    )
                }
            }

            is MatchesUiState.Loaded -> {
                if (matches.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyState(
                            title = "No connections yet",
                            description = "Explore profiles in Discover and accept incoming requests to see your mutual matches here.",
                            icon = {
                                Icon(
                                    imageVector = Icons.Outlined.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = palette.brandPrimary,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        )
                    }
                } else if (filteredMatches.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyState(
                            title = "No matching chats",
                            description = "Try searching with a different name, Member ID, or keyword."
                        )
                    }
                } else {
                    Text(
                        text = "Conversations",
                        color = palette.textSecondary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp)
                    )

                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredMatches, key = { it.id }) { match ->
                            MatchConversationRow(
                                match = match,
                                currentUserId = currentUserId,
                                viewerIsAdmin = isTrustedAdmin,
                                repository = repository,
                                onOpenChat = { openConversation(match) },
                                onStartAudioCall = { partnerUid, displayName ->
                                    onStartCall(partnerUid, displayName, false)
                                },
                                onStartVideoCall = { partnerUid, displayName ->
                                    onStartCall(partnerUid, displayName, true)
                                },
                                onOpenProfile = { partnerUid ->
                                    onNavigateToPublicProfile(partnerUid)
                                }
                            )
                        }
                        item { Spacer(modifier = Modifier.height(12.dp)) }
                    }
                }
            }
        }
    }

    val sheetMatch = actionSheetMatch
    if (sheetMatch != null) {
        MatchedProfileActionSheet(
            match = sheetMatch,
            currentUserId = currentUserId,
            viewerIsAdmin = isTrustedAdmin,
            repository = repository,
            onDismiss = { actionSheetMatch = null },
            onOpenChat = {
                actionSheetMatch = null
                openConversation(sheetMatch)
            },
            onStartAudioCall = { partnerUid, displayName ->
                actionSheetMatch = null
                onStartCall(partnerUid, displayName, false)
            },
            onStartVideoCall = { partnerUid, displayName ->
                actionSheetMatch = null
                onStartCall(partnerUid, displayName, true)
            },
            onOpenProfile = { partnerUid ->
                actionSheetMatch = null
                onNavigateToPublicProfile(partnerUid)
            }
        )
    }
}

@Composable
private fun MemberCircleAvatar(
    photoUrl: String,
    displayName: String,
    size: Dp,
    showOnlineDot: Boolean = false,
    withGradientBorder: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val palette = BondlyTheme.colors
    val baseModifier = Modifier
        .size(size)
        .let { if (onClick != null) it.clickable { onClick() } else it }

    Box(modifier = baseModifier) {
        val imageModifier = Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .let { if (withGradientBorder) it.border(2.2.dp, BondlyGradient, CircleShape) else it }

        val initialFallback: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.brandPrimarySoft),
                contentAlignment = Alignment.Center
            ) {
                val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                Text(
                    text = initial,
                    color = palette.brandPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.36f).sp
                )
            }
        }

        BondlyNetworkImage(
            model = photoUrl,
            contentDescription = displayName,
            tier = BondlyImageTier.AVATAR_SMALL,
            contentScale = ContentScale.Crop,
            fallbackContent = initialFallback,
            modifier = imageModifier
        )

        if (showOnlineDot) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(OnlineGreenBright)
                    .border(2.dp, palette.surface, CircleShape)
            )
        }
    }
}

@Composable
private fun MatchCarouselAvatar(
    match: Match,
    currentUserId: String,
    viewerIsAdmin: Boolean,
    repository: BondlyRepository,
    onClick: () -> Unit
) {
    val palette = BondlyTheme.colors
    val partnerUid = if (match.user1Id == currentUserId) match.user2Id else match.user1Id
    val fallbackName = if (match.user1Id == currentUserId) match.user2Name else match.user1Name
    val fallbackPhoto = if (match.user1Id == currentUserId) match.user2Photo else match.user1Photo
    val partnerProfile by repository.observePublicProfile(partnerUid).collectAsState(initial = null)

    val displayName = partnerProfile?.displayName?.ifBlank { fallbackName } ?: fallbackName
    val photoUrl = partnerProfile?.effectivePrimaryPhotoUrl?.ifBlank { fallbackPhoto } ?: fallbackPhoto
    val isOnline = partnerProfile?.isVisibleOnlineTo(viewerIsAdmin) == true

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(68.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(vertical = 2.dp)
            .testTag("match_avatar_${match.id}")
    ) {
        MemberCircleAvatar(
            photoUrl = photoUrl,
            displayName = displayName,
            size = 62.dp,
            showOnlineDot = isOnline,
            withGradientBorder = true
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = displayName.split(" ").firstOrNull() ?: displayName,
            color = palette.textPrimary,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MatchConversationRow(
    match: Match,
    currentUserId: String,
    viewerIsAdmin: Boolean,
    repository: BondlyRepository,
    onOpenChat: () -> Unit,
    onStartAudioCall: (partnerUid: String, displayName: String) -> Unit,
    onStartVideoCall: (partnerUid: String, displayName: String) -> Unit,
    onOpenProfile: (partnerUid: String) -> Unit
) {
    val palette = BondlyTheme.colors
    val partnerUid = match.partnerId(currentUserId)
    val fallbackName = match.partnerName(currentUserId)
    val fallbackPhoto = match.partnerPhoto(currentUserId)
    val fallbackMemberId = match.partnerMemberId(currentUserId)
    val partnerProfile by repository.observePublicProfile(partnerUid).collectAsState(initial = null)

    val displayName = partnerProfile?.displayName?.ifBlank { fallbackName }?.ifBlank { "Mini Match Member" } ?: fallbackName.ifBlank { "Mini Match Member" }
    val photoUrl = partnerProfile?.effectivePrimaryPhotoUrl?.ifBlank { fallbackPhoto } ?: fallbackPhoto
    val memberId = partnerProfile?.effectiveMemberId?.ifBlank { fallbackMemberId } ?: fallbackMemberId
    val partnerAge = partnerProfile?.age ?: 0
    val partnerCity = partnerProfile?.city?.trim().orEmpty()
    val isOnline = partnerProfile?.isVisibleOnlineTo(viewerIsAdmin) == true
    val unreadCount = match.unreadCountFor(currentUserId)
    val hasRealMsg = match.hasRealMessage()
    val isLastMine = match.lastMessageSenderId == currentUserId
    val previewText = when {
        !hasRealMsg -> "Tap to say hello"
        isLastMine -> "You: ${match.lastMessage}"
        else -> match.lastMessage
    }
    val timeLabel = remember(match.lastMessageTimestamp, match.createdAt) {
        AsiaKolkataTime.formatRelativeMessageTime(match.lastMessageTimestamp ?: match.createdAt)
    }

    val headerTitle = if (partnerAge >= 18) "$displayName, $partnerAge" else displayName
    val subtitleMeta = buildList {
        if (memberId.isNotBlank()) add(memberId)
        if (partnerCity.isNotBlank()) add(partnerCity)
    }.joinToString(" · ")

    Card(
        onClick = onOpenChat,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("match_row_${match.id}"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (unreadCount > 0) palette.cardElevated else palette.card
        ),
        border = BorderStroke(
            width = if (unreadCount > 0) 1.2.dp else 1.dp,
            color = if (unreadCount > 0) palette.brandPrimary.copy(alpha = 0.55f) else palette.border
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 1.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MemberCircleAvatar(
                    photoUrl = photoUrl,
                    displayName = displayName,
                    size = 56.dp,
                    showOnlineDot = isOnline,
                    withGradientBorder = unreadCount > 0,
                    onClick = { if (partnerUid.isNotBlank()) onOpenProfile(partnerUid) }
                )

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = headerTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary,
                            fontWeight = if (unreadCount > 0) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (timeLabel.isNotBlank()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = timeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (unreadCount > 0) palette.brandPrimary else palette.textMuted,
                                fontWeight = if (unreadCount > 0) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }

                    if (subtitleMeta.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = subtitleMeta,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = previewText,
                            color = when {
                                !hasRealMsg -> palette.brandPrimary
                                unreadCount > 0 -> palette.textPrimary
                                else -> palette.textMuted
                            },
                            fontWeight = if (unreadCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        if (unreadCount > 0) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                                    .clip(CircleShape)
                                    .background(palette.brandPrimary)
                                    .padding(horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                                    color = TextWhite,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = palette.border.copy(alpha = 0.55f), thickness = 0.6.dp)
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MatchQuickActionChip(
                    label = "Chat",
                    icon = Icons.Outlined.ChatBubbleOutline,
                    tint = palette.brandPrimary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("match_chat_action_${match.id}"),
                    onClick = onOpenChat
                )
                MatchQuickActionChip(
                    label = "Audio",
                    icon = Icons.Filled.Call,
                    tint = OnlineGreen,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("match_audio_call_action_${match.id}"),
                    onClick = { if (partnerUid.isNotBlank()) onStartAudioCall(partnerUid, displayName) }
                )
                MatchQuickActionChip(
                    label = "Video",
                    icon = Icons.Filled.Videocam,
                    tint = SuperLikeBlue,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("match_video_call_action_${match.id}"),
                    onClick = { if (partnerUid.isNotBlank()) onStartVideoCall(partnerUid, displayName) }
                )
                MatchQuickActionChip(
                    label = "Profile",
                    icon = Icons.Filled.Person,
                    tint = palette.textSecondary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("match_profile_action_${match.id}"),
                    onClick = { if (partnerUid.isNotBlank()) onOpenProfile(partnerUid) }
                )
            }
        }
    }
}

@Composable
private fun MatchQuickActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = BondlyTheme.colors
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 38.dp),
        shape = RoundedCornerShape(12.dp),
        color = palette.cardElevated.copy(alpha = 0.7f),
        border = BorderStroke(0.8.dp, palette.border.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MatchedProfileActionSheet(
    match: Match,
    currentUserId: String,
    viewerIsAdmin: Boolean,
    repository: BondlyRepository,
    onDismiss: () -> Unit,
    onOpenChat: () -> Unit,
    onStartAudioCall: (partnerUid: String, displayName: String) -> Unit,
    onStartVideoCall: (partnerUid: String, displayName: String) -> Unit,
    onOpenProfile: (partnerUid: String) -> Unit
) {
    val palette = BondlyTheme.colors
    val partnerUid = match.partnerId(currentUserId)
    val fallbackName = match.partnerName(currentUserId)
    val fallbackPhoto = match.partnerPhoto(currentUserId)
    val fallbackMemberId = match.partnerMemberId(currentUserId)
    val partnerProfile by repository.observePublicProfile(partnerUid).collectAsState(initial = null)

    val displayName = partnerProfile?.displayName?.ifBlank { fallbackName }?.ifBlank { "Mini Match Member" } ?: fallbackName.ifBlank { "Mini Match Member" }
    val photoUrl = partnerProfile?.effectivePrimaryPhotoUrl?.ifBlank { fallbackPhoto } ?: fallbackPhoto
    val memberId = partnerProfile?.effectiveMemberId?.ifBlank { fallbackMemberId } ?: fallbackMemberId
    val partnerAge = partnerProfile?.age ?: 0
    val partnerCity = partnerProfile?.city?.trim().orEmpty()
    val isOnline = partnerProfile?.isVisibleOnlineTo(viewerIsAdmin) == true

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        contentColor = palette.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            MemberCircleAvatar(
                photoUrl = photoUrl,
                displayName = displayName,
                size = 76.dp,
                showOnlineDot = isOnline,
                withGradientBorder = true
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = if (partnerAge >= 18) "$displayName, $partnerAge" else displayName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            val meta = buildList {
                if (memberId.isNotBlank()) add(memberId)
                if (partnerCity.isNotBlank()) add(partnerCity)
                if (isOnline) add("Online now")
            }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onOpenChat,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("sheet_open_chat_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.brandPrimary)
                ) {
                    Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Chat", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { if (partnerUid.isNotBlank()) onOpenProfile(partnerUid) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("sheet_view_profile_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, palette.border)
                ) {
                    Icon(Icons.Filled.Person, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("View Profile", fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { if (partnerUid.isNotBlank()) onStartAudioCall(partnerUid, displayName) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("sheet_audio_call_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, OnlineGreen.copy(alpha = 0.5f))
                ) {
                    Icon(Icons.Filled.Call, contentDescription = null, tint = OnlineGreen, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Audio Call", fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                }
                OutlinedButton(
                    onClick = { if (partnerUid.isNotBlank()) onStartVideoCall(partnerUid, displayName) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("sheet_video_call_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, SuperLikeBlue.copy(alpha = 0.5f))
                ) {
                    Icon(Icons.Filled.Videocam, contentDescription = null, tint = SuperLikeBlue, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Video Call", fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ActiveChatView(
    match: Match,
    partnerUid: String,
    partnerName: String,
    partnerPhoto: String,
    currentUserId: String,
    userLevel: Int,
    isAdmin: Boolean = false,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onStartCall: (Boolean) -> Unit,
    onViewProfile: () -> Unit,
    onInsufficientBcoin: (InsufficientBcoinPrompt) -> Unit = {},
    onAccountRequired: () -> Unit = {},
    isAccountComplete: Boolean = true
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var retryKey by remember(match.id) { mutableIntStateOf(0) }
    val messagesStateFlow = remember(match.id, retryKey) { repository.observeMessagesState(match.id) }
    val partnerProfileFlow = remember(partnerUid) { repository.observePublicProfile(partnerUid) }
    val dailyUsageFlow = remember(currentUserId) { repository.observeDailyUsage(currentUserId) }

    val messagesState by messagesStateFlow.collectAsState(initial = ChatMessagesState.Loading)
    val messages = (messagesState as? ChatMessagesState.Loaded)?.messages ?: emptyList()
    val partnerProfile by partnerProfileFlow.collectAsState(initial = null)
    val dailyUsage by dailyUsageFlow.collectAsState(
        initial = DailyUsageQuota(dateKey = AsiaKolkataTime.todayDateKey(), isUnlimited = isAdmin)
    )

    val resolvedPartnerName = partnerProfile?.displayName?.ifBlank { partnerName } ?: partnerName
    val resolvedPartnerPhoto = partnerProfile?.effectivePrimaryPhotoUrl?.ifBlank { partnerPhoto } ?: partnerPhoto
    val isPartnerOnline = partnerProfile?.isVisibleOnlineTo(isAdmin) == true

    var inputText by remember(match.id) { mutableStateOf("") }
    var pendingClientMessageId by remember(match.id) { mutableStateOf<String?>(null) }
    var isSending by remember(match.id) { mutableStateOf(false) }
    var warningMessage by remember(match.id) { mutableStateOf<String?>(null) }
    var activeSafetyWarning by remember(match.id) {
        mutableStateOf<Pair<ChatSafetyModerationEngine.ModerationDecision, Int>?>(null)
    }
    var fullScreenPhotoUrl by remember { mutableStateOf<String?>(null) }
    var messageForAction by remember { mutableStateOf<ChatMessage?>(null) }

    val quotaExhausted = !isAdmin && !dailyUsage.isUnlimited && dailyUsage.remainingMessages <= 0

    // Mark incoming unseen messages as seen in real time whenever visible
    val unseenPartnerMessageIds = remember(messages, currentUserId) {
        messages
            .filter { it.senderId != currentUserId && it.status != "seen" && it.id.isNotBlank() }
            .map { it.id }
    }
    LaunchedEffect(match.id, unseenPartnerMessageIds) {
        if (unseenPartnerMessageIds.isNotEmpty()) {
            repository.markMessagesAsSeen(match.id, unseenPartnerMessageIds)
        } else if (match.unreadCountFor(currentUserId) > 0) {
            repository.markAllMessagesAsSeen(match.id)
        }
    }

    // Auto-scroll to newest message
    val lastMessageId = messages.lastOrNull()?.id
    LaunchedEffect(messages.size, lastMessageId) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    if (fullScreenPhotoUrl != null) {
        FullScreenImageViewer(
            photoUrls = listOf(fullScreenPhotoUrl!!),
            onDismiss = { fullScreenPhotoUrl = null }
        )
    }

    // Category- & Severity-Specific Safety Warning Dialog
    activeSafetyWarning?.let { (decision, count) ->
        val warningBody = ChatSafetyModerationEngine.warningTextForDecision(decision, count)
        val isHigh = decision.severity == ChatSafetyModerationEngine.SeverityLevel.HIGH
        val warningTitle = decision.warningTitle.ifBlank { ChatSafetyModerationEngine.COMMUNITY_SAFETY_TITLE }
        AlertDialog(
            onDismissRequest = { activeSafetyWarning = null },
            containerColor = palette.card,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            icon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (isHigh) ErrorRed.copy(alpha = 0.16f) else palette.destructiveSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isHigh) Icons.Default.GppMaybe else Icons.Default.Warning,
                        contentDescription = null,
                        tint = ErrorRed,
                        modifier = Modifier.size(26.dp)
                    )
                }
            },
            title = {
                Text(
                    text = warningTitle,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    color = palette.textPrimary,
                    modifier = Modifier.testTag("contact_warning_title")
                )
            },
            text = {
                Text(
                    text = warningBody,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    modifier = Modifier.testTag("contact_warning_body")
                )
            },
            confirmButton = {
                Button(
                    onClick = { activeSafetyWarning = null },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isHigh) ErrorRed else palette.brandPrimary
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("contact_warning_acknowledge_button")
                ) {
                    Text("I Understand", color = TextWhite, fontWeight = FontWeight.SemiBold)
                }
            },
            modifier = Modifier.testTag("contact_warning_dialog")
        )
    }

    // Message Action Dialog (Delete for me / Delete for everyone)
    messageForAction?.let { targetMsg ->
        val isMine = targetMsg.senderId == currentUserId
        AlertDialog(
            onDismissRequest = { messageForAction = null },
            containerColor = palette.card,
            titleContentColor = palette.textPrimary,
            textContentColor = palette.textSecondary,
            title = { Text("Message Options", fontWeight = FontWeight.Bold) },
            text = { Text("Choose how you would like to remove this message.") },
            confirmButton = {
                if (isMine) {
                    TextButton(
                        onClick = {
                            val id = targetMsg.id
                            messageForAction = null
                            coroutineScope.launch {
                                val res = repository.deleteMessageForEveryone(match.id, id)
                                res.onFailure {
                                    Toast.makeText(context, it.localizedMessage ?: "Could not delete message", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    ) {
                        Text("Delete for Everyone", color = ErrorRed, fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { messageForAction = null }) {
                        Text("Cancel", color = palette.textMuted)
                    }
                    TextButton(
                        onClick = {
                            val id = targetMsg.id
                            messageForAction = null
                            coroutineScope.launch {
                                val res = repository.deleteMessageForMe(match.id, id)
                                res.onFailure {
                                    Toast.makeText(context, it.localizedMessage ?: "Could not remove message", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    ) {
                        Text("Delete for Me", color = palette.brandPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        MemberCircleAvatar(
                            photoUrl = resolvedPartnerPhoto,
                            displayName = resolvedPartnerName,
                            size = 40.dp,
                            showOnlineDot = isPartnerOnline,
                            onClick = {
                                if (resolvedPartnerPhoto.isNotBlank()) {
                                    fullScreenPhotoUrl = resolvedPartnerPhoto
                                }
                            }
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onViewProfile() }
                                .padding(vertical = 2.dp)
                        ) {
                            Text(
                                text = resolvedPartnerName,
                                color = palette.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isPartnerOnline) "Online now" else "Tap to view profile",
                                color = if (isPartnerOnline) OnlineGreen else palette.textMuted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("chat_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.textPrimary
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { onStartCall(true) }, modifier = Modifier.testTag("chat_video_call_button")) {
                        Icon(Icons.Default.Videocam, contentDescription = "Video Call", tint = palette.brandPrimary)
                    }
                    IconButton(onClick = { onStartCall(false) }, modifier = Modifier.testTag("chat_voice_call_button")) {
                        Icon(Icons.Default.Call, contentDescription = "Voice Call", tint = palette.brandPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = palette.surface)
            )
        },
        containerColor = palette.background
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
        ) {
            HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)

            // Safety & Contact sharing alert
            if (warningMessage != null) {
                Surface(
                    color = palette.destructiveSoft,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = warningMessage!!,
                            color = palette.textPrimary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { warningMessage = null }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss warning", tint = palette.textPrimary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Message List Area (Loading / Error / Empty / Loaded)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                when (val state = messagesState) {
                    is ChatMessagesState.Loading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            LoadingState(message = "Loading conversation...")
                        }
                    }
                    is ChatMessagesState.Error -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            ErrorState(
                                message = state.message,
                                onRetry = { retryKey++ }
                            )
                        }
                    }
                    is ChatMessagesState.Loaded -> {
                        if (state.messages.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(32.dp)
                                ) {
                                    MemberCircleAvatar(
                                        photoUrl = resolvedPartnerPhoto,
                                        displayName = resolvedPartnerName,
                                        size = 76.dp,
                                        showOnlineDot = isPartnerOnline,
                                        withGradientBorder = true,
                                        onClick = onViewProfile
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Text(
                                        text = "You're connected with $resolvedPartnerName",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.textPrimary,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "Send a warm greeting to start the conversation.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textMuted,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(vertical = 12.dp)
                            ) {
                                itemsIndexed(
                                    items = state.messages,
                                    key = { index, msg -> if (msg.id.isNotEmpty()) msg.id else "msg_${index}_${msg.localTimestamp}" }
                                ) { index, msg ->
                                    val msgMillis = ChatMessageParser.effectiveTimestampMillis(msg)
                                    val prevMillis = if (index > 0) ChatMessageParser.effectiveTimestampMillis(state.messages[index - 1]) else null
                                    val showDateHeader = prevMillis == null || !isSameCalendarDay(prevMillis, msgMillis)

                                    if (showDateHeader) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = palette.cardElevated,
                                                border = BorderStroke(0.5.dp, palette.border)
                                            ) {
                                                Text(
                                                    text = formatChatDateHeader(msgMillis),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.textMuted,
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }

                                    val isMine = msg.senderId == currentUserId
                                    val bubbleShape = RoundedCornerShape(
                                        topStart = 20.dp,
                                        topEnd = 20.dp,
                                        bottomStart = if (isMine) 20.dp else 6.dp,
                                        bottomEnd = if (isMine) 6.dp else 20.dp
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .widthIn(max = 290.dp)
                                                .clip(bubbleShape)
                                                .then(
                                                    if (isMine) {
                                                        Modifier.background(BondlyGradient)
                                                    } else {
                                                        Modifier
                                                            .background(palette.incomingBubble)
                                                            .border(1.dp, palette.incomingBubbleBorder, bubbleShape)
                                                    }
                                                )
                                                .combinedClickable(
                                                    onClick = {},
                                                    onLongClick = {
                                                        if (msg.id.isNotBlank()) {
                                                            messageForAction = msg
                                                        }
                                                    }
                                                )
                                        ) {
                                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                                if (msg.imageUrl.isNotBlank()) {
                                                    BondlyNetworkImage(
                                                        model = msg.imageUrl,
                                                        contentDescription = "Shared photo",
                                                        tier = BondlyImageTier.CARD_THUMB,
                                                        contentScale = ContentScale.Crop,
                                                        showRetryOnError = true,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .heightIn(max = 220.dp)
                                                            .clip(RoundedCornerShape(12.dp))
                                                            .clickable { fullScreenPhotoUrl = msg.imageUrl }
                                                    )
                                                    if (msg.text.isNotBlank()) {
                                                        Spacer(modifier = Modifier.height(6.dp))
                                                    }
                                                }
                                                if (msg.text.isNotBlank()) {
                                                    Text(
                                                        text = msg.text,
                                                        color = if (isMine) palette.outgoingBubbleText else palette.incomingBubbleText,
                                                        style = MaterialTheme.typography.bodyMedium
                                                    )
                                                }
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Row(
                                                    modifier = Modifier.align(Alignment.End),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(msgMillis))
                                                    Text(
                                                        text = time,
                                                        color = if (isMine) TextWhite.copy(alpha = 0.78f) else palette.textMuted,
                                                        fontSize = 10.sp
                                                    )
                                                    if (isMine) {
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Icon(
                                                            imageVector = when (msg.status) {
                                                                "seen", "delivered" -> Icons.Default.DoneAll
                                                                "sent" -> Icons.Default.Done
                                                                else -> Icons.Default.Schedule
                                                            },
                                                            contentDescription = msg.status,
                                                            tint = when (msg.status) {
                                                                "seen" -> Color(0xFF7BE8FF)
                                                                "delivered" -> TextWhite.copy(alpha = 0.92f)
                                                                else -> TextWhite.copy(alpha = 0.65f)
                                                            },
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Daily Message Quota Banner (server-enforced 20/day IST)
            Surface(
                color = if (quotaExhausted) palette.warningSoft else palette.cardElevated,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = when {
                                isAdmin || dailyUsage.isUnlimited -> "Unlimited messages (Admin)"
                                quotaExhausted -> "Daily limit reached (20/20). Resets at 12:00 AM IST."
                                else -> "Remaining messages today: ${dailyUsage.remainingMessages} / ${dailyUsage.dailyMessageLimit}"
                            },
                            color = when {
                                isAdmin || dailyUsage.isUnlimited -> OnlineGreen
                                quotaExhausted -> WarningOrange
                                dailyUsage.remainingMessages <= 5 -> WarningOrange
                                else -> palette.textMuted
                            },
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .testTag("chat_daily_quota_label")
                        )
                        if (!isAdmin && com.example.util.BcoinPolicy.activeConfig.messageDeductionsEnabled) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${com.example.util.BcoinPolicy.activeConfig.messageCost} Bcoin / msg",
                                color = BondlyGold,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.testTag("chat_bcoin_cost_label")
                            )
                        }
                    }
                }
            }

            // Message Input Bar — respects navigationBars and smoothly lifts with IME without double gap
            Surface(
                color = palette.surface,
                shadowElevation = if (palette.isDark) 0.dp else 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = {
                            inputText = it
                            if (it.isBlank()) pendingClientMessageId = null
                        },
                        enabled = !quotaExhausted && !isSending,
                        placeholder = {
                            Text(
                                text = if (quotaExhausted) "Daily limit reached (resets 12:00 AM IST)" else "Write a message...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textMuted
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_message_input"),
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = palette.brandPrimary,
                            unfocusedBorderColor = palette.border,
                            focusedContainerColor = palette.card,
                            unfocusedContainerColor = palette.card,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            cursorColor = palette.brandPrimary
                        ),
                        maxLines = 4
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    val canSend = !quotaExhausted && !isSending && inputText.isNotBlank()
                    IconButton(
                        enabled = canSend,
                        onClick = {
                            val toSend = inputText.trim()
                            if (toSend.isNotEmpty() && !isSending && !quotaExhausted) {
                                if (!isAccountComplete || currentUserId.isBlank()) {
                                    onAccountRequired()
                                    return@IconButton
                                }
                                if (!NetworkConnectivityManager.isConnected()) {
                                    Toast.makeText(
                                        context,
                                        "No internet connection. Please connect and try again.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    return@IconButton
                                }
                                val safetyDecision = ChatSafetyModerationEngine.evaluateMessage(toSend, isAdmin)
                                if (safetyDecision.isBlocked) {
                                    // Immediately warn the sender without delivering the message
                                    activeSafetyWarning = safetyDecision to 1
                                    warningMessage = null
                                    isSending = true
                                    coroutineScope.launch {
                                        val (count, _) = repository.reportChatSafetyViolation(
                                            matchId = match.id,
                                            recipientUidHint = partnerUid,
                                            decision = safetyDecision
                                        )
                                        if (activeSafetyWarning != null) {
                                            activeSafetyWarning = safetyDecision to count
                                        }
                                        isSending = false
                                    }
                                    return@IconButton
                                }
                                val clientMsgId = pendingClientMessageId ?: UUID.randomUUID().toString()
                                pendingClientMessageId = clientMsgId
                                warningMessage = null
                                isSending = true
                                coroutineScope.launch {
                                    val sendResult = repository.sendMessage(
                                        matchId = match.id,
                                        text = toSend,
                                        clientMessageId = clientMsgId
                                    )
                                    sendResult.onSuccess {
                                        inputText = ""
                                        pendingClientMessageId = null
                                    }.onFailure { err ->
                                        when (err) {
                                            is InsufficientBcoinException -> {
                                                onInsufficientBcoin(
                                                    InsufficientBcoinPrompt(
                                                        actionLabel = "send a message",
                                                        required = err.required,
                                                        available = err.available
                                                    )
                                                )
                                            }
                                            is ChatModerationBlockedException -> {
                                                activeSafetyWarning = err.decision to err.violationCount
                                            }
                                            is ContactProtectionBlockedException -> {
                                                val fallbackDecision = ChatSafetyModerationEngine.ModerationDecision(
                                                    isBlocked = true,
                                                    shouldReport = true,
                                                    category = ChatSafetyModerationEngine.ViolationCategory.PHONE_NUMBER,
                                                    severity = ChatSafetyModerationEngine.SeverityLevel.MEDIUM,
                                                    confidenceScore = err.detection.confidenceScore,
                                                    reasonCode = err.detection.reasonCode,
                                                    humanReason = err.detection.humanReason,
                                                    redactedPreview = err.detection.redactedPreview,
                                                    warningTitle = ContactProtectionDetector.WARNING_TITLE,
                                                    warningBody = ContactProtectionDetector.WARNING_BODY
                                                )
                                                activeSafetyWarning = fallbackDecision to err.violationCount
                                            }
                                            else -> {
                                                val msg = err.localizedMessage
                                                    ?: BondlyErrorClassifier.getUserFriendlyMessage(err)
                                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    }
                                    isSending = false
                                }
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (canSend) BondlyGradient else SolidColor(palette.border))
                            .testTag("chat_send_button")
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                color = TextWhite,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send message",
                                tint = if (canSend) TextWhite else palette.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun isSameCalendarDay(ts1: Long, ts2: Long): Boolean {
    val c1 = Calendar.getInstance().apply { timeInMillis = ts1 }
    val c2 = Calendar.getInstance().apply { timeInMillis = ts2 }
    return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
        c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
}

private fun formatChatDateHeader(timestampMillis: Long): String {
    val now = System.currentTimeMillis()
    if (isSameCalendarDay(now, timestampMillis)) return "Today"
    val yesterday = Calendar.getInstance().apply {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, -1)
    }.timeInMillis
    if (isSameCalendarDay(yesterday, timestampMillis)) return "Yesterday"
    return SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(timestampMillis))
}
