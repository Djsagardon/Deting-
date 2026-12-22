package com.example.ui.screens

import android.content.Intent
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
import androidx.compose.ui.unit.sp
import com.example.data.model.BcoinWalletState
import com.example.data.model.UserProfile
import com.example.ui.components.*
import com.example.ui.theme.*
import com.example.util.BcoinPolicy
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier
import com.example.util.ShareMessageFormatter
import com.example.util.UserLevelManager

private data class ProfileCompletionSummary(
    val completedChecks: Int,
    val totalChecks: Int,
    val percentage: Int,
    val nextTip: String?,
    val nextTipIsPhoto: Boolean
)

private fun computeProfileCompletion(profile: UserProfile, photoCount: Int): ProfileCompletionSummary {
    val checks = listOf(
        Triple(profile.displayName.isNotBlank() && profile.age >= 18, "Complete your name & age", false),
        Triple(photoCount >= 1, "Add a profile photo to stand out", true),
        Triple(photoCount >= 3, "Add at least 3 photos for better matches", true),
        Triple(profile.bio.trim().length >= 20, "Write a short bio about yourself", false),
        Triple(profile.city.isNotBlank(), "Add your city so nearby matches find you", false),
        Triple(profile.gender.isNotBlank() && profile.datingPreference.isNotBlank(), "Set your gender & match preference", false),
        Triple(profile.interests.size >= 3, "Choose at least 3 interests or hobbies", false)
    )
    val done = checks.count { it.first }
    val total = checks.size
    val pct = ((done.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
    val firstMissing = checks.firstOrNull { !it.first }
    return ProfileCompletionSummary(
        completedChecks = done,
        totalChecks = total,
        percentage = pct,
        nextTip = firstMissing?.second,
        nextTipIsPhoto = firstMissing?.third == true
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    currentUserId: String,
    userProfile: UserProfile?,
    onNavigateToSettings: () -> Unit,
    isCurrentAdmin: Boolean = false,
    bcoinWalletState: BcoinWalletState = BcoinWalletState.NotInitialized,
    onNavigateToBcoinCenter: () -> Unit = {},
    onNavigateToEditProfile: () -> Unit = {},
    onNavigateToPhotoManagement: () -> Unit = {},
    onNavigateToPrivacySafety: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current

    if (userProfile == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background),
            contentAlignment = Alignment.Center
        ) {
            LoadingState(message = "Loading your profile...")
        }
        return
    }

    val profile = userProfile
    val progression = remember(profile) { UserLevelManager.calculateProgression(profile) }
    val photos = remember(profile.profilePhotoUrls) {
        profile.profilePhotoUrls.filter { it.isNotBlank() }
    }
    val memberId = profile.effectiveMemberId
    val isGenuineVerified = remember(profile.verificationStatus, profile.isAdmin, isCurrentAdmin) {
        profile.verificationStatus.equals("verified", ignoreCase = true) || profile.isAdmin || isCurrentAdmin
    }
    val completion = remember(profile, photos.size) {
        computeProfileCompletion(profile, photos.size)
    }

    var selectedPhotoIndex by remember { mutableIntStateOf(0) }
    var showFullScreenViewer by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.background)
                .statusBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "My Profile",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = palette.textPrimary
                )
                if (memberId.isNotEmpty()) {
                    Text(
                        text = "ID $memberId",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onNavigateToEditProfile,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(palette.card)
                        .border(1.dp, palette.border, CircleShape)
                        .testTag("profile_edit_top_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "Edit Profile",
                        tint = palette.brandPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = onNavigateToSettings,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(palette.card)
                        .border(1.dp, palette.border, CircleShape)
                        .testTag("settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = "Settings",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            // 1. Hero Swipeable Photo Gallery
            item {
                if (photos.isEmpty()) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp)
                            .clickable(onClick = onNavigateToPhotoManagement)
                            .testTag("profile_empty_photos_card"),
                        shape = RoundedCornerShape(28.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(palette.brandPrimarySoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AddAPhoto,
                                    contentDescription = "Add profile photos",
                                    tint = palette.brandPrimary,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Add your best photos",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Profiles with clear photos get significantly more genuine matches.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            PrimaryButton(
                                text = "Add Photos",
                                onClick = onNavigateToPhotoManagement,
                                modifier = Modifier.widthIn(min = 160.dp)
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
                                    contentDescription = "Profile photo ${page + 1} of ${photos.size}",
                                    tier = BondlyImageTier.PROFILE_HERO,
                                    contentScale = ContentScale.Crop,
                                    showRetryOnError = true,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        // Subtle top scrim & progress bars
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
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

                        // Bottom gradient overlay with Name, Age, Location, Badges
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
                                                append(profile.displayName.ifBlank { "Bondly Member" })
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
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val locationText = listOf(profile.city, profile.state)
                                            .filter { it.isNotBlank() }
                                            .joinToString(", ")
                                            .ifEmpty { "Location not set" }
                                        Icon(
                                            imageVector = Icons.Filled.LocationOn,
                                            contentDescription = null,
                                            tint = BondlyRose,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = locationText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = TextWhite.copy(alpha = 0.9f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0x88000000),
                                    border = BorderStroke(1.dp, TextWhite.copy(alpha = 0.2f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PhotoLibrary,
                                            contentDescription = null,
                                            tint = TextWhite,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Text(
                                            text = "${pagerState.currentPage + 1}/${photos.size}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextWhite
                                        )
                                    }
                                }
                            }
                        }

                        // Manage photos shortcut floating chip
                        Surface(
                            onClick = onNavigateToPhotoManagement,
                            shape = CircleShape,
                            color = Color(0x990C0B13),
                            border = BorderStroke(1.dp, TextWhite.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 24.dp, end = 14.dp)
                                .size(40.dp)
                                .testTag("profile_manage_photos_fab")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Filled.AddAPhoto,
                                    contentDescription = "Manage Photos",
                                    tint = TextWhite,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Identity & Member ID Action Bar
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
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                UserIdChip(publicUserId = memberId.ifEmpty { "Assigning ID..." })
                                LevelBadge(level = profile.userLevel, isAdmin = isCurrentAdmin)
                            }

                            IconButton(
                                onClick = {
                                    if (memberId.isNotEmpty()) {
                                        val shareIntent = Intent().apply {
                                            action = Intent.ACTION_SEND
                                            putExtra(Intent.EXTRA_TEXT, ShareMessageFormatter.formatMemberIdInvite(memberId))
                                            type = "text/plain"
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Share Member ID"))
                                    }
                                },
                                enabled = memberId.isNotEmpty(),
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(palette.brandPrimarySoft)
                                    .testTag("profile_share_id_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Share,
                                    contentDescription = "Share Member ID",
                                    tint = if (memberId.isNotEmpty()) palette.brandPrimary else palette.textMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Quick Action Buttons Grid
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ProfileQuickActionTile(
                                icon = Icons.Filled.Edit,
                                label = "Edit Profile",
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("quick_action_edit_profile"),
                                onClick = onNavigateToEditProfile
                            )
                            ProfileQuickActionTile(
                                icon = Icons.Filled.PhotoLibrary,
                                label = "Photos (${photos.size})",
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("quick_action_manage_photos"),
                                onClick = onNavigateToPhotoManagement
                            )
                            ProfileQuickActionTile(
                                icon = Icons.Filled.Shield,
                                label = "Safety",
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("quick_action_privacy_safety"),
                                onClick = onNavigateToPrivacySafety
                            )
                        }
                    }
                }
            }

            // 2b. Bcoin Wallet Entry Card
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable(onClick = onNavigateToBcoinCenter)
                        .testTag("profile_bcoin_center_card"),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, BondlyGold.copy(alpha = 0.45f)),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(BondlyGold.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MonetizationOn,
                                contentDescription = "Bcoin Center",
                                tint = BondlyGold,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Bcoin Center",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = when (bcoinWalletState) {
                                    is BcoinWalletState.Loading -> "Syncing balance..."
                                    is BcoinWalletState.Error -> "Tap to retry loading wallet"
                                    is BcoinWalletState.Ready -> "${BcoinPolicy.formatAmount(bcoinWalletState.wallet.balance)} available"
                                    is BcoinWalletState.NotInitialized -> "0 Bcoin • View wallet & history"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = palette.brandPrimarySoft
                        ) {
                            Text(
                                text = "Open",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.brandPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            // 3. Honest Profile Completion Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (completion.percentage == 100) Icons.Filled.CheckCircle else Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = if (completion.percentage == 100) OnlineGreen else palette.brandPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Profile Strength",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                            }
                            Text(
                                text = "${completion.percentage}%",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (completion.percentage == 100) OnlineGreen else palette.brandPrimary
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        LinearProgressIndicator(
                            progress = { completion.percentage / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = if (completion.percentage == 100) OnlineGreen else palette.brandPrimary,
                            trackColor = palette.cardElevated
                        )

                        if (completion.nextTip != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.cardElevated)
                                    .clickable {
                                        if (completion.nextTipIsPhoto) onNavigateToPhotoManagement()
                                        else onNavigateToEditProfile()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = completion.nextTip,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textSecondary,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (completion.nextTipIsPhoto) "Add" else "Update",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = palette.brandPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "All key profile details are filled in and looking great.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                        }
                    }
                }
            }

            // 4. About Me / Bio Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "About Me",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            TextButton(onClick = onNavigateToEditProfile) {
                                Text(
                                    text = if (profile.bio.isBlank()) "Add Bio" else "Edit",
                                    color = palette.brandPrimary,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        if (profile.bio.isNotBlank()) {
                            Text(
                                text = profile.bio,
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.textSecondary
                            )
                        } else {
                            Text(
                                text = "Share a bit about your personality, passions, or what you're looking for on Bondly.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textMuted
                            )
                        }
                    }
                }
            }

            // 5. Interests & Hobbies Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Interests & Hobbies",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            TextButton(onClick = onNavigateToEditProfile) {
                                Text(
                                    text = if (profile.interests.isEmpty()) "Add" else "Edit",
                                    color = palette.brandPrimary,
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        if (profile.interests.isEmpty()) {
                            Text(
                                text = "No interests selected yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textMuted
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                profile.interests.forEach { hobby ->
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
                                            text = hobby,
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

            // 6. Personal Details Card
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
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = "Personal Details",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )

                        ProfileDetailItem(
                            icon = Icons.Filled.Person,
                            label = "Gender",
                            value = profile.gender.ifEmpty { "Not set" }
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                        ProfileDetailItem(
                            icon = Icons.Filled.Favorite,
                            label = "Looking For",
                            value = profile.datingPreference.ifEmpty { "Everyone" }
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                        ProfileDetailItem(
                            icon = Icons.Filled.LocationOn,
                            label = "Location",
                            value = listOf(profile.city, profile.state)
                                .filter { it.isNotBlank() }
                                .joinToString(", ")
                                .ifEmpty { "Not set" }
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.6f))
                        ProfileDetailItem(
                            icon = Icons.Filled.VerifiedUser,
                            label = "Verification",
                            value = if (isGenuineVerified) "Verified" else "Standard Member"
                        )
                    }
                }
            }

            // 7. Trust & Calling Level Progression Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Trust & Calling Level",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            LevelBadge(level = profile.userLevel, isAdmin = isCurrentAdmin)
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = if (isCurrentAdmin) "Bondly Exclusive Account" else progression.currentLevelName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (isCurrentAdmin) BondlyGold else palette.brandPrimary
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        LinearProgressIndicator(
                            progress = { progression.overallProgressFraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = palette.brandPrimary,
                            trackColor = palette.cardElevated
                        )

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FeatureUnlockPill(
                                label = "Voice Calling",
                                unlocked = progression.isVoiceCallAllowed,
                                modifier = Modifier.weight(1f)
                            )
                            FeatureUnlockPill(
                                label = "Video Calling",
                                unlocked = progression.isVideoCallAllowed,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
        }
    }

    if (showFullScreenViewer && photos.isNotEmpty()) {
        FullScreenImageViewer(
            photoUrls = photos,
            initialIndex = selectedPhotoIndex,
            onDismiss = { showFullScreenViewer = false }
        )
    }
}

@Composable
private fun ProfileQuickActionTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = BondlyTheme.colors
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 66.dp),
        shape = RoundedCornerShape(16.dp),
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = palette.brandPrimary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FeatureUnlockPill(
    label: String,
    unlocked: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (unlocked) palette.successSoft else palette.cardElevated)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (unlocked) Icons.Filled.CheckCircle else Icons.Filled.Lock,
            contentDescription = null,
            tint = if (unlocked) OnlineGreen else palette.textMuted,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (unlocked) palette.textPrimary else palette.textMuted
        )
    }
}

@Composable
private fun ProfileDetailItem(
    icon: ImageVector,
    label: String,
    value: String
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.brandPrimarySoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = palette.brandPrimary,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textMuted
            )
        }
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary
        )
    }
}
