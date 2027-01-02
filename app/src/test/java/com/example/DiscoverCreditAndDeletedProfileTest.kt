package com.example

import com.example.ui.components.ACCOUNT_REQUIRED_MESSAGE
import com.example.util.DiscoverCreditPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverCreditAndDeletedProfileTest {

    @Test
    fun loadOrRefresh_neverDeductsDiscoverCredits() {
        assertFalse(DiscoverCreditPolicy.shouldDeductOnLoadOrRefresh())
    }

    @Test
    fun intentionalAction_chargesExactlyOneCredit_andUpdatesRemaining() {
        val decision = DiscoverCreditPolicy.evaluateActionCredit(
            targetUid = "user_b",
            usedToday = 0,
            isAdmin = false,
            isTargetDeleted = false,
            alreadyChargedProfileIds = emptySet(),
            dailyLimit = 10
        )
        assertTrue(decision is DiscoverCreditPolicy.Decision.ChargeOne)
        val charge = decision as DiscoverCreditPolicy.Decision.ChargeOne
        assertEquals(1, charge.nextUsedCount)
        assertEquals(9, charge.remainingAfter)
    }

    @Test
    fun duplicateActionOnSameProfile_isIdempotentAndNeverDoubleCharges() {
        val decision = DiscoverCreditPolicy.evaluateActionCredit(
            targetUid = "user_b",
            usedToday = 3,
            isAdmin = false,
            isTargetDeleted = false,
            alreadyChargedProfileIds = setOf("user_b"),
            dailyLimit = 10
        )
        assertTrue(decision is DiscoverCreditPolicy.Decision.NoCharge)
        val noCharge = decision as DiscoverCreditPolicy.Decision.NoCharge
        assertEquals("already_charged", noCharge.reason)
        assertEquals(3, noCharge.currentUsedCount)
        assertEquals(7, noCharge.remaining)
    }

    @Test
    fun deletedProfile_neverDeductsCredit() {
        val decision = DiscoverCreditPolicy.evaluateActionCredit(
            targetUid = "deleted_user",
            usedToday = 4,
            isAdmin = false,
            isTargetDeleted = true,
            alreadyChargedProfileIds = emptySet(),
            dailyLimit = 10
        )
        assertTrue(decision is DiscoverCreditPolicy.Decision.NoCharge)
        val noCharge = decision as DiscoverCreditPolicy.Decision.NoCharge
        assertEquals("target_deleted", noCharge.reason)
        assertEquals(4, noCharge.currentUsedCount)
        assertEquals(6, noCharge.remaining)
    }

    @Test
    fun admin_isExemptFromDiscoverDailyLimit() {
        val decision = DiscoverCreditPolicy.evaluateActionCredit(
            targetUid = "user_z",
            usedToday = 10,
            isAdmin = true,
            isTargetDeleted = false,
            alreadyChargedProfileIds = emptySet(),
            dailyLimit = 10
        )
        assertTrue(decision is DiscoverCreditPolicy.Decision.NoCharge)
        assertEquals("admin_exempt", (decision as DiscoverCreditPolicy.Decision.NoCharge).reason)
    }

    @Test
    fun dailyLimitReached_blocksEleventhProfileAction() {
        val decision = DiscoverCreditPolicy.evaluateActionCredit(
            targetUid = "user_11",
            usedToday = 10,
            isAdmin = false,
            isTargetDeleted = false,
            alreadyChargedProfileIds = setOf("user_1", "user_2"),
            dailyLimit = 10
        )
        assertTrue(decision is DiscoverCreditPolicy.Decision.LimitReached)
        val blocked = decision as DiscoverCreditPolicy.Decision.LimitReached
        assertEquals(10, blocked.usedCount)
        assertEquals(10, blocked.dailyLimit)
    }

    @Test
    fun profileEligibility_excludesDeletedInactiveAndIncompleteProfiles() {
        assertTrue(DiscoverCreditPolicy.isProfileEligibleStatus("active", profileCompleted = true))
        assertTrue(DiscoverCreditPolicy.isProfileEligibleStatus("ACTIVE", profileCompleted = true))
        assertTrue(DiscoverCreditPolicy.isProfileEligibleStatus("", profileCompleted = true))
        assertTrue(DiscoverCreditPolicy.isProfileEligibleStatus(null, profileCompleted = true))

        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("deleted", profileCompleted = true))
        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("banned", profileCompleted = true))
        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("suspended", profileCompleted = true))
        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("inactive", profileCompleted = true))
        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("deactivated", profileCompleted = true))
        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("disabled", profileCompleted = true))
        assertFalse(DiscoverCreditPolicy.isProfileEligibleStatus("active", profileCompleted = false))
    }

    @Test
    fun accountRequiredMessage_isEnglishOnlyAndClear() {
        assertEquals(
            "Please create your account first to send messages and use other Mini Match features. Once your account is set up, you can earn Bcoins to unlock the features you enjoy.",
            ACCOUNT_REQUIRED_MESSAGE
        )
        assertFalse(Regex("[\\u0980-\\u09FF]").containsMatchIn(ACCOUNT_REQUIRED_MESSAGE))
    }
}
