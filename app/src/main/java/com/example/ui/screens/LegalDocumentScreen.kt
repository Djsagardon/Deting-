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
    val configuredEmail = AppLinksConfig.SUPPORT_EMAIL.trim()
    val contactSentence = if (configuredEmail.isNotEmpty()) {
        "If you have questions about these terms or your privacy, please contact Mini Match support at $configuredEmail or through the Contact Us section in Settings."
    } else {
        "If you have questions about these terms or your privacy, please use the Contact Us section in Settings once official support contact details are published by the app operator."
    }

    val sections = if (isTerms) {
        listOf(
            LegalSection(
                "1. Eligibility and Account Registration",
                "You must be at least 18 years old and legally able to enter into a binding agreement to create or use a Mini Match account. Accounts are created and accessed using Google Sign-In via Firebase Authentication. You are responsible for safeguarding your Google account and all activity that occurs under your Mini Match profile. Each completed profile is assigned a Member ID to support account identification, invitations, and safety enforcement."
            ),
            LegalSection(
                "2. Profiles, Photos, and On-Device Verification",
                "You agree to provide accurate profile information (including display name, date of birth, gender, dating preferences, city/state, bio, and interests) and to upload only genuine photographs of yourself that you have the right to share. During onboarding, Mini Match performs a preliminary on-device live selfie check using Google ML Kit Face Detection as an anti-impersonation step. This check assists platform safety but does not guarantee another member's identity."
            ),
            LegalSection(
                "3. Matching and Discovery",
                "Mini Match enables members to discover profiles, send or respond to match requests, search by Member ID, and form mutual matches. Daily discovery suggestions, request limits, and certain account capabilities may vary based on account standing, trust level, and fair-use protections."
            ),
            LegalSection(
                "4. Messaging",
                "Matched members can exchange text messages and images inside Mini Match. You are solely responsible for the messages and media you send. Do not share sensitive financial details, passwords, or private information with people you do not trust."
            ),
            LegalSection(
                "5. Voice and Video Calls",
                "Mini Match provides optional peer-to-peer WebRTC voice and video calling between eligible matched members. Call availability may depend on account trust level, privacy settings, daily usage limits, and network conditions. Mini Match does not record voice or video calls. You agree not to misuse calling features for harassment, spam, or unlawful conduct."
            ),
            LegalSection(
                "6. Bcoin Virtual Credits",
                "Bcoin is a virtual in-app balance maintained within Mini Match. New accounts that finish initial profile setup receive a one-time welcome bonus of 10 Bcoin under current rules; existing accounts are not eligible for duplicate welcome bonuses. Additional Bcoin may become available through eligible rewarded video ads subject to verification. Bcoin has no monetary or cash value, cannot be transferred, sold, or redeemed for money, and any spending rules (such as for match requests, messages, or calls when active) are displayed inside the Bcoin Center. Balances cannot go below zero."
            ),
            LegalSection(
                "7. Advertising and Rewarded Ads",
                "Mini Match uses Google AdMob to display advertisements, which may include App Open ads, Interstitial ads at natural transitions, and optional Rewarded video ads inside the Bcoin Center. Ad eligibility and privacy preferences are managed through Google's User Messaging Platform (UMP) where required. You must never artificially generate ad impressions, encourage or incentivize clicks on ads, or attempt to manipulate ad reward callbacks."
            ),
            LegalSection(
                "8. Acceptable Conduct and Prohibited Activities",
                "You agree to treat other members with respect. Harassment, bullying, hate speech, threats, impersonation, fraud, scams, sexually explicit unsolicited content, sharing content involving minors, spamming, reverse engineering, attempting to bypass security rules, or interfering with the service are strictly prohibited."
            ),
            LegalSection(
                "9. User-Generated Content",
                "You retain ownership of the photos, profile text, and messages you submit to Mini Match. By submitting content, you grant Mini Match a limited, non-exclusive license to host, display, process, and transmit that content as needed to operate, moderate, and improve the app—including using Firebase services and ImgBB for uploaded profile photos. You may remove photos or delete your account at any time."
            ),
            LegalSection(
                "10. Moderation, Suspension, and Termination",
                "Mini Match provides blocking and reporting tools to protect the community. Accounts that violate these Terms or Community Guidelines may receive warnings, feature restrictions, temporary suspension, or permanent removal. You may permanently delete your account at any time through Settings > Delete Account."
            ),
            LegalSection(
                "11. Disclaimers and Limitation of Liability",
                "Mini Match is provided on an \"as is\" and \"as available\" basis without warranties of uninterrupted operation, error-free performance, match outcomes, or verification accuracy. Always exercise caution when communicating with or meeting people in person. To the extent permitted by applicable law, Mini Match and its operator are not liable for indirect, incidental, or consequential damages arising from your use of the app or interactions with other members."
            ),
            LegalSection(
                "12. Changes to These Terms",
                "We may update these Terms as Mini Match evolves, features change, or legal requirements apply. Updated Terms will be published within the app. Continued use of Mini Match after changes take effect constitutes acceptance of the revised Terms."
            ),
            LegalSection(
                "13. Contact Information",
                contactSentence
            )
        )
    } else {
        listOf(
            LegalSection(
                "1. Overview",
                "This Privacy Policy describes how Mini Match collects, uses, stores, and shares information when you use the Mini Match Android application, based on the features and third-party services integrated into the app."
            ),
            LegalSection(
                "2. Information We Collect",
                "Depending on how you use Mini Match, we process:\n" +
                    "• Account & Authentication Data: Google account identifier and email address provided through Google Sign-In and Firebase Authentication.\n" +
                    "• Profile Information: Display name, date of birth/age (to verify 18+ eligibility), gender, dating preferences, city/state, bio, interests, and your assigned Member ID.\n" +
                    "• Photos & Media: Up to 5 profile photos you choose to upload, plus images you send in chat.\n" +
                    "• Matching & Communication Data: Match requests, accepted matches, rejections, blocks, reports, chat messages, and message delivery metadata.\n" +
                    "• Voice & Video Call Metadata: Participants, call type (audio or video), call status, timestamps, and duration for call history and alerts. Call audio and video streams use peer-to-peer WebRTC and are not recorded by Mini Match.\n" +
                    "• Bcoin Wallet Data: Your Bcoin balance, earned and spent totals, and transaction history ledger.\n" +
                    "• Device & Notification Data: Firebase Cloud Messaging (FCM) registration tokens, basic presence/online status, and usage/quota counters needed to deliver notifications and enforce fair-use limits."
            ),
            LegalSection(
                "3. On-Device Face Check Processing",
                "With your permission during onboarding, Mini Match uses Google ML Kit Face Detection directly on your device to perform a preliminary liveness and basic facial-proportion check against your uploaded profile photos. Raw selfie camera frames are processed strictly in temporary device memory and are not saved to device storage or uploaded to Mini Match servers or cloud storage. Only verification status metadata (such as status, method, reason, attempt count, and timestamps) is stored with your account."
            ),
            LegalSection(
                "4. How We Use Information",
                "We use collected information to operate core app features including sign-in, profile discovery, Member ID search, matching, messaging, voice/video calling, push notifications, Bcoin wallet management, safety moderation, fraud/abuse prevention, and advertising delivery where permitted by your consent preferences. Mini Match does not sell your personal information."
            ),
            LegalSection(
                "5. Third-Party Services & Data Sharing",
                "Mini Match integrates the following third-party services to operate:\n" +
                    "• Google Firebase (Authentication, Cloud Firestore, Cloud Messaging): Hosts authentication, database records, security rules, and push notification delivery.\n" +
                    "• ImgBB: Hosts uploaded profile photo files via ImgBB's image upload API.\n" +
                    "• Google ML Kit (On-Device): Performs local face detection during onboarding without uploading raw selfie frames.\n" +
                    "• Google AdMob & User Messaging Platform (UMP): Serves advertisements (App Open, Interstitial, and Rewarded) and manages regional privacy consent. Google may process device and advertising identifiers, IP address, and ad interaction data in accordance with Google's privacy policies and your consent choices."
            ),
            LegalSection(
                "6. Permissions",
                "Mini Match requests device permissions only when needed for specific features:\n" +
                    "• Camera: For the onboarding live selfie check and video calls.\n" +
                    "• Microphone: For voice and video calls.\n" +
                    "• Notifications: To alert you about match requests, messages, incoming or missed calls, and important updates.\n" +
                    "• Photo Selection: Uses Android's system photo picker rather than requesting broad access to your entire media library."
            ),
            LegalSection(
                "7. Data Security and Visibility",
                "Account data in Cloud Firestore is protected by owner-scoped and match-scoped security rules. Private account details—such as notification tokens, date of birth, verification status metadata, and Bcoin transaction records—are excluded from public discovery cards. You can also manage who can call you or see your online status under Settings > Privacy & Safety."
            ),
            LegalSection(
                "8. Data Retention and Account Deletion",
                "Your profile, match, message, call history, and Bcoin wallet records are retained while your account remains active so the app can function. You may permanently delete your account at any time inside the app via Settings > Delete Account. Specific archival retention timelines for deleted-account logs, safety reports, or third-party host copies (such as ImgBB or Firebase backups) depend on operator policy and each third-party provider's retention practices."
            ),
            LegalSection(
                "9. Your Privacy Rights and Controls",
                "Inside Mini Match you can edit your profile details, manage or remove profile photos, block or report members, adjust privacy and safety preferences, delete your account, and—where required in your region—revisit advertising consent choices via Settings > Ad Privacy Options. Depending on your jurisdiction, you may also have statutory rights to access, correct, export, or delete your personal data or withdraw consent."
            ),
            LegalSection(
                "10. Children's Privacy",
                "Mini Match is strictly intended for adults aged 18 and older. We do not knowingly allow minors to create accounts or collect personal information from anyone under 18."
            ),
            LegalSection(
                "11. Updates to This Policy",
                "We may revise this Privacy Policy as features, integrations, or legal requirements change. Any updates will be made available directly inside the app."
            ),
            LegalSection(
                "12. Contact Us",
                contactSentence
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
                            text = if (isTerms) {
                                "Rules, services, Bcoin, and advertising terms"
                            } else {
                                "How your data is collected, used, and protected"
                            },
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
