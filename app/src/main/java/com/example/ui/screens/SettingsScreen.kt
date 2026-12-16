package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.UserProfile
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.theme.*
import com.example.util.BondlyThemeMode
import com.example.util.ThemePreferenceManager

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
    onNavigateToPrivacySafety: () -> Unit,
    onNavigateToBlockedUsers: () -> Unit,
    onNavigateToAccountDeletion: () -> Unit,
    onNavigateToHelp: () -> Unit,
    onNavigateToAdmin: () -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val palette = BondlyTheme.colors
    val themeMode by ThemePreferenceManager.themeMode.collectAsState()
    var showSignOutDialog by remember { mutableStateOf(false) }
    var isVerifiedAdmin by remember(currentUserId) { mutableStateOf(false) }

    LaunchedEffect(currentUserId) {
        isVerifiedAdmin = repository.checkIsAdmin(currentUserId)
    }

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
                                    text = "Choose how Bondly looks on your device",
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

            if (isVerifiedAdmin) {
                item {
                    SectionHeader("Administration")
                    Spacer(modifier = Modifier.height(8.dp))
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.2.dp, BondlyGold.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_admin_card")
                    ) {
                        Column {
                            SettingsNavigationRow(
                                title = "Admin Dashboard",
                                subtitle = "Manage members, stats, reports, and announcements",
                                icon = Icons.Filled.AdminPanelSettings,
                                iconTint = BondlyGold,
                                onClick = onNavigateToAdmin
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
                            subtitle = "Log out of Bondly on this device",
                            icon = Icons.AutoMirrored.Filled.ExitToApp,
                            iconTint = palette.textMuted,
                            onClick = { showSignOutDialog = true }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
        }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = { Text("Sign Out of Bondly?", color = palette.textPrimary, fontWeight = FontWeight.Bold) },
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
    onClick: () -> Unit
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier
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
