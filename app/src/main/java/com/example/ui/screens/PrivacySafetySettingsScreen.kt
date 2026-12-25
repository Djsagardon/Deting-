package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.repository.BondlyRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacySafetySettingsScreen(
    currentUserId: String,
    repository: BondlyRepository,
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val userProfile by repository.observeProfile(currentUserId).collectAsState(initial = null)

    var showOnlineStatus by remember { mutableStateOf(true) }
    var allowCallsFromMatchesOnly by remember { mutableStateOf(true) }
    var isUpdating by remember { mutableStateOf(false) }

    LaunchedEffect(userProfile) {
        userProfile?.let {
            showOnlineStatus = it.showOnlineStatus
            allowCallsFromMatchesOnly = !it.allowCallsFrom.equals("everyone", ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Privacy & Safety",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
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
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = palette.card),
                border = BorderStroke(1.dp, palette.border),
                elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Show Online Activity", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text("Let matches see when you are active on Mini Match", style = MaterialTheme.typography.bodySmall, color = palette.textMuted)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = showOnlineStatus,
                            enabled = !isUpdating && userProfile != null,
                            onCheckedChange = { checked ->
                                val base = userProfile ?: return@Switch
                                showOnlineStatus = checked
                                isUpdating = true
                                coroutineScope.launch {
                                    val res = repository.saveProfile(base.copy(showOnlineStatus = checked))
                                    isUpdating = false
                                    if (res.isSuccess) {
                                        Toast.makeText(context, "Online activity visibility saved", Toast.LENGTH_SHORT).show()
                                    } else {
                                        showOnlineStatus = base.showOnlineStatus
                                        Toast.makeText(context, res.exceptionOrNull()?.localizedMessage ?: "Could not save setting", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = TextWhite,
                                checkedTrackColor = palette.brandPrimary,
                                uncheckedThumbColor = palette.textMuted,
                                uncheckedTrackColor = palette.cardElevated
                            )
                        )
                    }

                    HorizontalDivider(color = palette.border.copy(alpha = 0.7f), thickness = 0.6.dp, modifier = Modifier.padding(vertical = 14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Only Matches Can Call", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text("Restrict incoming calls strictly to mutual matches", style = MaterialTheme.typography.bodySmall, color = palette.textMuted)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = allowCallsFromMatchesOnly,
                            enabled = !isUpdating && userProfile != null,
                            onCheckedChange = { checked ->
                                val base = userProfile ?: return@Switch
                                allowCallsFromMatchesOnly = checked
                                isUpdating = true
                                coroutineScope.launch {
                                    val newPref = if (checked) "matches" else "everyone"
                                    val res = repository.saveProfile(base.copy(allowCallsFrom = newPref))
                                    isUpdating = false
                                    if (res.isSuccess) {
                                        Toast.makeText(context, "Call preference saved", Toast.LENGTH_SHORT).show()
                                    } else {
                                        allowCallsFromMatchesOnly = !base.allowCallsFrom.equals("everyone", ignoreCase = true)
                                        Toast.makeText(context, res.exceptionOrNull()?.localizedMessage ?: "Could not save setting", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = TextWhite,
                                checkedTrackColor = palette.brandPrimary,
                                uncheckedThumbColor = palette.textMuted,
                                uncheckedTrackColor = palette.cardElevated
                            )
                        )
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = palette.card),
                border = BorderStroke(1.dp, palette.border),
                elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text("Chat Safety & Contact Protection", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.brandPrimary)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "Mini Match welcomes romantic, friendly, and respectful conversations. Before delivery, chat message text is screened automatically for abusive language, harassment, threats, phone numbers, external social media links/usernames, emails, and hashtags. Flagged messages are not delivered and may be reviewed by authorized moderators; repeated violations can lead to temporary restrictions or suspension after review. Automated screening is not perfect, and Mini Match does not secretly record voice or video calls or upload call audio/video for moderation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }
        }
        }
    }
}
