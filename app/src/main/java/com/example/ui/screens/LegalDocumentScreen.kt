package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.theme.*
import com.example.util.AppLinksConfig

enum class LegalDocumentType {
    TERMS_AND_CONDITIONS,
    PRIVACY_POLICY
}

private data class LegalSection(
    val heading: String,
    val body: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LegalDocumentScreen(
    type: LegalDocumentType,
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors
    val isTerms = type == LegalDocumentType.TERMS_AND_CONDITIONS
    val title = if (isTerms) "Terms & Conditions" else "Privacy Policy"
    val contactLine = AppLinksConfig.SUPPORT_EMAIL.trim()
        .ifBlank { "[Official support email not yet configured — add before public launch]" }

    val sections = if (isTerms) {
        listOf(
            LegalSection(
                "1. Eligibility (18+ Only)",
                "You must be at least 18 years old and legally able to enter into a binding agreement to create or use a Mini Match account."
            ),
            LegalSection(
                "2. Respectful Conduct & Community Safety",
                "Mini Match is built for genuine, respectful connections. Harassment, hate speech, impersonation, scams, unsolicited explicit content, threats, spam, and unlawful activity are strictly prohibited."
            ),
            LegalSection(
                "3. Account Security & Member IDs",
                "You are responsible for safeguarding your Google account sign-in and all activity under your Mini Match profile. Member IDs are permanently assigned to protect account identity and prevent abuse."
            ),
            LegalSection(
                "4. Photos & Verification Checks",
                "You must upload genuine photographs of yourself that you have the right to share. During onboarding, Mini Match runs an on-device live selfie check as a preliminary anti-impersonation step. This free-tier check is not a guarantee of another member's identity."
            ),
            LegalSection(
                "5. Service Availability & Usage Limits",
                "Certain features—such as daily discovery suggestions, messaging limits, and voice/video calling eligibility—are subject to trust levels and fair-use limits designed to keep the platform safe and available."
            ),
            LegalSection(
                "6. Moderation, Suspension & Termination",
                "Accounts that violate these Terms or Community Guidelines may be warned, restricted, suspended, or permanently removed. You may delete your account at any time from Settings."
            ),
            LegalSection(
                "7. Disclaimers & Liability",
                "Mini Match is provided on an \"as is\" basis without warranties of uninterrupted availability, match outcomes, or verification accuracy. Always exercise caution when communicating with or meeting people in person."
            ),
            LegalSection(
                "8. Updates to These Terms",
                "These Terms may be revised prior to public release and periodically thereafter. Continued use of Mini Match after updated Terms are published signifies acceptance."
            ),
            LegalSection(
                "9. Contact Information",
                "For legal or policy questions once published, contact Mini Match support at: $contactLine"
            )
        )
    } else {
        listOf(
            LegalSection(
                "1. Information We Collect",
                "When you use Mini Match, we process your Google account identifier, display name, date of birth/age, gender, dating preferences, city/state, bio, interests, Member ID, uploaded profile photos (up to 5), match and chat records, call session details, and device notification identifier."
            ),
            LegalSection(
                "2. Live Selfie & Face Check Processing",
                "With your explicit consent during registration, Mini Match uses on-device camera processing to perform a preliminary liveness check and compare basic facial proportions against your uploaded profile photos. Raw selfie camera frames are processed only in temporary memory on your device and are NOT saved to device storage or uploaded to Mini Match servers or cloud storage. Only minimal verification status information (status, method, reason, attempt count, and timestamps) is stored with your account profile."
            ),
            LegalSection(
                "3. Voice & Video Calls and Permissions",
                "Audio and camera permissions are requested only when you place, answer, or join a voice or video call, or complete the live selfie step. Voice and video call details (call participants, type, status, timestamps, and duration) are stored securely by Mini Match to manage call history and notifications. Mini Match does not record voice or video calls."
            ),
            LegalSection(
                "4. Notifications",
                "If granted, notification permissions allow Mini Match to display alerts for match requests, messages, incoming calls, and important updates. Missed or ended call alerts open Call Details rather than reconnecting automatically."
            ),
            LegalSection(
                "5. How We Use Information",
                "We use your information strictly to operate Mini Match's core dating, matching, messaging, calling, safety moderation, and abuse-prevention features. Mini Match does not sell your personal information."
            ),
            LegalSection(
                "6. Data Security & Public vs. Private Fields",
                "Your private account fields (such as contact info, notification identifiers, date of birth, and face-check status) are kept out of public discovery profiles and protected by strict account access controls."
            ),
            LegalSection(
                "7. Retention & Your Rights",
                "You can edit your profile, manage your photos, block or report members, adjust privacy controls, or permanently delete your account inside the app under Settings > Delete Account."
            ),
            LegalSection(
                "8. Draft Notice & Legal Contact",
                "This privacy policy is a draft prepared for review prior to public release. Before publishing on Google Play or distributing widely, it must be reviewed and finalized with official operator/company details, applicable jurisdiction disclosures (e.g., DPDP Act, GDPR, CCPA as applicable), and a monitored privacy contact email: $contactLine"
            )
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag(if (isTerms) "terms_back_button" else "privacy_back_button")
                    ) {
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
            maxWidth = 680.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Draft Legal Review Banner
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = BondlyGold.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, BondlyGold.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = BondlyGold,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "DRAFT — For Legal Review",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "This document is a starter draft only and is not final legal advice. Replace placeholders and have qualified counsel review it before public release.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                    }
                }

                // Document Header
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.brandPrimarySoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isTerms) Icons.Filled.Gavel else Icons.Filled.PrivacyTip,
                            contentDescription = null,
                            tint = palette.brandPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Mini Match $title",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Draft Version • Effective upon final approval",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textMuted
                        )
                    }
                }

                sections.forEach { section ->
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = section.heading,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary
                            )
                            Text(
                                text = section.body,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}
