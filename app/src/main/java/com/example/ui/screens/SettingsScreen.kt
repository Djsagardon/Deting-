package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ads.BondlyAdManager
import com.example.ads.ConsentManager
import com.example.ads.findActivity
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.theme.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontFamily
import com.example.service.BondlyFirebaseMessagingService
import com.example.util.AppLinksConfig
import com.example.util.AppVersionInfo
import com.example.util.BondlyThemeMode
import com.example.util.PushDiagnosticHelper
import com.example.util.ThemePreferenceManager
import com.example.util.TokenRegistrationStatus
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.tasks.await

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    currentUserId: String,
    userProfile: UserProfile?,
    repository: BondlyRepository,
    onBack: () -> Unit,
    onNavigateToEditProfile: () -> Unit,
    onNavigateToPhotoManagement: () -> Unit,
    onNavigateToCallHistory: () -> Unit,
    onNavigateToBcoinCenter: () -> Unit = {},
    bcoinBalanceLabel: String = "View balance and transaction history",
    onNavigateToPrivacySafety: () -> Unit,
    onNavigateToBlockedUsers: () -> Unit,
    onNavigateToAccountDeletion: () -> Unit,
    onNavigateToHelp: () -> Unit,
    onNavigateToTerms: () -> Unit = {},
    onNavigateToPrivacyPolicy: () -> Unit = {},
    onNavigateToContactUs: () -> Unit = {},
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val palette = BondlyTheme.colors
    val themeMode by ThemePreferenceManager.themeMode.collectAsState()
    val isPrivacyOptionsRequired by ConsentManager.isPrivacyOptionsRequired.collectAsState()
    var showSignOutDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Settings",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back_button")) {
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
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            // Appearance Section (Dark / Light / System Theme Switcher)
            item {
                SectionHeader("Appearance")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(palette.brandPrimarySoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (palette.isDark) Icons.Filled.DarkMode else Icons.Filled.LightMode,
                                    contentDescription = null,
                                    tint = palette.brandPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Theme Mode",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                                Text(
                                    text = "Choose how Mini Match looks on your device",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.textMuted
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ThemeModeOptionChip(
                                label = "System",
                                icon = Icons.Filled.SettingsBrightness,
                                selected = themeMode == BondlyThemeMode.SYSTEM,
                                onClick = { ThemePreferenceManager.setThemeMode(context, BondlyThemeMode.SYSTEM) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_mode_system")
                            )
                            ThemeModeOptionChip(
                                label = "Light",
                                icon = Icons.Filled.LightMode,
                                selected = themeMode == BondlyThemeMode.LIGHT,
                                onClick = { ThemePreferenceManager.setThemeMode(context, BondlyThemeMode.LIGHT) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_mode_light")
                            )
                            ThemeModeOptionChip(
                                label = "Dark",
                                icon = Icons.Filled.DarkMode,
                                selected = themeMode == BondlyThemeMode.DARK,
                                onClick = { ThemePreferenceManager.setThemeMode(context, BondlyThemeMode.DARK) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_mode_dark")
                            )
                        }
                    }
                }
            }

            // Profile & Media Section
            item {
                SectionHeader("Profile & Media")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SettingsNavigationRow(
                            title = "Edit Profile Details",
                            subtitle = "Update bio, city, hobbies and dating preferences",
                            icon = Icons.Filled.Edit,
                            iconTint = palette.brandPrimary,
                            onClick = onNavigateToEditProfile
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                        SettingsNavigationRow(
                            title = "Manage Photos (5 Slots)",
                            subtitle = "Add, reorder or update your profile photos",
                            icon = Icons.Filled.PhotoLibrary,
                            iconTint = BondlyPurple,
                            onClick = onNavigateToPhotoManagement
                        )
                    }
                }
            }

            // Wallet & Rewards Section
            item {
                SectionHeader("Bcoin Wallet")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SettingsNavigationRow(
                            title = "Bcoin Center",
                            subtitle = bcoinBalanceLabel,
                            icon = Icons.Filled.MonetizationOn,
                            iconTint = BondlyGold,
                            onClick = onNavigateToBcoinCenter,
                            modifier = Modifier.testTag("settings_bcoin_center_row")
                        )
                    }
                }
            }

            // Calls & Activity Section
            item {
                SectionHeader("Calls & Privacy")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SettingsNavigationRow(
                            title = "Call History",
                            subtitle = "Review recent voice and video calls",
                            icon = Icons.Filled.Call,
                            iconTint = OnlineGreen,
                            onClick = onNavigateToCallHistory
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                        SettingsNavigationRow(
                            title = "Privacy & Safety",
                            subtitle = "Control who can call and see your online status",
                            icon = Icons.Filled.Security,
                            iconTint = SuperLikeBlue,
                            onClick = onNavigateToPrivacySafety
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                        SettingsNavigationRow(
                            title = "Blocked Members",
                            subtitle = "Manage restricted accounts",
                            icon = Icons.Filled.Block,
                            iconTint = ErrorRed,
                            onClick = onNavigateToBlockedUsers
                        )
                    }
                }
            }

            // Community & Help Section
            item {
                SectionHeader("Community & Safety")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SettingsNavigationRow(
                            title = "Help, Guidelines & Safety",
                            subtitle = "Anti-harassment rules and safe dating practices",
                            icon = Icons.Filled.HelpOutline,
                            iconTint = BondlyGold,
                            onClick = onNavigateToHelp
                        )
                    }
                }
            }

            // Legal & Support Section
            item {
                SectionHeader("Legal & Support")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SettingsNavigationRow(
                            title = "Terms and Conditions",
                            subtitle = "Terms of use, Bcoin, ads, and community standards",
                            icon = Icons.Filled.Gavel,
                            iconTint = BondlyPurple,
                            onClick = onNavigateToTerms,
                            modifier = Modifier.testTag("settings_terms_row")
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                        SettingsNavigationRow(
                            title = "Privacy Policy",
                            subtitle = "How Mini Match collects, uses, and protects your data",
                            icon = Icons.Filled.PrivacyTip,
                            iconTint = SuperLikeBlue,
                            onClick = onNavigateToPrivacyPolicy,
                            modifier = Modifier.testTag("settings_privacy_policy_row")
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                        SettingsNavigationRow(
                            title = "Contact Us",
                            subtitle = "Support email, hours and safety reporting info",
                            icon = Icons.Filled.SupportAgent,
                            iconTint = palette.brandPrimary,
                            onClick = onNavigateToContactUs,
                            modifier = Modifier.testTag("settings_contact_us_row")
                        )
                        if (isPrivacyOptionsRequired) {
                            HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                            SettingsNavigationRow(
                                title = "Ad Privacy Options",
                                subtitle = "Manage your ad privacy preferences",
                                icon = Icons.Filled.Policy,
                                iconTint = BondlyGold,
                                onClick = {
                                    val activity = context.findActivity()
                                    if (activity != null) {
                                        ConsentManager.showPrivacyOptionsForm(activity) { err ->
                                            BondlyAdManager.onConsentUpdated(context)
                                            if (err != null) {
                                                Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("settings_ad_privacy_options_row")
                            )
                        }
                    }
                }
            }

            // Account Actions
            item {
                SectionHeader("Account")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        SettingsNavigationRow(
                            title = "Delete Account",
                            subtitle = "Permanently remove your profile and chats",
                            icon = Icons.Filled.DeleteForever,
                            iconTint = ErrorRed,
                            onClick = onNavigateToAccountDeletion
                        )
                        HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                        SettingsNavigationRow(
                            title = "Sign Out",
                            subtitle = "Log out of Mini Match on this device",
                            icon = Icons.AutoMirrored.Filled.ExitToApp,
                            iconTint = palette.textMuted,
                            onClick = { showSignOutDialog = true }
                        )
                    }
                }
            }

            // Follow Bondly Social Media Section
            item {
                SectionHeader("Follow Mini Match")
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = palette.card),
                    border = BorderStroke(1.dp, palette.border),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SocialFollowButton(
                                label = "Follow",
                                contentDesc = "Follow Mini Match on Instagram",
                                onClick = {
                                    openSocialPage(
                                        context = context,
                                        platform = "Instagram",
                                        url = AppLinksConfig.INSTAGRAM_URL,
                                        appPackage = "com.instagram.android"
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("social_follow_instagram"),
                                logo = { InstagramLogo(modifier = Modifier.size(28.dp)) }
                            )
                            SocialFollowButton(
                                label = "Follow",
                                contentDesc = "Follow Mini Match on Facebook",
                                onClick = {
                                    openSocialPage(
                                        context = context,
                                        platform = "Facebook",
                                        url = AppLinksConfig.FACEBOOK_URL,
                                        appPackage = "com.facebook.katana"
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("social_follow_facebook"),
                                logo = { FacebookLogo(modifier = Modifier.size(28.dp)) }
                            )
                            SocialFollowButton(
                                label = "Follow",
                                contentDesc = "Follow Mini Match on YouTube",
                                onClick = {
                                    openSocialPage(
                                        context = context,
                                        platform = "YouTube",
                                        url = AppLinksConfig.YOUTUBE_URL,
                                        appPackage = "com.google.android.youtube"
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("social_follow_youtube"),
                                logo = { YouTubeLogo(modifier = Modifier.size(28.dp)) }
                            )
                        }
                        if (
                            !AppLinksConfig.isValidHttpUrl(AppLinksConfig.INSTAGRAM_URL) &&
                            !AppLinksConfig.isValidHttpUrl(AppLinksConfig.FACEBOOK_URL) &&
                            !AppLinksConfig.isValidHttpUrl(AppLinksConfig.YOUTUBE_URL)
                        ) {
                            Text(
                                text = "Official social links will activate once configured.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                        }
                    }
                }
            }

            // Read-Only Push Diagnostics Section (privacy-safe: zero raw tokens or UIDs)
            item {
                PushDiagnosticsCard(
                    currentUserId = currentUserId,
                    userProfile = userProfile
                )
            }

            item {
                val installedVersion = remember(context) { AppVersionInfo.read(context) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = AppVersionInfo.formatLabel(installedVersion),
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.textMuted,
                        modifier = Modifier.testTag("settings_app_version_text")
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = context.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textMuted.copy(alpha = 0.7f)
                    )
                }
            }
        }
        }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = { Text("Sign Out of Mini Match?", color = palette.textPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("You can sign back in at any time with your Google account.", color = palette.textSecondary) },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutDialog = false
                        onSignOut()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed)
                ) {
                    Text("Sign Out", color = TextWhite)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) {
                    Text("Cancel", color = palette.textMuted)
                }
            },
            containerColor = palette.card
        )
    }
}

