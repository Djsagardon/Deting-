package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.ChatMessage
import com.example.data.model.DailyUsageQuota
import com.example.data.model.Match
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.ui.theme.*
import com.example.util.AsiaKolkataTime
import com.example.util.ContactSharingFilter
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatchesAndChatScreen(
    currentUserId: String,
    currentUserProfile: UserProfile,
    repository: BondlyRepository,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit,
    onNavigateToPublicProfile: (String) -> Unit,
    initialPartnerUid: String? = null,
    onClearInitialPartner: () -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val matchesFlow = remember(currentUserId) { repository.observeMatches() }
    val matches by matchesFlow.collectAsState(initial = emptyList())
    var selectedMatch by remember { mutableStateOf<Match?>(null) }
    var isTrustedAdmin by remember { mutableStateOf(false) }

    LaunchedEffect(currentUserId) {
        isTrustedAdmin = repository.checkIsAdmin(currentUserId)
    }

    LaunchedEffect(initialPartnerUid, matches) {
        if (!initialPartnerUid.isNullOrEmpty()) {
            val existing = matches.find { it.user1Id == initialPartnerUid || it.user2Id == initialPartnerUid }
            if (existing != null) {
                selectedMatch = existing
                onClearInitialPartner()
            } else if (isTrustedAdmin) {
                coroutineScope.launch {
                    val res = repository.getOrCreateAdminMatch(initialPartnerUid)
                    res.onSuccess { m ->
                        selectedMatch = m
                        onClearInitialPartner()
                    }
                }
            }
        }
    }

    BackHandler(enabled = selectedMatch != null) {
        selectedMatch = null
    }

    // If a chat is open, render ActiveChatView
    val activeMatch = selectedMatch
    if (activeMatch != null) {
        val liveMatch = matches.find { it.id == activeMatch.id } ?: activeMatch
        val partnerUid = if (liveMatch.user1Id == currentUserId) liveMatch.user2Id else liveMatch.user1Id
        val partnerName = if (liveMatch.user1Id == currentUserId) liveMatch.user2Name else liveMatch.user1Name
        val partnerPhoto = if (liveMatch.user1Id == currentUserId) liveMatch.user2Photo else liveMatch.user1Photo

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
            onViewProfile = { onNavigateToPublicProfile(partnerUid) }
        )
        return
    }

    // MAIN CONVERSATIONS LIST
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CharcoalDark)
    ) {
        // Top Header
        Surface(
            color = CharcoalSurface,
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Matches & Chats",
                    style = MaterialTheme.typography.titleLarge,
                    color = TextWhite,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // CONFIRMED MATCHES CAROUSEL
        if (matches.isNotEmpty()) {
            Text(
                text = "New Connections",
                color = BondlyPink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp)
            )

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(matches, key = { "avatar_${it.id}" }) { match ->
                    MatchCarouselAvatar(
                        match = match,
                        currentUserId = currentUserId,
                        viewerIsAdmin = isTrustedAdmin,
                        repository = repository,
                        onClick = { selectedMatch = match }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = CharcoalBorder, thickness = 0.5.dp)
        }

        // ALL CONFIRMED MATCHES LIST
        if (matches.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(32.dp)
                ) {
                    Icon(
                        Icons.Outlined.ChatBubbleOutline,
                        contentDescription = null,
                        tint = TextMuted,
                        modifier = Modifier.size(54.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "No connections yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextWhite,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Explore profiles in Discover and send match requests to start real conversations!",
                        color = TextMuted,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            Text(
                text = "All Confirmed Matches",
                color = TextLightGrey,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 6.dp)
            )

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(matches, key = { it.id }) { match ->
                    MatchConversationRow(
                        match = match,
                        currentUserId = currentUserId,
                        viewerIsAdmin = isTrustedAdmin,
                        repository = repository,
                        onClick = { selectedMatch = match }
                    )
                }
            }
        }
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
    val baseModifier = Modifier
        .size(size)
        .let { if (onClick != null) it.clickable { onClick() } else it }

    Box(modifier = baseModifier) {
        val imageModifier = Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .let { if (withGradientBorder) it.border(2.dp, BondlyGradient, CircleShape) else it }

        if (photoUrl.isNotBlank()) {
            AsyncImage(
                model = photoUrl,
                contentDescription = displayName,
                contentScale = ContentScale.Crop,
                modifier = imageModifier
            )
        } else {
            Box(
                modifier = imageModifier.background(CharcoalCardElevated),
                contentAlignment = Alignment.Center
            ) {
                val initial = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
                Text(
                    text = initial,
                    color = BondlyPink,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.36f).sp
                )
            }
        }

        if (showOnlineDot) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(OnlineGreen)
                    .border(2.dp, CharcoalDark, CircleShape)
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
    val partnerUid = if (match.user1Id == currentUserId) match.user2Id else match.user1Id
    val fallbackName = if (match.user1Id == currentUserId) match.user2Name else match.user1Name
    val fallbackPhoto = if (match.user1Id == currentUserId) match.user2Photo else match.user1Photo
    val partnerProfile by repository.observePublicProfile(partnerUid).collectAsState(initial = null)

    val displayName = partnerProfile?.displayName?.ifBlank { fallbackName } ?: fallbackName
    val photoUrl = partnerProfile?.profilePhotoUrls?.firstOrNull()?.ifBlank { fallbackPhoto } ?: fallbackPhoto
    val isOnline = partnerProfile?.isVisibleOnlineTo(viewerIsAdmin) == true

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable { onClick() }
            .testTag("match_avatar_${match.id}")
    ) {
        MemberCircleAvatar(
            photoUrl = photoUrl,
            displayName = displayName,
            size = 62.dp,
            showOnlineDot = isOnline,
            withGradientBorder = true
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = displayName.split(" ").firstOrNull() ?: displayName,
            color = TextLightGrey,
            fontSize = 11.sp,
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
    onClick: () -> Unit
) {
    val partnerUid = if (match.user1Id == currentUserId) match.user2Id else match.user1Id
    val fallbackName = if (match.user1Id == currentUserId) match.user2Name else match.user1Name
    val fallbackPhoto = if (match.user1Id == currentUserId) match.user2Photo else match.user1Photo
    val partnerProfile by repository.observePublicProfile(partnerUid).collectAsState(initial = null)

    val displayName = partnerProfile?.displayName?.ifBlank { fallbackName } ?: fallbackName
    val photoUrl = partnerProfile?.profilePhotoUrls?.firstOrNull()?.ifBlank { fallbackPhoto } ?: fallbackPhoto
    val isOnline = partnerProfile?.isVisibleOnlineTo(viewerIsAdmin) == true
    val unreadCount = match.unreadCountFor(currentUserId)
    val hasRealMsg = match.hasRealMessage()
    val previewText = if (hasRealMsg) match.lastMessage else "Start a conversation"
    val timeLabel = remember(match.lastMessageTimestamp, match.createdAt) {
        AsiaKolkataTime.formatRelativeMessageTime(match.lastMessageTimestamp ?: match.createdAt)
    }

    Surface(
        color = CharcoalSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("match_row_${match.id}"),
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(
            width = if (unreadCount > 0) 1.dp else 0.5.dp,
            color = if (unreadCount > 0) BondlyPink.copy(alpha = 0.6f) else CharcoalBorder
        )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MemberCircleAvatar(
                photoUrl = photoUrl,
                displayName = displayName,
                size = 52.dp,
                showOnlineDot = isOnline,
                withGradientBorder = false
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextWhite,
                        fontWeight = if (unreadCount > 0) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (timeLabel.isNotBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = timeLabel,
                            fontSize = 11.sp,
                            color = if (unreadCount > 0) BondlyPink else TextMuted,
                            fontWeight = if (unreadCount > 0) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = previewText,
                        color = when {
                            !hasRealMsg -> BondlyPink
                            unreadCount > 0 -> TextWhite
                            else -> TextLightGrey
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
                                .background(BondlyPink)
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    onViewProfile: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val messagesFlow = remember(match.id) { repository.observeMessages(match.id) }
    val partnerProfileFlow = remember(partnerUid) { repository.observePublicProfile(partnerUid) }
    val dailyUsageFlow = remember(currentUserId) { repository.observeDailyUsage(currentUserId) }

    val messages by messagesFlow.collectAsState(initial = emptyList())
    val partnerProfile by partnerProfileFlow.collectAsState(initial = null)
    val dailyUsage by dailyUsageFlow.collectAsState(
        initial = DailyUsageQuota(dateKey = AsiaKolkataTime.todayDateKey(), isUnlimited = isAdmin)
    )

    val resolvedPartnerName = partnerProfile?.displayName?.ifBlank { partnerName } ?: partnerName
    val resolvedPartnerPhoto = partnerProfile?.profilePhotoUrls?.firstOrNull()?.ifBlank { partnerPhoto } ?: partnerPhoto
    val isPartnerOnline = partnerProfile?.isVisibleOnlineTo(isAdmin) == true

    var inputText by remember { mutableStateOf("") }
    var isSending by remember { mutableStateOf(false) }
    var warningMessage by remember { mutableStateOf<String?>(null) }
    var showFullPhoto by remember { mutableStateOf(false) }

    val quotaExhausted = !isAdmin && !dailyUsage.isUnlimited && dailyUsage.remainingMessages <= 0

    // Auto mark all incoming messages as seen when reading
    LaunchedEffect(match.id, messages.size) {
        repository.markAllMessagesAsSeen(match.id)
    }

    // Auto-scroll to bottom on new message
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    if (showFullPhoto && resolvedPartnerPhoto.isNotBlank()) {
        com.example.ui.components.FullScreenImageViewer(
            photoUrls = listOf(resolvedPartnerPhoto),
            onDismiss = { showFullPhoto = false }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MemberCircleAvatar(
                            photoUrl = resolvedPartnerPhoto,
                            displayName = resolvedPartnerName,
                            size = 40.dp,
                            showOnlineDot = isPartnerOnline,
                            onClick = {
                                if (resolvedPartnerPhoto.isNotBlank()) {
                                    showFullPhoto = true
                                }
                            }
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.clickable { onViewProfile() }) {
                            Text(
                                text = resolvedPartnerName,
                                color = TextWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isPartnerOnline) "Online" else "Offline",
                                color = if (isPartnerOnline) OnlineGreen else TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextWhite)
                    }
                },
                actions = {
                    IconButton(onClick = { onStartCall(true) }) {
                        Icon(Icons.Default.Videocam, contentDescription = "Video Call", tint = BondlyPink)
                    }
                    IconButton(onClick = { onStartCall(false) }) {
                        Icon(Icons.Default.Call, contentDescription = "Voice Call", tint = BondlyPink)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = CharcoalSurface)
            )
        },
        containerColor = CharcoalDark
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
        ) {
            // Safety & Contact sharing alert
            if (warningMessage != null) {
                Surface(
                    color = ErrorRed.copy(alpha = 0.15f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(warningMessage!!, color = TextWhite, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = { warningMessage = null }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = TextWhite, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Message List - Chronological, newest at the bottom
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                itemsIndexed(
                    items = messages,
                    key = { index, msg -> if (msg.id.isNotEmpty()) msg.id else "msg_${index}_${msg.localTimestamp}" }
                ) { _, msg ->
                    val isMine = msg.senderId == currentUserId
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start
                    ) {
                        Surface(
                            shape = RoundedCornerShape(
                                topStart = 18.dp,
                                topEnd = 18.dp,
                                bottomStart = if (isMine) 18.dp else 4.dp,
                                bottomEnd = if (isMine) 4.dp else 18.dp
                            ),
                            color = if (isMine) BondlyPink else CharcoalCard,
                            border = if (isMine) null else androidx.compose.foundation.BorderStroke(1.dp, CharcoalBorder),
                            modifier = Modifier.widthIn(max = 280.dp)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text(
                                    text = msg.text,
                                    color = TextWhite,
                                    fontSize = 14.sp
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.align(Alignment.End),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(msg.localTimestamp))
                                    Text(
                                        text = time,
                                        color = if (isMine) TextWhite.copy(alpha = 0.7f) else TextMuted,
                                        fontSize = 10.sp
                                    )
                                    if (isMine) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = when (msg.status) {
                                                "seen" -> Icons.Default.DoneAll
                                                "delivered" -> Icons.Default.DoneAll
                                                "sent" -> Icons.Default.Done
                                                else -> Icons.Default.Schedule
                                            },
                                            contentDescription = msg.status,
                                            tint = if (msg.status == "seen") SuperLikeBlue
                                            else if (msg.status == "delivered") TextWhite.copy(alpha = 0.9f)
                                            else TextWhite.copy(alpha = 0.6f),
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Daily Message Quota Banner (server-enforced 20/day IST)
            Surface(
                color = if (quotaExhausted) WarningOrange.copy(alpha = 0.14f) else CharcoalCard,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when {
                            isAdmin || dailyUsage.isUnlimited -> "Unlimited messages (Admin)"
                            quotaExhausted -> "Daily message limit reached (20/20). Resets at 12:00 AM IST."
                            else -> "Remaining messages today: ${dailyUsage.remainingMessages} / ${dailyUsage.dailyMessageLimit}"
                        },
                        color = when {
                            isAdmin || dailyUsage.isUnlimited -> OnlineGreen
                            quotaExhausted -> WarningOrange
                            dailyUsage.remainingMessages <= 5 -> WarningOrange
                            else -> TextMuted
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.testTag("chat_daily_quota_label")
                    )
                }
            }

            // Input Bar
            Surface(
                color = CharcoalSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        enabled = !quotaExhausted && !isSending,
                        placeholder = {
                            Text(
                                text = if (quotaExhausted) "Daily limit reached (resets 12:00 AM IST)" else "Write a message...",
                                color = TextMuted
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_message_input"),
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = BondlyPink,
                            unfocusedBorderColor = CharcoalBorder,
                            focusedTextColor = TextWhite,
                            unfocusedTextColor = TextWhite,
                            cursorColor = BondlyPink
                        ),
                        maxLines = 3
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    IconButton(
                        enabled = !quotaExhausted && !isSending && inputText.isNotBlank(),
                        onClick = {
                            if (inputText.isNotBlank() && !isSending && !quotaExhausted) {
                                if (!com.example.util.NetworkConnectivityManager.isConnected()) {
                                    Toast.makeText(context, "No internet connection. Please connect to the internet and try again.", Toast.LENGTH_SHORT).show()
                                    return@IconButton
                                }
                                val check = ContactSharingFilter.checkMessage(inputText, userLevel, isAdmin)
                                if (check.isRestricted) {
                                    warningMessage = check.reason
                                    return@IconButton
                                }
                                val toSend = inputText.trim()
                                inputText = ""
                                warningMessage = null
                                isSending = true
                                coroutineScope.launch {
                                    val sendResult = repository.sendMessage(match.id, toSend)
                                    sendResult.onFailure { err ->
                                        inputText = toSend
                                        val msg = err.localizedMessage
                                            ?: com.example.util.BondlyErrorClassifier.getUserFriendlyMessage(err)
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                    isSending = false
                                }
                            }
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (!quotaExhausted && inputText.isNotBlank()) BondlyGradient else androidx.compose.ui.graphics.SolidColor(CharcoalBorder))
                            .testTag("chat_send_button")
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                color = TextWhite,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = TextWhite, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}
