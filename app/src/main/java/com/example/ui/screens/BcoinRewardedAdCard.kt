package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ads.AdConfig
import com.example.ads.AdLoadState
import com.example.ads.RewardUiFeedback
import com.example.ads.TestRewardEvent
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Earning section card for Bcoin Center featuring explicit-tap Rewarded Video Ads.
 *
 * Security & policy guarantees:
 * - Users must explicitly tap "Watch Video Ad" to start an ad.
 * - Rewards are triggered strictly inside Google's `onUserEarnedReward` callback.
 * - While in Test Mode, reward callbacks are logged strictly in-memory and NEVER alter
 *   the real production Firestore Bcoin balance.
 */
@Composable
internal fun BcoinRewardedAdCard(
    rewardedState: AdLoadState,
    isAdShowing: Boolean,
    canRequestAds: Boolean,
    rewardFeedback: RewardUiFeedback?,
    testRewardEvents: List<TestRewardEvent>,
    onWatchVideoAd: () -> Unit,
    onRetryLoad: () -> Unit,
    onSimulateTestCallback: () -> Unit,
    onSimulateDuplicateCallback: () -> Unit
) {
    val palette = BondlyTheme.colors
    val isReady = rewardedState is AdLoadState.Ready
    val isLoading = rewardedState is AdLoadState.Loading

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.card),
        border = BorderStroke(1.dp, palette.brandPrimary.copy(alpha = 0.45f)),
        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bcoin_rewarded_ad_card")
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(palette.brandPrimarySoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayCircle,
                            contentDescription = "Rewarded Video Ad",
                            tint = palette.brandPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Earn Bcoin",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Watch a short video ad to earn rewards",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textMuted
                        )
                    }
                }
                if (AdConfig.isTestMode) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = WarningOrange.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Test Mode",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = WarningOrange,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Status summary line
            val statusText = when {
                !canRequestAds -> "Checking privacy consent. Tap Watch Video Ad to retry consent check."
                isReady -> "Official test video ad is ready to watch."
                isLoading -> "Loading video ad..."
                rewardedState is AdLoadState.Failed -> {
                    val codeSuffix = rewardedState.errorCode?.let { " (code $it)" } ?: ""
                    "Video ad unavailable$codeSuffix: ${rewardedState.message}. Tap Retry or Watch Video Ad."
                }
                else -> "Tap to load and watch a short video ad."
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted
            )

            // Reward feedback banner (earned / dismissed / duplicate / unavailable)
            if (rewardFeedback != null) {
                val (bannerColor, bannerText) = when (rewardFeedback) {
                    is RewardUiFeedback.EarnedTestMode -> OnlineGreen to (
                        if (rewardFeedback.isSimulated) {
                            "Test callback verified: +${rewardFeedback.amount} ${rewardFeedback.rewardType}. Real Bcoin balance unchanged."
                        } else {
                            "Video completed! +${rewardFeedback.amount} ${rewardFeedback.rewardType} recorded in Test Mode (real balance unchanged)."
                        }
                    )
                    is RewardUiFeedback.DismissedIncomplete -> WarningOrange to "Ad closed before completion. No reward was granted."
                    is RewardUiFeedback.DuplicateIgnored -> SuperLikeBlue to "Duplicate reward callback blocked. No extra credit recorded."
                    is RewardUiFeedback.Unavailable -> ErrorRed to rewardFeedback.reason
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = bannerColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rewarded_ad_feedback_banner")
                ) {
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            // Primary explicit-tap Watch Video Ad button (>= 48dp touch target)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onWatchVideoAd,
                    enabled = !isAdShowing && !isLoading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.brandPrimary,
                        contentColor = TextWhite
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("watch_rewarded_ad_button")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            color = TextWhite,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Loading Ad...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(
                            imageVector = Icons.Filled.OndemandVideo,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Watch Video Ad", fontWeight = FontWeight.Bold)
                    }
                }

                if (rewardedState is AdLoadState.Failed) {
                    OutlinedButton(
                        onClick = onRetryLoad,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("retry_rewarded_ad_button")
                    ) {
                        Text("Retry")
                    }
                }
            }

            // Test Mode verification controls & isolated callback log (never writes to Firestore)
            if (AdConfig.isTestMode) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.cardElevated,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Test Mode Callback Verification",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Text(
                            text = "Official Google test ads are active. Rewarded callbacks are logged locally for testing and never modify your real production Bcoin balance.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textMuted
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSimulateTestCallback,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("test_reward_callback_button")
                            ) {
                                Text("Test Callback", fontWeight = FontWeight.SemiBold)
                            }
                            OutlinedButton(
                                onClick = onSimulateDuplicateCallback,
                                enabled = testRewardEvents.isNotEmpty(),
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("test_duplicate_callback_button")
                            ) {
                                Text("Test Duplicate", fontWeight = FontWeight.SemiBold)
                            }
                        }

                        if (testRewardEvents.isNotEmpty()) {
                            HorizontalDivider(color = palette.border.copy(alpha = 0.65f), thickness = 0.6.dp)
                            Text(
                                text = "Recent Test Callbacks (${testRewardEvents.size})",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textMuted
                            )
                            testRewardEvents.take(3).forEach { ev ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${ev.sourceLabel} (#${ev.sessionId})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.textPrimary
                                    )
                                    Text(
                                        text = "+${ev.rewardAmount} · ${formatShortIstTime(ev.timestampMs)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = OnlineGreen,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Text(
                text = "Production Bcoin credits from video ads require server-side verification (AdMob SSV) before enabling real wallet additions.",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textMuted
            )
        }
    }
}

private fun formatShortIstTime(timestampMs: Long): String {
    val formatter = SimpleDateFormat("hh:mm a", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Kolkata")
    }
    return formatter.format(Date(timestampMs))
}
