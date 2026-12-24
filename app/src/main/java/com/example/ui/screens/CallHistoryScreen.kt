package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.components.EmptyState
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallHistoryScreen(
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit,
    onOpenCallDetails: (callId: String) -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val calls by repository.observeCallHistory().collectAsState(initial = emptyList())

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Call History",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("call_history_back_button")) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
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
            if (calls.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    EmptyState(
                        title = "No Recent Calls",
                        description = "When you voice or video call with trusted matches, your history appears here.",
                        icon = {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(palette.brandPrimarySoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.CallEnd,
                                    contentDescription = null,
                                    tint = BondlyPink,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(calls, key = { it.callId }) { call ->
                        val isOutgoing = call.callerUid == currentUserId
                        val partnerName = if (isOutgoing) call.receiverName else call.callerName
                        val partnerUid = if (isOutgoing) call.receiverUid else call.callerUid
                        val isVideo = call.callType == "video"

                        val timeString = remember(call.startedAt) {
                            val d = call.startedAt?.toDate() ?: Date()
                            SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(d)
                        }

                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = palette.surface,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable { onOpenCallDetails(call.callId) }
                                .testTag("call_history_item_${call.callId}")
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isVideo) BondlyPink.copy(alpha = 0.14f)
                                            else OnlineGreen.copy(alpha = 0.14f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isVideo) Icons.Filled.Videocam else Icons.Filled.Call,
                                        contentDescription = null,
                                        tint = if (isVideo) BondlyPink else OnlineGreen,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = partnerName.ifEmpty { "Mini Match Member" },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = if (isOutgoing) Icons.Filled.CallMade else Icons.Filled.CallReceived,
                                            contentDescription = null,
                                            tint = if (call.status == "rejected" || call.status == "missed") ErrorRed else OnlineGreen,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "${if (isOutgoing) "Outgoing" else "Incoming"} · $timeString",
                                            fontSize = 12.sp,
                                            color = palette.textMuted
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = { onStartCall(partnerUid, partnerName, isVideo) },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(palette.cardElevated)
                                        .border(1.dp, palette.border, CircleShape)
                                ) {
                                    Icon(
                                        imageVector = if (isVideo) Icons.Filled.Videocam else Icons.Filled.Call,
                                        contentDescription = "Call Back",
                                        tint = if (isVideo) BondlyPink else OnlineGreen,
                                        modifier = Modifier.size(20.dp)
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
