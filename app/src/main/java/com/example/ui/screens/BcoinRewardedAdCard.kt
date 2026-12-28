package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ads.AdLoadState
import com.example.ads.RewardUiFeedback
import com.example.data.model.BcoinWalletState
import com.example.ui.theme.*
import com.example.util.BcoinPolicy

/**
 * Clean user-facing Earn Bcoin card.
 * Displays only the user's current Bcoin balance, a short explanation,
 * optional friendly feedback after watching or failing to load, and one Watch Ad button.
 */
@Composable
internal fun BcoinRewardedAdCard(
    walletState: BcoinWalletState,
    rewardedState: AdLoadState,
    isAdShowing: Boolean,
    rewardFeedback: RewardUiFeedback?,
    onWatchAd: () -> Unit
) {
    val palette = BondlyTheme.colors
    val isLoading = rewardedState is AdLoadState.Loading
    val balanceLabel = when (walletState) {
        is BcoinWalletState.Ready -> BcoinPolicy.formatAmount(walletState.wallet.balance)
        is BcoinWalletState.NotInitialized -> BcoinPolicy.formatAmount(0L)
        is BcoinWalletState.Loading -> "Syncing..."
        is BcoinWalletState.Error -> "Unavailable"
    }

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
                            contentDescription = "Earn Bcoin",
                            tint = palette.brandPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Text(
                        text = "Earn Bcoin",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.cardElevated,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.testTag("earn_bcoin_balance_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MonetizationOn,
                            contentDescription = null,
                            tint = BondlyGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = balanceLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                    }
                }
            }

            Text(
                text = "Watch a short video ad to earn Bcoin.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )

            if (rewardFeedback != null) {
                val (bannerColor, bannerText) = when (rewardFeedback) {
                    is RewardUiFeedback.Crediting -> SuperLikeBlue to "Adding +${rewardFeedback.amount} Bcoin to your wallet..."
                    is RewardUiFeedback.Credited -> OnlineGreen to (
                        "+${rewardFeedback.amount} Bcoin added! New balance: ${rewardFeedback.newBalance} Bcoin" +
                            if (rewardFeedback.isTestMode) " (Test Ad)." else "."
                        )
                    is RewardUiFeedback.EarnedTestMode -> OnlineGreen to "Thanks for watching! Your reward was received."
                    is RewardUiFeedback.EarnedPendingVerification -> OnlineGreen to "Thanks for watching! Your Bcoin balance will update once the reward is confirmed."
                    is RewardUiFeedback.DismissedIncomplete -> WarningOrange to "The ad closed before finishing, so no Bcoin was earned."
                    is RewardUiFeedback.DuplicateIgnored -> SuperLikeBlue to "This ad reward was already processed."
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

            Button(
                onClick = onWatchAd,
                enabled = !isAdShowing && !isLoading,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.brandPrimary,
                    contentColor = TextWhite
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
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
                    Text("Watch Ad", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
