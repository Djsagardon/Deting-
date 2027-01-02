package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.data.model.CallSession
import com.example.data.repository.BondlyRepository
import com.example.data.webrtc.CallConnectionState
import com.example.data.webrtc.CallSignalingPolicy
import com.example.data.webrtc.IceCandidateDeduplicator
import com.example.data.webrtc.WebRtcCallManager
import com.example.service.BondlyNotificationManager
import com.example.service.IncomingCallRingtoneController
import com.example.ui.components.BondlyNetworkImage
import com.example.ui.theme.*
import com.example.util.BondlyImageTier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.webrtc.SurfaceViewRenderer

@Composable
fun CallScreen(
    callId: String,
    targetUid: String,
    targetName: String,
    targetPhoto: String = "",
    isVideo: Boolean,
    isIncoming: Boolean,
    repository: BondlyRepository,
    onCallFinished: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var lastHandledAnswerSdp by remember(callId) { mutableStateOf("") }
    var lastHandledOfferSdp by remember(callId) { mutableStateOf("") }
    var hasRecordedQuota by remember(callId) { mutableStateOf(false) }
    var hasEndedRemotelyOrFinished by remember(callId) { mutableStateOf(false) }
    var remoteMicEnabled by remember(callId) { mutableStateOf(true) }
    var remoteCameraEnabled by remember(callId) { mutableStateOf(isVideo) }
    var webRtcInitialized by remember(callId) { mutableStateOf(false) }
    var permissionsChecked by remember(callId) {
        val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasCam = !isVideo || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        mutableStateOf(hasAudio && hasCam)
    }
    var permissionDeniedError by remember(callId) { mutableStateOf(false) }
    val receivedCandidateIds = remember(callId) { mutableSetOf<String>() }
    val receivedCandidateDeduplicator = remember(callId) { IceCandidateDeduplicator() }

    val callManager = remember(callId) {
        WebRtcCallManager(
            context = context,
            onSendOffer = { sdp ->
                coroutineScope.launch {
                    repository.setCallOffer(callId, sdp)
                }
            },
            onSendAnswer = { sdp ->
                coroutineScope.launch {
                    repository.setCallAnswer(callId, sdp)
                }
            },
            onSendIceCandidate = { sdpMid, sdpMLineIndex, sdp ->
                coroutineScope.launch {
                    if (!isIncoming) {
                        repository.addCallerCandidate(callId, sdpMid, sdpMLineIndex, sdp)
                    } else {
                        repository.addReceiverCandidate(callId, sdpMid, sdpMLineIndex, sdp)
                    }
                }
            },
            onCallEndedCallback = { _, duration ->
                if (!hasEndedRemotelyOrFinished) {
                    hasEndedRemotelyOrFinished = true
                    coroutineScope.launch {
                        repository.updateCallStatus(callId, "ended", duration, bypassConnectivityCheck = true)
                    }
                }
            },
            onLocalMediaStateChanged = { micEnabled, cameraEnabled ->
                coroutineScope.launch {
                    repository.updateCallMediaState(
                        callId = callId,
                        isCaller = !isIncoming,
                        micEnabled = micEnabled,
                        cameraEnabled = cameraEnabled
                    )
                }
            }
        )
    }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val audioOk = perms[Manifest.permission.RECORD_AUDIO] == true
        val camOk = !isVideo || perms[Manifest.permission.CAMERA] == true
        if (audioOk && camOk) {
            permissionDeniedError = false
            permissionsChecked = true
        } else {
            permissionDeniedError = true
            Toast.makeText(
                context,
                if (isVideo) "Microphone and camera permissions are required for video calls."
                else "Microphone permission is required for voice calls.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun finishCallUiOnce() {
        if (!hasEndedRemotelyOrFinished) {
            hasEndedRemotelyOrFinished = true
            onCallFinished()
        } else {
            onCallFinished()
        }
    }

    val connectionState by callManager.connectionState.collectAsState()
    val isMicMuted by callManager.isMicMuted.collectAsState()
    val isCameraEnabled by callManager.isCameraEnabled.collectAsState()
    val isFrontCamera by callManager.isFrontCamera.collectAsState()
    val isSpeakerOn by callManager.isSpeakerOn.collectAsState()
    val callDuration by callManager.callDurationSeconds.collectAsState()
    val mediaErrorMessage by callManager.mediaErrorMessage.collectAsState()

    var lastChargedBlock by remember(callId) { mutableIntStateOf(0) }
    var isVerifiedAdminCaller by remember(callId, repository.currentUid) { mutableStateOf(false) }
    LaunchedEffect(callId, repository.currentUid) {
        isVerifiedAdminCaller = if (repository.currentUid.isNotBlank()) {
            repository.bcoinRepository.isVerifiedAdminRoleForBcoinExemption(repository.currentUid)
        } else false
    }
    LaunchedEffect(connectionState, callId) {
        if (!isIncoming && connectionState is CallConnectionState.Connected && !hasRecordedQuota && callId.isNotEmpty()) {
            hasRecordedQuota = true
            repository.recordConnectedCallQuota(callId)
        }
    }
    LaunchedEffect(connectionState, callDuration, callId, isVerifiedAdminCaller) {
        val cfg = com.example.util.BcoinPolicy.activeConfig
        if (!isVerifiedAdminCaller && cfg.callDeductionsEnabled && connectionState is CallConnectionState.Connected && callId.isNotEmpty()) {
            val completedBlocks = com.example.util.BcoinPolicy.calculateCallBlocks(
                connectedDurationSeconds = callDuration,
                blockDurationSeconds = cfg.callBlockDurationSeconds,
                chargePartialBlocks = false
            )
            if (completedBlocks > lastChargedBlock) {
                for (blockIdx in (lastChargedBlock + 1)..completedBlocks) {
                    val res = repository.bcoinRepository.chargeCallBlock(
                        userId = repository.currentUid,
                        callId = callId,
                        isVideo = isVideo,
                        isCaller = !isIncoming,
                        blockIndex = blockIdx
                    )
                    if (res.isSuccess) {
                        lastChargedBlock = blockIdx
                    } else if (res.exceptionOrNull() is com.example.util.InsufficientBcoinException) {
                        android.widget.Toast.makeText(
                            context,
                            "Call ended: insufficient Bcoins to continue.",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        if (!hasEndedRemotelyOrFinished) {
                            hasEndedRemotelyOrFinished = true
                            repository.updateCallStatus(callId, "ended", callDuration, bypassConnectivityCheck = true)
                            callManager.endCall()
                            onCallFinished()
                        }
                        break
                    }
                }
            }
        }
    }

    DisposableEffect(callId) {
        onDispose {
            IncomingCallRingtoneController.stop(callId)
            callManager.release()
            com.example.ads.BondlyAdManager.recordCallEnded()
        }
    }

    BackHandler {
        if (!hasEndedRemotelyOrFinished) {
            hasEndedRemotelyOrFinished = true
            coroutineScope.launch {
                val duration = callDuration
                callManager.endCall("Call ended by user")
                kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                    repository.updateCallStatus(callId, "ended", duration, bypassConnectivityCheck = true)
                }
                onCallFinished()
            }
        } else {
            finishCallUiOnce()
        }
    }

    // Request required permissions before initializing WebRTC hardware tracks
    LaunchedEffect(callId, permissionsChecked) {
        if (!permissionsChecked && !permissionDeniedError) {
            val perms = if (isVideo) {
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            } else {
                arrayOf(Manifest.permission.RECORD_AUDIO)
            }
            runtimePermissionLauncher.launch(perms)
        }
    }

    // Initialize WebRTC signaling lifecycle strictly after permissions are confirmed
    LaunchedEffect(callId, permissionsChecked) {
        if (callId.isNotEmpty() && permissionsChecked && !webRtcInitialized) {
            webRtcInitialized = true
            IncomingCallRingtoneController.stop(callId)
            BondlyNotificationManager.cancelCallNotification(context, callId)
            callManager.initWebRtc(isVideo = isVideo, isCaller = !isIncoming)

            if (!isIncoming) {
                // Caller generates offer
                callManager.startOutgoingCall()

                // 45-second unanswered ring timeout so calls never hang indefinitely in "ringing"
                launch {
                    delay(45_000L)
                    if (lastHandledAnswerSdp.isEmpty() && !hasEndedRemotelyOrFinished &&
                        callManager.connectionState.value is CallConnectionState.OutgoingRinging
                    ) {
                        hasEndedRemotelyOrFinished = true
                        Toast.makeText(context, "No answer from $targetName", Toast.LENGTH_SHORT).show()
                        repository.updateCallStatus(callId, "missed", 0, bypassConnectivityCheck = true)
                        callManager.endCall("No answer")
                        onCallFinished()
                    }
                }

                // 30-second connecting watchdog once receiver accepts, so hung handshakes terminate cleanly
                var connectingTimeoutStarted = false

                // Listen for receiver's answer and status updates
                launch {
                    repository.observeCallSession(callId).collect { session ->
                        if (session != null) {
                            remoteMicEnabled = session.receiverMicEnabled
                            remoteCameraEnabled = session.receiverCameraEnabled

                            // Immediately stop caller ringback as soon as receiver accepts
                            if (session.status == "active" || session.status == "accepted") {
                                callManager.onCallAcceptedByRemote()
                                if (!connectingTimeoutStarted && !hasEndedRemotelyOrFinished) {
                                    connectingTimeoutStarted = true
                                    launch {
                                        delay(30_000L)
                                        if (!hasEndedRemotelyOrFinished &&
                                            callManager.connectionState.value !is CallConnectionState.Connected
                                        ) {
                                            hasEndedRemotelyOrFinished = true
                                            Toast.makeText(context, "Could not connect the call. Please try again.", Toast.LENGTH_SHORT).show()
                                            repository.updateCallStatus(callId, "failed", 0, bypassConnectivityCheck = true)
                                            callManager.endCall("Connection timeout")
                                            onCallFinished()
                                        }
                                    }
                                }
                            }

                            val answerSdp = session.answer?.get("sdp")
                            if (!answerSdp.isNullOrEmpty() && answerSdp != lastHandledAnswerSdp) {
                                lastHandledAnswerSdp = answerSdp
                                callManager.onRemoteAnswerReceived(answerSdp)
                            }

                            if (!hasEndedRemotelyOrFinished) {
                                when (session.status) {
                                    "rejected" -> {
                                        hasEndedRemotelyOrFinished = true
                                        Toast.makeText(context, "$targetName declined the call", Toast.LENGTH_SHORT).show()
                                        callManager.endCall("Call declined")
                                        onCallFinished()
                                    }
                                    "busy" -> {
                                        hasEndedRemotelyOrFinished = true
                                        Toast.makeText(context, "$targetName is currently busy", Toast.LENGTH_SHORT).show()
                                        callManager.endCall("User busy")
                                        onCallFinished()
                                    }
                                    "missed", "timeout" -> {
                                        hasEndedRemotelyOrFinished = true
                                        Toast.makeText(context, "No answer from $targetName", Toast.LENGTH_SHORT).show()
                                        callManager.endCall("No answer")
                                        onCallFinished()
                                    }
                                    "ended", "failed" -> {
                                        hasEndedRemotelyOrFinished = true
                                        callManager.endCall("Call ended")
                                        onCallFinished()
                                    }
                                }
                            }
                        }
                    }
                }

                // Listen for receiver's ICE candidates
                launch {
                    repository.observeReceiverCandidates(callId).collect { candidates ->
                        for (cand in candidates) {
                            if (cand.id.isNotEmpty() && cand.id !in receivedCandidateIds) {
                                receivedCandidateIds.add(cand.id)
                                if (receivedCandidateDeduplicator.markIfNew(cand.sdpMid, cand.sdpMLineIndex, cand.sdp)) {
                                    callManager.addRemoteIceCandidate(cand.sdpMid, cand.sdpMLineIndex, cand.sdp)
                                }
                            }
                        }
                    }
                }
            } else {
                // Receiver 30-second connecting watchdog so hung calls do not stay stuck forever
                launch {
                    delay(30_000L)
                    if (!hasEndedRemotelyOrFinished &&
                        callManager.connectionState.value !is CallConnectionState.Connected
                    ) {
                        hasEndedRemotelyOrFinished = true
                        Toast.makeText(context, "Could not connect the call. Please try again.", Toast.LENGTH_SHORT).show()
                        repository.updateCallStatus(callId, "failed", 0, bypassConnectivityCheck = true)
                        callManager.endCall("Connection timeout")
                        onCallFinished()
                    }
                }

                // Receiver listens for offer and terminal statuses
                launch {
                    repository.observeCallSession(callId).collect { session ->
                        if (session != null) {
                            remoteMicEnabled = session.callerMicEnabled
                            remoteCameraEnabled = session.callerCameraEnabled
                            val offerSdp = session.offer?.get("sdp")
                            if (!offerSdp.isNullOrEmpty() && offerSdp != lastHandledOfferSdp) {
                                lastHandledOfferSdp = offerSdp
                                callManager.answerIncomingCall(offerSdp)
                            }

                            if (!hasEndedRemotelyOrFinished &&
                                CallSignalingPolicy.isTerminalStatus(session.status)
                            ) {
                                hasEndedRemotelyOrFinished = true
                                Toast.makeText(context, "Call ended", Toast.LENGTH_SHORT).show()
                                callManager.endCall("Call ended")
                                onCallFinished()
                            }
                        }
                    }
                }

                // Listen for caller's ICE candidates
                launch {
                    repository.observeCallerCandidates(callId).collect { candidates ->
                        for (cand in candidates) {
                            if (cand.id.isNotEmpty() && cand.id !in receivedCandidateIds) {
                                receivedCandidateIds.add(cand.id)
                                if (receivedCandidateDeduplicator.markIfNew(cand.sdpMid, cand.sdpMLineIndex, cand.sdp)) {
                                    callManager.addRemoteIceCandidate(cand.sdpMid, cand.sdpMLineIndex, cand.sdp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Pulsing animation for audio calls and connecting state
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    fun formatDuration(seconds: Int): String {
        val mins = seconds / 60
        val secs = seconds % 60
        return "%02d:%02d".format(mins, secs)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CharcoalDark)
    ) {
        if (isVideo) {
            // =========================================================================
            // VIDEO CALL VIEW (REAL WEBRTC RENDERING)
            // =========================================================================
            Box(modifier = Modifier.fillMaxSize()) {
                // Remote Video Renderer (Full Screen)
                AndroidView(
                    factory = { ctx ->
                        SurfaceViewRenderer(ctx).apply {
                            callManager.setRemoteRenderer(this)
                        }
                    },
                    onRelease = { renderer ->
                        callManager.releaseRemoteRendererIfSame(renderer)
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Placeholder if remote video not connected OR remote peer turned off camera
                if (connectionState !is CallConnectionState.Connected || !remoteCameraEnabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CharcoalDark.copy(alpha = 0.9f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(140.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(130.dp)
                                        .scale(pulseScale)
                                        .clip(CircleShape)
                                        .background(BondlyPink.copy(alpha = 0.2f))
                                )
                                BondlyNetworkImage(
                                    model = targetPhoto,
                                    contentDescription = targetName,
                                    tier = BondlyImageTier.AVATAR_SMALL,
                                    contentScale = ContentScale.Crop,
                                    fallbackContent = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(CharcoalCardElevated),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Person,
                                                contentDescription = targetName,
                                                tint = TextWhite,
                                                modifier = Modifier.size(44.dp)
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .size(100.dp)
                                        .clip(CircleShape)
                                        .border(2.dp, BondlyPink, CircleShape)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = targetName,
                                style = MaterialTheme.typography.titleLarge,
                                color = TextWhite,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = when {
                                    connectionState is CallConnectionState.Connected && !remoteCameraEnabled -> "$targetName turned off their camera"
                                    connectionState is CallConnectionState.OutgoingRinging -> "Ringing..."
                                    connectionState is CallConnectionState.IncomingRinging -> "Incoming video call..."
                                    connectionState is CallConnectionState.Connecting -> "Connecting..."
                                    connectionState is CallConnectionState.Failed -> "Connection failed"
                                    else -> "Starting video call..."
                                },
                                color = if (connectionState is CallConnectionState.Failed) ErrorRed else TextLightGrey,
                                fontSize = 14.sp
                            )
                        }
                    }
                }

                // Local Video Preview (Picture-in-Picture in Top-Right)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(top = 76.dp, end = 16.dp)
                        .size(width = 110.dp, height = 150.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(CharcoalCard)
                        .border(2.dp, BondlyPink, RoundedCornerShape(16.dp))
                ) {
                    AndroidView(
                        factory = { ctx ->
                            SurfaceViewRenderer(ctx).apply {
                                callManager.setLocalRenderer(this)
                            }
                        },
                        onRelease = { renderer ->
                            callManager.releaseLocalRendererIfSame(renderer)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CharcoalCard)
                    )
                    if (!isCameraEnabled) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(CharcoalCard),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.VideocamOff,
                                contentDescription = "Camera off",
                                tint = TextMuted,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(topStart = 8.dp),
                        color = Color.Black.copy(alpha = 0.6f),
                        modifier = Modifier.align(Alignment.BottomEnd)
                    ) {
                        Text(
                            text = "You",
                            color = TextWhite,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Top gradient overlay with call info
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.85f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = targetName,
                            style = MaterialTheme.typography.titleLarge,
                            color = TextWhite,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                modifier = Modifier.size(8.dp),
                                shape = CircleShape,
                                color = if (connectionState is CallConnectionState.Connected) OnlineGreen else WarningOrange
                            ) {}
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when (connectionState) {
                                    is CallConnectionState.Connected -> "Live • ${formatDuration(callDuration)}"
                                    is CallConnectionState.OutgoingRinging -> "Ringing..."
                                    is CallConnectionState.IncomingRinging -> "Incoming call..."
                                    is CallConnectionState.Connecting -> "Connecting..."
                                    is CallConnectionState.Failed -> "Connection Failed"
                                    else -> "Connecting..."
                                },
                                color = TextLightGrey,
                                fontSize = 13.sp
                            )
                        }
                    }

                    // Private Call Badge
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = CharcoalCard.copy(alpha = 0.85f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CharcoalBorder)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = BondlyPink, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Private Call", color = TextWhite, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else {
            // =========================================================================
            // VOICE CALL VIEW (NATIVE WEBRTC AUDIO)
            // =========================================================================
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(start = 24.dp, end = 24.dp, bottom = 112.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(200.dp)
                ) {
                    // Pulsating ring
                    Box(
                        modifier = Modifier
                            .size(180.dp)
                            .scale(pulseScale)
                            .clip(CircleShape)
                            .background(BondlyPink.copy(alpha = 0.15f))
                    )
                    Box(
                        modifier = Modifier
                            .size(150.dp)
                            .clip(CircleShape)
                            .background(BondlyPurple.copy(alpha = 0.25f))
                    )
                    // Profile Photo
                    BondlyNetworkImage(
                        model = targetPhoto,
                        contentDescription = targetName,
                        tier = BondlyImageTier.AVATAR_SMALL,
                        contentScale = ContentScale.Crop,
                        fallbackContent = {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(CharcoalCardElevated),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = targetName,
                                    tint = TextWhite,
                                    modifier = Modifier.size(52.dp)
                                )
                            }
                        },
                        modifier = Modifier
                            .size(120.dp)
                            .clip(CircleShape)
                            .border(3.dp, BondlyPink, CircleShape)
                    )
                }

                Spacer(modifier = Modifier.height(28.dp))
                Text(
                    text = targetName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = TextWhite
                )

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = when (connectionState) {
                        is CallConnectionState.Connected -> "Connected • ${formatDuration(callDuration)}"
                        is CallConnectionState.OutgoingRinging -> "Ringing..."
                        is CallConnectionState.IncomingRinging -> "Incoming call..."
                        is CallConnectionState.Connecting -> "Connecting audio..."
                        is CallConnectionState.Failed -> "Connection failed"
                        else -> "Connecting..."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (connectionState is CallConnectionState.Connected) OnlineGreen else if (connectionState is CallConnectionState.Failed) ErrorRed else TextLightGrey
                )

                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CharcoalCardElevated,
                    border = androidx.compose.foundation.BorderStroke(1.dp, CharcoalBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = BondlyPink, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Private Voice Call",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextLightGrey
                        )
                    }
                }
            }
        }

        // Remote peer mute indicator badge
        if (connectionState is CallConnectionState.Connected && !remoteMicEnabled) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(top = 76.dp, start = 16.dp),
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.72f),
                border = androidx.compose.foundation.BorderStroke(1.dp, WarningOrange.copy(alpha = 0.8f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.MicOff, contentDescription = null, tint = WarningOrange, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("$targetName is muted", color = TextWhite, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Local hardware/permission error banner (honestly reflects unavailable camera/mic)
        val displayMediaError = when {
            permissionDeniedError -> if (isVideo) "Microphone and camera permissions are required to join this video call." else "Microphone permission is required to join this voice call."
            !mediaErrorMessage.isNullOrBlank() -> mediaErrorMessage
            else -> null
        }
        if (displayMediaError != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 104.dp),
                shape = RoundedCornerShape(14.dp),
                color = ErrorRed.copy(alpha = 0.92f)
            ) {
                Text(
                    text = displayMediaError,
                    color = TextWhite,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        // Connection failure notice
        if (connectionState is CallConnectionState.Failed) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(32.dp),
                shape = RoundedCornerShape(16.dp),
                color = CharcoalCard,
                border = androidx.compose.foundation.BorderStroke(1.dp, ErrorRed)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Default.SignalWifiBad, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(36.dp))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Connection Failed",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextWhite,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = (connectionState as CallConnectionState.Failed).message,
                        color = TextLightGrey,
                        fontSize = 12.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            }
        }

        // =========================================================================
        // BOTTOM CONTROLS BAR (For both Voice and Video)
        // =========================================================================
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f)),
                        startY = 0f
                    )
                )
                .navigationBarsPadding()
                .padding(bottom = 20.dp, top = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Mic Mute Toggle
                CallControlButton(
                    icon = if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                    isActive = !isMicMuted,
                    onClick = { callManager.toggleMic() },
                    contentDescription = "Toggle Mic"
                )

                if (isVideo) {
                    // Video Camera Toggle
                    CallControlButton(
                        icon = if (isCameraEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                        isActive = isCameraEnabled,
                        onClick = { callManager.toggleCamera() },
                        contentDescription = "Toggle Video"
                    )

                    // Switch Camera (Front / Back)
                    CallControlButton(
                        icon = Icons.Default.FlipCameraAndroid,
                        isActive = true,
                        onClick = { callManager.switchCamera() },
                        contentDescription = "Switch Camera"
                    )
                }

                // Speaker Toggle
                CallControlButton(
                    icon = if (isSpeakerOn) Icons.Default.VolumeUp else Icons.Default.VolumeDown,
                    isActive = isSpeakerOn,
                    onClick = { callManager.toggleSpeaker() },
                    contentDescription = "Toggle Speaker"
                )

                // End Call Button
                IconButton(
                    onClick = {
                        if (!hasEndedRemotelyOrFinished) {
                            hasEndedRemotelyOrFinished = true
                            coroutineScope.launch {
                                val duration = callDuration
                                callManager.endCall("Call ended by user")
                                kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                                    repository.updateCallStatus(callId, "ended", duration, bypassConnectivityCheck = true)
                                }
                                onCallFinished()
                            }
                        } else {
                            finishCallUiOnce()
                        }
                    },
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(ErrorRed)
                        .testTag("end_call_button")
                ) {
                    Icon(
                        Icons.Default.CallEnd,
                        contentDescription = "End Call",
                        tint = TextWhite,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun CallControlButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isActive: Boolean,
    onClick: () -> Unit,
    contentDescription: String
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(if (isActive) CharcoalCardElevated else CharcoalBorder)
            .border(1.dp, if (isActive) BondlyPink.copy(alpha = 0.5f) else CharcoalBorder, CircleShape)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isActive) TextWhite else TextMuted,
            modifier = Modifier.size(24.dp)
        )
    }
}
