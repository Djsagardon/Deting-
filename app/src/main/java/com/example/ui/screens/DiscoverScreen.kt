package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.ui.components.*
import com.example.ui.theme.*
import android.content.Context
import com.example.util.AsiaKolkataTime
import com.example.util.BondlyErrorClassifier
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier
import com.example.util.InsufficientBcoinException
import kotlinx.coroutines.launch

@Composable
fun DiscoverScreen(
    currentUserId: String,
    currentUserProfile: UserProfile?,
    repository: BondlyRepository,
    onNavigateToSearchById: () -> Unit,
    onNavigateToProfileDetails: (String) -> Unit,
    onNavigateToChat: (String) -> Unit,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit,
    isCurrentAdmin: Boolean = false,
    onAdminDirectMessage: ((String) -> Unit)? = null,
    onInsufficientBcoin: (InsufficientBcoinPrompt) -> Unit = {},
    onAccountRequired: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    val todayKey = remember { AsiaKolkataTime.todayDateKey() }
    val historyPrefs = remember(context) {
        context.getSharedPreferences("discover_acted_history", Context.MODE_PRIVATE)
    }
    val historyPrefKey = remember(currentUserId, todayKey) { "${currentUserId}_$todayKey" }

    var batchProfiles by remember { mutableStateOf<List<UserProfile>>(emptyList()) }
    var actedIds by remember(historyPrefKey) {
        val saved = if (currentUserId.isNotBlank()) {
            historyPrefs.getStringSet(historyPrefKey, emptySet())?.toSet().orEmpty()
        } else emptySet()
        mutableStateOf(saved)
    }
    var deletedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var sessionSeenIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isLoading by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var limitReached by remember { mutableStateOf(false) }
    var usedToday by remember { mutableIntStateOf(0) }
    var dailyLimit by remember { mutableIntStateOf(10) }
    var isUnlimited by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var matchedUser by remember { mutableStateOf<UserProfile?>(null) }
    var isSwiping by remember { mutableStateOf(false) }
    var inFlightProfileId by remember { mutableStateOf<String?>(null) }

    fun markProfileActed(targetUid: String) {
        if (targetUid.isBlank()) return
        val updated = actedIds + targetUid
        actedIds = updated
        if (currentUserId.isNotBlank()) {
            historyPrefs.edit().putStringSet(historyPrefKey, updated).apply()
        }
    }

    fun dropDeletedProfile(targetUid: String) {
        if (targetUid.isBlank()) return
        deletedIds = deletedIds + targetUid
        batchProfiles = batchProfiles.filterNot { it.userId == targetUid }
        Toast.makeText(
            context,
            "This profile is no longer available.",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun ensureAccountReady(): Boolean {
        if (currentUserId.isBlank() || currentUserProfile == null || !currentUserProfile.profileCompleted) {
            onAccountRequired()
            return false
        }
        return true
    }

    fun loadRecommendations(isRefresh: Boolean) {
        if (currentUserId.isBlank()) return
        coroutineScope.launch {
            if (isRefresh) isRefreshing = true else isLoading = true
            errorMessage = null
            val excludeList = (actedIds + deletedIds + if (isRefresh) batchProfiles.map { it.userId } else emptyList()).distinct()
            val result = repository.fetchDiscoverRecommendations(
                excludeIds = excludeList,
                batchSize = 10
            )
            result.onSuccess { batch ->
                val fresh = batch.profiles
                    .filter { it.userId != currentUserId && it.userId !in actedIds && it.userId !in deletedIds }
                    .distinctBy { it.userId }
                batchProfiles = fresh
                sessionSeenIds = sessionSeenIds + fresh.map { it.userId }
                usedToday = batch.usedToday
                dailyLimit = batch.dailyLimit
                limitReached = batch.limitReached
                isUnlimited = batch.isUnlimited
                statusMessage = batch.message
                if (isRefresh) {
                    val toastText = when {
                        fresh.isNotEmpty() -> "Loaded ${fresh.size} fresh profile${if (fresh.size == 1) "" else "s"}."
                        batch.limitReached -> "Daily discovery limit reached (${batch.dailyLimit}/${batch.dailyLimit}). Resets at 12:00 AM IST."
                        else -> batch.message.ifBlank { "No new profiles available right now." }
                    }
                    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                errorMessage = BondlyErrorClassifier.getUserFriendlyMessage(err)
                if (isRefresh) {
                    Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
                }
            }
            isLoading = false
            isRefreshing = false
        }
    }

    LaunchedEffect(currentUserId, currentUserProfile?.gender, currentUserProfile?.datingPreference) {
        if (currentUserId.isNotBlank() && !currentUserProfile?.gender.isNullOrBlank()) {
            loadRecommendations(isRefresh = false)
        } else if (currentUserId.isNotBlank() && currentUserProfile != null) {
            isLoading = false
            statusMessage = "Please set your gender (Male, Female, or Non-binary) in your profile to discover compatible matches."
        }
    }

    val candidates = remember(batchProfiles, actedIds, deletedIds, currentUserId) {
        batchProfiles.filter {
            it.userId != currentUserId &&
                it.userId !in actedIds &&
                it.userId !in deletedIds &&
                it.profileCompleted &&
                it.profilePhotoUrls.isNotEmpty()
        }
    }

    val nextCandidateUrls = remember(candidates) {
        candidates.drop(1).take(3).map { it.effectivePrimaryPhotoUrl }.filter { it.isNotBlank() }
    }
    LaunchedEffect(nextCandidateUrls) {
        if (nextCandidateUrls.isNotEmpty()) {
            BondlyImageCache.preloadThumbnails(
                context = context,
                urls = nextCandidateUrls,
                tier = BondlyImageTier.PROFILE_HERO,
                maxCount = 3
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
        ) {
            // Editorial Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Discover",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = palette.textPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (limitReached && !isUnlimited) palette.warningSoft else palette.brandPrimarySoft,
                            border = BorderStroke(
                                1.dp,
                                if (limitReached && !isUnlimited) WarningOrange.copy(alpha = 0.5f) else palette.brandPrimary.copy(alpha = 0.3f)
                            )
                        ) {
                            Text(
                                text = if (isUnlimited) "Unlimited" else "${usedToday.coerceAtMost(dailyLimit)}/$dailyLimit today",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (limitReached && !isUnlimited) WarningOrange else palette.brandPrimary,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Text(
                        text = "Curated matches tailored for you",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = {
                            if (!isLoading && !isRefreshing) {
                                loadRecommendations(isRefresh = true)
                            }
                        },
                        enabled = !isLoading && !isRefreshing,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(palette.card)
                            .border(1.dp, palette.border, CircleShape)
                            .testTag("refresh_discover_button")
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                color = palette.brandPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Refresh recommendations",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onNavigateToSearchById,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(palette.card)
                            .border(1.dp, palette.border, CircleShape)
                            .testTag("search_by_id_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "Search by Member ID",
                            tint = palette.brandPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Body
            if (isLoading) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    LoadingState(message = "Finding compatible profiles...")
                }
            } else if (candidates.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    val emptyTitle = when {
                        errorMessage != null -> "Unable to Load Profiles"
                        limitReached && !isUnlimited -> "Daily Limit Reached ($dailyLimit/$dailyLimit)"
                        else -> "No More Profiles Right Now"
                    }
                    val emptyDesc = when {
                        errorMessage != null -> errorMessage!!
                        limitReached && !isUnlimited -> "You've viewed all $dailyLimit daily recommendations. Fresh profiles unlock at 12:00 AM IST."
                        statusMessage.isNotBlank() -> statusMessage
                        else -> "No new eligible profiles are available right now. Tap Refresh to check again or search by Member ID."
                    }

                    EmptyState(
                        title = emptyTitle,
                        description = emptyDesc,
                        icon = {
                            Icon(
                                imageVector = if (limitReached && !isUnlimited) Icons.Outlined.Schedule else Icons.Outlined.PersonSearch,
                                contentDescription = null,
                                tint = if (limitReached && !isUnlimited) WarningOrange else palette.brandPrimary,
                                modifier = Modifier.size(34.dp)
                            )
                        },
                        actionButton = {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                PrimaryButton(
                                    text = if (isRefreshing) "Refreshing..." else "Refresh Profiles",
                                    enabled = !isRefreshing,
                                    isLoading = isRefreshing,
                                    onClick = { loadRecommendations(isRefresh = true) },
                                    modifier = Modifier
                                        .widthIn(min = 210.dp)
                                        .testTag("empty_refresh_profiles_button")
                                )
                                SecondaryButton(
                                    text = "Search by Member ID",
                                    onClick = onNavigateToSearchById,
                                    modifier = Modifier.widthIn(min = 210.dp)
                                )
                            }
                        }
                    )
                }
            } else {
                val currentCandidate = candidates.first()

                // Observe the currently shown profile in real time so if it is deleted in Firestore,
                // it disappears immediately and loads the next profile WITHOUT deducting a credit.
                val liveCandidateState by remember(currentCandidate.userId) {
                    repository.observePublicProfileState(currentCandidate.userId)
                }.collectAsState(initial = BondlyRepository.PublicProfileState.Loading)

                LaunchedEffect(liveCandidateState, currentCandidate.userId) {
                    if (liveCandidateState is BondlyRepository.PublicProfileState.NotFound) {
                        dropDeletedProfile(currentCandidate.userId)
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .align(Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Bengali Discover credit & gesture instruction banner (matches Swipe Up to Pass)
                    if (!isUnlimited) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = palette.cardElevated,
                            border = BorderStroke(1.dp, palette.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("discover_credit_instruction_banner")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = null,
                                    tint = palette.brandPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "প্রথম প্রোফাইল দেখা ফ্রি। এরপর প্রতিটি অ্যাকশনে (উপরে সোয়াইপ / Pass / Match Request / Super Like) ১টি Discover ক্রেডিট খরচ হবে।",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textSecondary
                                )
                            }
                        }
                    }

                    ProfileCard(
                        profile = currentCandidate,
                        isProcessing = isSwiping,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        onLike = {
                            if (!ensureAccountReady()) return@ProfileCard
                            val targetId = currentCandidate.userId
                            if (isSwiping || inFlightProfileId == targetId) return@ProfileCard
                            if (!isUnlimited && limitReached) {
                                Toast.makeText(
                                    context,
                                    "Daily Discover limit reached ($dailyLimit/$dailyLimit). Resets at 12:00 AM IST.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@ProfileCard
                            }
                            isSwiping = true
                            inFlightProfileId = targetId
                            coroutineScope.launch {
                                try {
                                    if (!repository.verifyPublicProfileActive(targetId)) {
                                        dropDeletedProfile(targetId)
                                        return@launch
                                    }
                                    val result = repository.sendLike(targetId)
                                    result.onSuccess { isMutual ->
                                        repository.consumeDiscoverCreditForAction(targetId).onSuccess { credit ->
                                            usedToday = credit.usedToday
                                            dailyLimit = credit.dailyLimit
                                            limitReached = credit.limitReached
                                            isUnlimited = credit.isUnlimited
                                        }
                                        markProfileActed(targetId)
                                        if (isMutual) {
                                            matchedUser = currentCandidate
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Match request sent to ${currentCandidate.displayName}!",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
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
                                            Toast.makeText(
                                                context,
                                                err.localizedMessage ?: "Could not send match request",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                } finally {
                                    inFlightProfileId = null
                                    isSwiping = false
                                }
                            }
                        },
                        onPass = {
                            if (!ensureAccountReady()) return@ProfileCard
                            val rejectedId = currentCandidate.userId
                            if (isSwiping || inFlightProfileId == rejectedId) return@ProfileCard
                            if (!isUnlimited && limitReached) {
                                Toast.makeText(
                                    context,
                                    "Daily Discover limit reached ($dailyLimit/$dailyLimit). Resets at 12:00 AM IST.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@ProfileCard
                            }
                            isSwiping = true
                            inFlightProfileId = rejectedId
                            coroutineScope.launch {
                                try {
                                    if (!repository.verifyPublicProfileActive(rejectedId)) {
                                        dropDeletedProfile(rejectedId)
                                        return@launch
                                    }
                                    val creditResult = repository.consumeDiscoverCreditForAction(rejectedId)
                                    val credit = creditResult.getOrNull()
                                    if (credit == null) {
                                        Toast.makeText(
                                            context,
                                            creditResult.exceptionOrNull()?.localizedMessage
                                                ?: "Could not update Discover limit.",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        return@launch
                                    }
                                    usedToday = credit.usedToday
                                    dailyLimit = credit.dailyLimit
                                    limitReached = credit.limitReached
                                    isUnlimited = credit.isUnlimited

                                    val rejResult = repository.rejectUser(rejectedId)
                                    rejResult.onSuccess {
                                        markProfileActed(rejectedId)
                                    }.onFailure { err ->
                                        Toast.makeText(
                                            context,
                                            err.localizedMessage ?: "Could not save pass",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } finally {
                                    inFlightProfileId = null
                                    isSwiping = false
                                }
                            }
                        },
                        onSuperLike = {
                            if (!ensureAccountReady()) return@ProfileCard
                            val targetId = currentCandidate.userId
                            if (isSwiping || inFlightProfileId == targetId) return@ProfileCard
                            if (!isUnlimited && limitReached) {
                                Toast.makeText(
                                    context,
                                    "Daily Discover limit reached ($dailyLimit/$dailyLimit). Resets at 12:00 AM IST.",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@ProfileCard
                            }
                            isSwiping = true
                            inFlightProfileId = targetId
                            coroutineScope.launch {
                                try {
                                    if (!repository.verifyPublicProfileActive(targetId)) {
                                        dropDeletedProfile(targetId)
                                        return@launch
                                    }
                                    val result = repository.sendLike(targetId, type = "superlike")
                                    result.onSuccess { isMutual ->
                                        repository.consumeDiscoverCreditForAction(targetId).onSuccess { credit ->
                                            usedToday = credit.usedToday
                                            dailyLimit = credit.dailyLimit
                                            limitReached = credit.limitReached
                                            isUnlimited = credit.isUnlimited
                                        }
                                        markProfileActed(targetId)
                                        if (isMutual) {
                                            matchedUser = currentCandidate
                                        } else {
                                            Toast.makeText(
                                                context,
                                                "Super Like sent to ${currentCandidate.displayName}!",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }.onFailure { err ->
                                        if (err is InsufficientBcoinException) {
                                            onInsufficientBcoin(
                                                InsufficientBcoinPrompt(
                                                    actionLabel = "send a super like",
                                                    required = err.required,
                                                    available = err.available
                                                )
                                            )
                                        } else {
                                            Toast.makeText(
                                                context,
                                                err.localizedMessage ?: "Could not send super like",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                } finally {
                                    inFlightProfileId = null
                                    isSwiping = false
                                }
                            }
                        },
                        onViewDetails = {
                            if (!ensureAccountReady()) return@ProfileCard
                            val targetId = currentCandidate.userId
                            coroutineScope.launch {
                                if (!repository.verifyPublicProfileActive(targetId)) {
                                    dropDeletedProfile(targetId)
                                } else {
                                    onNavigateToProfileDetails(targetId)
                                }
                            }
                        }
                    )

                    if (isCurrentAdmin) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("discover_admin_actions_bar"),
                            shape = RoundedCornerShape(16.dp),
                            color = palette.card,
                            border = BorderStroke(1.dp, BondlyGold.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Admin Direct",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BondlyGold,
                                    fontWeight = FontWeight.Bold
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    IconButton(
                                        onClick = { onAdminDirectMessage?.invoke(currentCandidate.userId) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("discover_admin_message_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Chat,
                                            contentDescription = "Direct message member",
                                            tint = palette.brandPrimary
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            onStartCall(currentCandidate.userId, currentCandidate.displayName, false)
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("discover_admin_voice_call_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Call,
                                            contentDescription = "Direct voice call",
                                            tint = OnlineGreen
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            onStartCall(currentCandidate.userId, currentCandidate.displayName, true)
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("discover_admin_video_call_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Videocam,
                                            contentDescription = "Direct video call",
                                            tint = SuperLikeBlue
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // MATCH CELEBRATION DIALOG
        val match = matchedUser
        if (match != null) {
            Dialog(onDismissRequest = { matchedUser = null }) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    shape = RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.5.dp, BondlyPink)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "It's a Match!",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = palette.brandPrimary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "You and ${match.displayName} connected on Mini Match.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(24.dp))

                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val myPhoto = currentUserProfile?.effectivePrimaryPhotoUrl ?: ""
                            val matchPhoto = match.effectivePrimaryPhotoUrl

                            BondlyNetworkImage(
                                model = myPhoto,
                                contentDescription = "You",
                                tier = BondlyImageTier.AVATAR_SMALL,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(82.dp)
                                    .clip(CircleShape)
                                    .border(2.5.dp, BondlyPink, CircleShape)
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(BondlyGradient),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Favorite,
                                    contentDescription = null,
                                    tint = TextWhite,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(14.dp))
                            BondlyNetworkImage(
                                model = matchPhoto,
                                contentDescription = match.displayName,
                                tier = BondlyImageTier.AVATAR_SMALL,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(82.dp)
                                    .clip(CircleShape)
                                    .border(2.5.dp, BondlyPurple, CircleShape)
                            )
                        }

                        Spacer(modifier = Modifier.height(28.dp))

                        PrimaryButton(
                            text = "Send Message",
                            onClick = {
                                val targetId = match.userId
                                matchedUser = null
                                onNavigateToChat(targetId)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        SecondaryButton(
                            text = "Keep Browsing",
                            onClick = { matchedUser = null },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}