@Composable
private fun PushDiagnosticsCard(
    currentUserId: String,
    userProfile: UserProfile?
) {
    val context = LocalContext.current
    val palette = BondlyTheme.colors
    var deviceFingerprint by remember(currentUserId) { mutableStateOf("") }
    var lastSyncedFingerprint by remember(currentUserId) { mutableStateOf("") }
    var lastSyncedAtMs by remember(currentUserId) { mutableStateOf(0L) }
    var isLoaded by remember(currentUserId) { mutableStateOf(false) }
    var notificationsGranted by remember {
        mutableStateOf(PushDiagnosticHelper.isPostNotificationsGranted(context))
    }
    var playServicesStatus by remember {
        mutableStateOf(PushDiagnosticHelper.getPlayServicesStatus(context))
    }
    var channelDiagnostics by remember {
        mutableStateOf(PushDiagnosticHelper.getChannelDiagnostics(context))
    }
    var backgroundDiagnostic by remember {
        mutableStateOf(PushDiagnosticHelper.getBackgroundRestrictionDiagnostic(context))
    }

    LaunchedEffect(currentUserId) {
        notificationsGranted = PushDiagnosticHelper.isPostNotificationsGranted(context)
        playServicesStatus = PushDiagnosticHelper.getPlayServicesStatus(context)
        channelDiagnostics = PushDiagnosticHelper.getChannelDiagnostics(context)
        backgroundDiagnostic = PushDiagnosticHelper.getBackgroundRestrictionDiagnostic(context)
        val liveToken = try {
            FirebaseMessaging.getInstance().token.await()
        } catch (_: Exception) {
            null
        }
        val lastSynced = if (currentUserId.isNotBlank()) {
            BondlyFirebaseMessagingService.getLastSyncedToken(context, currentUserId)
        } else {
            null
        }
        lastSyncedAtMs = if (currentUserId.isNotBlank()) {
            BondlyFirebaseMessagingService.getLastSyncedTokenTimestamp(context, currentUserId)
        } else {
            0L
        }
        deviceFingerprint = PushDiagnosticHelper.computeTokenFingerprint(liveToken)
        lastSyncedFingerprint = PushDiagnosticHelper.computeTokenFingerprint(lastSynced)
        isLoaded = true
    }

    val registeredFingerprints = remember(userProfile?.fcmTokens) {
        userProfile?.fcmTokens
            .orEmpty()
            .mapNotNull { PushDiagnosticHelper.computeTokenFingerprint(it).takeIf { fp -> fp.isNotEmpty() } }
            .toSet()
    }
    val registrationStatus = remember(isLoaded, deviceFingerprint, lastSyncedFingerprint, registeredFingerprints) {
        if (!isLoaded) {
            TokenRegistrationStatus.LOADING
        } else {
            PushDiagnosticHelper.evaluateRegistrationStatus(
                deviceTokenFingerprint = deviceFingerprint,
                lastSyncedTokenFingerprint = lastSyncedFingerprint,
                registeredFingerprints = registeredFingerprints
            )
        }
    }

    val bgRestrictionText = remember(backgroundDiagnostic) {
        when (backgroundDiagnostic.isBackgroundRestricted) {
            true -> "Restricted"
            false -> "Not restricted"
            null -> "Unavailable"
        }
    }
    val batteryOptText = remember(backgroundDiagnostic) {
        when (backgroundDiagnostic.isIgnoringBatteryOptimizations) {
            true -> "Unrestricted"
            false -> "Optimized"
            null -> "Unavailable"
        }
    }

    Column {
        SectionHeader("Push Diagnostics (Read-Only)")
        Spacer(modifier = Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = palette.card),
            border = BorderStroke(1.dp, palette.border),
            elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_push_diagnostics_card")
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Token Fingerprint (SHA-256)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted
                    )
                    SelectionContainer {
                        Text(
                            text = when {
                                !isLoaded -> "Checking..."
                                deviceFingerprint.isNotEmpty() -> deviceFingerprint
                                else -> "Unavailable"
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                            modifier = Modifier.testTag("settings_push_fingerprint_text")
                        )
                    }
                }
                HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                DiagnosticStatusRow(
                    label = "Registration Status",
                    value = registrationStatus.label,
                    valueColor = when (registrationStatus) {
                        TokenRegistrationStatus.MATCHES_SERVER -> OnlineGreen
                        TokenRegistrationStatus.LOADING -> palette.textMuted
                        else -> BondlyGold
                    },
                    testTag = "settings_push_registration_status_text"
                )
                HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                DiagnosticStatusRow(
                    label = "Last Token Sync",
                    value = if (!isLoaded) "Checking..." else PushDiagnosticHelper.formatTimestamp(lastSyncedAtMs),
                    valueColor = if (lastSyncedAtMs > 0L) palette.textPrimary else palette.textMuted,
                    testTag = "settings_push_last_sync_text"
                )
                HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                DiagnosticStatusRow(
                    label = "POST_NOTIFICATIONS",
                    value = if (notificationsGranted) "Granted" else "Not granted",
                    valueColor = if (notificationsGranted) OnlineGreen else ErrorRed,
                    testTag = "settings_push_permission_text"
                )
                HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                DiagnosticStatusRow(
                    label = "Google Play Services",
                    value = playServicesStatus.second,
                    valueColor = if (playServicesStatus.first) OnlineGreen else ErrorRed,
                    testTag = "settings_push_play_services_text"
                )
                HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                DiagnosticStatusRow(
                    label = "Background Restriction",
                    value = bgRestrictionText,
                    valueColor = when (backgroundDiagnostic.isBackgroundRestricted) {
                        false -> OnlineGreen
                        true -> ErrorRed
                        null -> palette.textMuted
                    },
                    testTag = "settings_push_background_restriction_text"
                )
                DiagnosticStatusRow(
                    label = "Battery Optimization",
                    value = batteryOptText,
                    valueColor = when (backgroundDiagnostic.isIgnoringBatteryOptimizations) {
                        true -> OnlineGreen
                        false -> BondlyGold
                        null -> palette.textMuted
                    },
                    testTag = "settings_push_battery_opt_text"
                )
                DiagnosticStatusRow(
                    label = "App Standby Bucket",
                    value = backgroundDiagnostic.standbyBucketLabel,
                    valueColor = palette.textPrimary,
                    testTag = "settings_push_standby_bucket_text"
                )
                HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp)
                Text(
                    text = "Notification Channels",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textMuted
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.testTag("settings_push_channels_section")
                ) {
                    channelDiagnostics.forEach { channel ->
                        DiagnosticStatusRow(
                            label = channel.label,
                            value = channel.statusLabel,
                            valueColor = if (channel.isHealthy) OnlineGreen else ErrorRed,
                            testTag = "settings_push_channel_${channel.channelId}"
                        )
                    }
                }
                Text(
                    text = "Only a 12-character SHA-256 hash is shown. Compare it with acceptedDiagnostics in GitHub Actions logs. No raw tokens or user IDs are displayed.",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textMuted
                )
            }
        }
    }
}

