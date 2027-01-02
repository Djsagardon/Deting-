package com.example

import com.example.data.model.BcoinTransaction
import com.example.data.model.BcoinTransactionType
import com.example.data.model.BcoinWallet
import com.example.data.model.BcoinWalletState
import com.example.util.BcoinConfig
import com.example.util.BcoinPolicy
import com.example.util.InsufficientBcoinException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BcoinUnitTest {

    @Test
    fun defaultPolicy_matchesRequestedAmounts_andEnablesDeductions() {
        val cfg = BcoinConfig()
        assertEquals(10L, cfg.welcomeBonusAmount)
        assertEquals(1L, cfg.rewardedAdAmount)
        assertEquals(1L, cfg.matchRequestCost)
        assertEquals(1L, cfg.messageCost)
        assertEquals(5L, cfg.videoCallCostPerBlock)
        assertEquals(3L, cfg.audioCallCostPerBlock)
        assertEquals(300, cfg.callBlockDurationSeconds)
        assertTrue(cfg.welcomeBonusEnabled)
        assertTrue(cfg.matchRequestDeductionsEnabled)
        assertTrue(cfg.messageDeductionsEnabled)
        assertTrue(cfg.callDeductionsEnabled)
        assertFalse(cfg.chargePartialCallBlocks)
        assertFalse(cfg.chargeCallReceiver)
    }

    @Test
    fun calculateCallBlocks_handlesZeroUnansweredPartialAndCompletedBlocks() {
        assertEquals(0, BcoinPolicy.calculateCallBlocks(0, 300, chargePartialBlocks = false))
        assertEquals(0, BcoinPolicy.calculateCallBlocks(-10, 300, chargePartialBlocks = false))
        assertEquals(0, BcoinPolicy.calculateCallBlocks(299, 300, chargePartialBlocks = false))
        assertEquals(1, BcoinPolicy.calculateCallBlocks(300, 300, chargePartialBlocks = false))
        assertEquals(1, BcoinPolicy.calculateCallBlocks(599, 300, chargePartialBlocks = false))
        assertEquals(2, BcoinPolicy.calculateCallBlocks(600, 300, chargePartialBlocks = false))

        assertEquals(0, BcoinPolicy.calculateCallBlocks(0, 300, chargePartialBlocks = true))
        assertEquals(1, BcoinPolicy.calculateCallBlocks(1, 300, chargePartialBlocks = true))
        assertEquals(1, BcoinPolicy.calculateCallBlocks(300, 300, chargePartialBlocks = true))
        assertEquals(2, BcoinPolicy.calculateCallBlocks(301, 300, chargePartialBlocks = true))
    }

    @Test
    fun calculateCallCharge_respectsVideoAudioAndReceiverPolicy() {
        val callerOnly = BcoinConfig(chargePartialCallBlocks = false, chargeCallReceiver = false)
        assertEquals(0L, BcoinPolicy.calculateCallCharge(180, isVideo = true, isCaller = true, config = callerOnly))
        assertEquals(5L, BcoinPolicy.calculateCallCharge(300, isVideo = true, isCaller = true, config = callerOnly))
        assertEquals(10L, BcoinPolicy.calculateCallCharge(650, isVideo = true, isCaller = true, config = callerOnly))
        assertEquals(3L, BcoinPolicy.calculateCallCharge(300, isVideo = false, isCaller = true, config = callerOnly))
        assertEquals(6L, BcoinPolicy.calculateCallCharge(600, isVideo = false, isCaller = true, config = callerOnly))
        // Receiver is NOT charged under default caller-only policy
        assertEquals(0L, BcoinPolicy.calculateCallCharge(600, isVideo = true, isCaller = false, config = callerOnly))
        assertEquals(0L, BcoinPolicy.calculateCallCharge(600, isVideo = false, isCaller = false, config = callerOnly))

        val bothParticipants = callerOnly.copy(chargeCallReceiver = true)
        assertEquals(10L, BcoinPolicy.calculateCallCharge(600, isVideo = true, isCaller = false, config = bothParticipants))
    }

    @Test
    fun canAfford_blocksNegativeBalancesAndInvalidCosts() {
        assertTrue(BcoinPolicy.canAfford(10L, 1L))
        assertTrue(BcoinPolicy.canAfford(1L, 1L))
        assertTrue(BcoinPolicy.canAfford(5L, 5L))
        assertFalse(BcoinPolicy.canAfford(0L, 1L))
        assertFalse(BcoinPolicy.canAfford(2L, 3L))
        assertFalse(BcoinPolicy.canAfford(4L, 5L))
        assertFalse(BcoinPolicy.canAfford(10L, -1L))
    }

    @Test
    fun idempotencyTransactionIds_areDeterministicAndSanitized() {
        assertEquals("welcome_user_123", BcoinPolicy.welcomeBonusTxId("user_123"))
        assertEquals("match_req_a_b", BcoinPolicy.matchRequestTxId("a/b"))
        assertEquals("msg_msg42", BcoinPolicy.messageTxId("msg42"))
        assertEquals("call_c1_b1", BcoinPolicy.callBlockTxId("c1", 1))
        assertEquals("call_c1_b1", BcoinPolicy.callBlockTxId("c1", 0))
        assertEquals("call_c1_b3", BcoinPolicy.callBlockTxId("c1", 3))
        assertEquals("ad_sess_12345678", BcoinPolicy.rewardedAdTxId("sess/12345678"))
        assertEquals(1L, BcoinConfig().rewardedAdAmount)
    }

    @Test
    fun formattingAndModels_workAsExpected() {
        assertEquals("10 Bcoin", BcoinPolicy.formatAmount(10L))
        assertEquals("+10 Bcoin", BcoinPolicy.formatSignedAmount(10L, isCredit = true))
        assertEquals("-1 Bcoin", BcoinPolicy.formatSignedAmount(1L, isCredit = false))

        assertEquals(BcoinTransactionType.WELCOME_BONUS, BcoinTransactionType.fromKey("welcome_bonus"))
        assertEquals(BcoinTransactionType.REWARDED_AD, BcoinTransactionType.fromKey("rewarded_ad"))
        assertEquals(BcoinTransactionType.MATCH_REQUEST, BcoinTransactionType.fromKey("match_request"))
        assertEquals(BcoinTransactionType.MESSAGE_SENT, BcoinTransactionType.fromKey("message_sent"))
        assertEquals(BcoinTransactionType.AUDIO_CALL, BcoinTransactionType.fromKey("audio_call"))
        assertEquals(BcoinTransactionType.VIDEO_CALL, BcoinTransactionType.fromKey("video_call"))
        assertEquals(BcoinTransactionType.FUTURE_REWARD, BcoinTransactionType.fromKey("future_reward"))

        val txCredit = BcoinTransaction(type = "welcome_bonus", direction = "credit", amount = 10L)
        assertTrue(txCredit.isCredit)
        val txDebit = BcoinTransaction(type = "message_sent", direction = "debit", amount = 1L)
        assertFalse(txDebit.isCredit)

        val walletState = BcoinWalletState.Ready(BcoinWallet(userId = "u1", balance = 7L, totalEarned = 10L, totalSpent = 3L))
        assertEquals(7L, walletState.displayBalance)
        assertEquals(0L, BcoinWalletState.NotInitialized.displayBalance)

        val err = InsufficientBcoinException(required = 5L, available = 2L, actionLabel = "Video Call")
        assertTrue(err.message!!.contains("Required: 5 Bcoin"))
        assertTrue(err.message!!.contains("Available: 2 Bcoin"))
    }

    @Test
    fun errorMappingAndTransactionStates_distinguishPermissionAuthNetworkAndPrecondition() {
        val permMsg = com.example.data.repository.BcoinRepository.mapFirestoreErrorMessage("PERMISSION_DENIED")
        assertTrue(permMsg.contains("permission", ignoreCase = true))

        val authMsg = com.example.data.repository.BcoinRepository.mapFirestoreErrorMessage("UNAUTHENTICATED")
        assertTrue(authMsg.contains("sign", ignoreCase = true))

        val netMsg = com.example.data.repository.BcoinRepository.mapFirestoreErrorMessage("UNAVAILABLE")
        assertTrue(netMsg.contains("internet", ignoreCase = true))

        val txErr = com.example.data.model.BcoinTransactionsState.Error(
            message = com.example.data.repository.BcoinRepository.mapFirestoreErrorMessage("PERMISSION_DENIED", isTransactions = true),
            errorCode = "PERMISSION_DENIED"
        )
        assertEquals("PERMISSION_DENIED", txErr.errorCode)
        assertTrue(txErr.message.contains("Bcoin activity"))

        val walletErr = BcoinWalletState.Error(message = permMsg, errorCode = "PERMISSION_DENIED")
        assertEquals("PERMISSION_DENIED", walletErr.errorCode)
        assertEquals(0L, walletErr.displayBalance)
    }

    @Test
    fun checkOwnerMatch_preventsUnauthenticatedAndCrossUserWalletAccess() {
        val repo = com.example.data.repository.BcoinRepository::class.java
        assertEquals(
            null,
            com.example.data.repository.BcoinRepository.checkOwnerMatch("uid_abc", "uid_abc")
        )
        assertEquals(
            null,
            com.example.data.repository.BcoinRepository.checkOwnerMatch(" uid_abc ", "uid_abc")
        )
        assertEquals(
            "EMPTY_UID",
            com.example.data.repository.BcoinRepository.checkOwnerMatch("   ", "uid_abc")
        )
        assertEquals(
            "UNAUTHENTICATED",
            com.example.data.repository.BcoinRepository.checkOwnerMatch("uid_abc", null)
        )
        assertEquals(
            "UNAUTHENTICATED",
            com.example.data.repository.BcoinRepository.checkOwnerMatch("uid_abc", "")
        )
        assertEquals(
            "UID_MISMATCH",
            com.example.data.repository.BcoinRepository.checkOwnerMatch("uid_abc", "uid_other")
        )
        assertTrue(repo.name.endsWith("BcoinRepository"))
    }

    @Test
    fun adminBcoinExemption_requiresActiveTrustedAdminRole() {
        assertTrue(BcoinPolicy.isAdminBcoinExempt("admin", "active"))
        assertTrue(BcoinPolicy.isAdminBcoinExempt(" admin ", "ACTIVE"))
        assertTrue(BcoinPolicy.isAdminBcoinExempt("admin", null))
        assertTrue(BcoinPolicy.isAdminBcoinExempt("admin", ""))

        // Non-admin roles never receive exemption
        assertFalse(BcoinPolicy.isAdminBcoinExempt("user", "active"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("moderator", "active"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("ADMIN", "active"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt(null, "active"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("", "active"))

        // Inactive/suspended/banned/disabled/deleted admin accounts lose exemption
        assertFalse(BcoinPolicy.isAdminBcoinExempt("admin", "suspended"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("admin", "banned"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("admin", "disabled"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("admin", "deleted"))
        assertFalse(BcoinPolicy.isAdminBcoinExempt("admin", "inactive"))

        // Regular user costs and deductions remain unchanged
        val cfg = BcoinPolicy.activeConfig
        assertTrue(cfg.matchRequestDeductionsEnabled)
        assertTrue(cfg.messageDeductionsEnabled)
        assertTrue(cfg.callDeductionsEnabled)
        assertEquals(1L, cfg.matchRequestCost)
        assertEquals(1L, cfg.messageCost)
        assertEquals(3L, cfg.audioCallCostPerBlock)
        assertEquals(5L, cfg.videoCallCostPerBlock)
    }
}
