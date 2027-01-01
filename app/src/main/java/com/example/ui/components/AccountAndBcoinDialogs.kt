package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MonetizationOn
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.BondlyGold
import com.example.ui.theme.BondlyTheme
import com.example.ui.theme.TextWhite

/**
 * Exact Bengali copy shown when an unauthenticated or incomplete-profile user
 * attempts to message or use protected Mini Match features.
 */
const val ACCOUNT_REQUIRED_BENGALI_MESSAGE =
    "মেসেজ করতে এবং Mini Match-এর অন্যান্য সুবিধা ব্যবহার করতে প্রথমে আপনার অ্যাকাউন্ট তৈরি করুন। অ্যাকাউন্ট তৈরি করার পর Bcoin সংগ্রহ করে আপনার পছন্দের সুবিধাগুলো ব্যবহার করতে পারবেন।"

/**
 * Data representing an insufficient Bcoin prompt triggered by a blocked action.
 */
data class InsufficientBcoinPrompt(
    val actionLabel: String,
    val required: Long,
    val available: Long
)

/**
 * Reusable dialog prompting unauthenticated or incomplete-profile users to create an account.
 */
@Composable
fun AccountRequiredDialog(
    onCreateAccount: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BondlyTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        icon = {
            Icon(
                imageVector = Icons.Default.PersonAdd,
                contentDescription = "Create Account",
                tint = palette.brandPrimary,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = "Create Account",
                color = palette.textPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(
                text = ACCOUNT_REQUIRED_BENGALI_MESSAGE,
                color = palette.textSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onCreateAccount,
                colors = ButtonDefaults.buttonColors(containerColor = palette.brandPrimary),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("account_required_create_button")
            ) {
                Text(
                    text = "Create Account",
                    color = TextWhite,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("account_required_dismiss_button")
            ) {
                Text("Cancel", color = palette.textMuted)
            }
        },
        modifier = Modifier.testTag("account_required_dialog")
    )
}

/**
 * Reusable dialog shown when a user has zero or insufficient Bcoins for an action.
 */
@Composable
fun InsufficientBcoinDialog(
    prompt: InsufficientBcoinPrompt,
    onEarnCoins: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = BondlyTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        icon = {
            Icon(
                imageVector = Icons.Default.MonetizationOn,
                contentDescription = "Insufficient Bcoins",
                tint = BondlyGold,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = "Not Enough Bcoins",
                color = palette.textPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "You need ${prompt.required} Bcoin to ${prompt.actionLabel}, but your current balance is ${prompt.available} Bcoin.",
                    color = palette.textSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = palette.cardElevated,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Watch a rewarded ad in Earn Coins to collect 1 Bcoin right away.",
                        color = palette.textMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onEarnCoins,
                colors = ButtonDefaults.buttonColors(containerColor = BondlyGold),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("insufficient_bcoin_earn_button")
            ) {
                Text(
                    text = "Earn Coins",
                    color = palette.surface,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("insufficient_bcoin_dismiss_button")
            ) {
                Text("Close", color = palette.textMuted)
            }
        },
        modifier = Modifier.testTag("insufficient_bcoin_dialog")
    )
}
