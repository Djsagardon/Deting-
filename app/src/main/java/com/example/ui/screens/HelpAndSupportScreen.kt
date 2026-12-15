package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpAndSupportScreen(
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Help & Safety",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("help_back_button")) {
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = palette.brandPrimarySoft,
                        border = BorderStroke(1.dp, BondlyPink.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Security, contentDescription = null, tint = BondlyPink)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    "Safe Indian Dating",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                "Bondly is designed to foster genuine bonds with dignity and privacy. Our multi-level trust progression and anti-harassment safeguards protect every member.",
                                fontSize = 13.sp,
                                color = palette.textSecondary,
                                lineHeight = 19.sp
                            )
                        }
                    }
                }

                item {
                    Text(
                        "Frequently Asked Questions",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = BondlyPink,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                item {
                    FaqCard(
                        question = "How do I unlock Voice and Video Calls?",
                        answer = "Bondly uses trust progression. Complete your profile with 5 photos and stay active for 5 days to reach Level 2 (Voice Calling). Reach 15 active days to unlock Level 3 (Video Calling)."
                    )
                }

                item {
                    FaqCard(
                        question = "Why are external phone numbers masked?",
                        answer = "For your safety, our automated filter prevents sharing phone numbers and payment links in chats. Continue communicating through Bondly's protected in-app chat, voice, and video channels."
                    )
                }

                item {
                    FaqCard(
                        question = "What should I do if someone violates guidelines?",
                        answer = "Open the member's profile or chat menu and select 'Report' or 'Block'. Our moderation team reviews every report and takes action when necessary."
                    )
                }

                item {
                    FaqCard(
                        question = "How do I search for friends?",
                        answer = "Every Bondly profile has a permanent Member ID (e.g. BD979241). Use 'Search by Member ID' in Discover or Settings to look up someone directly."
                    )
                }
            }
        }
    }
}

@Composable
private fun FaqCard(question: String, answer: String) {
    val palette = BondlyTheme.colors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                question,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                answer,
                fontSize = 13.sp,
                color = palette.textSecondary,
                lineHeight = 19.sp
            )
        }
    }
}
