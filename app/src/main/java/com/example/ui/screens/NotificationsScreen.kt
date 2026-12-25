package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.data.model.NotificationItem
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyNetworkImage
import com.example.ui.components.EmptyState
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.*
import com.example.util.BondlyImageTier
import com.example.util.NotificationExpirationPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NotificationsScreen(
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onNavigateToMatches: () -> Unit,
    onNavigateToProfile: (String) -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val notificationsFlow = remember(currentUserId) { repository.observeNotifications() }
    val pendingRequestsFlow = remember(currentUserId) { repository.observePendingIncomingMatchRequests(currentUserId) }
    val notifications by notificationsFlow.collectAsState(initial = emptyList())
    val pendingRequests by pendingRequestsFlow.collectAsState(initial = emptyList())
    var selectedAnnouncement by remember { mutableStateOf<NotificationItem?>(null) }
    var processingKey by remember { mutableStateOf<String?>(null) }
    var localActionStates by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            nowMillis = System.currentTimeMillis()
        }
    }

    val activeNotifications = remember(notifications, nowMillis) {
        NotificationExpirationPolicy.filterActive(notifications, nowMillis)
    }

    val uniquePendingRequests = remember(pendingRequests) {
        pendingRequests.distinctBy { it.senderId.ifBlank { it.id } }
    }

    val pendingRequestIdsBySender = remember(uniquePendingRequests) {
        uniquePendingRequests.associate { it.senderId to it.id }
    }

    val pendingSenderIds = remember(uniquePendingRequests) {
        uniquePendingRequests.mapNotNull { it.senderId.takeIf { id -> id.isNotBlank() } }.toSet()
    }

    val pendingNotificationItems = remember(uniquePendingRequests, activeNotifications) {
        uniquePendingRequests.map { req ->
            val matchingNotif = activeNotifications.firstOrNull {
                it.type == "match_request" && it.targetId.isNotBlank() && it.targetId == req.senderId
            }
            val displayName = req.senderName.ifBlank { matchingNotif?.senderName.orEmpty() }.ifBlank { "Someone" }
            NotificationItem(
                id = matchingNotif?.id.orEmpty(),
                userId = currentUserId,
                title = "New Match Request",
                message = "$displayName sent you a match request.",
                type = "match_request",
                targetId = req.senderId,
                senderName = displayName,
                senderPhotoUrl = req.senderPhotoUrl.ifBlank { matchingNotif?.senderPhotoUrl.orEmpty() },
                read = false,
                delivered = true,
                deliveryStatus = "delivered",
                actionStatus = "pending",
                createdAt = req.createdAt ?: matchingNotif?.createdAt
            )
        }
    }

    val historyNotifications = remember(activeNotifications, pendingSenderIds) {
        activeNotifications.filterNot { item ->
            item.type == "match_request" && item.targetId in pendingSenderIds &&
                (item.actionStatus.isBlank() || item.actionStatus == "pending")
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.background)
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Alerts & Activity",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = if (pendingNotificationItems.isNotEmpty()) {
                            "${pendingNotificationItems.size} pending request${if (pendingNotificationItems.size == 1) "" else "s"}"
                        } else {
                            "Match requests, messages & updates"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted
                    )
                }
            }

            if (pendingNotificationItems.isEmpty() && historyNotifications.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    EmptyState(
                        title = "All Caught Up",
                        description = "You'll see new likes, match requests, message alerts, and community announcements here.",
                        icon = {
                            Icon(
                                imageVector = Icons.Filled.NotificationsNone,
                                contentDescription = null,
                                tint = palette.brandPrimary,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                if (pendingNotificationItems.isNotEmpty()) {
                    item(key = "header_pending_requests") {
                        Text(
                            text = "PENDING MATCH REQUESTS (${pendingNotificationItems.size})",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = palette.brandPrimary,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)
                        )
                    }

                    itemsIndexed(
                        items = pendingNotificationItems,
                        key = { index, item -> "pending_req_${index}_${item.targetId.ifBlank { item.id }}" }
                    ) { _, item ->
                        val itemKey = item.id.ifBlank { "req_${item.targetId}" }
                        val effectiveActionStatus = localActionStates[itemKey] ?: "pending"
                        NotificationCard(
                            item = item,
                            effectiveActionStatus = effectiveActionStatus,
                            isProcessing = processingKey == itemKey,
                            onClick = {
                                if (item.id.isNotBlank()) {
                                    coroutineScope.launch { repository.markNotificationAsRead(item.id) }
                                }
                                if (item.targetId.isNotEmpty()) {
                                    onNavigateToProfile(item.targetId)
                                }
                            },
                            onAcceptMatch = {
                                if (processingKey != null || item.targetId.isBlank()) return@NotificationCard
                                processingKey = itemKey
                                val reqDocId = pendingRequestIdsBySender[item.targetId].orEmpty()
                                coroutineScope.launch {
                                    val result = repository.acceptMatchRequest(
                                        senderUid = item.targetId,
                                        notificationId = item.id,
                                        requestId = reqDocId
                                    )
                                    result.onSuccess {
                                        localActionStates = localActionStates + (itemKey to "accepted")
                                        Toast.makeText(context, "Matched with ${item.senderName}!", Toast.LENGTH_SHORT).show()
                                        onNavigateToMatches()
                                    }.onFailure {
                                        Toast.makeText(context, "Could not accept match: ${it.localizedMessage}", Toast.LENGTH_SHORT).show()
                                    }
                                    processingKey = null
                                }
                            },
                            onRejectMatch = {
                                if (processingKey != null || item.targetId.isBlank()) return@NotificationCard
                                processingKey = itemKey
                                val reqDocId = pendingRequestIdsBySender[item.targetId].orEmpty()
                                coroutineScope.launch {
                                    val result = repository.rejectMatchRequest(
                                        senderUid = item.targetId,
                                        notificationId = item.id,
                                        requestId = reqDocId
                                    )
                                    result.onSuccess {
                                        localActionStates = localActionStates + (itemKey to "rejected")
                                        Toast.makeText(context, "Match request declined.", Toast.LENGTH_SHORT).show()
                                    }.onFailure {
                                        Toast.makeText(context, "Could not decline request: ${it.localizedMessage}", Toast.LENGTH_SHORT).show()
                                    }
                                    processingKey = null
                                }
                            }
                        )
                    }
                }

                if (historyNotifications.isNotEmpty()) {
                    if (pendingNotificationItems.isNotEmpty()) {
                        item(key = "header_recent_activity") {
                            Text(
                                text = "RECENT ACTIVITY",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = palette.textMuted,
                                modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp)
                            )
                        }
                    }

                    itemsIndexed(
                        items = historyNotifications,
                        key = { index, item -> "hist_${index}_${item.id.ifBlank { "noid" }}" }
                    ) { _, item ->
                        val itemKey = item.id.ifBlank { "hist_${item.targetId}" }
                        val resolvedStatus = when {
                            localActionStates[itemKey] != null -> localActionStates[itemKey]!!
                            item.actionStatus.isNotBlank() -> item.actionStatus
                            item.type == "match_request" && item.targetId !in pendingSenderIds -> "resolved"
                            else -> ""
                        }
                        NotificationCard(
                            item = item,
                            effectiveActionStatus = resolvedStatus,
                            isProcessing = processingKey == itemKey,
                            onClick = {
                                if (item.id.isNotBlank()) {
                                    coroutineScope.launch { repository.markNotificationAsRead(item.id) }
                                }
                                when (item.type) {
                                    "match_request" -> {
                                        if (item.targetId.isNotEmpty()) {
                                            onNavigateToProfile(item.targetId)
                                        }
                                    }
                                    "match", "match_accepted", "chat", "message", "call", "voice_call", "video_call", "missed_call" -> {
                                        onNavigateToMatches()
                                    }
                                    "admin_announcement" -> {
                                        selectedAnnouncement = item
                                    }
                                    else -> Unit
                                }
                            },
                            onAcceptMatch = {
                                if (processingKey != null || item.targetId.isBlank()) return@NotificationCard
                                processingKey = itemKey
                                val reqDocId = pendingRequestIdsBySender[item.targetId].orEmpty()
                                coroutineScope.launch {
                                    val result = repository.acceptMatchRequest(
                                        senderUid = item.targetId,
                                        notificationId = item.id,
                                        requestId = reqDocId
                                    )
                                    result.onSuccess {
                                        localActionStates = localActionStates + (itemKey to "accepted")
                                        Toast.makeText(context, "Matched with ${item.senderName}!", Toast.LENGTH_SHORT).show()
                                        onNavigateToMatches()
                                    }.onFailure {
                                        Toast.makeText(context, "Could not accept match: ${it.localizedMessage}", Toast.LENGTH_SHORT).show()
                                    }
                                    processingKey = null
                                }
                            },
                            onRejectMatch = {
                                if (processingKey != null || item.targetId.isBlank()) return@NotificationCard
                                processingKey = itemKey
                                val reqDocId = pendingRequestIdsBySender[item.targetId].orEmpty()
                                coroutineScope.launch {
                                    val result = repository.rejectMatchRequest(
                                        senderUid = item.targetId,
                                        notificationId = item.id,
                                        requestId = reqDocId
                                    )
                                    result.onSuccess {
                                        localActionStates = localActionStates + (itemKey to "rejected")
                                        Toast.makeText(context, "Match request declined.", Toast.LENGTH_SHORT).show()
                                    }.onFailure {
                                        Toast.makeText(context, "Could not decline request: ${it.localizedMessage}", Toast.LENGTH_SHORT).show()
                                    }
                                    processingKey = null
                                }
                            }
                        )
                    }
                }
                }
            }
        }
        }

        // Announcement Dialog
        val announcement = selectedAnnouncement
        if (announcement != null) {
            Dialog(onDismissRequest = { selectedAnnouncement = null }) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.2.dp, BondlyGold)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(BondlyGold.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Campaign,
                                contentDescription = null,
                                tint = BondlyGold,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = announcement.title.ifBlank { "Official Mini Match Announcement" },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = announcement.body.ifBlank { "No additional details provided." },
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        PrimaryButton(
                            text = "Acknowledge",
                            onClick = { selectedAnnouncement = null },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationCard(
    item: NotificationItem,
    effectiveActionStatus: String,
    isProcessing: Boolean,
    onClick: () -> Unit,
    onAcceptMatch: () -> Unit,
    onRejectMatch: () -> Unit
) {
    val palette = BondlyTheme.colors
    val (icon, iconColor) = when (item.type) {
        "welcome" -> Icons.Filled.AutoAwesome to palette.brandPrimary
        "call", "voice_call", "video_call" -> Icons.Filled.Call to SuperLikeBlue
        "missed_call" -> Icons.Filled.PhoneMissed to ErrorRed
        "admin_announcement" -> Icons.Filled.Campaign to BondlyGold
        "match_accepted", "match" -> Icons.Filled.Celebration to palette.brandPrimary
        "match_rejected" -> Icons.Filled.Cancel to WarningOrange
        "match_request" -> Icons.Filled.Favorite to palette.brandPrimary
        "chat", "message" -> Icons.AutoMirrored.Filled.Chat to OnlineGreen
        "safety" -> Icons.Filled.Security to WarningOrange
        else -> Icons.Filled.Notifications to palette.brandPrimary
    }

    val timeString = remember(item.timestamp) {
        try {
            val date = item.timestamp?.toDate() ?: Date()
            SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(date)
        } catch (_: Exception) {
            "Recent"
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (!item.isRead) palette.cardElevated else palette.card
        ),
        border = BorderStroke(
            width = if (!item.isRead) 1.2.dp else 1.dp,
            color = if (!item.isRead) {
                if (item.type == "admin_announcement") BondlyGold else palette.brandPrimary.copy(alpha = 0.65f)
            } else palette.border
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BondlyNetworkImage(
                    model = item.senderPhotoUrl,
                    contentDescription = item.senderName,
                    tier = BondlyImageTier.AVATAR_SMALL,
                    contentScale = ContentScale.Crop,
                    fallbackContent = {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(iconColor.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = iconColor,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .then(
                            if (item.senderPhotoUrl.isNotEmpty()) Modifier.border(1.5.dp, palette.brandPrimary, CircleShape)
                            else Modifier
                        )
                )

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.title.ifBlank { "Mini Match Notification" },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = if (!item.isRead) FontWeight.Bold else FontWeight.SemiBold,
                            color = if (item.type == "admin_announcement") BondlyGold else palette.textPrimary
                        )

                        if (!item.isRead) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(if (item.type == "admin_announcement") BondlyGold else palette.brandPrimary)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = item.body.ifBlank { "Tap to view details." },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = timeString,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted
                    )
                }
            }

            if (item.type == "match_request") {
                Spacer(modifier = Modifier.height(12.dp))
                when (effectiveActionStatus) {
                    "accepted" -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.successSoft,
                            border = BorderStroke(1.dp, OnlineGreen.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = OnlineGreen, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Match Accepted", color = OnlineGreen, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    "rejected" -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.cardElevated,
                            border = BorderStroke(1.dp, palette.border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.Cancel, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Request Declined", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    "resolved" -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.cardElevated,
                            border = BorderStroke(1.dp, palette.border)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Filled.CheckCircleOutline, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Responded", color = palette.textMuted, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            OutlinedButton(
                                onClick = onRejectMatch,
                                enabled = !isProcessing,
                                shape = RoundedCornerShape(20.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = palette.textSecondary),
                                border = BorderStroke(1.dp, palette.border),
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .testTag("reject_match_request_button"),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                            ) {
                                Text("Reject", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Button(
                                onClick = onAcceptMatch,
                                enabled = !isProcessing,
                                shape = RoundedCornerShape(20.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = palette.brandPrimary),
                                modifier = Modifier
                                    .heightIn(min = 44.dp)
                                    .testTag("accept_match_request_button"),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                            ) {
                                if (isProcessing) {
                                    CircularProgressIndicator(
                                        color = TextWhite,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Filled.Favorite, contentDescription = null, tint = TextWhite, modifier = Modifier.size(15.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Accept", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = TextWhite)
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
