package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.MemberSearchResult
import com.example.data.repository.BondlyRepository
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.util.BondlyErrorClassifier
import com.example.util.BondlyImageTier
import com.example.util.NetworkConnectivityManager
import com.example.util.NoInternetException
import com.example.ui.components.InsufficientBcoinPrompt
import com.example.util.InsufficientBcoinException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.launch
import java.util.Locale

private enum class SearchErrorCategory {
    NONE,
    NETWORK,
    PERMISSION,
    SELF_SEARCH,
    NOT_FOUND,
    GENERAL
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchByIdScreen(
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onViewProfile: (String) -> Unit,
    onStartCall: (targetUid: String, targetName: String, isVideo: Boolean) -> Unit,
    isCurrentAdmin: Boolean = false,
    onNavigateToChat: ((String) -> Unit)? = null,
    onInsufficientBcoin: (InsufficientBcoinPrompt) -> Unit = {},
    onAccountRequired: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var searchInput by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var searchResultState by remember { mutableStateOf<MemberSearchResult?>(null) }
    var hasSearched by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var errorCategory by remember { mutableStateOf(SearchErrorCategory.NONE) }
    var showFullImageViewer by remember { mutableStateOf(false) }
    var isSendingRequest by remember { mutableStateOf(false) }

    val searchResult = searchResultState?.profile
    val safeOpenProfile: (String) -> Unit = { targetUid ->
        val cleanUid = targetUid.trim()
        if (cleanUid.isNotEmpty()) {
            coroutineScope.launch {
                val active = repository.verifyPublicProfileActive(cleanUid)
                if (!active) {
                    searchResultState = null
                    searchError = "This profile is no longer available."
                    errorCategory = SearchErrorCategory.NOT_FOUND
                    Toast.makeText(context, "This profile is no longer available.", Toast.LENGTH_SHORT).show()
                } else {
                    onViewProfile(cleanUid)
                }
            }
        } else {
            Toast.makeText(context, "Unable to open this profile. Please search again.", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Search by Member ID",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
            maxWidth = 640.dp,
            imeAware = true
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            item {
                Text(
                    text = "Enter an exact Mini Match Member ID (e.g. BD979241) to view their public profile and send a match request.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchInput,
                        onValueChange = {
                            searchInput = it
                            hasSearched = false
                            searchError = null
                            errorCategory = SearchErrorCategory.NONE
                        },
                        placeholder = { Text("BD979241", color = palette.textMuted) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("search_id_input"),
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = palette.card,
                            unfocusedContainerColor = palette.card,
                            focusedBorderColor = palette.brandPrimary,
                            unfocusedBorderColor = palette.border,
                            focusedTextColor = palette.textPrimary,
                            unfocusedTextColor = palette.textPrimary,
                            cursorColor = palette.brandPrimary
                        ),
                        leadingIcon = {
                            Icon(Icons.Filled.Tag, contentDescription = null, tint = palette.brandPrimary)
                        }
                    )

                    Spacer(modifier = Modifier.width(12.dp))

                    IconButton(
                        onClick = {
                            val rawQuery = searchInput.trim()
                            if (rawQuery.isNotEmpty()) {
                                if (!NetworkConnectivityManager.isConnected()) {
                                    hasSearched = true
                                    errorCategory = SearchErrorCategory.NETWORK
                                    searchError = "No internet connection. Please connect to the internet and try again."
                                    return@IconButton
                                }
                                isSearching = true
                                hasSearched = true
                                searchError = null
                                searchResultState = null
                                errorCategory = SearchErrorCategory.NONE
                                coroutineScope.launch {
                                    try {
                                        val outcome = repository.searchMemberByIdSecure(rawQuery)
                                        outcome.onSuccess { res ->
                                            when {
                                                res.isSelf -> {
                                                    searchResultState = null
                                                    errorCategory = SearchErrorCategory.SELF_SEARCH
                                                    searchError = res.message.ifBlank { "You cannot search for your own Member ID." }
                                                }
                                                !res.found || res.profile == null -> {
                                                    searchResultState = null
                                                    errorCategory = SearchErrorCategory.NOT_FOUND
                                                    val normalizedUpper = rawQuery.uppercase(Locale.ROOT)
                                                    searchError = "No member found with ID $normalizedUpper. Please check the Member ID and try again."
                                                }
                                                else -> searchResultState = res
                                            }
                                        }.onFailure { e ->
                                            when {
                                                e is NoInternetException -> {
                                                    errorCategory = SearchErrorCategory.NETWORK
                                                    searchError = "No internet connection. Please verify your connection and retry."
                                                }
                                                e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                                                    errorCategory = SearchErrorCategory.PERMISSION
                                                    searchError = "Access denied: Missing permissions to query member index."
                                                }
                                                else -> {
                                                    errorCategory = SearchErrorCategory.GENERAL
                                                    searchError = BondlyErrorClassifier.getUserFriendlyMessage(e)
                                                }
                                            }
                                        }
                                    } finally {
                                        isSearching = false
                                    }
                                }
                            }
                        },
                        enabled = searchInput.isNotBlank() && !isSearching,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (searchInput.isNotBlank()) BondlyGradient else SolidColor(palette.border))
                            .testTag("search_submit_button")
                    ) {
                        if (isSearching) {
                            CircularProgressIndicator(color = TextWhite, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Filled.Search, contentDescription = "Search", tint = TextWhite)
                        }
                    }
                }
            }

            val resultState = searchResultState
            val result = resultState?.profile
            if (resultState != null && result != null) {
                item {
                    val isGenuineVerified = result.verificationStatus.equals("verified", ignoreCase = true) || result.isAdmin
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("search_result_card"),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.2.dp, palette.brandPrimary),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 3.dp)
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val photo = result.profilePhotoUrls.firstOrNull() ?: ""
                                BondlyNetworkImage(
                                    model = photo,
                                    contentDescription = result.displayName,
                                    tier = BondlyImageTier.AVATAR_SMALL,
                                    contentScale = ContentScale.Crop,
                                    fallbackContent = {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(palette.cardElevated),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Person,
                                                contentDescription = result.displayName,
                                                tint = palette.textMuted,
                                                modifier = Modifier.size(34.dp)
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .size(68.dp)
                                        .clip(CircleShape)
                                        .border(2.dp, palette.brandPrimary, CircleShape)
                                        .then(if (photo.isNotBlank()) Modifier.clickable { showFullImageViewer = true } else Modifier)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = if (result.age > 0) "${result.displayName}, ${result.age}" else result.displayName,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = palette.textPrimary
                                        )
                                        if (isGenuineVerified) {
                                            Spacer(modifier = Modifier.width(6.dp))
                                            VerifiedBadge()
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        UserIdChip(publicUserId = result.effectiveMemberId, showCopy = true)
                                        LevelBadge(level = result.userLevel, isAdmin = false)
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        val online = result.isVisibleOnlineTo(false)
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(if (online) OnlineGreenBright else palette.textMuted)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (online) "Online now" else "Offline",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (online) OnlineGreen else palette.textMuted
                                        )
                                    }
                                }
                            }

                            if (result.city.isNotEmpty() || result.state.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.LocationOn, contentDescription = null, tint = palette.brandPrimary, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "${result.city}${if (result.state.isNotEmpty()) ", ${result.state}" else ""}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textSecondary
                                    )
                                }
                            }

                            if (result.bio.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = result.bio,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    maxLines = 3
                                )
                            }

                            if (result.interests.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    result.interests.take(6).forEach { hobby ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = palette.cardElevated,
                                            border = BorderStroke(1.dp, palette.border)
                                        ) {
                                            Text(
                                                text = hobby,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = palette.textPrimary,
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            when {
                                resultState.isMatched -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        PrimaryButton(
                                            text = "View Profile",
                                            onClick = { safeOpenProfile(result.userId) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("search_view_profile_button")
                                        )
                                        IconButton(
                                            onClick = { onStartCall(result.userId, result.displayName, false) },
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(CircleShape)
                                                .background(palette.cardElevated)
                                                .border(1.dp, palette.border, CircleShape)
                                        ) {
                                            Icon(Icons.Filled.Call, contentDescription = "Voice Call", tint = OnlineGreen)
                                        }
                                        IconButton(
                                            onClick = { onStartCall(result.userId, result.displayName, true) },
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(CircleShape)
                                                .background(palette.cardElevated)
                                                .border(1.dp, palette.border, CircleShape)
                                        ) {
                                            Icon(Icons.Filled.Videocam, contentDescription = "Video Call", tint = palette.brandPrimary)
                                        }
                                    }
                                }
                                resultState.sentRequestStatus == "pending" -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = palette.brandPrimarySoft,
                                            border = BorderStroke(1.dp, palette.brandPrimary.copy(alpha = 0.5f)),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(Icons.Filled.HourglassTop, contentDescription = null, tint = palette.brandPrimary, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Match Request Pending", color = palette.brandPrimary, style = MaterialTheme.typography.labelLarge)
                                            }
                                        }
                                        SecondaryButton(
                                            text = "View Full Profile",
                                            onClick = { safeOpenProfile(result.userId) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("search_view_profile_button")
                                        )
                                    }
                                }
                                resultState.receivedRequestStatus == "pending" -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        PrimaryButton(
                                            text = if (isSendingRequest) "Accepting..." else "Accept Match Request",
                                            enabled = !isSendingRequest,
                                            isLoading = isSendingRequest,
                                            onClick = {
                                                isSendingRequest = true
                                                coroutineScope.launch {
                                                    val res = repository.acceptMatchRequest(result.userId)
                                                    res.onSuccess {
                                                        searchResultState = resultState.copy(isMatched = true, receivedRequestStatus = "accepted")
                                                        Toast.makeText(context, "You matched with ${result.displayName}!", Toast.LENGTH_SHORT).show()
                                                    }.onFailure { err ->
                                                        Toast.makeText(context, err.localizedMessage ?: "Failed to accept match request", Toast.LENGTH_SHORT).show()
                                                    }
                                                    isSendingRequest = false
                                                }
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("search_accept_match_button")
                                        )
                                        SecondaryButton(
                                            text = "View Full Profile",
                                            onClick = { safeOpenProfile(result.userId) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("search_view_profile_button")
                                        )
                                    }
                                }
                                else -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        PrimaryButton(
                                            text = if (isSendingRequest) "Sending Request..." else "Send Match Request",
                                            enabled = !isSendingRequest,
                                            isLoading = isSendingRequest,
                                            onClick = {
                                                if (currentUserId.isBlank()) {
                                                    onAccountRequired()
                                                    return@PrimaryButton
                                                }
                                                isSendingRequest = true
                                                coroutineScope.launch {
                                                    if (!repository.verifyPublicProfileActive(result.userId)) {
                                                        searchResultState = null
                                                        searchError = "This profile is no longer available."
                                                        errorCategory = SearchErrorCategory.NOT_FOUND
                                                        Toast.makeText(context, "This profile is no longer available.", Toast.LENGTH_SHORT).show()
                                                        isSendingRequest = false
                                                        return@launch
                                                    }
                                                    val res = repository.sendLike(result.userId)
                                                    res.onSuccess { isMutual ->
                                                        searchResultState = if (isMutual) {
                                                            resultState.copy(isMatched = true, sentRequestStatus = "accepted")
                                                        } else {
                                                            resultState.copy(sentRequestStatus = "pending")
                                                        }
                                                        val msg = if (isMutual) "It's a Match with ${result.displayName}!" else "Match request sent to ${result.displayName}!"
                                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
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
                                                            Toast.makeText(context, err.localizedMessage ?: "Could not send match request", Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                    isSendingRequest = false
                                                }
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("search_send_match_request_button")
                                        )
                                        SecondaryButton(
                                            text = "View Full Profile",
                                            onClick = { safeOpenProfile(result.userId) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("search_view_profile_button")
                                        )
                                    }
                                }
                            }

                            if (isCurrentAdmin && !resultState.isMatched) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("search_admin_actions_bar"),
                                    shape = RoundedCornerShape(16.dp),
                                    color = palette.cardElevated,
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
                                                onClick = {
                                                    val targetUid = result.userId.trim()
                                                    if (targetUid.isNotEmpty()) {
                                                        onNavigateToChat?.invoke(targetUid)
                                                    }
                                                },
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("search_admin_message_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.Chat,
                                                    contentDescription = "Direct message member",
                                                    tint = palette.brandPrimary
                                                )
                                            }
                                            IconButton(
                                                onClick = { onStartCall(result.userId, result.displayName, false) },
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("search_admin_voice_call_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Call,
                                                    contentDescription = "Direct voice call",
                                                    tint = OnlineGreen
                                                )
                                            }
                                            IconButton(
                                                onClick = { onStartCall(result.userId, result.displayName, true) },
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("search_admin_video_call_button")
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
            } else if (hasSearched && searchError != null) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        when (errorCategory) {
                            SearchErrorCategory.NETWORK -> EmptyState(
                                title = "Connection Error",
                                description = searchError ?: "Unable to connect. Please check your internet connection.",
                                icon = { Icon(Icons.Filled.WifiOff, contentDescription = null, tint = ErrorRed, modifier = Modifier.size(34.dp)) }
                            )
                            SearchErrorCategory.PERMISSION -> EmptyState(
                                title = "Access Restricted",
                                description = searchError ?: "Unable to search for this Member ID right now. Please try again.",
                                icon = { Icon(Icons.Filled.Lock, contentDescription = null, tint = WarningOrange, modifier = Modifier.size(34.dp)) }
                            )
                            SearchErrorCategory.SELF_SEARCH -> EmptyState(
                                title = "That's Your Own Member ID",
                                description = searchError ?: "You cannot search for your own Member ID.",
                                icon = { Icon(Icons.Filled.AccountCircle, contentDescription = null, tint = palette.brandPrimary, modifier = Modifier.size(34.dp)) }
                            )
                            else -> EmptyState(
                                title = "No Member Found",
                                description = searchError ?: "Double check the Mini Match Member ID (e.g. BD979241) and try again.",
                                icon = { Icon(Icons.Filled.SearchOff, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(34.dp)) }
                            )
                        }
                    }
                }
            }
        }
        }
    }

    if (showFullImageViewer && searchResult?.profilePhotoUrls?.isNotEmpty() == true) {
        FullScreenImageViewer(
            photoUrls = searchResult.profilePhotoUrls,
            initialIndex = 0,
            onDismiss = { showFullImageViewer = false }
        )
    }
}
