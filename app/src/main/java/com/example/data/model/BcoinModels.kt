package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.IgnoreExtraProperties

enum class BcoinTransactionType(
    val key: String,
    val label: String,
    val isCredit: Boolean
) {
    WELCOME_BONUS("welcome_bonus", "Welcome Bonus", true),
    MATCH_REQUEST("match_request", "Match Request", false),
    MESSAGE_SENT("message_sent", "Message Sent", false),
    AUDIO_CALL("audio_call", "Audio Call", false),
    VIDEO_CALL("video_call", "Video Call", false),
    REWARDED_AD("rewarded_ad", "Rewarded Ad", true),
    FUTURE_REWARD("future_reward", "Reward", true);

    companion object {
        fun fromKey(raw: String?): BcoinTransactionType {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.key == normalized } ?: FUTURE_REWARD
        }
    }
}

@Keep
@IgnoreExtraProperties
data class BcoinWallet(
    val userId: String = "",
    val balance: Long = 0L,
    val totalEarned: Long = 0L,
    val totalSpent: Long = 0L,
    val welcomeBonusClaimed: Boolean = false,
    val lastTxId: String = "",
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class BcoinTransaction(
    val id: String = "",
    val userId: String = "",
    val type: String = "",
    val amount: Long = 0L,
    val direction: String = "debit",
    val reason: String = "",
    val balanceAfter: Long = 0L,
    val referenceId: String = "",
    val createdAt: Timestamp? = null
) {
    val parsedType: BcoinTransactionType
        get() = BcoinTransactionType.fromKey(type)

    val isCredit: Boolean
        get() = direction.equals("credit", ignoreCase = true)
}

sealed class BcoinWalletState {
    data object Loading : BcoinWalletState()
    data object NotInitialized : BcoinWalletState()
    data class Ready(val wallet: BcoinWallet) : BcoinWalletState()
    data class Error(val message: String, val errorCode: String? = null) : BcoinWalletState()

    val displayBalance: Long
        get() = when (this) {
            is Ready -> wallet.balance
            else -> 0L
        }
}

sealed class BcoinTransactionsState {
    data object Loading : BcoinTransactionsState()
    data class Ready(val transactions: List<BcoinTransaction>) : BcoinTransactionsState()
    data class Error(val message: String, val errorCode: String? = null) : BcoinTransactionsState()
}

object BcoinParser {
    fun walletFromSnapshot(snapshot: DocumentSnapshot?): BcoinWallet? {
        if (snapshot == null || !snapshot.exists()) return null
        val balance = (snapshot.getLong("balance") ?: 0L).coerceAtLeast(0L)
        val totalEarned = (snapshot.getLong("totalEarned") ?: 0L).coerceAtLeast(0L)
        val totalSpent = (snapshot.getLong("totalSpent") ?: 0L).coerceAtLeast(0L)
        return BcoinWallet(
            userId = snapshot.getString("userId").orEmpty().ifBlank { snapshot.id },
            balance = balance,
            totalEarned = totalEarned,
            totalSpent = totalSpent,
            welcomeBonusClaimed = snapshot.getBoolean("welcomeBonusClaimed") == true,
            lastTxId = snapshot.getString("lastTxId").orEmpty(),
            createdAt = snapshot.getTimestamp("createdAt"),
            updatedAt = snapshot.getTimestamp("updatedAt")
        )
    }

    fun transactionFromSnapshot(snapshot: DocumentSnapshot?): BcoinTransaction? {
        if (snapshot == null || !snapshot.exists()) return null
        val typeStr = snapshot.getString("type").orEmpty()
        val parsedType = BcoinTransactionType.fromKey(typeStr)
        val direction = snapshot.getString("direction").orEmpty()
            .ifBlank { if (parsedType.isCredit) "credit" else "debit" }
        return BcoinTransaction(
            id = snapshot.getString("id").orEmpty().ifBlank { snapshot.id },
            userId = snapshot.getString("userId").orEmpty(),
            type = typeStr.ifBlank { parsedType.key },
            amount = (snapshot.getLong("amount") ?: 0L).coerceAtLeast(0L),
            direction = direction,
            reason = snapshot.getString("reason").orEmpty(),
            balanceAfter = (snapshot.getLong("balanceAfter") ?: 0L).coerceAtLeast(0L),
            referenceId = snapshot.getString("referenceId").orEmpty(),
            createdAt = snapshot.getTimestamp("createdAt")
        )
    }
}
