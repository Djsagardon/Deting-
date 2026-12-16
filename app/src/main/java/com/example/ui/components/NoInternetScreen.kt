package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.ui.theme.*
import com.example.util.NetworkConnectivityManager
import kotlinx.coroutines.launch

@Composable
fun NoInternetScreen(
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = {}
) {
    val palette = BondlyTheme.colors
    val coroutineScope = rememberCoroutineScope()
    var isProbing by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
            .testTag("no_internet_screen"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = palette.card),
            border = BorderStroke(1.dp, palette.border),
            elevation = CardDefaults.cardElevation(defaultElevation = if (palette.isDark) 0.dp else 4.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .background(palette.brandPrimarySoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.WifiOff,
                        contentDescription = "No internet connection",
                        tint = palette.brandPrimary,
                        modifier = Modifier.size(40.dp)
                    )
                }

                Text(
                    text = "No internet connection",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = "Please connect to the internet and try again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center
                )

                feedbackMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.brandPrimary,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                PrimaryButton(
                    text = if (isProbing) "Checking connection..." else "Retry",
                    onClick = {
                        if (!isProbing) {
                            isProbing = true
                            feedbackMessage = null
                            coroutineScope.launch {
                                val isNowOnline = NetworkConnectivityManager.probeLiveInternet()
                                isProbing = false
                                if (isNowOnline) {
                                    NetworkConnectivityManager.checkConnectivity(forceProbe = false)
                                    onRetry()
                                } else {
                                    feedbackMessage = "Still offline. Please check your Wi-Fi or mobile data."
                                }
                            }
                        }
                    },
                    isLoading = isProbing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("retry_connection_button")
                )
            }
        }
    }
}
