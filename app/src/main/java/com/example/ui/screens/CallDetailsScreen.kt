package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.CallSession
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyNetworkImage
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.components.PrimaryButton
import com.example.ui.theme.*
import com.example.util.BondlyImageTier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallDetailsScreen(
    callId: String,
    currentUserId: String,
    isCurrentAdmin: Boolean,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit
) {
    val palette = BondlyTheme.colors
    var isLoading by remember(callId) { mutableStateOf(true) }
    var callSession by remember(callId) { mutableStateOf<CallSession?>(null) }
    var errorMessage by remember(callId) { mutableStateOf<String?>(null) }

    LaunchedEffect(callId, currentUserId, isCurrentAdmin) {
        isLoading = true
        errorMessage = null
        try {
            if (callId.isBlank()) {
                errorMessage = "Call details are unavailable."
                callSession = null
            } else {
                val session = repository.getCallSession(callId)
                if (session == null) {
                    errorMessage = "This call record could not be found or may have been removed."
                    callSession = null
                } else {
                    val isParticipant = session.callerUid == currentUserId || session.receiverUid == currentUserId
                    if (!isParticipant && !isCurrentAdmin) {
                        errorMessage = "You do not have permission to view this call record."
                        callSession = null
                    } else {
                        callSession = session
                    }
                }
            }
        } catch (e: Exception) {
            errorMessage = e.localizedMessage ?: "Unable to load call details right now."
            callSession = null
        } finally {
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Call Details",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("call_details_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.textPrimary
                        )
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
            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = palette.brandPrimary, strokeWidth = 3.dp)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Loading call details...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textMuted
                            )
                        }
                    }
                }

                errorMessage != null || callSession == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Card(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.card),
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(CircleShape)
                                        .background(palette.brandPrimarySoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CallEnd,
                                        contentDescription = null,
                                        tint = ErrorRed,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Text(
                                    text = "Call Unavailable",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = errorMessage ?: "This call record could not be found.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textMuted,
                                    textAlign = TextAlign.Center
                                )
                                PrimaryButton(
                                    text = "Go Back",
                                    onClick = onBack,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("call_details_error_back_button")
                                )
                            }
                        }
                    }
                }

                else -> {
                    val call = callSession!!
                    val isOutgoing = call.callerUid == currentUserId
                    val partnerUid = if (isOutgoing) call.receiverUid else call.callerUid
                    val partnerName = (if (isOutgoing) call.receiverName else call.callerName).ifBlank { "Mini Match Member" }
                    val partnerPhoto = if (isOutgoing) call.receiverPhotoUrl else call.callerPhotoUrl
                    val isVideo = call.callType.equals("video", ignoreCase = true)

                    val (statusLabel, statusColor) = when (call.status.lowercase(Locale.ROOT)) {
                        "missed" -> "Missed Call" to ErrorRed
                        "rejected", "declined" -> "Declined" to ErrorRed
                        "busy" -> "Busy" to BondlyGold
                        "timeout", "no_answer" -> "No Answer" to BondlyGold
                        "failed" -> "Call Failed" to ErrorRed
                        "active", "accepted" -> "In Progress" to OnlineGreen
                        "ringing" -> "Ringing" to SuperLikeBlue
                        "ended" -> "Ended" to palette.textSecondary
                        else -> call.status.replaceFirstChar { it.uppercase() }.ifBlank { "Ended" } to palette.textSecondary
                    }

                    val timestampText = remember(call.createdAt, call.startedAt) {
                        val date = call.startedAt?.toDate() ?: call.createdAt?.toDate()
                        if (date != null) {
                            SimpleDateFormat("EEE, MMM d, yyyy • h:mm a", Locale.getDefault()).format(date)
                        } else {
                            "Timestamp unavailable"
                        }
                    }

                    val durationText = remember(call.durationSeconds) {
                        val secs = call.durationSeconds.coerceAtLeast(0)
                        val mins = secs / 60
                        val rem = secs % 60
                        String.format(Locale.getDefault(), "%02d:%02d", mins, rem)
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Partner Header Card
                        Card(
                            shape = RoundedCornerShape(24.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.card),
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                BondlyNetworkImage(
                                    model = partnerPhoto,
                                    contentDescription = "$partnerName profile photo",
                                    tier = BondlyImageTier.AVATAR_SMALL,
                                    contentScale = ContentScale.Crop,
                                    fallbackContent = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(palette.brandPrimarySoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Person,
                                                contentDescription = partnerName,
                                                tint = palette.brandPrimary,
                                                modifier = Modifier.size(40.dp)
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .size(88.dp)
                                        .clip(CircleShape)
                                        .border(
                                            2.dp,
                                            if (partnerPhoto.isNotBlank()) palette.brandPrimary else palette.brandPrimary.copy(alpha = 0.4f),
                                            CircleShape
                                        )
                                )

                                Spacer(modifier = Modifier.height(14.dp))

                                Text(
                                    text = partnerName,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = statusColor.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.35f))
                                ) {
                                    Text(
                                        text = statusLabel,
                                        color = statusColor,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }

                        // Metadata Card
                        Card(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.cardColors(containerColor = palette.card),
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                CallDetailRow(
                                    icon = if (isVideo) Icons.Filled.Videocam else Icons.Filled.Call,
                                    label = "Call Type",
                                    value = if (isVideo) "Video Call" else "Voice Call",
                                    tint = if (isVideo) BondlyPink else OnlineGreen
                                )
                                HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                                CallDetailRow(
                                    icon = if (isOutgoing) Icons.Filled.CallMade else Icons.Filled.CallReceived,
                                    label = "Direction",
                                    value = if (isOutgoing) "Outgoing" else "Incoming",
                                    tint = SuperLikeBlue
                                )
                                HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                                CallDetailRow(
                                    icon = Icons.Filled.Schedule,
                                    label = "Date & Time",
                                    value = timestampText,
                                    tint = BondlyPurple
                                )
                                HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                                CallDetailRow(
                                    icon = Icons.Filled.Timer,
                                    label = "Duration",
                                    value = if (call.durationSeconds > 0) durationText else "Not connected",
                                    tint = BondlyGold
                                )
                            }
                        }

                        // Info note for ended/missed calls
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = palette.cardElevated,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = palette.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Opening a past call never reconnects automatically. Tap Call Back below only if you want to start a new call.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textMuted
                                )
                            }
                        }

                        // Explicit Call Back CTA (never auto-reconnects)
                        if (partnerUid.isNotBlank() && partnerUid != currentUserId) {
                            PrimaryButton(
                                text = if (isVideo) "Video Call Back" else "Voice Call Back",
                                onClick = { onStartCall(partnerUid, partnerName, isVideo) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("call_details_callback_button")
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun CallDetailRow(
    icon: ImageVector,
    label: String,
    value: String,
    tint: Color
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textMuted
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