@Composable
private fun DiagnosticStatusRow(
    label: String,
    value: String,
    valueColor: Color,
    testTag: String
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textMuted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun ThemeModeOptionChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = BondlyTheme.colors
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) palette.brandPrimarySoft else palette.cardElevated,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) palette.brandPrimary else palette.border
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) palette.brandPrimary else palette.textMuted,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) palette.brandPrimary else palette.textPrimary
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    val palette = BondlyTheme.colors
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = palette.brandPrimary,
        letterSpacing = 0.9.sp,
        modifier = Modifier.padding(start = 6.dp)
    )
}

@Composable
private fun SettingsNavigationRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(20.dp)
        )
    }
}

private fun openSocialPage(
    context: Context,
    platform: String,
    url: String,
    appPackage: String
) {
    val trimmed = url.trim()
    if (!AppLinksConfig.isValidHttpUrl(trimmed)) {
        Toast.makeText(
            context,
            "Official $platform link is not configured yet.",
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    val uri = Uri.parse(trimmed)
    try {
        val appIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(appPackage)
        }
        context.startActivity(appIntent)
    } catch (_: Exception) {
        try {
            val browserIntent = Intent(Intent.ACTION_VIEW, uri)
            context.startActivity(browserIntent)
        } catch (_: Exception) {
            Toast.makeText(context, "Unable to open $platform right now.", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun SocialFollowButton(
    label: String,
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    logo: @Composable () -> Unit
) {
    val palette = BondlyTheme.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = palette.cardElevated,
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier.heightIn(min = 76.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier.size(30.dp),
                contentAlignment = Alignment.Center
            ) {
                logo()
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun InstagramLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val gradient = Brush.linearGradient(
            colors = listOf(Color(0xFFFEDA75), Color(0xFFFA7E1E), Color(0xFFD62976), Color(0xFF962FBF), Color(0xFF4F5BD5)),
            start = Offset(0f, h),
            end = Offset(w, 0f)
        )
        drawRoundRect(
            brush = gradient,
            cornerRadius = CornerRadius(w * 0.28f, h * 0.28f),
            size = size
        )
        val inset = w * 0.18f
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(inset, inset),
            size = Size(w - inset * 2f, h - inset * 2f),
            cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
            style = Stroke(width = w * 0.08f)
        )
        drawCircle(
            color = Color.White,
            radius = w * 0.16f,
            center = Offset(w / 2f, h / 2f),
            style = Stroke(width = w * 0.08f)
        )
        drawCircle(
            color = Color.White,
            radius = w * 0.055f,
            center = Offset(w * 0.70f, h * 0.30f)
        )
    }
}

@Composable
private fun FacebookLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawCircle(
            color = Color(0xFF1877F2),
            radius = minOf(w, h) / 2f,
            center = Offset(w / 2f, h / 2f)
        )
        val fPath = Path().apply {
            moveTo(w * 0.62f, h * 0.26f)
            lineTo(w * 0.56f, h * 0.26f)
            cubicTo(w * 0.48f, h * 0.26f, w * 0.46f, h * 0.32f, w * 0.46f, h * 0.40f)
            lineTo(w * 0.46f, h * 0.90f)
        }
        drawPath(
            path = fPath,
            color = Color.White,
            style = Stroke(width = w * 0.13f, cap = StrokeCap.Round)
        )
        drawLine(
            color = Color.White,
            start = Offset(w * 0.34f, h * 0.52f),
            end = Offset(w * 0.64f, h * 0.52f),
            strokeWidth = w * 0.12f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun YouTubeLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val rectTop = h * 0.16f
        val rectHeight = h * 0.68f
        drawRoundRect(
            color = Color(0xFFFF0000),
            topLeft = Offset(0f, rectTop),
            size = Size(w, rectHeight),
            cornerRadius = CornerRadius(w * 0.20f, w * 0.20f)
        )
        val playTriangle = Path().apply {
            moveTo(w * 0.40f, h * 0.34f)
            lineTo(w * 0.68f, h * 0.50f)
            lineTo(w * 0.40f, h * 0.66f)
            close()
        }
        drawPath(path = playTriangle, color = Color.White)
    }
}

