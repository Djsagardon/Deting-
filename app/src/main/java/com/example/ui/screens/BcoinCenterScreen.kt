package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ads.BondlyAdManager
import com.example.ads.ConsentManager
import com.example.ads.findActivity
import com.example.data.model.BcoinTransaction
import com.example.data.model.BcoinTransactionType
import com.example.data.model.BcoinTransactionsState
import com.example.data.model.BcoinWalletState
import com.example.data.repository.BcoinRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.theme.*
import com.example.util.BcoinPolicy
import com.google.firebase.Timestamp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BcoinCenterScreen(
    currentUserId: String,
    bcoinRepository: BcoinRepository,
    onBack: () -> Unit,
    onNavigateToHistory: () -> Unit
) {
    val palette = BondlyTheme.colors
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var retryToken by remember { mutableIntStateOf(0) }
    var isCreatingWallet by remember { mutableStateOf(false) }
    var walletInitError by remember { mutableStateOf<String?>(null) }
    val walletState by remember(currentUserId, retryToken) {
        bcoinRepository.observeWallet(currentUserId)
    }.collectAsState(initial = BcoinWalletState.Loading)

    val recentTxState by remember(currentUserId, retryToken) {
        bcoinRepository.observeTransactionsState(currentUserId, limitCount = 5L)
    }.collectAsState(initial = BcoinTransactionsState.Loading)

    val rewardedState by BondlyAdManager.rewardedState.collectAsState()
    val isAdShowing by BondlyAdManager.isAdCurrentlyShowing.collectAsState()
    val rewardFeedback by BondlyAdManager.lastRewardFeedback.collectAsState()
    val canRequestAds by ConsentManager.canRequestAds.collectAsState()
    val isAdsSdkReady by BondlyAdManager.isSdkInitialized.collectAsState()

    val config = remember { BcoinPolicy.activeConfig }

    LaunchedEffect(canRequestAds, isAdsSdkReady) {
        if (canRequestAds) {
            BondlyAdManager.preloadRewarded(context)
        }
    }

    DisposableEffect(currentUserId, bcoinRepository) {
        BondlyAdManager.onRewardVerifiedForCredit = { sessionToken, isTestMode ->
            bcoinRepository.creditForRewardedAd(
                userId = currentUserId,
                sessionToken = sessionToken,
                isTestMode = isTestMode
            )
        }
        onDispose {
            BondlyAdManager.cancelPendingRewardedShow()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Bcoin Center",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("bcoin_center_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.textPrimary
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onNavigateToHistory,
                        modifier = Modifier.testTag("bcoin_center_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = "Transaction History",
                            tint = palette.brandPrimary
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Live Balance Hero Card
                item {
                    BcoinHeroBalanceCard(
                        walletState = walletState,
                        isCreatingWallet = isCreatingWallet,
                        walletInitError = walletInitError,
                        onRetry = {
                            walletInitError = null
                            retryToken++
                        },
                        onCreateWallet = {
                            if (!isCreatingWallet) {
                                isCreatingWallet = true
                                walletInitError = null
                                coroutineScope.launch {
                                    val result = bcoinRepository.ensureWalletInitialized(currentUserId)
                                    isCreatingWallet = false
                                    result.onFailure { err ->
                                        walletInitError = if (err is com.example.util.NoInternetException) {
                                            "No internet connection. Please connect and try creating your wallet again."
                                        } else {
                                            val code = (err as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name
                                            BcoinRepository.mapFirestoreErrorMessage(code, isTransactions = false)
                                        }
                                    }
                                }
                            }
                        }
                    )
                }

                // 2. Earned & Spent Summary Tiles
                item {
                    val earned = (walletState as? BcoinWalletState.Ready)?.wallet?.totalEarned ?: 0L
                    val spent = (walletState as? BcoinWalletState.Ready)?.wallet?.totalSpent ?: 0L
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        BcoinStatTile(
                            title = "Total Earned",
                            value = BcoinPolicy.formatAmount(earned),
                            icon = Icons.Filled.ArrowDownward,
                            accentColor = OnlineGreen,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bcoin_total_earned_card")
                        )
                        BcoinStatTile(
                            title = "Total Spent",
                            value = BcoinPolicy.formatAmount(spent),
                            icon = Icons.Filled.ArrowUpward,
                            accentColor = palette.brandPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("bcoin_total_spent_card")
                        )
                    }
                }

                // 3. Earning Section — Rewarded Video Ads (placed prominently above Usage Rules)
                item {
                    BcoinRewardedAdCard(
                        walletState = walletState,
                        rewardedState = rewardedState,
                        isAdShowing = isAdShowing,
                        rewardFeedback = rewardFeedback,
                        onWatchAd = {
                            BondlyAdManager.clearRewardFeedback()
                            BondlyAdManager.showRewardedAd(context.findActivity())
                        }
                    )
                }

                // 4. Spending Rules Card
                item {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                        modifier = Modifier.fillMaxWidth()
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
                                Text(
                                    text = "Bcoin Usage Rules",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                                val anyDeductionsLive = config.matchRequestDeductionsEnabled ||
                                    config.messageDeductionsEnabled ||
                                    config.callDeductionsEnabled
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (anyDeductionsLive) OnlineGreen.copy(alpha = 0.14f) else palette.brandPrimarySoft
                                ) {
                                    Text(
                                        text = if (anyDeductionsLive) "Active" else "Preview",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (anyDeductionsLive) OnlineGreen else palette.brandPrimary,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            BcoinRuleRow(
                                icon = Icons.Filled.Favorite,
                                iconTint = palette.brandPrimary,
                                title = "Send Match Request",
                                subtitle = "Charged only when sent successfully",
                                costLabel = "${config.matchRequestCost} Bcoin"
                            )
                            HorizontalDivider(color = palette.border.copy(alpha = 0.65f), thickness = 0.6.dp)
                            BcoinRuleRow(
                                icon = Icons.AutoMirrored.Filled.Chat,
                                iconTint = SuperLikeBlue,
                                title = "Send a Message",
                                subtitle = "Receiving messages is always free",
                                costLabel = "${config.messageCost} Bcoin"
                            )
                            HorizontalDivider(color = palette.border.copy(alpha = 0.65f), thickness = 0.6.dp)
                            BcoinRuleRow(
                                icon = Icons.Filled.Videocam,
                                iconTint = BondlyPurple,
                                title = "Video Call",
                                subtitle = "Per completed 5-minute block",
                                costLabel = "${config.videoCallCostPerBlock} Bcoin"
                            )
                            HorizontalDivider(color = palette.border.copy(alpha = 0.65f), thickness = 0.6.dp)
                            BcoinRuleRow(
                                icon = Icons.Filled.Call,
                                iconTint = OnlineGreen,
                                title = "Audio Call",
                                subtitle = "Per completed 5-minute block",
                                costLabel = "${config.audioCallCostPerBlock} Bcoin"
                            )

                            if (!config.matchRequestDeductionsEnabled &&
                                !config.messageDeductionsEnabled &&
                                !config.callDeductionsEnabled
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = palette.cardElevated,
                                    border = BorderStroke(1.dp, palette.border),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Deductions are paused while final call and existing-account billing rules are reviewed. No Bcoin is currently deducted for matches, messages, or calls.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textMuted,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Recent Transaction History
                item {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 2.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(vertical = 14.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recent Activity",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                                TextButton(
                                    onClick = onNavigateToHistory,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("bcoin_view_all_history_button")
                                ) {
                                    Text(
                                        text = "View All",
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.brandPrimary
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = "View all transactions",
                                        tint = palette.brandPrimary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            when (val txState = recentTxState) {
                                is BcoinTransactionsState.Loading -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 24.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(
                                            color = palette.brandPrimary,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                                is BcoinTransactionsState.Error -> {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp, vertical = 18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = txState.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textMuted
                                        )
                                        OutlinedButton(
                                            onClick = { retryToken++ },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("bcoin_recent_retry_button")
                                        ) {
                                            Text("Retry")
                                        }
                                    }
                                }
                                is BcoinTransactionsState.Ready -> {
                                    val recentTransactions = txState.transactions
                                    if (recentTransactions.isEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 18.dp, vertical = 20.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Icon(
                                                    imageVector = Icons.Filled.ReceiptLong,
                                                    contentDescription = null,
                                                    tint = palette.textMuted,
                                                    modifier = Modifier.size(30.dp)
                                                )
                                                Spacer(modifier = Modifier.height(8.dp))
                                                Text(
                                                    text = "No transactions yet",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = palette.textPrimary
                                                )
                                                Text(
                                                    text = "Your Bcoin credits and spending will appear here.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = palette.textMuted
                                                )
                                            }
                                        }
                                    } else {
                                        recentTransactions.forEachIndexed { idx, tx ->
                                            if (idx > 0) {
                                                HorizontalDivider(
                                                    color = palette.border.copy(alpha = 0.65f),
                                                    thickness = 0.6.dp,
                                                    modifier = Modifier.padding(horizontal = 18.dp)
                                                )
                                            }
                                            BcoinTransactionRow(
                                                tx = tx,
                                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. How Bcoin Works
                item {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Info,
                                    contentDescription = null,
                                    tint = SuperLikeBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "How Bcoin Works",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.textPrimary
                                )
                            }
                            Text(
                                text = "• Genuinely new accounts receive ${config.welcomeBonusAmount} Bcoin once after completing account creation and profile setup.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                            Text(
                                text = "• Existing accounts do not receive the welcome bonus again.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                            Text(
                                text = "• Failed requests, undelivered messages, and unanswered calls never deduct Bcoin.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                            Text(
                                text = "• Balances can never go negative, and every transaction is recorded permanently in your wallet history.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textMuted
                            )
                        }
                    }
                }

                // 7. Future Rewards Placeholder Card

                item {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = palette.card),
                        border = BorderStroke(1.dp, BondlyGold.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bcoin_future_rewards_card")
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
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(BondlyGold.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Stars,
                                            contentDescription = null,
                                            tint = BondlyGold,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Column {
                                        Text(
                                            text = "More Ways to Earn",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = palette.textPrimary
                                        )
                                        Text(
                                            text = "Planned community rewards",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textMuted
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = BondlyGold.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = "Coming Soon",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = BondlyGold,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            HorizontalDivider(color = palette.border.copy(alpha = 0.65f), thickness = 0.6.dp)

                            FutureRewardPlaceholderItem(
                                icon = Icons.Filled.CalendarToday,
                                title = "Activity Streaks",
                                description = "Planned rewards for consistent community check-ins."
                            )
                            FutureRewardPlaceholderItem(
                                icon = Icons.Filled.VerifiedUser,
                                title = "Profile Milestones",
                                description = "Planned bonuses for verified and completed profiles."
                            )
                            FutureRewardPlaceholderItem(
                                icon = Icons.Filled.EmojiEvents,
                                title = "Community Achievements",
                                description = "Additional earning options will appear here once launched."
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BcoinHeroBalanceCard(
    walletState: BcoinWalletState,
    isCreatingWallet: Boolean,
    walletInitError: String?,
    onRetry: () -> Unit,
    onCreateWallet: () -> Unit
) {
    val palette = BondlyTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(BondlyPink, BondlyPurple)
                )
            )
            .padding(22.dp)
            .testTag("bcoin_balance_hero_card")
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(TextWhite.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.MonetizationOn,
                        contentDescription = "Bcoin Balance",
                        tint = BondlyGold,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    text = "Available Bcoin Balance",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = TextWhite.copy(alpha = 0.92f)
                )
            }

            when (walletState) {
                is BcoinWalletState.Loading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = TextWhite,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = "Syncing wallet...",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextWhite
                        )
                    }
                }
                is BcoinWalletState.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = walletState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextWhite
                        )
                        OutlinedButton(
                            onClick = onRetry,
                            border = BorderStroke(1.dp, TextWhite.copy(alpha = 0.8f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextWhite),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("bcoin_retry_button")
                        ) {
                            Text("Retry")
                        }
                    }
                }
                is BcoinWalletState.NotInitialized -> {
                    Text(
                        text = "0 Bcoin",
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = TextWhite
                    )
                    Text(
                        text = "No wallet record found yet. Create your wallet to track your Bcoin balance safely. Existing balances are never reset.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextWhite.copy(alpha = 0.88f)
                    )
                    if (!walletInitError.isNullOrBlank()) {
                        Text(
                            text = walletInitError,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextWhite
                        )
                    }
                    OutlinedButton(
                        onClick = onCreateWallet,
                        enabled = !isCreatingWallet,
                        border = BorderStroke(1.dp, TextWhite.copy(alpha = 0.85f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextWhite),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bcoin_create_wallet_button")
                    ) {
                        if (isCreatingWallet) {
                            CircularProgressIndicator(
                                color = TextWhite,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Creating...")
                        } else {
                            Text("Create Wallet")
                        }
                    }
                }
                is BcoinWalletState.Ready -> {
                    Text(
                        text = BcoinPolicy.formatAmount(walletState.wallet.balance),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = TextWhite
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CloudDone,
                            contentDescription = null,
                            tint = TextWhite.copy(alpha = 0.9f),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (walletState.wallet.welcomeBonusClaimed) {
                                "Synced live • Welcome bonus claimed"
                            } else {
                                "Synced live"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextWhite.copy(alpha = 0.9f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BcoinStatTile(
    title: String,
    value: String,
    icon: ImageVector,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val palette = BondlyTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = palette.card),
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textMuted
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = palette.textPrimary
            )
        }
    }
}

@Composable
private fun BcoinRuleRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    costLabel: String
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = palette.cardElevated,
            border = BorderStroke(1.dp, palette.border)
        ) {
            Text(
                text = costLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }
    }
}

@Composable
private fun FutureRewardPlaceholderItem(
    icon: ImageVector,
    title: String,
    description: String
) {
    val palette = BondlyTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.textMuted,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted
            )
        }
    }
}

@Composable
internal fun BcoinTransactionRow(
    tx: BcoinTransaction,
    modifier: Modifier = Modifier
) {
    val palette = BondlyTheme.colors
    val txType = tx.parsedType
    val (icon, tint) = when (txType) {
        BcoinTransactionType.WELCOME_BONUS -> Icons.Filled.CardGiftcard to OnlineGreen
        BcoinTransactionType.MATCH_REQUEST -> Icons.Filled.Favorite to palette.brandPrimary
        BcoinTransactionType.MESSAGE_SENT -> Icons.AutoMirrored.Filled.Chat to SuperLikeBlue
        BcoinTransactionType.AUDIO_CALL -> Icons.Filled.Call to OnlineGreen
        BcoinTransactionType.VIDEO_CALL -> Icons.Filled.Videocam to BondlyPurple
        BcoinTransactionType.REWARDED_AD -> Icons.Filled.OndemandVideo to OnlineGreen
        BcoinTransactionType.FUTURE_REWARD -> Icons.Filled.Stars to BondlyGold
    }
    val amountColor = if (tx.isCredit) OnlineGreen else palette.brandPrimary

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = txType.label,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = txType.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (tx.reason.isNotBlank()) {
                Text(
                    text = tx.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = formatBcoinTimestamp(tx.createdAt),
                style = MaterialTheme.typography.labelSmall,
                color = palette.textMuted
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = BcoinPolicy.formatSignedAmount(tx.amount, tx.isCredit),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = amountColor
            )
            Text(
                text = "Bal: ${tx.balanceAfter}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textMuted
            )
        }
    }
}

internal fun formatBcoinTimestamp(timestamp: Timestamp?): String {
    if (timestamp == null) return "Pending timestamp"
    val formatter = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Kolkata")
    }
    return "${formatter.format(timestamp.toDate())} IST"
}
