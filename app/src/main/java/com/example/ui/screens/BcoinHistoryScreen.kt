package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.model.BcoinTransactionsState
import com.example.data.repository.BcoinRepository
import com.example.ui.components.BondlyScreenContainer
import com.example.ui.theme.BondlyTheme

private enum class BcoinHistoryFilter(val label: String) {
    ALL("All"),
    EARNED("Earned"),
    SPENT("Spent")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BcoinHistoryScreen(
    currentUserId: String,
    bcoinRepository: BcoinRepository,
    onBack: () -> Unit
) {
    val palette = BondlyTheme.colors
    var selectedFilter by remember { mutableStateOf(BcoinHistoryFilter.ALL) }
    var retryToken by remember { mutableIntStateOf(0) }
    val txState by remember(currentUserId, retryToken) {
        bcoinRepository.observeTransactionsState(currentUserId, limitCount = 200L)
    }.collectAsState(initial = BcoinTransactionsState.Loading)

    val allTransactions = (txState as? BcoinTransactionsState.Ready)?.transactions.orEmpty()
    val filteredTransactions = remember(allTransactions, selectedFilter) {
        when (selectedFilter) {
            BcoinHistoryFilter.ALL -> allTransactions
            BcoinHistoryFilter.EARNED -> allTransactions.filter { it.isCredit }
            BcoinHistoryFilter.SPENT -> allTransactions.filter { !it.isCredit }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Bcoin History",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("bcoin_history_back_button")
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
            maxWidth = 640.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BcoinHistoryFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text(filter.label, fontWeight = FontWeight.SemiBold) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = palette.brandPrimarySoft,
                                selectedLabelColor = palette.brandPrimary
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("bcoin_filter_${filter.name.lowercase()}")
                        )
                    }
                }

                when (val state = txState) {
                    is BcoinTransactionsState.Loading -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = palette.brandPrimary)
                        }
                    }
                    is BcoinTransactionsState.Error -> {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = palette.brandPrimary,
                                    modifier = Modifier.size(40.dp)
                                )
                                Text(
                                    text = state.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.textSecondary,
                                    textAlign = TextAlign.Center
                                )
                                OutlinedButton(
                                    onClick = { retryToken++ },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("bcoin_history_retry_button")
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                    is BcoinTransactionsState.Ready -> {
                        if (filteredTransactions.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.Filled.ReceiptLong,
                                        contentDescription = null,
                                        tint = palette.textMuted,
                                        modifier = Modifier.size(44.dp)
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "No transactions found",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = when (selectedFilter) {
                                            BcoinHistoryFilter.ALL -> "Your complete Bcoin ledger will appear here."
                                            BcoinHistoryFilter.EARNED -> "No earned Bcoin transactions yet."
                                            BcoinHistoryFilter.SPENT -> "No spent Bcoin transactions yet."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.textMuted
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                itemsIndexed(
                                    items = filteredTransactions,
                                    key = { idx, item -> item.id.ifBlank { "tx_$idx" } }
                                ) { _, tx ->
                                    Card(
                                        shape = RoundedCornerShape(18.dp),
                                        colors = CardDefaults.cardColors(containerColor = palette.card),
                                        border = BorderStroke(1.dp, palette.border),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        BcoinTransactionRow(
                                            tx = tx,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
